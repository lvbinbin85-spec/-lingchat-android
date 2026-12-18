package com.lingchat.app

import android.content.Context
import org.json.JSONObject

internal data class CloudSession(
    val userId: String,
    val identifier: String,
    val displayName: String,
    val accessToken: String,
    val bio: String = "",
    val avatarUrl: String? = null,
    val refreshToken: String = "",
    val sessionId: String = "",
    val deviceId: String = ""
)

internal const val API_BASE_URL = "https://xiaxiaoji-api-difc.onrender.com"

internal enum class SessionRefreshResult { SUCCESS, TRANSIENT_FAILURE, UNAUTHORIZED, NO_SESSION }

/**
 * Encrypts the bearer token and session metadata with a non-exportable AES key
 * stored by Android Keystore. The encrypted value can be backed up as ordinary
 * app data, but it cannot be decrypted without the original device key.
 */
internal object CloudSessionVault {
    private const val PREF_KEY = "cloud_session_encrypted_v1"
    private const val KEY_ALIAS = "com.lingchat.app.cloud-session.v1"
    private const val LEGACY_TOKEN_KEY = "cloud_access_token"
    private val legacyKeys = listOf(
        LEGACY_TOKEN_KEY,
        "cloud_user_id",
        "cloud_identifier",
        "cloud_display_name",
        "cloud_bio",
        "cloud_avatar_url"
    )

    private fun keyStore(): java.security.KeyStore =
        java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun secretKey(): javax.crypto.SecretKey {
        val store = keyStore()
        (store.getKey(KEY_ALIAS, null) as? javax.crypto.SecretKey)?.let { return it }
        val generator = javax.crypto.KeyGenerator.getInstance(
            android.security.keystore.KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        )
        val spec = android.security.keystore.KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
                android.security.keystore.KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    fun encrypt(plainText: String): String {
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        require(iv.size == 12) { "Unexpected AES-GCM IV length" }
        val packed = ByteArray(1 + iv.size + encrypted.size)
        packed[0] = 1
        System.arraycopy(iv, 0, packed, 1, iv.size)
        System.arraycopy(encrypted, 0, packed, 1 + iv.size, encrypted.size)
        return android.util.Base64.encodeToString(packed, android.util.Base64.NO_WRAP)
    }

    fun decrypt(encoded: String): String? = runCatching {
        val packed = android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP)
        require(packed.size > 1 + 12 + 16 && packed[0].toInt() == 1) { "Invalid encrypted session envelope" }
        val iv = packed.copyOfRange(1, 13)
        val cipherText = packed.copyOfRange(13, packed.size)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.DECRYPT_MODE,
            secretKey(),
            javax.crypto.spec.GCMParameterSpec(128, iv)
        )
        String(cipher.doFinal(cipherText), Charsets.UTF_8)
    }.getOrNull()

    fun preferenceKey(): String = PREF_KEY
    fun legacyPreferenceKeys(): List<String> = legacyKeys

    private val refreshLock = Any()

    fun getOrCreateInstallationId(prefs: android.content.SharedPreferences): String {
        val existing = prefs.getString("xiaxiaoji_installation_id", null)
        if (!existing.isNullOrBlank()) return existing
        val created = java.util.UUID.randomUUID().toString()
        check(prefs.edit().putString("xiaxiaoji_installation_id", created).commit()) {
            "无法保存本机安装标识"
        }
        return created
    }

    fun readSession(context: Context): CloudSession? {
        val prefs = context.getSharedPreferences("xia_xiao_ji_local", Context.MODE_PRIVATE)
        val encrypted = prefs.getString(PREF_KEY, null) ?: return null
        return decrypt(encrypted)?.let(::parseCloudSession)
    }

    fun readAccessToken(context: Context): String? = readSession(context)?.accessToken
    fun readUserId(context: Context): String? = readSession(context)?.userId

    /**
     * Upgrade a legacy 0.9.56 session once, then rotate the per-installation
     * refresh token. The synchronized section prevents WorkManager and the UI
     * from rotating the same refresh token concurrently in one app process.
     */
    fun refreshSession(context: Context): SessionRefreshResult = synchronized(refreshLock) {
        val prefs = context.getSharedPreferences("xia_xiao_ji_local", Context.MODE_PRIVATE)
        val current = readSession(context) ?: return@synchronized SessionRefreshResult.NO_SESSION
        val deviceId = current.deviceId.ifBlank { getOrCreateInstallationId(prefs) }
        val upgradingLegacySession = current.refreshToken.isBlank() || current.sessionId.isBlank()
        val endpoint = if (upgradingLegacySession) {
            "$API_BASE_URL/v1/auth/session/upgrade"
        } else {
            "$API_BASE_URL/v1/auth/refresh"
        }
        var connection: java.net.HttpURLConnection? = null
        try {
            connection = (java.net.URL(endpoint).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20000
                readTimeout = 25000
                doOutput = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                if (upgradingLegacySession) {
                    setRequestProperty("Authorization", "Bearer ${current.accessToken}")
                }
            }
            val requestBody = if (upgradingLegacySession) {
                JSONObject().put("deviceId", deviceId)
            } else {
                JSONObject()
                    .put("sessionId", current.sessionId)
                    .put("deviceId", deviceId)
                    .put("refreshToken", current.refreshToken)
            }
            connection.outputStream.use {
                it.write(requestBody.toString().toByteArray(Charsets.UTF_8))
            }
            val status = connection.responseCode
            val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status == 401 || status == 403) return@synchronized SessionRefreshResult.UNAUTHORIZED
            if (status == 409 || status == 408 || status == 429 || status >= 500) {
                return@synchronized SessionRefreshResult.TRANSIENT_FAILURE
            }
            if (status !in 200..299) return@synchronized SessionRefreshResult.TRANSIENT_FAILURE

            val response = JSONObject(body)
            val user = response.optJSONObject("user") ?: return@synchronized SessionRefreshResult.TRANSIENT_FAILURE
            val updated = CloudSession(
                userId = user.optString("id").ifBlank { current.userId },
                identifier = user.optString("identifier").ifBlank { current.identifier },
                displayName = user.optString("displayName").ifBlank { current.displayName },
                accessToken = response.optString("accessToken"),
                bio = user.optString("bio"),
                avatarUrl = user.optString("avatarUrl").takeIf { it.isNotBlank() && it != "null" },
                refreshToken = response.optString("refreshToken"),
                sessionId = response.optString("sessionId"),
                deviceId = response.optString("deviceId").ifBlank { deviceId }
            )
            if (updated.accessToken.isBlank() || updated.refreshToken.isBlank() || updated.sessionId.isBlank()) {
                return@synchronized SessionRefreshResult.TRANSIENT_FAILURE
            }
            saveCloudSession(prefs, updated)
            SessionRefreshResult.SUCCESS
        } catch (_: java.net.SocketTimeoutException) {
            SessionRefreshResult.TRANSIENT_FAILURE
        } catch (_: java.io.IOException) {
            SessionRefreshResult.TRANSIENT_FAILURE
        } catch (_: Exception) {
            SessionRefreshResult.TRANSIENT_FAILURE
        } finally {
            connection?.disconnect()
        }
    }

    fun revokeSession(context: Context, session: CloudSession) {
        synchronized(refreshLock) {
            val prefs = context.getSharedPreferences("xia_xiao_ji_local", Context.MODE_PRIVATE)
            val fcmToken = prefs.getString("fcm_device_token", null)
            var connection: java.net.HttpURLConnection? = null
            try {
                if (session.refreshToken.isBlank() || session.sessionId.isBlank() || session.deviceId.isBlank()) {
                    // A user upgrading from the previous 7-day-token app may sign
                    // out before the one-time session upgrade succeeds. Remove only
                    // this installation's FCM token while the legacy access token
                    // is still valid; its JWT cannot be revoked server-side.
                    if (fcmToken.isNullOrBlank()) return
                    connection = (java.net.URL("$API_BASE_URL/v1/push/devices").openConnection() as java.net.HttpURLConnection).apply {
                        requestMethod = "DELETE"
                        connectTimeout = 8000
                        readTimeout = 8000
                        doOutput = true
                        setRequestProperty("Authorization", "Bearer ${session.accessToken}")
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    }
                    connection.outputStream.use {
                        it.write(JSONObject().put("token", fcmToken).toString().toByteArray(Charsets.UTF_8))
                    }
                    connection.responseCode
                    return
                }

                connection = (java.net.URL("$API_BASE_URL/v1/auth/logout").openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8000
                    readTimeout = 8000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
                val body = JSONObject()
                    .put("sessionId", session.sessionId)
                    .put("deviceId", session.deviceId)
                    .put("refreshToken", session.refreshToken)
                    .put("fcmToken", fcmToken ?: JSONObject.NULL)
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                connection.responseCode
            } catch (_: Exception) {
                // Local logout still succeeds; an unrevoked server session expires
                // automatically after its rolling 365-day inactivity window.
            } finally {
                connection?.disconnect()
                // Serialize local logout with refreshSession(). Do not clear a
                // different account if the user signed in again while this network
                // revocation was finishing.
                val latestSession = readSession(context)
                val stillSameSession = latestSession?.userId == session.userId &&
                    if (session.sessionId.isNotBlank()) {
                        latestSession.sessionId == session.sessionId
                    } else {
                        latestSession.accessToken == session.accessToken
                    }
                if (stillSameSession) clearCloudSession(prefs)
            }
        }
    }
}

private fun cloudSessionJson(session: CloudSession): String =
    JSONObject()
        .put("userId", session.userId)
        .put("identifier", session.identifier)
        .put("displayName", session.displayName)
        .put("accessToken", session.accessToken)
        .put("bio", session.bio)
        .put("avatarUrl", session.avatarUrl)
        .put("refreshToken", session.refreshToken)
        .put("sessionId", session.sessionId)
        .put("deviceId", session.deviceId)
        .toString()

private fun parseCloudSession(raw: String): CloudSession? = runCatching {
    val value = JSONObject(raw)
    val token = value.optString("accessToken")
    val userId = value.optString("userId")
    val identifier = value.optString("identifier")
    val displayName = value.optString("displayName")
    if (token.isBlank() || userId.isBlank() || identifier.isBlank() || displayName.isBlank()) {
        return@runCatching null
    }
    CloudSession(
        userId = userId,
        identifier = identifier,
        displayName = displayName,
        accessToken = token,
        bio = value.optString("bio"),
        avatarUrl = value.optString("avatarUrl").takeIf { it.isNotBlank() && it != "null" },
        refreshToken = value.optString("refreshToken"),
        sessionId = value.optString("sessionId"),
        deviceId = value.optString("deviceId")
    )
}.getOrNull()

internal fun loadCloudSession(prefs: android.content.SharedPreferences): CloudSession? {
    val encrypted = prefs.getString(CloudSessionVault.preferenceKey(), null)
    if (!encrypted.isNullOrBlank()) {
        val decrypted = CloudSessionVault.decrypt(encrypted)
        val session = decrypted?.let(::parseCloudSession)
        if (session != null) return session
        // If the hardware-backed key is unavailable or the payload is damaged,
        // fail closed instead of silently keeping an unusable bearer token.
        val editor = prefs.edit().remove(CloudSessionVault.preferenceKey())
        CloudSessionVault.legacyPreferenceKeys().forEach { editor.remove(it) }
        editor.commit()
        return null
    }

    // One-time migration from the previous plaintext SharedPreferences format.
    val legacyToken = prefs.getString("cloud_access_token", null) ?: return null
    val legacySession = CloudSession(
        userId = prefs.getString("cloud_user_id", null).orEmpty(),
        identifier = prefs.getString("cloud_identifier", null).orEmpty(),
        displayName = prefs.getString("cloud_display_name", null).orEmpty(),
        accessToken = legacyToken,
        bio = prefs.getString("cloud_bio", "").orEmpty(),
        avatarUrl = prefs.getString("cloud_avatar_url", null)
    )
    if (legacySession.userId.isBlank() || legacySession.identifier.isBlank() || legacySession.displayName.isBlank()) {
        clearCloudSession(prefs)
        return null
    }
    return runCatching {
        val encryptedValue = CloudSessionVault.encrypt(cloudSessionJson(legacySession))
        val editor = prefs.edit().putString(CloudSessionVault.preferenceKey(), encryptedValue)
        CloudSessionVault.legacyPreferenceKeys().forEach(editor::remove)
        check(editor.commit()) { "无法保存加密登录状态" }
        legacySession
    }.getOrElse {
        clearCloudSession(prefs)
        null
    }
}

internal fun saveCloudSession(prefs: android.content.SharedPreferences, session: CloudSession) {
    val encrypted = CloudSessionVault.encrypt(cloudSessionJson(session))
    val editor = prefs.edit().putString(CloudSessionVault.preferenceKey(), encrypted)
    CloudSessionVault.legacyPreferenceKeys().forEach(editor::remove)
    check(editor.commit()) { "无法安全保存登录状态，请重新登录后重试。" }
}

internal fun clearCloudSession(prefs: android.content.SharedPreferences) {
    val editor = prefs.edit().remove(CloudSessionVault.preferenceKey())
    CloudSessionVault.legacyPreferenceKeys().forEach(editor::remove)
    editor.commit()
}

internal suspend fun requestCloudAuth(path: String, payload: JSONObject): CloudSession =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val connection = (java.net.URL(API_BASE_URL + path).openConnection() as java.net.HttpURLConnection)
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15000
            connection.readTimeout = 20000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val responseText = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val response = runCatching { JSONObject(responseText) }.getOrElse { JSONObject() }
            if (status !in 200..299) {
                throw IllegalStateException(
                    response.optString("message").ifBlank {
                        when (response.optString("error")) {
                            "IDENTIFIER_TAKEN" -> "这个账号已经注册，请切换到登录。"
                            "INVALID_CREDENTIALS" -> "账号或密码不正确。"
                            "INVALID_INPUT" -> "信息格式不正确，请检查账号和密码（密码至少 8 位）。"
                            else -> "请求失败（$status），请稍后重试。"
                        }
                    }
                )
            }
            val user = response.getJSONObject("user")
            CloudSession(
                userId = user.getString("id"),
                identifier = user.getString("identifier"),
                displayName = user.getString("displayName"),
                accessToken = response.getString("accessToken"),
                bio = user.optString("bio"),
                avatarUrl = user.optString("avatarUrl").takeIf { it.isNotBlank() && it != "null" },
                refreshToken = response.optString("refreshToken"),
                sessionId = response.optString("sessionId"),
                deviceId = response.optString("deviceId")
            )
        } finally {
            connection.disconnect()
        }
    }

