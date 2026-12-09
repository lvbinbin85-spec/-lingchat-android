package com.lingchat.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.pm.PackageManager
import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

private const val PUSH_API_BASE = "https://xiaxiaoji-api-difc.onrender.com"
private const val PUSH_PREFS = "xia_xiao_ji_local"
private const val PUSH_TOKEN_KEY = "fcm_device_token"
private const val VIVO_TOKEN_KEY = "vivo_device_token"
private const val CALL_CHANNEL_ID = "incoming_calls"
private const val MESSAGE_CHANNEL_ID = "chat_messages"

object PushNotifications {
    const val PREF_APP_FOREGROUND = "push_app_foreground"
    const val PREF_ACTIVE_CONVERSATION = "push_active_conversation_id"
    const val PREF_OPEN_CONVERSATION = "push_open_conversation_id"
    const val PREF_VIVO_PUSH_CONSENT = "vivo_push_privacy_consent"
    const val PREF_DEVICE_REGISTRATION_STATUS = "push_device_registration_status"
    fun registrationStatusKey(userId: String): String = "${PREF_DEVICE_REGISTRATION_STATUS}_$userId"

    fun registerCurrentToken(
        context: Context,
        accessToken: String,
        onResult: ((Boolean, String?) -> Unit)? = null
    ) {
        val prefs = context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
        if (isVivoDevice() && prefs.getBoolean(PREF_VIVO_PUSH_CONSENT, false)) {
            tryRegisterVivo(context, accessToken) { vivoReady, detail ->
                if (vivoReady) {
                    onResult?.let { callback -> Handler(Looper.getMainLooper()).post { callback(true, detail) } }
                } else {
                    registerFcmToken(context, accessToken, "vivo通道暂不可用：${detail ?: "未完成配置"}", onResult)
                }
            }
        } else {
            registerFcmToken(context, accessToken, null, onResult)
        }
    }

    fun setVivoPushConsent(
        context: Context,
        accessToken: String,
        enabled: Boolean,
        onResult: ((Boolean, String?) -> Unit)? = null
    ) {
        val prefs = context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(PREF_VIVO_PUSH_CONSENT, enabled).apply()
        if (enabled) {
            registerCurrentToken(context, accessToken, onResult)
            return
        }

        prefs.edit().putBoolean("vivo_push_active", false).apply()
        val vivoToken = prefs.getString(VIVO_TOKEN_KEY, null)
        if (!vivoToken.isNullOrBlank()) {
            sendDeviceRequest(context, accessToken, vivoToken, "DELETE", "VIVO", null)
        }
        prefs.edit().remove(VIVO_TOKEN_KEY).apply()
        VivoPushBridge.stop(context)
        registerFcmToken(context, accessToken, null, onResult)
    }

    fun unregisterCurrentToken(context: Context, accessToken: String) {
        val prefs = context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
        val fcmToken = prefs.getString(PUSH_TOKEN_KEY, null)
        val vivoToken = prefs.getString(VIVO_TOKEN_KEY, null)
        if (!fcmToken.isNullOrBlank()) {
            sendDeviceRequest(context, accessToken, fcmToken, "DELETE", "ANDROID", null)
        }
        if (!vivoToken.isNullOrBlank()) {
            sendDeviceRequest(context, accessToken, vivoToken, "DELETE", "VIVO", null)
        }
        prefs.edit()
            .remove(VIVO_TOKEN_KEY)
            .putBoolean("vivo_push_active", false)
            .apply()
        VivoPushBridge.stop(context)
    }

    fun onNewToken(context: Context, token: String) {
        val prefs = context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(PUSH_TOKEN_KEY, token).apply()
        val accessToken = prefs.getString("cloud_access_token", null) ?: return
        registerCurrentToken(context, accessToken)
    }

    private fun registerFcmToken(
        context: Context,
        accessToken: String,
        fallbackReason: String?,
        onResult: ((Boolean, String?) -> Unit)?
    ) {
        if (FirebaseApp.getApps(context).isEmpty()) {
            onResult?.let { callback ->
                Handler(Looper.getMainLooper()).post { callback(false, "应用未加载 Firebase 配置") }
            }
            return
        }
        try {
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                if (!task.isSuccessful) {
                    onResult?.let { callback ->
                        callback(false, task.exception?.message ?: "无法获取 FCM 设备令牌")
                    }
                    return@addOnCompleteListener
                }
                val token = task.result?.takeIf { it.isNotBlank() }
                if (token == null) {
                    onResult?.let { callback -> callback(false, "Firebase 返回空设备令牌") }
                    return@addOnCompleteListener
                }
                context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
                    .edit().putString(PUSH_TOKEN_KEY, token).apply()
                sendDeviceRequest(context, accessToken, token, "POST", "ANDROID") { registered, detail ->
                    val message = if (registered) {
                        if (fallbackReason.isNullOrBlank()) "FCM" else "FCM 回退通道（$fallbackReason）"
                    } else detail
                    onResult?.let { callback -> callback(registered, message) }
                }
            }
        } catch (error: Exception) {
            onResult?.let { callback ->
                Handler(Looper.getMainLooper()).post {
                    callback(false, error.message ?: "Firebase 初始化失败")
                }
            }
        }
    }

    private fun isVivoDevice(): Boolean {
        val identity = (Build.BRAND + " " + Build.MANUFACTURER + " " + Build.PRODUCT)
            .lowercase(java.util.Locale.ROOT)
        return identity.contains("vivo") || identity.contains("iqoo")
    }

    private fun isVivoSdkConfigured(context: Context): Boolean {
        return runCatching {
            val info = context.packageManager.getApplicationInfo(
                context.packageName,
                PackageManager.GET_META_DATA
            )
            val appId = info.metaData?.get("com.vivo.push.app_id")?.toString().orEmpty()
            val appKey = info.metaData?.get("com.vivo.push.api_key")?.toString().orEmpty()
            appId.isNotBlank() && appId != "0" && appKey.isNotBlank() && appKey != "0"
        }.getOrDefault(false)
    }

    private fun vivoBackendReady(accessToken: String): Boolean {
        return runCatching {
            val connection = (URL("$PUSH_API_BASE/v1/push/providers").openConnection() as HttpURLConnection)
            try {
                connection.requestMethod = "GET"
                connection.connectTimeout = 8000
                connection.readTimeout = 8000
                connection.setRequestProperty("Authorization", "Bearer $accessToken")
                if (connection.responseCode != HttpURLConnection.HTTP_OK) return false
                val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                JSONObject(body).optJSONObject("providers")?.optBoolean("vivo", false) == true
            } finally {
                connection.disconnect()
            }
        }.getOrDefault(false)
    }

    private fun tryRegisterVivo(
        context: Context,
        accessToken: String,
        onResult: (Boolean, String?) -> Unit
    ) {
        Thread {
            if (!isVivoSdkConfigured(context)) {
                Handler(Looper.getMainLooper()).post {
                    onResult(false, "尚未配置 vivo 开放平台 AppID/AppKey 或官方 SDK")
                }
                return@Thread
            }
            if (!vivoBackendReady(accessToken)) {
                Handler(Looper.getMainLooper()).post {
                    onResult(false, "服务器尚未配置 vivo 推送凭据")
                }
                return@Thread
            }
            Handler(Looper.getMainLooper()).post {
                VivoPushBridge.start(
                    context,
                    onReady = { regId ->
                        val prefs = context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
                        prefs.edit().putString(VIVO_TOKEN_KEY, regId).apply()
                        sendDeviceRequest(context, accessToken, regId, "POST", "VIVO") { registered, error ->
                            if (!registered) {
                                onResult(false, error ?: "vivo RegId 登记失败")
                                return@sendDeviceRequest
                            }
                            prefs.edit().putBoolean("vivo_push_active", true).apply()
                            val fcmToken = prefs.getString(PUSH_TOKEN_KEY, null)
                            if (!fcmToken.isNullOrBlank()) {
                                sendDeviceRequest(context, accessToken, fcmToken, "DELETE", "ANDROID", null)
                            }
                            onResult(true, "vivo/iQOO 系统推送通道")
                        }
                    },
                    onFailure = { error -> onResult(false, error) }
                )
            }
        }.start()
    }

    private fun sendDeviceRequest(
        context: Context,
        accessToken: String,
        token: String,
        method: String,
        platform: String = "ANDROID",
        onResult: ((Boolean, String?) -> Unit)?
    ) {
        Thread {
            var result: Pair<Boolean, String?> = false to "设备登记请求未完成"
            try {
                val connection = (URL("$PUSH_API_BASE/v1/push/devices").openConnection() as HttpURLConnection)
                try {
                    connection.requestMethod = method
                    connection.connectTimeout = 10000
                    connection.readTimeout = 10000
                    connection.setRequestProperty("Authorization", "Bearer $accessToken")
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.doOutput = true
                    connection.outputStream.use {
                        it.write((if (method == "POST") JSONObject().put("token", token).put("platform", platform) else JSONObject().put("token", token)).toString().toByteArray(Charsets.UTF_8))
                    }
                    val code = connection.responseCode
                    if (code in 200..299) {
                        result = true to null
                    } else {
                        val detail = runCatching {
                            (connection.errorStream ?: connection.inputStream)
                                .bufferedReader(Charsets.UTF_8).use { it.readText() }
                        }.getOrNull()?.take(240)
                        result = false to ("服务器拒绝设备登记（HTTP $code）" + if (detail.isNullOrBlank()) "" else "：$detail")
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (error: Exception) {
                result = false to (error.message ?: "连接推送登记服务失败")
            }
            onResult?.let { callback ->
                Handler(Looper.getMainLooper()).post { callback(result.first, result.second) }
            }
        }.start()
    }
}

class XiaXiaoJiMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        PushNotifications.onNewToken(this, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val data = message.data
        when (data["type"]) {
            "call.invite" -> {
                val callId = data["callId"].orEmpty()
                val conversationId = data["conversationId"].orEmpty()
                if (callId.isBlank() || conversationId.isBlank()) return
                val validatedCall = fetchValidatedIncomingCall(callId, conversationId) ?: return
                showIncomingCall(validatedCall)
            }
            "message.new" -> showNewMessageNotification(data)
            "cloudflare.usage" -> showCloudflareUsageAlert(data)
        }
    }

    private fun showCloudflareUsageAlert(data: Map<String, String>) {
        val level = data["level"]?.toIntOrNull() ?: return
        val usedGb = data["usedGb"]?.toBigDecimalOrNull()?.toPlainString() ?: return
        val title = data["title"].orEmpty().ifBlank { "夏小集流量提醒" }
        val body = data["body"].orEmpty().ifBlank { "本月 Cloudflare TURN 出站流量已达到预警线：$usedGb GB" }
        val channelId = "cloudflare_usage_alerts"
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(channelId, "流量安全预警", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "夏小集 Cloudflare 月度流量和费用安全提醒"
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
                }
            )
        }
        val openApp = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this, 730000 + level, openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) return
        runCatching { NotificationManagerCompat.from(this).notify(730000 + level, notification) }
    }

    // FCM payloads are only wake-up hints. Confirm the invitation against the
    // authenticated API before showing caller-supplied details to the user.
    private fun fetchValidatedIncomingCall(callId: String, conversationId: String): JSONObject? {
        val accessToken = getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
            .getString("cloud_access_token", null) ?: return null
        return runCatching {
            val connection = (URL("$PUSH_API_BASE/v1/calls/incoming").openConnection() as HttpURLConnection)
            try {
                connection.requestMethod = "GET"
                connection.connectTimeout = 6000
                connection.readTimeout = 6000
                connection.setRequestProperty("Authorization", "Bearer $accessToken")
                if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
                val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val calls = JSONObject(body).optJSONArray("calls") ?: return null
                for (index in 0 until calls.length()) {
                    val call = calls.optJSONObject(index) ?: continue
                    if (call.optString("callId") == callId &&
                        call.optString("conversationId") == conversationId
                    ) return call
                }
                null
            } finally {
                connection.disconnect()
            }
        }.getOrNull()
    }

    private fun showIncomingCall(call: JSONObject) {
        val callId = call.optString("callId")
        val conversationId = call.optString("conversationId")
        if (callId.isBlank() || conversationId.isBlank()) return

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CALL_CHANNEL_ID, "来电通知", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "好友语音和视频来电"
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                }
            )
        }

        val openApp = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("incoming_call_id", callId)
            putExtra("incoming_conversation_id", conversationId)
        }
        val pendingIntent = PendingIntent.getActivity(
            this, callId.hashCode(), openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val callerName = call.optString("callerName").ifBlank { "好友" }
        val mediaLabel = if (call.optString("mediaType") == "VIDEO") "视频来电" else "语音来电"
        val notification = NotificationCompat.Builder(this, CALL_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle("$callerName 邀请你通话")
            .setContentText(mediaLabel)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) return
        runCatching { NotificationManagerCompat.from(this).notify(callId.hashCode(), notification) }
    }

    private fun showNewMessageNotification(data: Map<String, String>) {
        val conversationId = data["conversationId"].orEmpty()
        if (conversationId.isBlank()) return

        val prefs = getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
        val appForeground = prefs.getBoolean(PushNotifications.PREF_APP_FOREGROUND, false)
        val activeConversation = prefs.getString(PushNotifications.PREF_ACTIVE_CONVERSATION, "").orEmpty()
        if (appForeground && activeConversation == conversationId) return

        val senderName = data["senderName"].orEmpty().ifBlank { "好友" }
        val preview = data["preview"].orEmpty().ifBlank { "给你发来一条新消息" }
        val notificationId = conversationId.hashCode().let { if (it == 0) 1 else it }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(MESSAGE_CHANNEL_ID, "聊天消息", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "好友发来新消息时提醒你"
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
                    enableVibration(true)
                    setSound(
                        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build()
                    )
                }
            )
        }

        val openConversation = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_conversation_id", conversationId)
        }
        val pendingIntent = PendingIntent.getActivity(
            this, notificationId, openConversation,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val genericLockScreen = NotificationCompat.Builder(this, MESSAGE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle("夏小集")
            .setContentText("你收到一条新消息")
            .build()
        val notification = NotificationCompat.Builder(this, MESSAGE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(senderName)
            .setContentText(preview)
            .setStyle(NotificationCompat.BigTextStyle().bigText(preview))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(genericLockScreen)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) return
        runCatching { NotificationManagerCompat.from(this).notify(notificationId, notification) }
    }
}
