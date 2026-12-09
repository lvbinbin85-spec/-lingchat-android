package com.lingchat.app

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Account-scoped local data archive.
 *
 * Deliberately excludes cloud session credentials, FCM tokens, RTC secrets,
 * passwords, temporary cache files and media blobs. Media must be migrated
 * through their durable cloud URLs/objects, not from cacheDir.
 */
internal object LocalDataMigration {
    private const val FORMAT = "xiaxiaoji-local-backup"
    private const val VERSION = 1
    private val allowedAccountKeys = setOf(
        "conversations",
        "messages",
        "moments",
        "cloud_conversations",
        "deleted_conversations"
    )

    data class ImportResult(
        val restoredKeys: Int,
        val skippedKeys: Int,
        val backupId: String
    )

    fun export(preferences: SharedPreferences, userId: String): String {
        require(userId.isNotBlank()) { "账号信息无效，无法导出" }
        val prefix = accountStoragePrefix(userId) + "_"
        val values = JSONObject()

        // Explicit allow-list only. Never export arbitrary SharedPreferences keys.
        for (suffix in allowedAccountKeys) {
            val key = prefix + suffix
            val value = preferences.all[key]
            if (value is String) values.put(key, value)
            if (suffix == "deleted_conversations" && value is Set<*>) {
                values.put(key, JSONArray(value.filterIsInstance<String>()))
            }
        }

        val aiHistoryKey = "ai_history_$userId"
        val aiDraftKey = "ai_draft_$userId"
        (preferences.all[aiHistoryKey] as? String)?.let { values.put(aiHistoryKey, it) }
        (preferences.all[aiDraftKey] as? String)?.let { values.put(aiDraftKey, it) }

        val payload = JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("userId", userId)
            .put("createdAt", System.currentTimeMillis())
            .put("values", values)
        val canonical = payload.toString()
        return JSONObject()
            .put("payload", payload)
            .put("sha256", sha256(canonical))
            .toString()
    }

    fun import(
        preferences: SharedPreferences,
        archiveText: String,
        signedInUserId: String
    ): ImportResult {
        require(signedInUserId.isNotBlank()) { "当前账号无效，无法导入" }
        val envelope = JSONObject(archiveText)
        val payload = envelope.getJSONObject("payload")
        require(payload.optString("format") == FORMAT) { "这不是夏小集本地备份文件" }
        require(payload.optInt("version") == VERSION) { "备份文件版本不受支持" }
        require(payload.optString("userId") == signedInUserId) {
            "备份所属账号与当前登录账号不一致，已阻止导入"
        }
        require(envelope.optString("sha256") == sha256(payload.toString())) {
            "备份文件校验失败，文件可能已损坏或被修改"
        }

        val backupId = sha256(payload.toString()).take(32)
        val marker = "local_backup_imported_$backupId"
        if (preferences.getBoolean(marker, false)) {
            return ImportResult(0, 0, backupId)
        }

        val values = payload.getJSONObject("values")
        val editor = preferences.edit()
        var restored = 0
        var skipped = 0
        val prefix = accountStoragePrefix(signedInUserId) + "_"
        val allowedKeys = allowedAccountKeys.map { prefix + it }.toSet() +
            setOf("ai_history_$signedInUserId", "ai_draft_$signedInUserId")

        val keys = values.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            require(key in allowedKeys) { "备份包含不允许导入的数据项：$key" }
            val existing = preferences.all[key]
            val incoming = values.get(key)

            // Never overwrite existing local content. A user can restore to a clean
            // install; on an occupied install, existing data remains authoritative.
            if (existing != null) {
                skipped++
                continue
            }
            when (incoming) {
                is String -> editor.putString(key, incoming)
                is JSONArray -> {
                    if (key == prefix + "deleted_conversations") {
                        val set = buildSet {
                            for (i in 0 until incoming.length()) {
                                incoming.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                            }
                        }
                        editor.putStringSet(key, set)
                    } else {
                        skipped++
                        continue
                    }
                }
                else -> {
                    skipped++
                    continue
                }
            }
            restored++
        }
        editor.putBoolean(marker, true).apply()
        return ImportResult(restored, skipped, backupId)
    }

    private fun accountStoragePrefix(identifier: String): String {
        return "account_" + sha256(identifier).take(16)
    }

    private fun sha256(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
