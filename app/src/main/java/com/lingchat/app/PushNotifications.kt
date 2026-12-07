package com.lingchat.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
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
private const val CALL_CHANNEL_ID = "incoming_calls"

object PushNotifications {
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
        if (data["type"] != "call.invite") return
        showIncomingCall(data)
    }

    private fun showIncomingCall(data: Map<String, String>) {
        val callId = data["callId"].orEmpty()
        val conversationId = data["conversationId"].orEmpty()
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
        val callerName = data["callerName"].orEmpty().ifBlank { "好友" }
        val mediaLabel = if (data["mediaType"] == "VIDEO") "视频来电" else "语音来电"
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
        runCatching { NotificationManagerCompat.from(this).notify(callId.hashCode(), notification) }
    }
}
