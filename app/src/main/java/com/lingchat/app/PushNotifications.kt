package com.lingchat.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.flow.MutableStateFlow

private const val PUSH_API_BASE = "https://xiaxiaoji-api-difc.onrender.com"
private const val PUSH_PREFS = "xia_xiao_ji_local"
private const val PUSH_TOKEN_KEY = "fcm_device_token"
private const val CALL_CHANNEL_ID = "incoming_calls_v2"
private const val MESSAGE_CHANNEL_ID = "chat_messages_v2"

data class PendingCallNotification(
    val callId: String,
    val conversationId: String,
    val callerName: String,
    val mediaType: String,
    val callerId: String
)

object PushNotifications {
    val pendingIncomingCall = MutableStateFlow<PendingCallNotification?>(null)
    const val PREF_APP_FOREGROUND = "push_app_foreground"
    const val PREF_ACTIVE_CONVERSATION = "push_active_conversation_id"
    const val PREF_OPEN_CONVERSATION = "push_open_conversation_id"
    fun registerCurrentToken(context: Context, accessToken: String) {
        if (FirebaseApp.getApps(context).isEmpty()) return
        runCatching {
            FirebaseMessaging.getInstance().token
                .addOnSuccessListener { token ->
                    context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
                        .edit().putString(PUSH_TOKEN_KEY, token).apply()
                    sendDeviceRequest(context, accessToken, token, "POST")
                }
        }
    }

    fun unregisterCurrentToken(context: Context, accessToken: String) {
        val token = context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
            .getString(PUSH_TOKEN_KEY, null) ?: return
        Thread { sendDeviceRequest(context, accessToken, token, "DELETE") }.start()
    }

    fun onNewToken(context: Context, token: String) {
        val prefs = context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(PUSH_TOKEN_KEY, token).apply()
        val accessToken = prefs.getString("cloud_access_token", null) ?: return
        Thread { sendDeviceRequest(context, accessToken, token, "POST") }.start()
    }

    private fun sendDeviceRequest(context: Context, accessToken: String, token: String, method: String) {
        Thread {
            runCatching {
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
                    connection.responseCode
                } finally {
                    connection.disconnect()
                }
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
            "call.invite" -> showIncomingCall(data)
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
        runCatching { NotificationManagerCompat.from(this).notify(730000 + level, notification) }
    }

    // High-priority FCM handlers have a short execution window. Display
    // the call notification immediately instead of waiting for a sleeping API.
    private fun showIncomingCall(data: Map<String, String>) {
        val callId = data["callId"].orEmpty()
        val conversationId = data["conversationId"].orEmpty()
        if (callId.isBlank() || conversationId.isBlank()) return

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CALL_CHANNEL_ID, "来电通知", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "好友语音和视频来电，支持锁屏提醒"
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 700, 350, 700, 350, 1000)
                    setSound(
                        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build()
                    )
                }
            )
        }

        val callerName = data["callerName"].orEmpty().ifBlank { "好友" }
        val mediaType = data["mediaType"].orEmpty().ifBlank { "AUDIO" }
        val callerId = data["callerId"].orEmpty()
        val openApp = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("incoming_call_notification", true)
            putExtra("incoming_call_id", callId)
            putExtra("incoming_conversation_id", conversationId)
            putExtra("incoming_caller_name", callerName)
            putExtra("incoming_media_type", mediaType)
            putExtra("incoming_caller_id", callerId)
        }
        val pendingIntent = PendingIntent.getActivity(
            this, callId.hashCode(), openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val mediaLabel = if (mediaType == "VIDEO") "视频来电" else "语音来电"
        val notificationBuilder = NotificationCompat.Builder(this, CALL_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle(callerName + " 邀请你通话")
            .setContentText(mediaLabel)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setTimeoutAfter(45_000L)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)

        // Android 14+ may withhold full-screen intent access. Keep a high-priority
        // heads-up notification as the fallback instead of assuming permission.
        if (Build.VERSION.SDK_INT < 34 || manager.canUseFullScreenIntent()) {
            notificationBuilder.setFullScreenIntent(pendingIntent, true)
        }
        val notification = notificationBuilder.build()
        runCatching { NotificationManagerCompat.from(this).notify(callId.hashCode(), notification) }
    }

    private fun showNewMessageNotification(data: Map<String, String>) {
        val conversationId = data["conversationId"].orEmpty()
        if (conversationId.isBlank()) return
        val prefs = getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
        val appForeground = prefs.getBoolean(PushNotifications.PREF_APP_FOREGROUND, false)
        val activeConversation = prefs.getString(PushNotifications.PREF_ACTIVE_CONVERSATION, "").orEmpty()
        if (appForeground && activeConversation == conversationId) return

        val messageId = data["messageId"].orEmpty()
        val senderName = data["senderName"].orEmpty().ifBlank { "好友" }
        val preview = data["preview"].orEmpty().ifBlank { "给你发来一条新消息" }
        val idFromMessage = messageId.hashCode()
        val notificationId = if (idFromMessage == 0) conversationId.hashCode() else idFromMessage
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

        val openApp = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_conversation_id", conversationId)
        }
        val pendingIntent = PendingIntent.getActivity(
            this, notificationId, openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val publicNotification = NotificationCompat.Builder(this, MESSAGE_CHANNEL_ID)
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
            .setPublicVersion(publicNotification)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        runCatching { NotificationManagerCompat.from(this).notify(notificationId, notification) }
    }
}