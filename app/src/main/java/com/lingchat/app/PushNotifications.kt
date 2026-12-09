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
private const val CALL_CHANNEL_ID = "incoming_calls_v2"
private const val MESSAGE_CHANNEL_ID = "chat_messages"

object PushNotifications {
    const val PREF_APP_FOREGROUND = "push_app_foreground"
    const val PREF_ACTIVE_CONVERSATION = "push_active_conversation_id"
    const val PREF_OPEN_CONVERSATION = "push_open_conversation_id"

    fun registerCurrentToken(
        context: Context,
        accessToken: String,
        onResult: ((Boolean, String?) -> Unit)? = null
    ) {
        fun report(success: Boolean, detail: String?) {
            onResult?.let { callback -> Handler(Looper.getMainLooper()).post { callback(success, detail) } }
        }
        if (FirebaseApp.getApps(context).isEmpty()) {
            report(false, "应用未加载 Firebase 配置")
            return
        }
        try {
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                if (!task.isSuccessful) {
                    report(false, task.exception?.message ?: "无法获取 FCM 设备令牌")
                    return@addOnCompleteListener
                }
                val token = task.result?.takeIf { it.isNotBlank() }
                if (token == null) {
                    report(false, "Firebase 返回空设备令牌")
                    return@addOnCompleteListener
                }
                context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
                    .edit().putString(PUSH_TOKEN_KEY, token).apply()
                sendDeviceRequest(context, accessToken, token, "POST", ::report)
            }
        } catch (error: Exception) {
            report(false, error.message ?: "Firebase 初始化失败")
        }
    }

    fun unregisterCurrentToken(context: Context, accessToken: String) {
        val token = context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
            .getString(PUSH_TOKEN_KEY, null) ?: return
        sendDeviceRequest(context, accessToken, token, "DELETE", null)
    }

    fun onNewToken(context: Context, token: String) {
        val prefs = context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(PUSH_TOKEN_KEY, token).apply()
        val accessToken = prefs.getString("cloud_access_token", null) ?: return
        sendDeviceRequest(context, accessToken, token, "POST", null)
    }

    private fun sendDeviceRequest(
        context: Context,
        accessToken: String,
        token: String,
        method: String,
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
                        it.write(JSONObject().put("token", token).put("platform", "ANDROID").toString().toByteArray(Charsets.UTF_8))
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
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 700, 350, 700)
                    setSound(
                        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build()
                    )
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
