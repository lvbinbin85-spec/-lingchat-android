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
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val PUSH_API_BASE = "https://xiaxiaoji-api-difc.onrender.com"
private const val PUSH_PREFS = "xia_xiao_ji_local"
private const val PUSH_TOKEN_KEY = "fcm_device_token"
private const val PUSH_DEVICE_REGISTRATION_WORK = "xiaxiaoji-push-device-registration"
private const val PUSH_DEVICE_REGISTRATION_PERIODIC_WORK = "xiaxiaoji-push-device-registration-periodic"
private const val CALL_CHANNEL_ID = "incoming_calls"
private const val MESSAGE_CHANNEL_ID = "chat_messages"
private const val DEVICE_CONNECT_TIMEOUT_MS = 30000
private const val DEVICE_READ_TIMEOUT_MS = 60000

/**
 * Create notification channels while the app is foregrounded, not on the first
 * background FCM delivery. This is important on Android 12L and earlier, where
 * first-time channel creation in the background can prevent an alert from showing.
 */
fun ensureNotificationChannels(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    if (manager.getNotificationChannel(MESSAGE_CHANNEL_ID) == null) {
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
    if (manager.getNotificationChannel(CALL_CHANNEL_ID) == null) {
        manager.createNotificationChannel(
            NotificationChannel(CALL_CHANNEL_ID, "来电通知", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "好友语音和视频来电"
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
        )
    }
    if (manager.getNotificationChannel("cloudflare_usage_alerts") == null) {
        manager.createNotificationChannel(
            NotificationChannel("cloudflare_usage_alerts", "流量安全预警", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "夏小集 Cloudflare 月度流量和费用安全提醒"
                lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            }
        )
    }
}

private fun deviceRetryDelayMs(
    connection: HttpURLConnection?,
    attempt: Int,
    responseBody: String? = null
): Long {
    val retryAfterHeader = connection?.getHeaderField("Retry-After")?.toLongOrNull()
    val retryAfterBody = Regex("retry in\\s+(\\d+)\\s+seconds", RegexOption.IGNORE_CASE)
        .find(responseBody.orEmpty())?.groupValues?.getOrNull(1)?.toLongOrNull()
    return ((retryAfterHeader ?: retryAfterBody)?.times(1000L) ?: (1000L shl attempt))
        .coerceIn(1000L, 30000L)
}

private val deviceRegistrationExecutor = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "xiaxiaoji-device-registration").apply { isDaemon = true }
}

object PushNotifications {
    const val PREF_APP_FOREGROUND = "push_app_foreground"
    const val PREF_ACTIVE_CONVERSATION = "push_active_conversation_id"
    const val PREF_OPEN_CONVERSATION = "push_open_conversation_id"
    private const val TOKEN_MAX_ATTEMPTS = 4
    private const val REQUEST_MAX_ATTEMPTS = 4

    /**
     * Register this installation automatically after sign-in/app resume.
     * The immediate request gives fast feedback; WorkManager guarantees a
     * network-constrained retry after transient failures, even if the app exits.
     */
    fun registerCurrentToken(
        context: Context,
        accessToken: String,
        onResult: ((Boolean, String?) -> Unit)? = null
    ) {
        if (FirebaseApp.getApps(context).isEmpty()) {
            onResult?.let { callback ->
                Handler(Looper.getMainLooper()).post {
                    callback(false, "应用未加载 Firebase 配置，暂不启动推送登记")
                }
            }
            return
        }
        fun report(success: Boolean, detail: String?) {
            if (!success) scheduleAutomaticRegistration(context)
            onResult?.let { callback -> Handler(Looper.getMainLooper()).post { callback(success, detail) } }
        }
        fetchCurrentToken(context, attempt = 0) { token, detail ->
            if (token.isNullOrBlank()) {
                scheduleAutomaticRegistration(context)
                report(false, detail ?: "无法获取 FCM 设备令牌")
                return@fetchCurrentToken
            }
            context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
                .edit().putString(PUSH_TOKEN_KEY, token).apply()
            sendDeviceRequest(context, accessToken, token, "POST", ::report)
        }
    }

    /**
     * Install an automatic maintenance plan for every signed-in installation:
     * one immediate registration, then daily session renewal + FCM token upsert.
     * Work input never contains account IDs, access tokens or refresh secrets.
     */
    fun scheduleAutomaticDeviceMaintenance(context: Context) {
        if (FirebaseApp.getApps(context).isEmpty()) return
        scheduleAutomaticRegistration(context, replacePending = true)
        // Jitter first run across installations so a large app rollout does not
        // make every device refresh credentials in the same minute.
        val initialJitterMinutes = java.util.concurrent.ThreadLocalRandom.current().nextLong(0, 240)
        val request = PeriodicWorkRequestBuilder<PushDeviceRegistrationWorker>(1, TimeUnit.DAYS)
            .setInitialDelay(initialJitterMinutes, TimeUnit.MINUTES)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.HOURS)
            .addTag(PUSH_DEVICE_REGISTRATION_PERIODIC_WORK)
            .build()
        runCatching {
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                PUSH_DEVICE_REGISTRATION_PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }

    fun cancelAutomaticDeviceMaintenance(context: Context) {
        runCatching {
            val manager = WorkManager.getInstance(context.applicationContext)
            manager.cancelUniqueWork(PUSH_DEVICE_REGISTRATION_WORK)
            manager.cancelUniqueWork(PUSH_DEVICE_REGISTRATION_PERIODIC_WORK)
        }
    }

    /**
     * Durable retry for every installation. No device-count cap is applied:
     * each Firebase installation token is independently upserted server-side.
     */
    fun scheduleAutomaticRegistration(context: Context, replacePending: Boolean = false) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<PushDeviceRegistrationWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(PUSH_DEVICE_REGISTRATION_WORK)
            .build()
        val policy = if (replacePending) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
        runCatching {
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(PUSH_DEVICE_REGISTRATION_WORK, policy, request)
        }
    }

    private fun fetchCurrentToken(
        context: Context,
        attempt: Int,
        onResult: (String?, String?) -> Unit
    ) {
        if (FirebaseApp.getApps(context).isEmpty()) {
            onResult(null, "应用未加载 Firebase 配置（缺少 google-services.json）")
            return
        }
        try {
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                val token = if (task.isSuccessful) task.result?.takeIf { it.isNotBlank() } else null
                if (token != null) {
                    onResult(token, null)
                    return@addOnCompleteListener
                }

                val detail = task.exception?.message ?: "Firebase 返回空设备令牌"
                if (attempt + 1 < TOKEN_MAX_ATTEMPTS) {
                    // SERVICE_NOT_AVAILABLE is commonly transient on mobile networks.
                    // Retry with bounded backoff; never leave a registration attempt to fail silently.
                    val delayMs = 1000L shl attempt
                    Handler(Looper.getMainLooper()).postDelayed({
                        fetchCurrentToken(context, attempt + 1, onResult)
                    }, delayMs)
                } else {
                    onResult(null, detail)
                }
            }
        } catch (error: Exception) {
            val detail = error.message ?: "Firebase 初始化失败"
            if (attempt + 1 < TOKEN_MAX_ATTEMPTS) {
                Handler(Looper.getMainLooper()).postDelayed({
                    fetchCurrentToken(context, attempt + 1, onResult)
                }, 1000L shl attempt)
            } else {
                onResult(null, detail)
            }
        }
    }

    fun areMessageNotificationsEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
        // Session identity is encrypted at rest; use the shared Keystore-backed reader.
        val userId = CloudSessionVault.readUserId(context) ?: return false
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256").digest(userId.toByteArray(Charsets.UTF_8))
            val prefix = "account_" + digest.take(8).joinToString("") { "%02x".format(it) }
            prefs.getBoolean(prefix + "_notifications", true)
        }.getOrDefault(true)
    }

    fun unregisterCurrentToken(context: Context, accessToken: String) {
        val token = context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
            .getString(PUSH_TOKEN_KEY, null) ?: return
        sendDeviceRequest(context, accessToken, token, "DELETE", null)
    }

    fun onNewToken(context: Context, token: String) {
        context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
            .edit().putString(PUSH_TOKEN_KEY, token).apply()
        // FCM may rotate tokens while the app is backgrounded. Replace a stale
        // pending registration job; the worker reads the latest token at runtime.
        scheduleAutomaticRegistration(context, replacePending = true)
    }

    private fun sendDeviceRequest(
        context: Context,
        accessToken: String,
        token: String,
        method: String,
        onResult: ((Boolean, String?) -> Unit)?
    ) {
        deviceRegistrationExecutor.execute {
            var installationId: String? = null
            if (method == "POST") {
                val currentSession = CloudSessionVault.readSession(context)
                if (currentSession?.accessToken != accessToken) {
                    onResult?.let { callback ->
                        Handler(Looper.getMainLooper()).post {
                            callback(false, "登录状态已变化，已取消旧账号的迟到设备登记")
                        }
                    }
                    return@execute
                }
                // Do not bind a legacy JWT to a device ID until it has been
                // exchanged for a server AuthSession; keep legacy clients working
                // during the one-time upgrade window.
                installationId = currentSession.deviceId
                    .takeIf { currentSession.sessionId.isNotBlank() && it.isNotBlank() }
            }
            var result: Pair<Boolean, String?> = false to "设备登记请求未完成"
            for (attempt in 0 until REQUEST_MAX_ATTEMPTS) {
                var retryable = false
                var retryDelayMs = 1000L shl attempt
                var connection: HttpURLConnection? = null
                try {
                    connection = URL("$PUSH_API_BASE/v1/push/devices").openConnection() as HttpURLConnection
                    connection.requestMethod = method
                    connection.connectTimeout = DEVICE_CONNECT_TIMEOUT_MS
                    connection.readTimeout = DEVICE_READ_TIMEOUT_MS
                    connection.setRequestProperty("Authorization", "Bearer $accessToken")
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.doOutput = true
                    val payload = JSONObject()
                        .put("token", token)
                        .put("platform", "ANDROID")
                    installationId?.let { payload.put("deviceId", it) }
                    connection.outputStream.use {
                        it.write(payload.toString().toByteArray(Charsets.UTF_8))
                    }
                    val code = connection.responseCode
                    if (code in 200..299) {
                        result = true to null
                        break
                    }
                    val detail = runCatching {
                        (connection.errorStream ?: connection.inputStream)
                            .bufferedReader(Charsets.UTF_8).use { it.readText() }
                    }.getOrNull()?.take(240)
                    retryable = code == 408 || code == 429 || code in 500..599
                    retryDelayMs = deviceRetryDelayMs(connection, attempt, detail)
                    result = false to (
                        "服务器拒绝设备登记（HTTP $code）" +
                            if (detail.isNullOrBlank()) "" else "：$detail"
                        )
                } catch (error: Exception) {
                    retryable = true
                    result = false to (error.message ?: "连接推送登记服务失败")
                } finally {
                    connection?.disconnect()
                }

                if (!retryable || attempt + 1 >= REQUEST_MAX_ATTEMPTS) break
                try {
                    Thread.sleep(retryDelayMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
            onResult?.let { callback ->
                Handler(Looper.getMainLooper()).post { callback(result.first, result.second) }
            }
        }
    }
}

/**
 * Durable installation registration. It always reads the currently active
 * Keystore-backed account session and the latest FCM token; no credentials or
 * user identifiers are placed in WorkManager input data.
 */
class PushDeviceRegistrationWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {
    override fun doWork(): Result {
        val context = applicationContext
        if (FirebaseApp.getApps(context).isEmpty()) return Result.failure()

        // Renew the current installation session before registering its FCM
        // token. This one recurring worker keeps login and push self-healing
        // together without any per-account device limit.
        val refreshResult = CloudSessionVault.refreshSession(context)
        when (refreshResult) {
            SessionRefreshResult.NO_SESSION -> return Result.success()
            SessionRefreshResult.UNAUTHORIZED -> return Result.failure()
            SessionRefreshResult.SUCCESS,
            SessionRefreshResult.TRANSIENT_FAILURE -> Unit
        }
        val activeSession = CloudSessionVault.readSession(context) ?: return Result.success()
        val accessToken = activeSession.accessToken

        val fcmToken = try {
            com.google.android.gms.tasks.Tasks.await(
                FirebaseMessaging.getInstance().token,
                25,
                TimeUnit.SECONDS
            )?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            return Result.retry()
        } ?: return Result.retry()

        val prefs = context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(PUSH_TOKEN_KEY, fcmToken).apply()

        // Do not let a delayed job from a previous account register against that
        // account after a sign-out or account switch.
        if (CloudSessionVault.readAccessToken(context) != accessToken) return Result.success()

        var connection: HttpURLConnection? = null
        return try {
            connection = (URL("$PUSH_API_BASE/v1/push/devices").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = DEVICE_CONNECT_TIMEOUT_MS
                readTimeout = DEVICE_READ_TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer $accessToken")
                setRequestProperty("Content-Type", "application/json")
                doOutput = true
            }
            connection.outputStream.use {
                val payload = JSONObject().put("token", fcmToken).put("platform", "ANDROID")
                if (activeSession.sessionId.isNotBlank() && activeSession.deviceId.isNotBlank()) {
                    payload.put("deviceId", activeSession.deviceId)
                }
                it.write(payload.toString().toByteArray(Charsets.UTF_8))
            }
            when (val status = connection.responseCode) {
                in 200..299 -> if (refreshResult == SessionRefreshResult.TRANSIENT_FAILURE) Result.retry() else Result.success()
                408, 429 -> Result.retry()
                in 500..599 -> Result.retry()
                401, 403 -> Result.failure()
                else -> Result.failure()
            }
        } catch (_: Exception) {
            Result.retry()
        } finally {
            connection?.disconnect()
        }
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
        val accessToken = CloudSessionVault.readAccessToken(this) ?: return null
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
        if (!PushNotifications.areMessageNotificationsEnabled(this)) return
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
