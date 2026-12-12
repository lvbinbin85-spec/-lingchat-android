package com.lingchat.app

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.media.MediaPlayer
import android.view.MotionEvent
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationManagerCompat
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.pointer.pointerInteropFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean
import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.LocalActivity
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.MediaType
import okhttp3.RequestBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Protocol
import okio.Buffer
import okio.BufferedSink
import okio.source
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.collect
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import android.util.Base64
import java.security.SecureRandom
import java.security.MessageDigest
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import io.livekit.android.compose.local.RoomScope
import io.livekit.android.compose.state.rememberTracks
import io.livekit.android.compose.ui.VideoTrackView
import android.graphics.SurfaceTexture
import io.livekit.android.renderer.TextureViewRenderer
import livekit.org.webrtc.RendererCommon
import livekit.org.webrtc.VideoTrack
import java.util.Locale
import java.util.concurrent.TimeUnit

private val AppBg = Color(0xFF101316)
private val Ink = Color(0xFFE9EEF0)
private val Sub = Color(0xFF8D989F)
private val Line = Color(0xFF293138)
private val Green = Color(0xFF39C982)
private val White = Color(0xFF1A2025)
private val PanelRaised = Color(0xFF232A30)

private val mediaUploadHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        // Use the same broadly compatible transport on every Android device.
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
}

private class ProgressFileRequestBody(
    private val file: java.io.File,
    private val mediaType: MediaType?,
    private val onProgress: (Long, Long) -> Unit
) : RequestBody() {
    override fun contentType(): MediaType? = mediaType
    override fun contentLength(): Long = file.length()

    override fun writeTo(sink: BufferedSink) {
        val total = contentLength()
        var written = 0L
        file.inputStream().source().use { source ->
            val buffer = Buffer()
            while (true) {
                val count = source.read(buffer, 32 * 1024L)
                if (count < 0L) break
                sink.write(buffer, count)
                written += count
                onProgress(written, total)
            }
        }
    }
}

class MainActivity : ComponentActivity() {
    private fun saveNotificationConversation(intent: Intent?) {
        // Local notifications use open_conversation_id; FCM system-tray
        // notifications pass the original data payload extras instead.
        val conversationId = intent?.getStringExtra("open_conversation_id")
            ?: intent?.getStringExtra("conversationId")
            ?: intent?.getStringExtra("conversation_id")
            ?: ""
        if (conversationId.isBlank()) return
        getSharedPreferences("xia_xiao_ji_local", Context.MODE_PRIVATE)
            .edit().putString(PushNotifications.PREF_OPEN_CONVERSATION, conversationId).apply()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureNotificationChannels(this)
        saveNotificationConversation(intent)
        window.statusBarColor = android.graphics.Color.rgb(16, 19, 22)
        window.navigationBarColor = android.graphics.Color.rgb(16, 19, 22)
        window.decorView.systemUiVisibility = 0
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Green,
                    onPrimary = Color(0xFF082116),
                    secondary = Color(0xFF7BD9B0),
                    background = AppBg,
                    surface = White,
                    onSurface = Ink,
                    onBackground = Ink
                )
            ) {
                Box(
                    Modifier.fillMaxSize()
                        .background(AppBg)
                        .safeDrawingPadding()
                ) {
                    XiaXiaoJiApp()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        saveNotificationConversation(intent)
    }
}

private enum class MainTab(val title: String) {
    Messages("聊天"), Contacts("好友"), Assistant("AI"), Discover("探索"), Me("我")
}

private data class Conversation(
    val id: String,
    val name: String,
    val preview: String,
    val time: String,
    val avatar: String,
    val unread: Int = 0,
    val group: Boolean = false,
    val avatarUrl: String? = null
)

private fun formatConversationTime(rawTimestamp: String?): String {
    if (rawTimestamp.isNullOrBlank() || rawTimestamp == "null") return ""
    val parsed = listOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ss'Z'"
    ).firstNotNullOfOrNull { pattern ->
        runCatching {
            java.text.SimpleDateFormat(pattern, Locale.US).apply {
                isLenient = false
                if (pattern.endsWith("'Z'")) timeZone = java.util.TimeZone.getTimeZone("UTC")
            }.parse(rawTimestamp)?.time
        }.getOrNull()
    } ?: return rawTimestamp

    return formatConversationTime(parsed)
}

private fun formatConversationTime(timestampMillis: Long): String {
    val today = java.util.Calendar.getInstance()
    val messageDay = java.util.Calendar.getInstance().apply { timeInMillis = timestampMillis }
    val todayStart = (today.clone() as java.util.Calendar).apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0)
        set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }
    val messageStart = (messageDay.clone() as java.util.Calendar).apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0)
        set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }
    val dayDistance = java.util.concurrent.TimeUnit.MILLISECONDS.toDays(
        todayStart.timeInMillis - messageStart.timeInMillis
    ).toInt()

    return when {
        dayDistance <= 0 -> java.text.SimpleDateFormat("HH:mm", Locale.getDefault())
            .format(java.util.Date(timestampMillis))
        dayDistance == 1 -> "昨天"
        dayDistance in 2..6 -> when (messageDay.get(java.util.Calendar.DAY_OF_WEEK)) {
            java.util.Calendar.MONDAY -> "周一"
            java.util.Calendar.TUESDAY -> "周二"
            java.util.Calendar.WEDNESDAY -> "周三"
            java.util.Calendar.THURSDAY -> "周四"
            java.util.Calendar.FRIDAY -> "周五"
            java.util.Calendar.SATURDAY -> "周六"
            else -> "周日"
        }
        else -> java.text.SimpleDateFormat("MM-dd", Locale.getDefault())
            .format(java.util.Date(timestampMillis))
    }
}
private fun isTransientPushTransportError(detail: String?): Boolean {
    val message = detail?.lowercase(Locale.ROOT).orEmpty()
    return listOf(
        "timeout",
        "timed out",
        "failed to connect",
        "connection reset",
        "connection refused",
        "unable to resolve host",
        "network is unreachable"
    ).any(message::contains)
}

private data class MessageSearchResult(
    val messageId: String,
    val content: String,
    val senderName: String,
    val time: String,
    val conversation: Conversation
)
private data class CloudFriend(val id: String, val identifier: String, val displayName: String, val remark: String? = null, val groupName: String = "我的好友", val specialCare: Boolean = false, val blocked: Boolean = false, val avatarUrl: String? = null)
private data class CloudFriendRequest(val id: String, val sender: CloudFriend)

private data class ContactsSnapshot(
    val friends: List<CloudFriend>,
    val requests: List<CloudFriendRequest>
)

private object ContactsSnapshotCache {
    private val snapshots = mutableMapOf<String, ContactsSnapshot>()

    @Synchronized
    fun get(userId: String): ContactsSnapshot? = snapshots[userId]

    @Synchronized
    fun put(userId: String, friends: List<CloudFriend>, requests: List<CloudFriendRequest>) {
        snapshots[userId] = ContactsSnapshot(friends.toList(), requests.toList())
    }
}
private data class ActiveCall(
    val callId: String,
    val roomUrl: String = "",
    val token: String = "",
    val title: String,
    val mediaType: String,
    val status: String,
    val transport: String = "LIVEKIT",
    val signalingUrl: String = "",
    val signalToken: String = "",
    val iceServersJson: String = "[]",
    val isCaller: Boolean = true,
    val conversationId: String = "",
    val startedAt: Long = System.currentTimeMillis()
)
private data class IncomingCall(
    val callId: String,
    val conversationId: String,
    val callerName: String,
    val mediaType: String,
    val callerId: String = ""
)

private fun parseCloudFriend(item: JSONObject): CloudFriend =
    CloudFriend(
        id = item.optString("id"),
        identifier = item.optString("identifier"),
        displayName = item.optString("displayName"),
        remark = item.optString("remark").takeIf { it.isNotBlank() && it != "null" },
        groupName = item.optString("groupName", "我的好友"),
        specialCare = item.optBoolean("specialCare"),
        blocked = item.optBoolean("blocked"),
        avatarUrl = item.optString("avatarUrl").takeIf { it.isNotBlank() && it != "null" }
    )

private fun encodeContactsSnapshot(
    friends: List<CloudFriend>,
    requests: List<CloudFriendRequest>
): String {
    fun friendJson(friend: CloudFriend) = JSONObject()
        .put("id", friend.id)
        .put("identifier", friend.identifier)
        .put("displayName", friend.displayName)
        .put("remark", friend.remark)
        .put("groupName", friend.groupName)
        .put("specialCare", friend.specialCare)
        .put("blocked", friend.blocked)
        .put("avatarUrl", friend.avatarUrl)

    val friendArray = JSONArray()
    friends.forEach { friendArray.put(friendJson(it)) }
    val requestArray = JSONArray()
    requests.forEach { request ->
        requestArray.put(JSONObject().put("id", request.id).put("sender", friendJson(request.sender)))
    }
    return JSONObject()
        .put("friends", friendArray)
        .put("requests", requestArray)
        .put("savedAt", System.currentTimeMillis())
        .toString()
}

private fun decodeContactsSnapshot(raw: String?): ContactsSnapshot? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        val root = JSONObject(raw)
        val friendsArray = root.optJSONArray("friends") ?: JSONArray()
        val requestsArray = root.optJSONArray("requests") ?: JSONArray()
        val friends = buildList {
            for (index in 0 until friendsArray.length()) {
                friendsArray.optJSONObject(index)?.let { add(parseCloudFriend(it)) }
            }
        }
        val requests = buildList {
            for (index in 0 until requestsArray.length()) {
                val item = requestsArray.optJSONObject(index) ?: continue
                val sender = item.optJSONObject("sender") ?: continue
                add(CloudFriendRequest(item.optString("id"), parseCloudFriend(sender)))
            }
        }
        ContactsSnapshot(friends, requests)
    }.getOrNull()
}


private data class ChatMessage(
    val text: String,
    val fromMe: Boolean,
    val time: String,
    val id: String? = null,
    val type: String = "TEXT",
    val attachmentKey: String? = null,
    val deliveryStatus: String = "SENT",
    val readByCount: Int = 0,
    val readRecipientCount: Int = 0
)

/** Merge server events and optimistic local messages without rendering the same message twice. */
private fun mergeChatMessages(existing: List<ChatMessage>, incoming: List<ChatMessage>): List<ChatMessage> {
    val merged = existing.toMutableList()
    for (message in incoming) {
        val messageId = message.id?.takeIf { it.isNotBlank() }
        val byId = if (messageId == null) -1 else merged.indexOfFirst { it.id == messageId }
        if (byId >= 0) {
            merged[byId] = message.copy(deliveryStatus = "SENT")
            continue
        }
        val optimistic = if (message.fromMe) merged.indexOfFirst {
            val sameAttachment = !message.attachmentKey.isNullOrBlank() &&
                it.attachmentKey == message.attachmentKey
            it.fromMe && it.id?.startsWith("local-") == true &&
                it.type == message.type &&
                (sameAttachment || it.text == message.text) &&
                it.deliveryStatus in setOf("SENDING", "FAILED")
        } else -1
        if (optimistic >= 0) merged[optimistic] = message.copy(deliveryStatus = "SENT")
        else merged.add(message)
    }
    val seen = HashSet<String>()
    return merged.filter { item ->
        val id = item.id
        id.isNullOrBlank() || seen.add(id)
    }
}

private fun encodeChatCache(chats: Map<String, List<ChatMessage>>): String {
    val root = JSONObject()
    chats.entries.toList().takeLast(12).forEach { (conversationId, messages) ->
        val array = JSONArray()
        messages.takeLast(25).forEach { message ->
            array.put(
                JSONObject()
                    .put("text", message.text.take(2500))
                    .put("fromMe", message.fromMe)
                    .put("time", message.time)
                    .put("id", message.id)
                    .put("type", message.type)
                    .put("attachmentKey", message.attachmentKey)
                    .put("deliveryStatus", message.deliveryStatus)
                    .put("readByCount", message.readByCount)
                    .put("readRecipientCount", message.readRecipientCount)
            )
        }
        root.put(conversationId, array)
    }
    return root.toString()
}

private fun decodeChatCache(raw: String?): Map<String, List<ChatMessage>> {
    if (raw.isNullOrBlank()) return emptyMap()
    return runCatching {
        val root = JSONObject(raw)
        buildMap {
            val keys = root.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val array = root.optJSONArray(id) ?: continue
                val messages = buildList {
                    for (index in 0 until array.length()) {
                        val item = array.optJSONObject(index) ?: continue
                        add(
                            ChatMessage(
                                text = item.optString("text"),
                                fromMe = item.optBoolean("fromMe"),
                                time = item.optString("time", "之前"),
                                id = item.optString("id").takeIf { it.isNotBlank() && it != "null" },
                                type = item.optString("type", "TEXT"),
                                attachmentKey = item.optString("attachmentKey").takeIf { it.isNotBlank() && it != "null" },
                                deliveryStatus = item.optString("deliveryStatus", "SENT"),
                                readByCount = item.optInt("readByCount"),
                                readRecipientCount = item.optInt("readRecipientCount")
                            )
                        )
                    }
                }
                put(id, messages)
            }
        }
    }.getOrDefault(emptyMap())
}

private data class Moment(
    val id: String,
    val name: String,
    val avatar: String,
    val text: String,
    val time: String,
    val likes: Int = 0,
    val liked: Boolean = false,
    val comments: List<String> = emptyList(),
    val avatarUrl: String? = null
)

private data class LocalAccount(
    val identifier: String,
    val displayName: String,
    val salt: String,
    val passwordHash: String
)

private val initialConversations = listOf(
    Conversation("assistant", "夏小集小助手", "欢迎来到夏小集，先从一条消息开始吧", "刚刚", "夏"),
    Conversation("group1", "周末出行讨论组", "小周：周末天气不错，出去走走？", "10:26", "周", 2, true),
    Conversation("friend1", "林间晚风", "收到，晚上再仔细看看。", "昨天", "林"),
    Conversation("transfer", "文件传输助手", "文件已保存在本机体验记录中", "周五", "传")
)

private val initialMessages = mapOf(
    "assistant" to listOf(
        ChatMessage("你好，欢迎来到夏小集。", false, "刚刚"),
        ChatMessage("这里是本机交互体验。你可以试着发送一条消息。", false, "刚刚")
    ),
    "group1" to listOf(
        ChatMessage("大家周末有什么安排？", false, "10:18"),
        ChatMessage("小周：周末天气不错，出去走走？", false, "10:26")
    ),
    "friend1" to listOf(
        ChatMessage("上次聊的书，我找到了。", false, "昨天"),
        ChatMessage("收到，晚上再仔细看看。", true, "昨天")
    ),
    "transfer" to listOf(ChatMessage("这里可以作为文件传输入口。当前版本还没有云端文件服务。", false, "周五"))
)

@Composable
private fun XiaXiaoJiApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("xia_xiao_ji_local", Context.MODE_PRIVATE) }
    var activeAccount by remember { mutableStateOf(loadCloudSession(prefs)) }
    var selectedTab by remember { mutableStateOf(MainTab.Messages) }
    var aiPrefill by remember { mutableStateOf("") }
    var openAddFriendOnContacts by remember { mutableStateOf(false) }
    var activeChat by remember { mutableStateOf<Conversation?>(null) }
    var activeCall by remember { mutableStateOf<ActiveCall?>(null) }
    var acceptedCallIds by remember { mutableStateOf(emptySet<String>()) }
    var incomingCall by remember { mutableStateOf<IncomingCall?>(null) }
    var callNotice by remember { mutableStateOf<String?>(null) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            callNotice = "通知权限未开启，后台来电提醒可能无法显示"
        }
    }
    var showGroupSettings by remember { mutableStateOf(false) }
    var detailTitle by remember { mutableStateOf<String?>(null) }
    var novelSelectedBookId by remember { mutableStateOf<String?>(null) }
    var novelSelectedChapterNumber by remember { mutableStateOf(1) }
    var returnToProfileAfterQr by remember { mutableStateOf(false) }
    var startupUpdate by remember { mutableStateOf<AppRelease?>(null) }
    val signedIn = activeAccount
    if (signedIn != null) {
        BackHandler(enabled = showGroupSettings || activeChat != null || detailTitle != null || selectedTab != MainTab.Messages) {
            when {
                showGroupSettings -> showGroupSettings = false
                activeChat != null -> activeChat = null
                detailTitle != null -> detailTitle = null
                selectedTab != MainTab.Messages -> selectedTab = MainTab.Messages
            }
        }
    }
    if (signedIn == null) {
        AuthScreen(
            onLogin = { session ->
                val prefix = accountStoragePrefix(session.userId)
                migrateLegacyDataOnce(prefs, prefix)
                saveCloudSession(prefs, session)
                activeAccount = session
            }
        )
        return
    }

    DisposableEffect(signedIn.userId, signedIn.accessToken, signedIn.refreshToken, signedIn.displayName, signedIn.bio, signedIn.avatarUrl) {
        CloudSessionRuntime.bind(
            prefs,
            signedIn,
            updated = { activeAccount = it },
            invalid = { activeAccount = null }
        )
        onDispose { CloudSessionRuntime.unbind(signedIn.userId, signedIn.accessToken) }
    }
    LaunchedEffect(signedIn.userId, signedIn.refreshToken) {
        CloudSessionRuntime.ensureRefreshSession()
    }
    LaunchedEffect(signedIn.userId) {
        while (true) {
            delay(60_000L)
            CloudSessionRuntime.ensureRefreshSession()
        }
    }

    // Ask once on first authenticated use. Android itself still requires the
    // user to grant notification permission; device token registration is automatic.
    LaunchedEffect(signedIn.userId) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("push_notification_permission_prompted", false)
        ) {
            prefs.edit().putBoolean("push_notification_permission_prompted", true).commit()
            delay(900)
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(signedIn.userId) {
        val now = System.currentTimeMillis()
        val lastCheck = prefs.getLong("app_update_last_auto_check_at", 0L)
        if (now - lastCheck >= 24L * 60L * 60L * 1000L) {
            runCatching { AppUpdateManager.checkLatest(context) }
                .onSuccess { latest ->
                    // Only advance the 24-hour timer after a successful server check.
                    prefs.edit().putLong("app_update_last_auto_check_at", now).apply()
                    latest
                        ?.takeIf { it.versionCode > AppUpdateManager.installedVersion(context).versionCode }
                        ?.let { startupUpdate = it }
                }
        }
    }

    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val storagePrefix = remember(signedIn.userId) { accountStoragePrefix(signedIn.userId) }
    // Warm the contacts snapshot immediately after login/app launch. The Contacts tab can
    // render the last known friends and avatars without waiting for its first network round-trip.
    val contactsSnapshotKey = remember(signedIn.userId) { storagePrefix + "_contacts_snapshot" }
    LaunchedEffect(signedIn.userId, signedIn.accessToken, contactsSnapshotKey) {
        supervisorScope {
            val friendsTask = async {
                try {
                    Result.success(cloudRequest("/v1/friends", signedIn.accessToken))
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Result.failure(error)
                }
            }
            val requestsTask = async {
                try {
                    Result.success(cloudRequest("/v1/friends/requests", signedIn.accessToken))
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Result.failure(error)
                }
            }
            val friendsResult = friendsTask.await()
            val requestsResult = requestsTask.await()
            if (friendsResult.isSuccess || requestsResult.isSuccess) {
                val cached = decodeContactsSnapshot(prefs.getString(contactsSnapshotKey, null))
                val friends = friendsResult.getOrNull()?.let { data ->
                    val array = data.optJSONArray("friends") ?: JSONArray()
                    buildList {
                        for (index in 0 until array.length()) {
                            array.optJSONObject(index)?.let { add(parseCloudFriend(it)) }
                        }
                    }
                } ?: cached?.friends.orEmpty()
                val requests = requestsResult.getOrNull()?.let { data ->
                    val array = data.optJSONArray("requests") ?: JSONArray()
                    buildList {
                        for (index in 0 until array.length()) {
                            val item = array.optJSONObject(index) ?: continue
                            val sender = item.optJSONObject("sender") ?: continue
                            add(CloudFriendRequest(item.optString("id"), parseCloudFriend(sender)))
                        }
                    }
                } ?: cached?.requests.orEmpty()
                ContactsSnapshotCache.put(signedIn.userId, friends, requests)
                val snapshot = withContext(Dispatchers.Default) { encodeContactsSnapshot(friends, requests) }
                withContext(Dispatchers.IO) {
                    prefs.edit().putString(contactsSnapshotKey, snapshot).apply()
                }
            }
        }
    }
    val cloudConversationsKey = storagePrefix + "_cloud_conversations"
    val deletedConversationKey = storagePrefix + "_deleted_conversations"
    var deletedConversationIds by remember(storagePrefix) {
        mutableStateOf(prefs.getStringSet(deletedConversationKey, emptySet())?.toSet() ?: emptySet())
    }
    LaunchedEffect(deletedConversationKey, deletedConversationIds) {
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            prefs.edit().putStringSet(deletedConversationKey, deletedConversationIds).apply()
        }
    }
    var conversations by remember(storagePrefix) {
        val cached = runCatching {
            val array = JSONArray(prefs.getString(cloudConversationsKey, "[]"))
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.getJSONObject(index)
                    add(
                        Conversation(
                            id = item.optString("id"),
                            name = item.optString("name"),
                            preview = item.optString("preview"),
                            time = item.optString("time"),
                            avatar = item.optString("avatar"),
                            unread = item.optInt("unread"),
                            group = item.optBoolean("group"),
                            avatarUrl = item.optString("avatarUrl").takeIf { it.isNotBlank() && it != "null" }
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
        mutableStateOf(cached.filterNot { it.id in deletedConversationIds })
    }
    LaunchedEffect(conversations, cloudConversationsKey) {
        val snapshot = withContext(kotlinx.coroutines.Dispatchers.Default) { encodeConversations(conversations) }
        withContext(kotlinx.coroutines.Dispatchers.IO) { prefs.edit().putString(cloudConversationsKey, snapshot).apply() }
    }
    LaunchedEffect(activeChat?.id) {
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            prefs.edit().putString(PushNotifications.PREF_ACTIVE_CONVERSATION, activeChat?.id.orEmpty()).apply()
        }
    }
    LaunchedEffect(conversations) {
        val requestedConversationId = prefs.getString(PushNotifications.PREF_OPEN_CONVERSATION, null)
        if (!requestedConversationId.isNullOrBlank()) {
            val requestedConversation = conversations.firstOrNull { it.id == requestedConversationId }
            if (requestedConversation != null) {
                activeChat = requestedConversation
                prefs.edit().remove(PushNotifications.PREF_OPEN_CONVERSATION).apply()
            }
        }
    }
    var pinnedConversationIds by remember(storagePrefix) { mutableStateOf(prefs.getStringSet(storagePrefix + "_pinned_conversations", emptySet())?.toSet() ?: emptySet()) }
    var mutedConversationIds by remember(storagePrefix) { mutableStateOf(prefs.getStringSet(storagePrefix + "_muted_conversations", emptySet())?.toSet() ?: emptySet()) }
    val chatCacheKey = storagePrefix + "_cloud_messages"
    var messagesByChat by remember(storagePrefix) {
        mutableStateOf(decodeChatCache(prefs.getString(chatCacheKey, null)))
    }
    LaunchedEffect(messagesByChat, chatCacheKey) {
        val snapshot = withContext(kotlinx.coroutines.Dispatchers.Default) { encodeChatCache(messagesByChat) }
        withContext(kotlinx.coroutines.Dispatchers.IO) { prefs.edit().putString(chatCacheKey, snapshot).apply() }
    }
    var loggedCallIds by remember(storagePrefix) {
        mutableStateOf(prefs.getStringSet(storagePrefix + "_logged_call_ids", emptySet())?.toSet() ?: emptySet())
    }
    LaunchedEffect(loggedCallIds, storagePrefix) {
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            prefs.edit().putStringSet(storagePrefix + "_logged_call_ids", loggedCallIds.toSet()).apply()
        }
    }
    fun appendCallRecord(callId: String, conversationId: String, mediaType: String, fromMe: Boolean, startedAt: Long, callStatus: String, reason: String?) {
        if (callId.isBlank() || conversationId.isBlank() || callId in loggedCallIds) return
        loggedCallIds = loggedCallIds + callId
        val connected = callStatus == "connected" || callStatus == "accepted"
        val durationSeconds = if (connected) ((System.currentTimeMillis() - startedAt) / 1000L).coerceAtLeast(0) else 0L
        val content = when (reason) {
            "rejected" -> if (fromMe) "对方已拒绝" else "已拒绝"
            "no_answer", "timeout" -> "未接听"
            "cancelled" -> if (fromMe) "已取消" else "对方已取消"
            "service_disabled", "interrupted", "failed" -> "通话中断"
            else -> if (connected) {
                val hours = durationSeconds / 3600
                val minutes = (durationSeconds % 3600) / 60
                val seconds = durationSeconds % 60
                "通话时长 " + String.format(Locale.getDefault(), "%02d:%02d:%02d", hours, minutes, seconds)
            } else if (fromMe) "已取消" else "未接听"
        }
        val log = ChatMessage(content, fromMe, "刚刚", "local-call-$callId", if (mediaType == "VIDEO") "CALL_VIDEO" else "CALL_AUDIO")
        messagesByChat = messagesByChat + (conversationId to ((messagesByChat[conversationId] ?: emptyList()) + log))
        conversations = conversations.map { item ->
            if (item.id == conversationId) item.copy(preview = if (mediaType == "VIDEO") "视频通话" else "语音通话", time = "刚刚") else item
        }
    }
    fun appendActiveCallRecord(call: ActiveCall, reason: String?) {
        appendCallRecord(call.callId, call.conversationId.ifBlank { activeChat?.id.orEmpty() }, call.mediaType, call.isCaller, call.startedAt, call.status, reason)
    }
    fun appendIncomingCallRecord(call: IncomingCall, reason: String?) {
        appendCallRecord(call.callId, call.conversationId, call.mediaType, false, System.currentTimeMillis(), "ringing", reason)
    }
    var moments by remember(storagePrefix) { mutableStateOf(loadMoments(prefs, storagePrefix + "_moments")) }
    var presenceStatus by remember(storagePrefix) { mutableStateOf(prefs.getString(storagePrefix + "_presence_status", "在线") ?: "在线") }
    var customPresenceText by remember(storagePrefix) { mutableStateOf(prefs.getString(storagePrefix + "_presence_custom", "").orEmpty()) }
    var presenceSymbol by remember(storagePrefix) { mutableStateOf(prefs.getString(storagePrefix + "_presence_symbol", "●") ?: "●") }
    LaunchedEffect(signedIn.userId) {
        val migratedKey = storagePrefix + "_presence_migrated"
        try {
            if (!prefs.getBoolean(migratedKey, false)) {
                val migration = JSONObject()
                    .put("presenceStatus", presenceStatus)
                    .put("customPresenceText", customPresenceText)
                    .put("presenceSymbol", presenceSymbol)
                    .put("migrateLegacy", true)
                cloudRequest("/v1/me/presence", signedIn.accessToken, "PATCH", migration)
                prefs.edit().putBoolean(migratedKey, true).apply()
            }
            val profile = cloudRequest("/v1/me", signedIn.accessToken).optJSONObject("user")
            if (profile != null) {
                // Import an old device's local privacy choice immediately on
                // account startup, before the user needs to open Settings.
                try {
                    val profilePrivacyMigrated = profile.optBoolean("profilePrivacyMigrated", true)
                    val profilePublic = if (!profilePrivacyMigrated) {
                        val legacyChoice = prefs.getBoolean(storagePrefix + "_profile_public", true)
                        val migration = cloudRequest(
                            "/v1/me/privacy/migrate",
                            signedIn.accessToken,
                            "POST",
                            JSONObject().put("profilePublic", legacyChoice)
                        )
                        migration.optJSONObject("user")?.optBoolean("profilePublic", legacyChoice) ?: legacyChoice
                    } else {
                        profile.optBoolean("profilePublic", true)
                    }
                    prefs.edit().putBoolean(storagePrefix + "_profile_public", profilePublic).apply()
                } catch (_: Exception) {
                    // The one-time marker stays unset on the server; retry next launch.
                }
                presenceStatus = profile.optString("presenceStatus", "在线")
                customPresenceText = profile.optString("customPresenceText", "")
                presenceSymbol = profile.optString("presenceSymbol", "●")
                prefs.edit()
                    .putString(storagePrefix + "_presence_status", presenceStatus)
                    .putString(storagePrefix + "_presence_custom", customPresenceText)
                    .putString(storagePrefix + "_presence_symbol", presenceSymbol)
                    .putBoolean(migratedKey, true)
                    .apply()
            }
        } catch (_: Exception) {
            // Keep local cache during temporary offline periods; retry next launch.
        }
    }
    LaunchedEffect(presenceStatus, customPresenceText, presenceSymbol, storagePrefix) {
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            prefs.edit()
                .putString(storagePrefix + "_presence_status", presenceStatus)
                .putString(storagePrefix + "_presence_custom", customPresenceText)
                .putString(storagePrefix + "_presence_symbol", presenceSymbol)
                .apply()
        }
    }
    var syncMessage by remember { mutableStateOf("正在连接实时消息…") }
    var conversationRefreshSignal by remember { mutableIntStateOf(0) }
    var aiHistoryRefreshSignal by remember { mutableIntStateOf(0) }
    var profilePrivacyRefreshSignal by remember { mutableIntStateOf(0) }
    var profileRefreshSignal by remember { mutableIntStateOf(0) }
    val realtimeEvents = remember { kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 128) }
    val latestActiveCall by rememberUpdatedState(activeCall)
    val latestIncomingCall by rememberUpdatedState(incomingCall)
    val latestSignedIn by rememberUpdatedState(signedIn)
    LaunchedEffect(activeCall?.callId) {
        if (activeCall == null) {
            context.stopService(Intent(context, CallForegroundService::class.java))
        }
    }
    LaunchedEffect(realtimeEvents, signedIn.userId) {
        realtimeEvents.collect { raw ->
            val event = runCatching { JSONObject(raw) }.getOrNull() ?: return@collect
            when (event.optString("type")) {
                "presence.updated" -> {
                    if (event.optString("userId") == signedIn.userId) {
                        presenceStatus = event.optString("presenceStatus", presenceStatus)
                        customPresenceText = event.optString("customPresenceText", customPresenceText)
                        presenceSymbol = event.optString("presenceSymbol", presenceSymbol)
                        prefs.edit()
                            .putString(storagePrefix + "_presence_status", presenceStatus)
                            .putString(storagePrefix + "_presence_custom", customPresenceText)
                            .putString(storagePrefix + "_presence_symbol", presenceSymbol)
                            .apply()
                    }
                }
                "conversation.deleted" -> {
                    val conversationId = event.optString("conversationId")
                    if (conversationId.isNotBlank() && event.optString("userId") == signedIn.userId) {
                        deletedConversationIds = deletedConversationIds + conversationId
                        conversations = conversations.filterNot { it.id == conversationId }
                        messagesByChat = messagesByChat - conversationId
                        pinnedConversationIds = pinnedConversationIds - conversationId
                        mutedConversationIds = mutedConversationIds - conversationId
                        if (activeChat?.id == conversationId) activeChat = null
                        syncMessage = "聊天已在其他设备删除"
                    }
                }
                "message.created", "message.hidden", "message.recalled", "conversation.preferences.updated" -> {
                    conversationRefreshSignal += 1
                }
                "ai.history.updated" -> {
                    aiHistoryRefreshSignal += 1
                }
                "profile.updated" -> {
                    if (event.optString("userId") == signedIn.userId) {
                        val current = latestSignedIn
                        val updated = current.copy(
                            displayName = event.optString("displayName", current.displayName),
                            bio = event.optString("bio", current.bio),
                            avatarUrl = event.optString("avatarUrl")
                                .takeIf { it.isNotBlank() && it != "null" }
                        )
                        saveCloudSession(prefs, updated)
                        activeAccount = updated
                        prefs.edit()
                            .putBoolean(storagePrefix + "_profile_public", event.optBoolean("profilePublic", true))
                            .apply()
                        profileRefreshSignal += 1
                    }
                }
                "profile.privacy.updated" -> {
                    if (event.optString("userId") == signedIn.userId) {
                        val visible = event.optBoolean("profilePublic", true)
                        prefs.edit().putBoolean(storagePrefix + "_profile_public", visible).apply()
                        profilePrivacyRefreshSignal += 1
                    }
                }
                "conversation.read" -> {
                    if (event.optString("userId") == signedIn.userId) {
                        val conversationId = event.optString("conversationId")
                        if (conversationId.isNotBlank()) {
                            conversations = conversations.map { item ->
                                if (item.id == conversationId) item.copy(unread = 0) else item
                            }
                        }
                    }
                }
                "call.invite" -> {
                    val callId = event.optString("callId")
                    val conversationId = event.optString("conversationId")
                    if (callId.isNotBlank() && conversationId.isNotBlank() && latestActiveCall == null) {
                        incomingCall = IncomingCall(
                            callId = callId,
                            conversationId = conversationId,
                            callerName = event.optString("callerName", "好友"),
                            mediaType = event.optString("mediaType", "AUDIO"),
                            callerId = event.optString("callerId")
                        )
                    }
                }
                "call.accepted" -> {
                    val acceptedId = event.optString("callId")
                    if (acceptedId == latestActiveCall?.callId) {
                        activeCall = activeCall?.copy(
                            status = if (latestActiveCall?.transport == "P2P") "accepted" else "connected"
                        )
                    } else if (acceptedId.isNotBlank()) {
                        acceptedCallIds = acceptedCallIds + acceptedId
                    }
                }
                "call.participant_joined" -> {
                    if (event.optString("callId") == latestActiveCall?.callId) {
                        activeCall = activeCall?.copy(status = "connected")
                    }
                }
                "call.participant_left" -> {
                    val endedCall = latestActiveCall
                    if (event.optString("callId") == endedCall?.callId) {
                        endedCall?.let { appendActiveCallRecord(it, "completed") }
                        activeCall = null
                        callNotice = "好友已离开通话"
                    }
                }
                "call.participant_rejected", "call.participant_timeout" -> {
                    if (event.optString("callId") == latestActiveCall?.callId) {
                        callNotice = if (event.optString("type") == "call.participant_timeout") "对方暂时没有接听" else "对方拒绝了通话"
                    }
                }
                "call.rejected" -> {
                    val rejectedCall = latestActiveCall
                    if (event.optString("callId") == rejectedCall?.callId) {
                        rejectedCall?.let { appendActiveCallRecord(it, "rejected") }
                        activeCall = null
                        callNotice = "对方暂时无法接听"
                    }
                }
                "call.ended" -> {
                    val id = event.optString("callId")
                    val reason = event.optString("reason")
                    val endedCall = latestActiveCall
                    if (id == endedCall?.callId) {
                        endedCall?.let { appendActiveCallRecord(it, reason) }
                        activeCall = null
                        callNotice = when (reason) {
                            "no_answer" -> "对方暂时没有接听"
                            "rejected" -> "对方拒绝了通话"
                            "service_disabled" -> "通话服务已临时关闭，请稍后再试"
                            else -> "通话已结束"
                        }
                    }
                    val incoming = latestIncomingCall
                    if (id == incoming?.callId) {
                        incoming?.let { appendIncomingCallRecord(it, reason) }
                        incomingCall = null
                    }
                }
            }
        }
    }
    val appRealtimeClient = remember { OkHttpClient() }
    val hostActivity = LocalActivity.current as? ComponentActivity
    val appLifecycle = hostActivity?.lifecycle

    suspend fun refreshCloudConversations() {
        try {
            val preferencesMigrationKey = storagePrefix + "_conversation_preferences_migrated"
            if (!prefs.getBoolean(preferencesMigrationKey, false)) {
                val legacyPinned = prefs.getStringSet(storagePrefix + "_pinned_conversations", emptySet()).orEmpty()
                val legacyMuted = prefs.getStringSet(storagePrefix + "_muted_conversations", emptySet()).orEmpty()
                if (legacyPinned.isNotEmpty() || legacyMuted.isNotEmpty()) {
                    val migrationPayload = JSONObject()
                        .put("pinnedConversationIds", JSONArray().also { array -> legacyPinned.forEach { value -> array.put(value) } })
                        .put("mutedConversationIds", JSONArray().also { array -> legacyMuted.forEach { value -> array.put(value) } })
                    runCatching {
                        cloudRequest(
                            "/v1/conversations/preferences/migrate",
                            signedIn.accessToken,
                            "POST",
                            migrationPayload
                        )
                    }.onSuccess {
                        prefs.edit().putBoolean(preferencesMigrationKey, true).apply()
                    }
                }
            }

            val result = cloudRequest("/v1/conversations", signedIn.accessToken)
            val arr = result.optJSONArray("conversations") ?: JSONArray()
            val refreshedPinned = mutableSetOf<String>()
            val refreshedMuted = mutableSetOf<String>()
            val refreshed = buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.getJSONObject(i)
                    val conversationId = item.getString("id")
                    val members = item.optJSONArray("members") ?: JSONArray()
                    val currentMember = (0 until members.length())
                        .mapNotNull { members.optJSONObject(it) }
                        .firstOrNull { it.optString("userId") == signedIn.userId }
                    if (currentMember?.optBoolean("isPinned") == true) refreshedPinned.add(conversationId)
                    if (currentMember?.optBoolean("isMuted") == true) refreshedMuted.add(conversationId)
                    var title = item.optString("title", "群聊")
                    var avatarUrl: String? = null
                    if (!item.optBoolean("isGroup")) {
                        for (j in 0 until members.length()) {
                            val u = members.getJSONObject(j).optJSONObject("user") ?: continue
                            if (u.optString("id") != signedIn.userId) {
                                title = u.optString("displayName", title)
                                avatarUrl = u.optString("avatarUrl").takeIf { it.isNotBlank() && it != "null" }
                                break
                            }
                        }
                    }
                    val last = item.optJSONArray("messages")?.optJSONObject(0)
                    val lastContent = last?.optString("content") ?: "开始聊天吧"
                    val lastType = last?.optString("type", "TEXT") ?: "TEXT"
                    val preview = parseMessageContent(lastContent, lastType).first
                    val timestamp = last?.optString("createdAt")?.takeIf { it.isNotBlank() && it != "null" }
                        ?: item.optString("updatedAt").takeIf { it.isNotBlank() && it != "null" }
                    add(
                        Conversation(
                            conversationId,
                            title,
                            preview,
                            formatConversationTime(timestamp),
                            title.take(1),
                            unread = item.optInt("unreadCount"),
                            group = item.optBoolean("isGroup"),
                            avatarUrl = avatarUrl
                        )
                    )
                }
            }
            val serverConversationIds = refreshed.mapTo(mutableSetOf()) { it.id }
            val rejoinedConversationIds = deletedConversationIds.intersect(serverConversationIds)
            if (rejoinedConversationIds.isNotEmpty()) {
                deletedConversationIds = deletedConversationIds - rejoinedConversationIds
            }
            // The authenticated server membership list and member preferences are authoritative.
            conversations = refreshed
            pinnedConversationIds = refreshedPinned
            mutedConversationIds = refreshedMuted
            syncMessage = if (conversations.isEmpty()) "云端已连接 · 暂无会话，请到通讯录添加朋友" else "实时消息已连接"
        } catch (e: Exception) {
            syncMessage = e.message ?: "云端同步暂不可用"
        }
    }

    // Coalesce bursts of realtime events into a single conversation-list request.
    LaunchedEffect(conversationRefreshSignal) {
        if (conversationRefreshSignal > 0) {
            delay(300)
            refreshCloudConversations()
        }
    }

    // Periodic recovery only; realtime events handle normal message updates.
    LaunchedEffect(signedIn.accessToken, appLifecycle) {
        while (true) {
            kotlinx.coroutines.delay(120000)
            if (appLifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false) {
                refreshCloudConversations()
            }
        }
    }

    var callRecoveryInProgress by remember(signedIn.userId) { mutableStateOf(false) }

    suspend fun restoreActiveCall(): Boolean {
        if (activeCall != null || callRecoveryInProgress) return activeCall != null
        callRecoveryInProgress = true
        return try {
            val activeResult = cloudRequest("/v1/calls/active", signedIn.accessToken)
            val call = activeResult.optJSONObject("call") ?: return false
            val callId = call.optString("callId")
            val conversationId = call.optString("conversationId")
            if (callId.isBlank() || conversationId.isBlank()) return false

            val reconnect = cloudRequest(
                "/v1/calls/$callId/reconnect",
                signedIn.accessToken,
                "POST",
                JSONObject()
            )
            val transport = reconnect.optString("transport", call.optString("transport", "LIVEKIT"))
            val conversationTitle = conversations.firstOrNull { it.id == conversationId }?.name
            activeCall = ActiveCall(
                callId = callId,
                roomUrl = reconnect.optString("roomUrl"),
                token = reconnect.optString("token"),
                title = conversationTitle ?: call.optString("callerName").takeIf { it.isNotBlank() } ?: "通话中",
                mediaType = reconnect.optString("mediaType", call.optString("mediaType", "AUDIO")),
                status = if (transport == "P2P") "accepted" else "connected",
                transport = transport,
                signalingUrl = reconnect.optString("signalingUrl"),
                signalToken = reconnect.optString("signalToken"),
                iceServersJson = reconnect.optJSONArray("iceServers")?.toString() ?: "[]",
                isCaller = call.optString("callerId") == signedIn.userId,
                conversationId = conversationId
            )
            callNotice = "已恢复通话，正在重新连接…"
            true
        } catch (error: Exception) {
            // A missing active call is normal; the next foreground/socket reconnect retries.
            false
        } finally {
            callRecoveryInProgress = false
        }
    }

    suspend fun refreshIncomingCalls() {
        if (activeCall != null || incomingCall != null) return
        if (restoreActiveCall()) return
        if (activeCall != null || incomingCall != null) return
        try {
            val result = cloudRequest("/v1/calls/incoming", signedIn.accessToken)
            val calls = result.optJSONArray("calls") ?: JSONArray()
            if (calls.length() > 0 && activeCall == null && incomingCall == null) {
                val call = calls.getJSONObject(0)
                val callId = call.optString("callId")
                val conversationId = call.optString("conversationId")
                if (callId.isNotBlank() && conversationId.isNotBlank()) {
                    incomingCall = IncomingCall(
                        callId = callId,
                        conversationId = conversationId,
                        callerName = call.optString("callerName", "好友"),
                        mediaType = call.optString("mediaType", "AUDIO"),
                        callerId = call.optString("callerId")
                    )
                }
            }
        } catch (_: Exception) {
            // Realtime delivery remains the primary path; retry on the next foreground transition.
        }
    }

    // Recover missed call invitations or active-call state if mobile networking drops WebSocket events.
    LaunchedEffect(signedIn.accessToken, appLifecycle, activeCall?.callId, incomingCall?.callId) {
        while (true) {
            kotlinx.coroutines.delay(30000)
            if (activeCall == null && incomingCall == null &&
                appLifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false
            ) {
                refreshIncomingCalls()
            }
        }
    }

    // Keep the app-level socket alive only while the app is foregrounded.
    DisposableEffect(signedIn.accessToken, appLifecycle) {
        val handler = Handler(Looper.getMainLooper())
        var disposed = false
        var foreground = appLifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false
        val pushPrefs = context.getSharedPreferences("xia_xiao_ji_local", Context.MODE_PRIVATE)
        var reconnectDelay = 1000L
        var skipNextSocketOpenRefresh = true
        var reconnectScheduled = false
        var pushRegistrationInFlight = false
        var currentSocket: WebSocket? = null
        lateinit var connect: () -> Unit
        fun closeSocket() {
            handler.removeCallbacksAndMessages(null)
            reconnectScheduled = false
            currentSocket?.close(1000, "App backgrounded")
            currentSocket = null
        }
        fun registerPushDevice() {
            if (pushRegistrationInFlight || disposed) return
            pushRegistrationInFlight = true
            val latestAccessToken = CloudSessionRuntime.currentAccessToken(signedIn.accessToken)
            PushNotifications.registerCurrentToken(context, latestAccessToken) { registered, detail ->
                pushRegistrationInFlight = false
                // The registration retry is durable and automatic. Only expose a
                // quiet sync hint for permanent configuration errors; never ask
                // the user to manually register this installation.
                if (!registered && !disposed && foreground && !isTransientPushTransportError(detail)) {
                    syncMessage = "后台消息推送暂时不可用，夏小集会自动重试"
                }
            }
        }
        fun scheduleReconnect() {
            if (disposed || !foreground || reconnectScheduled) return
            reconnectScheduled = true
            val wait = reconnectDelay
            reconnectDelay = (reconnectDelay * 2).coerceAtMost(30000L)
            handler.postDelayed({
                reconnectScheduled = false
                if (!disposed && foreground) connect()
            }, wait)
        }
        connect = {
            if (!disposed && foreground) {
                val latestAccessToken = CloudSessionRuntime.currentAccessToken(signedIn.accessToken)
                val request = Request.Builder()
                    .url(API_BASE_URL.replace("https://", "wss://") + "/v1/realtime")
                    .header("Authorization", "Bearer " + latestAccessToken)
                    .build()
                currentSocket = appRealtimeClient.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    reconnectDelay = 1000L
                    reconnectScheduled = false
                    handler.post {
                        if (!disposed && foreground) {
                            realtimeEvents.tryEmit(JSONObject().put("type", "connection.ready").toString())
                            val shouldCatchUpConversations = !skipNextSocketOpenRefresh
                            skipNextSocketOpenRefresh = false
                            scope.launch {
                                if (shouldCatchUpConversations) refreshCloudConversations()
                                refreshIncomingCalls()
                            }
                        }
                    }
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    handler.post {
                        if (!disposed && foreground) realtimeEvents.tryEmit(text)
                    }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    handler.post { if (!disposed && foreground) syncMessage = "实时连接中断，正在重连…" }
                    scheduleReconnect()
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    scheduleReconnect()
                }
                })
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    foreground = true
                    skipNextSocketOpenRefresh = true
                    pushPrefs.edit().putBoolean(PushNotifications.PREF_APP_FOREGROUND, true).apply()
                    scope.launch {
                        CloudSessionRuntime.ensureRefreshSession()
                        registerPushDevice()
                        refreshCloudConversations()
                        refreshIncomingCalls()
                        connect()
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    foreground = false
                    pushPrefs.edit().putBoolean(PushNotifications.PREF_APP_FOREGROUND, false).apply()
                    closeSocket()
                }
                else -> Unit
            }
        }
        appLifecycle?.addObserver(observer)
        // addObserver synchronously catches the observer up to the current lifecycle state.
        // Only use this fallback when no Activity lifecycle is available.
        if (appLifecycle == null && foreground) {
            pushPrefs.edit().putBoolean(PushNotifications.PREF_APP_FOREGROUND, true).apply()
            scope.launch {
                CloudSessionRuntime.ensureRefreshSession()
                registerPushDevice()
                refreshCloudConversations()
                refreshIncomingCalls()
                connect()
            }
        }
        onDispose {
            disposed = true
            foreground = false
            pushPrefs.edit().putBoolean(PushNotifications.PREF_APP_FOREGROUND, false).apply()
            closeSocket()
            appLifecycle?.removeObserver(observer)
        }
    }
    LaunchedEffect(moments, storagePrefix) { prefs.edit().putString(storagePrefix + "_moments", encodeMoments(moments)).apply() }
    LaunchedEffect(signedIn.accessToken) {
        try {
            val data = cloudRequest("/v1/moments", signedIn.accessToken)
            val array = data.optJSONArray("moments") ?: JSONArray()
            moments = buildList {
                for (i in 0 until array.length()) add(parseCloudMoment(array.getJSONObject(i)))
            }
        } catch (_: Exception) { syncMessage = "动态同步暂不可用，保留本机内容" }
    }
    LaunchedEffect(pinnedConversationIds, storagePrefix) { prefs.edit().putStringSet(storagePrefix + "_pinned_conversations", pinnedConversationIds.toSet()).apply() }
    LaunchedEffect(mutedConversationIds, storagePrefix) { prefs.edit().putStringSet(storagePrefix + "_muted_conversations", mutedConversationIds.toSet()).apply() }

    when {
        activeCall != null -> {
            val call = activeCall!!
            val endCall: () -> Unit = {
                activeCall = null
                appendActiveCallRecord(call, if (call.status == "connected" || call.status == "accepted") "completed" else "cancelled")
                scope.launch {
                    runCatching { cloudRequest("/v1/calls/${call.callId}/end", signedIn.accessToken, "POST", JSONObject()) }
                }
            }
            if (call.transport == "P2P") {
                P2pCallScreen(
                    callId = call.callId,
                    signalingUrl = call.signalingUrl,
                    signalToken = call.signalToken,
                    iceServersJson = call.iceServersJson,
                    title = call.title,
                    mediaType = call.mediaType,
                    isCaller = call.isCaller,
                    callStatus = call.status,
                    onEnd = endCall
                )
            } else if (call.transport == "CLOUDFLARE") {
                CloudflareCallScreen(
                    call = call,
                    accessToken = signedIn.accessToken,
                    onEnd = endCall
                )
            } else {
                LiveCallScreen(call = call, onEnd = endCall)
            }
        }
        activeChat != null && showGroupSettings -> GroupSettingsScreen(
            conversation = activeChat!!,
            session = signedIn,
            onBack = { showGroupSettings = false },
            onGroupUpdated = { updated ->
                activeChat = updated
                conversations = conversations.map { if (it.id == updated.id) updated else it }
            }
        )
        activeChat != null -> {
            ChatScreen(
                conversation = activeChat!!,
                initial = messagesByChat[activeChat!!.id] ?: emptyList(),
                session = signedIn,
                realtimeEvents = realtimeEvents,
                availableConversations = conversations,
                onAskAI = { prompt -> aiPrefill = prompt; activeChat = null; selectedTab = MainTab.Assistant; detailTitle = null },
                onBack = { activeChat = null },
                onGroupSettings = { if (activeChat?.group == true) showGroupSettings = true },
                onOpenFavorites = { activeChat = null; detailTitle = "收藏" },
                onStartCall = { mediaType ->
                    val targetConversation = activeChat!!
                    scope.launch {
                        try {
                            val result = cloudRequest(
                                "/v1/calls",
                                signedIn.accessToken,
                                "POST",
                                JSONObject()
                                    .put("conversationId", targetConversation.id)
                                    .put("mediaType", mediaType)
                            )
                            val newCallId = result.getString("callId")
                            val alreadyAccepted = newCallId in acceptedCallIds
                            acceptedCallIds = acceptedCallIds - newCallId
                            activeCall = ActiveCall(
                                callId = newCallId,
                                roomUrl = result.optString("roomUrl"),
                                token = result.optString("token"),
                                title = targetConversation.name,
                                mediaType = mediaType,
                                status = if (alreadyAccepted) { if (result.optString("transport") == "P2P") "accepted" else "connected" } else "ringing",
                                transport = result.optString("transport", "LIVEKIT"),
                                signalingUrl = result.optString("signalingUrl"),
                                signalToken = result.optString("signalToken"),
                                iceServersJson = result.optJSONArray("iceServers")?.toString() ?: "[]",
                                isCaller = true,
                                conversationId = targetConversation.id
                            )
                            callNotice = null
                        } catch (e: Exception) {
                            callNotice = e.message ?: "无法发起通话"
                        }
                    }
                },
                onMessagesLoaded = { loaded ->
                    messagesByChat = messagesByChat + (activeChat!!.id to loaded)
                    conversations = conversations.map { if (it.id == activeChat!!.id) it.copy(unread = 0) else it }
                },
                onSend = { text, updated ->
                    messagesByChat = messagesByChat + (activeChat!!.id to updated)
                    conversations = conversations.map {
                        if (it.id == activeChat!!.id) it.copy(preview = text, time = formatConversationTime(System.currentTimeMillis()), unread = 0) else it
                    }
                }
            )
        }
        detailTitle == "聊天搜索" -> ChatSearchScreen(
            conversations = conversations.sortedByDescending { it.id in pinnedConversationIds },
            onBack = { detailTitle = null },
            onOpenChat = { conversation ->
                detailTitle = null
                activeChat = conversation
            }
        )
        detailTitle == "动态" -> MomentsScreen(
            moments = moments,
            session = signedIn,
            onMomentsChange = { moments = it },
            onBack = { detailTitle = null }
        )
        detailTitle == "个人中心" -> MeScreen(
            displayName = signedIn.displayName,
            accountId = signedIn.identifier,
            bio = signedIn.bio,
            avatarUrl = signedIn.avatarUrl,
            accessToken = signedIn.accessToken,
            onLogout = {
                if (signedIn.refreshToken != null) {
                    val pushToken = context.getSharedPreferences("xia_xiao_ji_local", Context.MODE_PRIVATE)
                        .getString("fcm_device_token", null)
                    val refreshToken = signedIn.refreshToken
                    scope.launch { runCatching { requestCloudLogout(refreshToken, pushToken) } }
                } else {
                    PushNotifications.unregisterCurrentToken(context, signedIn.accessToken)
                }
                CloudSessionRuntime.clear(signedIn.userId)
                clearCloudSession(prefs)
                activeAccount = null
            },
            onOpen = { detailTitle = it }
        )
        detailTitle == "个人资料" -> ProfileEditorScreen(
            session = signedIn,
            profileRefreshSignal = profileRefreshSignal,
            onBack = { detailTitle = null },
            onOpenQrCode = {
                returnToProfileAfterQr = true
                detailTitle = "我的二维码"
            },
            onSaved = { name, bio, avatarUrl ->
                val updated = signedIn.copy(displayName = name, bio = bio, avatarUrl = avatarUrl)
                saveCloudSession(prefs, updated)
                activeAccount = updated
            }
        )
        detailTitle == "小说" -> NovelHomeScreen(session = signedIn, onBack = { detailTitle = null }, onOpenBook = { bookId -> novelSelectedBookId = bookId; detailTitle = "小说详情" }, onOpenQimaoFreeBooks = { detailTitle = "七猫免费书库" })
        detailTitle == "七猫免费书库" -> QimaoFreeBooksScreen(onBack = { detailTitle = "小说" })
        detailTitle == "小说详情" && novelSelectedBookId != null -> NovelDetailScreen(session = signedIn, bookId = novelSelectedBookId!!, onBack = { detailTitle = "小说" }, onRead = { n -> novelSelectedChapterNumber = n; detailTitle = "小说阅读" })
        detailTitle == "小说阅读" && novelSelectedBookId != null -> NovelReaderScreen(session = signedIn, bookId = novelSelectedBookId!!, chapterNumber = novelSelectedChapterNumber, onBack = { detailTitle = "小说详情" }, onChapterChange = { novelSelectedChapterNumber = it })
        detailTitle == "AI助手" -> AssistantScreen(session = signedIn, historyRefreshSignal = aiHistoryRefreshSignal, initialPrompt = aiPrefill, onPromptConsumed = { aiPrefill = "" })
        detailTitle == "收藏" -> FavoritesScreen(session = signedIn, onBack = { detailTitle = null })
        detailTitle == "设置" -> SettingsScreen(
            prefs = prefs,
            storagePrefix = storagePrefix,
            session = signedIn,
            privacyRefreshSignal = profilePrivacyRefreshSignal,
            onBack = { detailTitle = null }
        )
        detailTitle == "扫一扫" -> QrScanScreen(session = signedIn, onBack = { detailTitle = null })
        detailTitle == "我的二维码" -> MyQrCodeScreen(
            session = signedIn,
            onBack = {
                detailTitle = if (returnToProfileAfterQr) "个人资料" else null
                returnToProfileAfterQr = false
            }
        )
        detailTitle != null -> SimpleDetailScreen(
            title = detailTitle!!,
            onBack = { detailTitle = null }
        )
        else -> {
            Column(Modifier.fillMaxSize().background(AppBg)) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (selectedTab) {
                        MainTab.Messages -> MessagesScreen(
                            session = signedIn,
                            conversations = conversations.sortedByDescending { it.id in pinnedConversationIds },
                            pinnedConversationIds = pinnedConversationIds,
                            mutedConversationIds = mutedConversationIds,
                            onTogglePin = { id ->
                                val nextPinned = id !in pinnedConversationIds
                                scope.launch {
                                    try {
                                        val response = cloudRequest(
                                            "/v1/conversations/$id/preferences",
                                            signedIn.accessToken,
                                            "PATCH",
                                            JSONObject().put("isPinned", nextPinned)
                                        )
                                        val saved = response.optJSONObject("preferences")?.optBoolean("isPinned") ?: nextPinned
                                        pinnedConversationIds = if (saved) pinnedConversationIds + id else pinnedConversationIds - id
                                        prefs.edit().putBoolean(storagePrefix + "_conversation_preferences_migrated", true).apply()
                                    } catch (e: Exception) {
                                        syncMessage = e.message ?: "置顶设置同步失败，请重试"
                                    }
                                }
                            },
                            onToggleMute = { id ->
                                val nextMuted = id !in mutedConversationIds
                                scope.launch {
                                    try {
                                        val response = cloudRequest(
                                            "/v1/conversations/$id/preferences",
                                            signedIn.accessToken,
                                            "PATCH",
                                            JSONObject().put("isMuted", nextMuted)
                                        )
                                        val saved = response.optJSONObject("preferences")?.optBoolean("isMuted") ?: nextMuted
                                        mutedConversationIds = if (saved) mutedConversationIds + id else mutedConversationIds - id
                                        prefs.edit().putBoolean(storagePrefix + "_conversation_preferences_migrated", true).apply()
                                    } catch (e: Exception) {
                                        syncMessage = e.message ?: "免打扰设置同步失败，请重试"
                                    }
                                }
                            },
                            onMarkUnread = { id ->
                                scope.launch {
                                    try {
                                        val response = cloudRequest("/v1/conversations/$id/unread", signedIn.accessToken, "POST", JSONObject())
                                        val unreadCount = response.optInt("unreadCount", 1).coerceAtLeast(1)
                                        conversations = conversations.map { item ->
                                            if (item.id == id) item.copy(unread = maxOf(item.unread, unreadCount)) else item
                                        }
                                        syncMessage = "已标为未读"
                                    } catch (e: Exception) {
                                        syncMessage = e.message ?: "标为未读失败，请重试"
                                    }
                                }
                            },
                            onHideConversation = { conversation ->
                                scope.launch {
                                    try {
                                        cloudRequest("/v1/conversations/${conversation.id}/hide", signedIn.accessToken, "POST", JSONObject())
                                        conversations = conversations.filterNot { it.id == conversation.id }
                                        syncMessage = "已不显示该聊天；收到新消息后会重新显示"
                                    } catch (e: Exception) {
                                        syncMessage = e.message ?: "隐藏聊天失败，请重试"
                                    }
                                }
                            },
                            onDeleteConversation = { conversation, onComplete ->
                                scope.launch {
                                    var succeeded = false
                                    try {
                                        val result = cloudRequest(
                                            "/v1/conversations/${conversation.id}",
                                            signedIn.accessToken,
                                            "DELETE"
                                        )
                                        if (!result.optBoolean("success") || !result.optBoolean("deletedForMe")) {
                                            throw IllegalStateException("服务器未确认删除成功，请重试")
                                        }

                                        deletedConversationIds = deletedConversationIds + conversation.id
                                        conversations = conversations.filterNot { it.id == conversation.id }
                                        val updatedMessages = messagesByChat - conversation.id
                                        messagesByChat = updatedMessages
                                        if (activeChat?.id == conversation.id) activeChat = null
                                        pinnedConversationIds = pinnedConversationIds - conversation.id
                                        mutedConversationIds = mutedConversationIds - conversation.id
                                        prefs.edit().putString(chatCacheKey, encodeChatCache(updatedMessages)).apply()

                                        syncMessage = if (conversation.group) {
                                            "已退出群聊，其他成员的聊天记录不受影响"
                                        } else {
                                            "聊天已从你的账号删除，对方记录和好友关系未受影响"
                                        }
                                        succeeded = true
                                    } catch (e: Exception) {
                                        syncMessage = e.message ?: "删除会话失败，请重试"
                                    } finally {
                                        onComplete(succeeded)
                                    }
                                }
                            },
                            onOpenChat = { activeChat = it },
                            onSearchResult = { activeChat = it },
                            onOpenSearch = { detailTitle = "聊天搜索" },
                            onNewChat = { selectedTab = MainTab.Contacts },
                            onAddFriend = { selectedTab = MainTab.Contacts; openAddFriendOnContacts = true },
                            onScan = { detailTitle = "扫一扫" },
                            onMyQrCode = {
                                returnToProfileAfterQr = false
                                detailTitle = "我的二维码"
                            },
                            onOpenProfile = { detailTitle = "个人资料" },
                            presenceStatus = presenceStatus,
                            customPresenceText = customPresenceText,
                            presenceSymbol = presenceSymbol,
                            onPresenceChange = { status, customText, symbol ->
                                scope.launch {
                                    try {
                                        cloudRequest(
                                            "/v1/me/presence",
                                            signedIn.accessToken,
                                            "PATCH",
                                            JSONObject()
                                                .put("presenceStatus", status)
                                                .put("customPresenceText", customText)
                                                .put("presenceSymbol", symbol)
                                        )
                                        presenceStatus = status
                                        customPresenceText = customText
                                        presenceSymbol = symbol
                                        prefs.edit().putBoolean(storagePrefix + "_presence_migrated", true).apply()
                                        syncMessage = "在线状态已同步到账号"
                                    } catch (e: Exception) {
                                        syncMessage = e.message ?: "在线状态保存失败，请重试"
                                    }
                                }
                            },
                            notice = syncMessage
                        )
                        MainTab.Contacts -> ContactsScreen(
                            session = signedIn,
                            showAddFriendRequested = openAddFriendOnContacts,
                            onAddFriendRequestConsumed = { openAddFriendOnContacts = false },
                            onCreateChat = { friend ->
                                scope.launch {
                                    try {
                                        val result = cloudRequest("/v1/conversations", signedIn.accessToken, "POST", JSONObject().put("participantIds", JSONArray().put(friend.id)))
                                        val item = result.getJSONObject("conversation")
                                        val chat = Conversation(item.getString("id"), friend.displayName, "开始聊天吧", "刚刚", friend.displayName.take(1), avatarUrl = friend.avatarUrl)
                                        deletedConversationIds = deletedConversationIds - chat.id
                                        conversations = listOf(chat) + conversations.filterNot { it.id == chat.id }
                                        activeChat = chat
                                    } catch (e: Exception) { syncMessage = e.message ?: "创建会话失败" }
                                }
                            },
                            onOpenDetail = { detailTitle = it }
                        )
                        MainTab.Discover -> DiscoverScreen(
                            onOpen = { detailTitle = it }
                        )
                        MainTab.Assistant -> AssistantScreen(
                            session = signedIn,
                            historyRefreshSignal = aiHistoryRefreshSignal,
                            initialPrompt = aiPrefill,
                            onPromptConsumed = { aiPrefill = "" }
                        )
                        MainTab.Me -> MeScreen(
                            displayName = signedIn.displayName,
                            accountId = signedIn.identifier,
                            bio = signedIn.bio,
                            avatarUrl = signedIn.avatarUrl,
                            accessToken = signedIn.accessToken,
                            onLogout = {
                                if (signedIn.refreshToken != null) {
                                    val pushToken = context.getSharedPreferences("xia_xiao_ji_local", Context.MODE_PRIVATE)
                                        .getString("fcm_device_token", null)
                                    val refreshToken = signedIn.refreshToken
                                    scope.launch { runCatching { requestCloudLogout(refreshToken, pushToken) } }
                                } else {
                                    PushNotifications.unregisterCurrentToken(context, signedIn.accessToken)
                                }
                                CloudSessionRuntime.clear(signedIn.userId)
                                clearCloudSession(prefs)
                                activeAccount = null
                            },
                            onOpen = { detailTitle = it }
                        )
                    }
                }
                BottomNavigationBar(selectedTab) { selectedTab = it }
            }
        }
    }

    val pendingIncoming = incomingCall
    if (pendingIncoming != null) {
        AlertDialog(
            onDismissRequest = {
                appendIncomingCallRecord(pendingIncoming, "rejected")
                incomingCall = null
                scope.launch {
                    runCatching { cloudRequest("/v1/calls/${pendingIncoming.callId}/reject", signedIn.accessToken, "POST", JSONObject()) }
                }
            },
            title = { Text(if (pendingIncoming.mediaType == "VIDEO") "视频通话邀请" else "语音通话邀请") },
            text = { Text("${pendingIncoming.callerName} 正在呼叫你") },
            confirmButton = {
                TextButton(onClick = {
                    incomingCall = null
                    scope.launch {
                        try {
                            val result = cloudRequest("/v1/calls/${pendingIncoming.callId}/accept", signedIn.accessToken, "POST", JSONObject())
                            activeCall = ActiveCall(
                                callId = result.getString("callId"),
                                roomUrl = result.optString("roomUrl"),
                                token = result.optString("token"),
                                title = pendingIncoming.callerName,
                                mediaType = pendingIncoming.mediaType,
                                status = if (result.optString("transport") == "P2P") "accepted" else "connected",
                                transport = result.optString("transport", "LIVEKIT"),
                                signalingUrl = result.optString("signalingUrl"),
                                signalToken = result.optString("signalToken"),
                                iceServersJson = result.optJSONArray("iceServers")?.toString() ?: "[]",
                                isCaller = false,
                                conversationId = pendingIncoming.conversationId
                            )
                            callNotice = null
                        } catch (e: Exception) {
                            callNotice = e.message ?: "接听失败"
                        }
                    }
                }) { Text("接听", color = Green) }
            },
            dismissButton = {
                TextButton(onClick = {
                    appendIncomingCallRecord(pendingIncoming, "rejected")
                    incomingCall = null
                    scope.launch {
                        runCatching { cloudRequest("/v1/calls/${pendingIncoming.callId}/reject", signedIn.accessToken, "POST", JSONObject()) }
                    }
                }) { Text("拒绝") }
            }
        )
    }
    val availableUpdate = startupUpdate
    if (availableUpdate != null && activeCall == null && incomingCall == null && detailTitle != "设置") {
        val mandatory = AppUpdatePolicy.requiresMandatoryUpdate(
            AppUpdateManager.installedVersion(context).versionCode,
            availableUpdate.minSupportedVersionCode
        )
        AlertDialog(
            onDismissRequest = { if (!mandatory) startupUpdate = null },
            title = { Text("发现夏小集新版本 ${availableUpdate.versionName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("版本 ${availableUpdate.versionName}（${availableUpdate.versionCode}）")
                    Text("更新内容")
                    Text(availableUpdate.notes.ifBlank { "本次更新包含体验优化和问题修复。" })
                    if (mandatory) Text("当前版本已停止支持，需要更新后继续使用。", color = Color(0xFFFFC27A))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (!mandatory) startupUpdate = null
                    activeChat = null
                    showGroupSettings = false
                    detailTitle = "设置"
                }) { Text("前往更新", color = Green) }
            },
            dismissButton = if (mandatory) null else ({
                TextButton(onClick = { startupUpdate = null }) { Text("稍后") }
            })
        )
    }
    if (!callNotice.isNullOrBlank()) {
        AlertDialog(
            onDismissRequest = { callNotice = null },
            title = { Text("通话提示") },
            text = { Text(callNotice.orEmpty()) },
            confirmButton = { TextButton(onClick = { callNotice = null }) { Text("知道了") } }
        )
    }
}


private data class CloudSession(
    val userId: String,
    val identifier: String,
    val displayName: String,
    val accessToken: String,
    val refreshToken: String? = null,
    val sessionId: String? = null,
    val accessTokenExpiresAt: Long? = null,
    val bio: String = "",
    val avatarUrl: String? = null
)

private const val API_BASE_URL = "https://xiaxiaoji-api-difc.onrender.com"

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

    private fun readSession(context: Context): CloudSession? {
        val prefs = context.getSharedPreferences("xia_xiao_ji_local", Context.MODE_PRIVATE)
        val encrypted = prefs.getString(PREF_KEY, null) ?: return null
        return decrypt(encrypted)?.let(::parseCloudSession)
    }

    fun readAccessToken(context: Context): String? =
        readSession(context)?.accessToken

    fun readUserId(context: Context): String? =
        readSession(context)?.userId
}

private fun cloudSessionJson(session: CloudSession): String =
    JSONObject()
        .put("userId", session.userId)
        .put("identifier", session.identifier)
        .put("displayName", session.displayName)
        .put("accessToken", session.accessToken)
        .put("refreshToken", session.refreshToken)
        .put("sessionId", session.sessionId)
        .put("accessTokenExpiresAt", session.accessTokenExpiresAt)
        .put("bio", session.bio)
        .put("avatarUrl", session.avatarUrl)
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
        refreshToken = value.optString("refreshToken").takeIf { it.isNotBlank() && it != "null" },
        sessionId = value.optString("sessionId").takeIf { it.isNotBlank() && it != "null" },
        accessTokenExpiresAt = value.optLong("accessTokenExpiresAt").takeIf { it > 0L },
        bio = value.optString("bio"),
        avatarUrl = value.optString("avatarUrl").takeIf { it.isNotBlank() && it != "null" }
    )
}.getOrNull()

private fun loadCloudSession(prefs: android.content.SharedPreferences): CloudSession? {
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

private fun saveCloudSession(prefs: android.content.SharedPreferences, session: CloudSession) {
    val encrypted = CloudSessionVault.encrypt(cloudSessionJson(session))
    val editor = prefs.edit().putString(CloudSessionVault.preferenceKey(), encrypted)
    CloudSessionVault.legacyPreferenceKeys().forEach(editor::remove)
    check(editor.commit()) { "无法安全保存登录状态，请重新登录后重试。" }
}

private fun clearCloudSession(prefs: android.content.SharedPreferences) {
    val editor = prefs.edit().remove(CloudSessionVault.preferenceKey())
    CloudSessionVault.legacyPreferenceKeys().forEach(editor::remove)
    editor.commit()
}

private class CloudSessionRejectedException(message: String) : IllegalStateException(message)

private suspend fun requestCloudSessionCredentials(
    current: CloudSession,
    path: String,
    payload: JSONObject,
    bearerToken: String? = null
): CloudSession = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    val connection = (java.net.URL(API_BASE_URL + path).openConnection() as java.net.HttpURLConnection)
    try {
        connection.requestMethod = "POST"
        connection.connectTimeout = 15000
        connection.readTimeout = 20000
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        connection.setRequestProperty("Accept", "application/json")
        if (!bearerToken.isNullOrBlank()) {
            connection.setRequestProperty("Authorization", "Bearer $bearerToken")
        }
        connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
        val status = connection.responseCode
        val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        val response = runCatching { JSONObject(body) }.getOrElse { JSONObject() }
        if (status == 401) {
            throw CloudSessionRejectedException(response.optString("message").ifBlank { "登录会话已失效。" })
        }
        if (status !in 200..299) {
            throw IllegalStateException(response.optString("message").ifBlank { "登录状态同步失败（$status）" })
        }
        current.copy(
            accessToken = response.getString("accessToken"),
            refreshToken = response.optString("refreshToken").takeIf { it.isNotBlank() && it != "null" },
            sessionId = response.optString("sessionId").takeIf { it.isNotBlank() && it != "null" },
            accessTokenExpiresAt = System.currentTimeMillis() + response.optLong("expiresIn", 900L) * 1000L
        )
    } finally {
        connection.disconnect()
    }
}

private suspend fun requestCloudSessionUpgrade(current: CloudSession): CloudSession =
    requestCloudSessionCredentials(
        current,
        "/v1/auth/session/upgrade",
        JSONObject().put("deviceName", "${Build.MANUFACTURER} ${Build.MODEL}".take(80)),
        current.accessToken
    )

private suspend fun requestCloudSessionRefresh(current: CloudSession): CloudSession {
    val refreshToken = current.refreshToken ?: throw CloudSessionRejectedException("缺少刷新凭据。")
    return requestCloudSessionCredentials(
        current,
        "/v1/auth/refresh",
        JSONObject().put("refreshToken", refreshToken)
    )
}

private suspend fun requestCloudLogout(refreshToken: String, pushToken: String?) {
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val connection = (java.net.URL(API_BASE_URL + "/v1/auth/logout").openConnection() as java.net.HttpURLConnection)
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 10000
            connection.readTimeout = 10000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val payload = JSONObject().put("refreshToken", refreshToken)
            if (!pushToken.isNullOrBlank()) payload.put("pushToken", pushToken)
            connection.outputStream.use {
                it.write(payload.toString().toByteArray(Charsets.UTF_8))
            }
            connection.responseCode
        } finally {
            connection.disconnect()
        }
    }
}

private object CloudSessionRuntime {
    private val refreshMutex = Mutex()
    @Volatile private var session: CloudSession? = null
    @Volatile private var preferences: android.content.SharedPreferences? = null
    @Volatile private var onUpdated: ((CloudSession) -> Unit)? = null
    @Volatile private var onInvalid: (() -> Unit)? = null

    fun bind(
        prefs: android.content.SharedPreferences,
        current: CloudSession,
        updated: (CloudSession) -> Unit,
        invalid: () -> Unit
    ) {
        preferences = prefs
        session = current
        onUpdated = updated
        onInvalid = invalid
    }

    fun unbind(userId: String, expectedAccessToken: String) {
        val current = session
        if (current?.userId == userId && current.accessToken == expectedAccessToken) {
            session = null
            preferences = null
            onUpdated = null
            onInvalid = null
        }
    }

    fun clear(userId: String) {
        if (session?.userId == userId) {
            session = null
            preferences = null
            onUpdated = null
            onInvalid = null
        }
    }

    fun currentAccessToken(fallback: String): String =
        session?.accessToken ?: fallback

    suspend fun accessTokenForBackground(context: Context): String? =
        refreshMutex.withLock {
            val prefs = context.getSharedPreferences("xia_xiao_ji_local", Context.MODE_PRIVATE)
            val current = loadCloudSession(prefs) ?: return@withLock null
            val needsUpgrade = current.refreshToken.isNullOrBlank()
            val expiresAt = current.accessTokenExpiresAt ?: 0L
            if (!needsUpgrade && expiresAt > System.currentTimeMillis() + 120_000L) {
                session = current
                return@withLock current.accessToken
            }

            try {
                val updated = if (needsUpgrade) requestCloudSessionUpgrade(current)
                    else requestCloudSessionRefresh(current)

                // Never restore a session after the user has logged out or switched accounts
                // while the refresh request was in flight.
                val latest = loadCloudSession(prefs) ?: return@withLock null
                if (latest.userId != current.userId ||
                    latest.sessionId != current.sessionId ||
                    latest.refreshToken != current.refreshToken ||
                    latest.accessToken != current.accessToken
                ) {
                    session = latest
                    return@withLock latest.accessToken
                }

                saveCloudSession(prefs, updated)
                session = updated
                withContext(kotlinx.coroutines.Dispatchers.Main) {
                    onUpdated?.invoke(updated)
                }
                updated.accessToken
            } catch (_: CloudSessionRejectedException) {
                val latest = loadCloudSession(prefs)
                if (latest?.userId == current.userId &&
                    latest.sessionId == current.sessionId &&
                    latest.refreshToken == current.refreshToken &&
                    latest.accessToken == current.accessToken
                ) {
                    clearCloudSession(prefs)
                    session = null
                    withContext(kotlinx.coroutines.Dispatchers.Main) {
                        onInvalid?.invoke()
                    }
                    null
                } else {
                    session = latest
                    latest?.accessToken
                }
            }
        }

    suspend fun ensureRefreshSession() {
        refreshMutex.withLock {
            val current = session ?: return@withLock
            val needsUpgrade = current.refreshToken.isNullOrBlank()
            val expiresAt = current.accessTokenExpiresAt ?: 0L
            if (!needsUpgrade && expiresAt > System.currentTimeMillis() + 120_000L) return@withLock
            try {
                val updated = if (needsUpgrade) requestCloudSessionUpgrade(current)
                    else requestCloudSessionRefresh(current)
                persist(updated)
            } catch (_: CloudSessionRejectedException) {
                invalidate()
            } catch (_: Exception) {
                // A temporary offline state must not sign the user out. The
                // legacy token remains usable and the upgrade is retried later.
            }
        }
    }

    suspend fun refreshAfterUnauthorized(failedToken: String): String? = refreshMutex.withLock {
        val current = session ?: return@withLock null
        if (current.accessToken != failedToken) return@withLock current.accessToken
        try {
            val updated = if (current.refreshToken.isNullOrBlank()) {
                requestCloudSessionUpgrade(current)
            } else {
                requestCloudSessionRefresh(current)
            }
            persist(updated)
            updated.accessToken
        } catch (_: CloudSessionRejectedException) {
            invalidate()
            null
        }
    }

    private suspend fun persist(updated: CloudSession) {
        val prefs = preferences ?: throw IllegalStateException("登录状态存储不可用")
        saveCloudSession(prefs, updated)
        session = updated
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            onUpdated?.invoke(updated)
        }
    }

    private suspend fun invalidate() {
        val prefs = preferences
        if (prefs != null) clearCloudSession(prefs)
        session = null
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            onInvalid?.invoke()
        }
    }
}

internal suspend fun getValidCloudAccessTokenForBackground(context: Context): String? =
    CloudSessionRuntime.accessTokenForBackground(context)

private suspend fun cloudRequest(
    path: String,
    token: String,
    method: String = "GET",
    payload: JSONObject? = null,
    readTimeoutMs: Int = 20000
): JSONObject = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    suspend fun execute(requestToken: String): Pair<Int, JSONObject> {
        val connection = java.net.URL(API_BASE_URL + path).openConnection() as java.net.HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 15000
            connection.readTimeout = readTimeoutMs
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Authorization", "Bearer $requestToken")
            val requestPayload = payload ?: if (method.equals("DELETE", ignoreCase = true)) JSONObject() else null
            if (requestPayload != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(requestPayload.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return status to (runCatching { JSONObject(body) }.getOrElse { JSONObject() })
        } finally {
            connection.disconnect()
        }
    }

    var requestToken = CloudSessionRuntime.currentAccessToken(token)
    var (status, json) = execute(requestToken)
    if (status == 401) {
        // Concurrent API failures share one refresh operation. If another call
        // already rotated the token, the latest token is returned without a
        // second refresh request.
        val refreshed = CloudSessionRuntime.refreshAfterUnauthorized(requestToken)
        if (!refreshed.isNullOrBlank()) {
            requestToken = refreshed
            val retry = execute(requestToken)
            status = retry.first
            json = retry.second
        }
    }
    if (status !in 200..299) {
        throw IllegalStateException(json.optString("message").ifBlank { "服务器请求失败（$status）" })
    }
    json
};

private suspend fun requestCloudAuth(path: String, payload: JSONObject): CloudSession =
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
                refreshToken = response.optString("refreshToken").takeIf { it.isNotBlank() && it != "null" },
                sessionId = response.optString("sessionId").takeIf { it.isNotBlank() && it != "null" },
                accessTokenExpiresAt = System.currentTimeMillis() + response.optLong("expiresIn", 900L) * 1000L,
                bio = user.optString("bio"),
                avatarUrl = user.optString("avatarUrl").takeIf { it.isNotBlank() && it != "null" }
            )
        } finally {
            connection.disconnect()
        }
    }

@Composable
private fun AuthScreen(onLogin: (CloudSession) -> Unit) {
    var registerMode by remember { mutableStateOf(false) }
    var identifier by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    Column(
        Modifier.fillMaxSize().background(AppBg).padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(70.dp))
        Box(Modifier.size(68.dp).background(Green, RoundedCornerShape(18.dp)), contentAlignment = Alignment.Center) {
            Text("夏", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(16.dp))
        Text("夏小集", color = Ink, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text("不求满世界相识，只愿一颗真心相知。", color = Sub, fontSize = 12.sp)
        Spacer(Modifier.height(34.dp))
        Surface(Modifier.fillMaxWidth(), color = White, shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.padding(20.dp)) {
                Text(if (registerMode) "创建云端账号" else "登录夏小集", color = Ink, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(7.dp))
                Text(if (registerMode) "首次使用请创建账号；注册后可在其他手机登录。" else "已有账号可直接登录，新手机也使用同一账号。首次使用请点击下方“立即注册”。当前暂不提供短信验证码。", color = Sub, fontSize = 11.sp, lineHeight = 17.sp)
                Spacer(Modifier.height(18.dp))
                OutlinedTextField(
                    value = identifier,
                    onValueChange = { identifier = it; error = "" },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("账号（手机号或邮箱）") },
                    enabled = !loading
                )
                if (registerMode) {
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = displayName,
                        onValueChange = { displayName = it; error = "" },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("昵称") },
                        enabled = !loading
                    )
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it; error = "" },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    label = { Text("密码（至少 8 位）") },
                    enabled = !loading
                )
                if (error.isNotEmpty()) {
                    Spacer(Modifier.height(9.dp))
                    Text(error, color = Color(0xFFD84A43), fontSize = 12.sp)
                }
                Spacer(Modifier.height(17.dp))
                Button(
                    onClick = {
                        val id = identifier.trim().lowercase()
                        if (id.isBlank() || password.isBlank()) {
                            error = "请填写账号和密码"
                        } else if (password.length < 8) {
                            error = "密码至少需要 8 位"
                        } else if (registerMode && displayName.isBlank()) {
                            error = "请填写昵称"
                        } else {
                            loading = true
                            error = ""
                            scope.launch {
                                try {
                                    val payload = JSONObject()
                                        .put("identifier", id)
                                        .put("password", password)
                                        .put("refreshSessions", true)
                                        .put("deviceName", "${Build.MANUFACTURER} ${Build.MODEL}".take(80))
                                    if (registerMode) payload.put("displayName", displayName.trim())
                                    val session = requestCloudAuth(
                                        if (registerMode) "/v1/auth/register" else "/v1/auth/login",
                                        payload
                                    )
                                    onLogin(session)
                                } catch (exception: Exception) {
                                    error = exception.message ?: "连接服务器失败，请检查网络后重试。"
                                } finally {
                                    loading = false
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(9.dp),
                    enabled = !loading
                ) {
                    if (loading) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                    } else {
                        Text(if (registerMode) "注册并进入" else "登录")
                    }
                }
                Spacer(Modifier.height(9.dp))
                TextButton(
                    onClick = { registerMode = !registerMode; error = "" },
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    enabled = !loading
                ) {
                    Text(if (registerMode) "已有云端账号？去登录" else "还没有账号？立即注册", color = Green)
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        Text("请使用自己能长期使用的账号；请勿使用他人手机号或邮箱。", color = Sub, fontSize = 11.sp)
    }
}

private fun createPasswordSalt(): String {
    val bytes = ByteArray(16)
    SecureRandom().nextBytes(bytes)
    return Base64.encodeToString(bytes, Base64.NO_WRAP)
}

private fun hashLocalPassword(password: String, salt: String): String {
    val spec = PBEKeySpec(password.toCharArray(), Base64.decode(salt, Base64.NO_WRAP), 120_000, 256)
    return try {
        val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        Base64.encodeToString(bytes, Base64.NO_WRAP)
    } finally {
        spec.clearPassword()
    }
}

private fun verifyLocalPassword(password: String, account: LocalAccount): Boolean {
    return runCatching {
        val expected = Base64.decode(account.passwordHash, Base64.NO_WRAP)
        val actual = Base64.decode(hashLocalPassword(password, account.salt), Base64.NO_WRAP)
        MessageDigest.isEqual(expected, actual)
    }.getOrDefault(false)
}

private fun loadLocalAccounts(prefs: android.content.SharedPreferences): List<LocalAccount> {
    val raw = prefs.getString("local_accounts", null) ?: return emptyList()
    return runCatching {
        val array = JSONArray(raw)
        buildList {
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                add(LocalAccount(
                    item.optString("identifier"),
                    item.optString("displayName"),
                    item.optString("salt"),
                    item.optString("passwordHash")
                ))
            }
        }
    }.getOrDefault(emptyList())
}

private fun encodeLocalAccounts(accounts: List<LocalAccount>): String {
    val array = JSONArray()
    accounts.forEach { account ->
        array.put(
            JSONObject()
                .put("identifier", account.identifier)
                .put("displayName", account.displayName)
                .put("salt", account.salt)
                .put("passwordHash", account.passwordHash)
        )
    }
    return array.toString()
}

private fun loadActiveAccount(
    prefs: android.content.SharedPreferences,
    accounts: List<LocalAccount>
): LocalAccount? {
    val activeId = prefs.getString("active_account", null) ?: return null
    return accounts.firstOrNull { it.identifier == activeId }
}

private fun accountStoragePrefix(identifier: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(identifier.toByteArray(Charsets.UTF_8))
    return "account_" + digest.take(8).joinToString("") { "%02x".format(it) }
}

private fun migrateLegacyDataOnce(
    prefs: android.content.SharedPreferences,
    storagePrefix: String
) {
    if (prefs.getBoolean("legacy_data_migrated", false)) return
    val editor = prefs.edit()
    listOf("conversations", "messages", "moments").forEach { key ->
        val legacy = prefs.getString(key, null)
        if (legacy != null && prefs.getString(storagePrefix + "_" + key, null) == null) {
            editor.putString(storagePrefix + "_" + key, legacy)
        }
    }
    editor.putBoolean("legacy_data_migrated", true).apply()
}

@Composable
private fun TopBar(
    title: String,
    rightText: String? = null,
    onRight: (() -> Unit)? = null,
    showBack: Boolean = false,
    onBack: (() -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth().height(56.dp).background(AppBg).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showBack) {
            Box(
                Modifier.size(44.dp).clip(CircleShape).clickable { onBack?.invoke() },
                contentAlignment = Alignment.Center
            ) { Text("‹", color = Ink, fontSize = 31.sp) }
            Spacer(Modifier.width(4.dp))
        }
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink, maxLines = 1)
        Spacer(Modifier.weight(1f))
        if (rightText != null) {
            Box(
                Modifier.defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = onRight != null) { onRight?.invoke() }
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center
            ) { Text(rightText, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium) }
        }
    }
}

@Composable
private fun LocalPreviewNote() {
    Row(
        Modifier.fillMaxWidth().background(PanelRaised).padding(horizontal = 16.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(6.dp).background(Green, CircleShape))
        Spacer(Modifier.width(7.dp))
        Text("夏小集 · 为每一次真诚相遇留一处空间", color = Sub, fontSize = 11.sp)
    }
}

@Composable
private fun SearchGlyph(color: Color = Ink) {
    Canvas(Modifier.size(20.dp)) {
        val line = 1.9.dp.toPx()
        val center = Offset(size.width * 0.42f, size.height * 0.42f)
        drawCircle(
            color = color,
            radius = size.minDimension * 0.29f,
            center = center,
            style = Stroke(width = line)
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.63f, size.height * 0.63f),
            end = Offset(size.width * 0.88f, size.height * 0.88f),
            strokeWidth = line,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun MessagesHeader(
    displayName: String,
    userId: String,
    avatarUrl: String?,
    accessToken: String,
    presenceStatus: String,
    customPresenceText: String,
    presenceSymbol: String,
    onPresenceChange: (String, String, String) -> Unit,
    onOpenProfile: () -> Unit,
    onAddFriend: () -> Unit,
    onScan: () -> Unit,
    onMyQrCode: () -> Unit,
    onToggleSearch: () -> Unit
) {
    var quickActionsExpanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(AppBg)) {
        Box(
            Modifier.fillMaxWidth().height(62.dp).padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("聊天", color = Ink, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(3.dp))
                Box(
                    Modifier.width(20.dp).height(2.dp)
                        .clip(CircleShape)
                        .background(Brush.horizontalGradient(listOf(Color.Transparent, Green, Color.Transparent)))
                )
            }
            Row(
                Modifier.align(Alignment.CenterEnd),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    Modifier.size(40.dp).clip(CircleShape)
                        .clickable(onClick = onToggleSearch),
                    contentAlignment = Alignment.Center
                ) {
                    SearchGlyph()
                }
                Box {
                    Box(
                        Modifier.size(40.dp).clip(CircleShape)
                            .clickable { quickActionsExpanded = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("＋", color = Ink, fontSize = 27.sp, fontWeight = FontWeight.Light)
                    }
                    DropdownMenu(
                        expanded = quickActionsExpanded,
                        onDismissRequest = { quickActionsExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("添加好友") },
                            onClick = { quickActionsExpanded = false; onAddFriend() }
                        )
                        DropdownMenuItem(
                            text = { Text("扫一扫") },
                            onClick = { quickActionsExpanded = false; onScan() }
                        )
                        DropdownMenuItem(
                            text = { Text("我的二维码") },
                            onClick = { quickActionsExpanded = false; onMyQrCode() }
                        )
                    }
                }
            }
        }
        Box(
            Modifier.fillMaxWidth().height(1.dp)
                .background(Brush.horizontalGradient(listOf(Color.Transparent, Color(0xFF29313A), Color.Transparent)))
        )
    }
}

@Composable
private fun ChatHeader(
    title: String,
    isGroup: Boolean,
    unreadCount: Int,
    onBack: () -> Unit,
    onSettings: () -> Unit,
    onMore: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().height(62.dp).background(AppBg).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(42.dp).clip(CircleShape).clickable(onClick = onBack),
            contentAlignment = Alignment.Center
        ) {
            Text("‹", color = Ink, fontSize = 31.sp)
        }
        if (unreadCount > 0) {
            Surface(color = Color(0xFF384149), shape = RoundedCornerShape(8.dp)) {
                Text(
                    if (unreadCount > 99) "99+" else unreadCount.toString(),
                    color = Color(0xFFE7ECEF),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                )
            }
            Spacer(Modifier.width(7.dp))
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
            Text(title, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (isGroup) "群聊 · 聊天详情" else "聊天详情", color = Sub, fontSize = 10.sp)
        }
        Box(
            Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onSettings),
            contentAlignment = Alignment.Center
        ) {
            Text("⚙", color = Ink, fontSize = 18.sp)
        }
        Box(
            Modifier.size(42.dp).clip(CircleShape).clickable(onClick = onMore),
            contentAlignment = Alignment.Center
        ) {
            Text("···", color = Ink, fontSize = 21.sp)
        }
    }
}

@Composable
private fun MessagesScreen(
    session: CloudSession,
    conversations: List<Conversation>,
    pinnedConversationIds: Set<String>,
    mutedConversationIds: Set<String>,
    onTogglePin: (String) -> Unit,
    onToggleMute: (String) -> Unit,
    onMarkUnread: (String) -> Unit,
    onHideConversation: (Conversation) -> Unit,
    onDeleteConversation: (Conversation, (Boolean) -> Unit) -> Unit,
    onOpenChat: (Conversation) -> Unit,
    onSearchResult: (Conversation) -> Unit,
    onOpenSearch: () -> Unit,
    onNewChat: () -> Unit,
    onAddFriend: () -> Unit,
    onScan: () -> Unit,
    onMyQrCode: () -> Unit,
    onOpenProfile: () -> Unit,
    presenceStatus: String,
    customPresenceText: String,
    presenceSymbol: String,
    onPresenceChange: (String, String, String) -> Unit,
    notice: String
) {
    Column(Modifier.fillMaxSize().background(AppBg)) {
        MessagesHeader(
            displayName = session.displayName,
            userId = session.userId,
            avatarUrl = session.avatarUrl,
            accessToken = session.accessToken,
            presenceStatus = presenceStatus,
            customPresenceText = customPresenceText,
            presenceSymbol = presenceSymbol,
            onPresenceChange = onPresenceChange,
            onOpenProfile = onOpenProfile,
            onAddFriend = onAddFriend,
            onScan = onScan,
            onMyQrCode = onMyQrCode,
            onToggleSearch = onOpenSearch
        )

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 11.dp, end = 11.dp, top = 9.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            items(conversations, key = { it.id }) { conversation ->
                ConversationRow(
                    conversation = conversation,
                    isPinned = conversation.id in pinnedConversationIds,
                    isMuted = conversation.id in mutedConversationIds,
                    accessToken = session.accessToken,
                    onTogglePin = { onTogglePin(conversation.id) },
                    onToggleMute = { onToggleMute(conversation.id) },
                    onMarkUnread = { onMarkUnread(conversation.id) },
                    onHideConversation = { onHideConversation(conversation) },
                    onDeleteConversation = { onComplete -> onDeleteConversation(conversation, onComplete) },
                    onClick = { onSearchResult(conversation) }
                )
            }
            if (conversations.isEmpty()) {
                item {
                    Column(
                        Modifier.fillMaxWidth().padding(top = 76.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            Modifier.size(62.dp).clip(CircleShape).background(PanelRaised),
                            contentAlignment = Alignment.Center
                        ) {
                            SearchGlyph(color = Sub)
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            "还没有聊天",
                            color = Ink,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(7.dp))
                        Text(
                            "添加朋友后，你们的聊天会显示在这里",
                            color = Sub,
                            fontSize = 12.sp
                        )
                        Spacer(Modifier.height(15.dp))
                        Text(
                            "去好友页面添加朋友  ›",
                            color = Green,
                            fontSize = 13.sp,
                            modifier = Modifier.clickable(onClick = onNewChat).padding(8.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatSearchScreen(
    conversations: List<Conversation>,
    onBack: () -> Unit,
    onOpenChat: (Conversation) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val filtered = conversations.filter { conversation ->
        val term = query.trim()
        term.isBlank() ||
            conversation.name.contains(term, ignoreCase = true) ||
            conversation.preview.contains(term, ignoreCase = true)
    }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
        keyboardController?.show()
    }

    Column(Modifier.fillMaxSize().background(AppBg)) {
        Row(
            Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "‹",
                color = Ink,
                fontSize = 34.sp,
                modifier = Modifier.clickable(onClick = onBack).padding(horizontal = 8.dp, vertical = 4.dp)
            )
            TextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f).height(48.dp).focusRequester(focusRequester),
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                placeholder = { Text("搜索聊天或消息", color = Sub, fontSize = 14.sp) },
                leadingIcon = { SearchGlyph(color = Sub) },
                trailingIcon = {
                    if (query.isNotBlank()) {
                        Text("×", color = Sub, fontSize = 22.sp,
                            modifier = Modifier.clickable { query = "" }.padding(horizontal = 10.dp))
                    }
                },
                colors = TextFieldDefaults.colors(
                    focusedTextColor = Ink,
                    unfocusedTextColor = Ink,
                    focusedContainerColor = Color(0xFF20262D),
                    unfocusedContainerColor = Color(0xFF20262D),
                    disabledContainerColor = Color(0xFF20262D),
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    cursorColor = Green
                )
            )
            Text(
                "取消",
                color = Green,
                fontSize = 14.sp,
                modifier = Modifier.clickable(onClick = onBack).padding(start = 11.dp, end = 4.dp)
            )
        }
        Text(
            if (query.isBlank()) "最近聊天" else "聊天结果（${filtered.size}）",
            color = Sub,
            fontSize = 12.sp,
            modifier = Modifier.fillMaxWidth().padding(start = 18.dp, top = 11.dp, bottom = 7.dp)
        )
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            items(filtered, key = { it.id }) { conversation ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
                        .background(Color(0xFF1D2328))
                        .clickable { onOpenChat(conversation) }
                        .padding(horizontal = 13.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Avatar(conversation.avatar, 44, avatarColor(conversation.id), imageUrl = conversation.avatarUrl)
                    Spacer(Modifier.width(11.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(conversation.name, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(conversation.preview.ifBlank { "暂无消息" }, color = Sub, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(conversation.time, color = Sub, fontSize = 10.sp)
                }
            }
            if (filtered.isEmpty()) {
                item {
                    Column(Modifier.fillMaxWidth().padding(top = 64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        SearchGlyph(color = Sub)
                        Spacer(Modifier.height(12.dp))
                        Text(if (query.isBlank()) "暂无最近聊天" else "没有找到相关聊天", color = Ink, fontSize = 14.sp)
                        Text("可尝试搜索聊天名称或最近消息", color = Sub, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun MutedLockGlyph() {
    Canvas(Modifier.size(width = 13.dp, height = 15.dp)) {
        val glyphColor = Color(0xFF77818A)
        val stroke = 1.35.dp.toPx()
        drawArc(
            color = glyphColor,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(size.width * 0.25f, size.height * 0.03f),
            size = Size(size.width * 0.5f, size.height * 0.57f),
            style = Stroke(width = stroke, cap = StrokeCap.Round)
        )
        drawRoundRect(
            color = glyphColor,
            topLeft = Offset(size.width * 0.12f, size.height * 0.48f),
            size = Size(size.width * 0.76f, size.height * 0.48f),
            cornerRadius = CornerRadius(size.width * 0.12f),
            style = Stroke(width = stroke)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationRow(
    conversation: Conversation,
    isPinned: Boolean,
    isMuted: Boolean,
    accessToken: String,
    onTogglePin: () -> Unit,
    onToggleMute: () -> Unit,
    onMarkUnread: () -> Unit,
    onHideConversation: () -> Unit,
    onDeleteConversation: ((Boolean) -> Unit) -> Unit,
    onClick: () -> Unit
) {
    var menuExpanded by remember(conversation.id) { mutableStateOf(false) }
    var confirmDelete by remember(conversation.id) { mutableStateOf(false) }
    var deleteSubmitting by remember(conversation.id) { mutableStateOf(false) }
    val displayPreview = remember(conversation.preview) {
        if (conversation.preview.startsWith("[[media:")) "媒体消息" else conversation.preview
    }

    Surface(
        modifier = Modifier.fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = { menuExpanded = true }),
        shape = RoundedCornerShape(17.dp),
        color = Color(0xFF1E2329),
        border = BorderStroke(1.dp, Color(0xFF2A3139))
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(55.dp).clip(CircleShape)
                    .background(Color(0xFF303943)),
                contentAlignment = Alignment.Center
            ) {
                Avatar(conversation.avatar, 53, avatarColor(conversation.id), imageUrl = conversation.avatarUrl, accessToken = accessToken)
            }
            Spacer(Modifier.width(13.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        conversation.name,
                        color = Ink,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (isPinned) {
                        Spacer(Modifier.width(6.dp))
                        Surface(color = Color(0xFF263A34), shape = RoundedCornerShape(5.dp)) {
                            Text(
                                "置顶",
                                color = Green,
                                fontSize = 9.sp,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    displayPreview,
                    color = Color(0xFF9AA3AC),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.Center) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(conversation.time, color = Color(0xFF818B95), fontSize = 11.sp)
                    if (isMuted) {
                        Spacer(Modifier.width(5.dp))
                        MutedLockGlyph()
                    }
                }
                if (conversation.unread > 0 && !isMuted) {
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier.defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                            .background(Color(0xFFE45B62), CircleShape)
                            .padding(horizontal = 5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (conversation.unread > 99) "99+" else conversation.unread.toString(),
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            Box(Modifier.width(1.dp).height(1.dp)) {
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    modifier = Modifier.width(176.dp)
                ) {
                    DropdownMenuItem(
                        text = { Text("标为未读", color = Color(0xFFE8E8E8), fontSize = 14.sp) },
                        onClick = { menuExpanded = false; onMarkUnread() },
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)
                    )
                    DropdownMenuItem(
                        text = { Text(if (isPinned) "取消置顶" else "置顶聊天", color = Color(0xFFE8E8E8), fontSize = 14.sp) },
                        onClick = { menuExpanded = false; onTogglePin() },
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)
                    )
                    DropdownMenuItem(
                        text = { Text(if (isMuted) "取消消息免打扰" else "消息免打扰", color = Color(0xFFE8E8E8), fontSize = 14.sp) },
                        onClick = { menuExpanded = false; onToggleMute() },
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)
                    )
                    DropdownMenuItem(
                        text = { Text("不显示该聊天", color = Color(0xFFE8E8E8), fontSize = 14.sp) },
                        onClick = { menuExpanded = false; onHideConversation() },
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)
                    )
                    DropdownMenuItem(
                        text = { Text("删除该聊天", color = Color(0xFFE06A68), fontSize = 14.sp) },
                        onClick = { menuExpanded = false; confirmDelete = true },
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)
                    )
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { if (!deleteSubmitting) confirmDelete = false },
            title = { Text(if (conversation.group) "退出群聊？" else "删除该聊天？") },
            text = {
                Text(
                    if (conversation.group) "退出后，这个群聊会从你的聊天列表移除。其他群成员不受影响。"
                    else "这条聊天会从你的账号中移除。对方的聊天记录和好友关系不会被删除。"
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !deleteSubmitting,
                    onClick = {
                        if (!deleteSubmitting) {
                            deleteSubmitting = true
                            onDeleteConversation { succeeded ->
                                deleteSubmitting = false
                                if (succeeded) confirmDelete = false
                            }
                        }
                    }
                ) {
                    Text(if (deleteSubmitting) "删除中…" else if (conversation.group) "确认退出" else "确认删除", color = Color(0xFFD66B63))
                }
            },
            dismissButton = {
                TextButton(enabled = !deleteSubmitting, onClick = { confirmDelete = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun ContactsScreen(
    session: CloudSession,
    showAddFriendRequested: Boolean,
    onAddFriendRequestConsumed: () -> Unit,
    onCreateChat: (CloudFriend) -> Unit,
    onOpenDetail: (String) -> Unit
) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("xia_xiao_ji_local", Context.MODE_PRIVATE) }
    val contactsSnapshotKey = remember(session.userId) { accountStoragePrefix(session.userId) + "_contacts_snapshot" }
    val cachedContacts = remember(session.userId) {
        ContactsSnapshotCache.get(session.userId)
            ?: decodeContactsSnapshot(prefs.getString(contactsSnapshotKey, null))?.also {
                ContactsSnapshotCache.put(session.userId, it.friends, it.requests)
            }
    }
    var friends by remember(session.userId) { mutableStateOf(cachedContacts?.friends.orEmpty()) }
    var requests by remember(session.userId) { mutableStateOf(cachedContacts?.requests.orEmpty()) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<CloudFriend>()) }
    var resultsNextCursor by remember { mutableStateOf<String?>(null) }
    var resultsHasMore by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    LaunchedEffect(showAddFriendRequested) {
        if (showAddFriendRequested) {
            showAdd = true
            onAddFriendRequestConsumed()
        }
    }
    var friendMenuId by remember { mutableStateOf<String?>(null) }
    var profileTarget by remember { mutableStateOf<CloudFriend?>(null) }
    var deleteTarget by remember { mutableStateOf<CloudFriend?>(null) }
    var remarkDraft by remember { mutableStateOf("") }
    var groupNameDraft by remember { mutableStateOf("我的好友") }
    var careDraft by remember { mutableStateOf(false) }
    var blockedDraft by remember { mutableStateOf(false) }
    var friendListQuery by remember { mutableStateOf("") }
    var friendViewMode by remember { mutableStateOf("分组") }
    var expandedFriendGroups by remember { mutableStateOf(setOf("特别关心", "我的好友")) }

    fun searchUsers(loadMore: Boolean) {
        val term = query.trim()
        if (term.length < 2) {
            notice = "请输入至少 2 个字符"
            return
        }
        if (searching) return
        val cursor = if (loadMore) resultsNextCursor else null
        if (loadMore && cursor.isNullOrBlank()) return
        searching = true
        scope.launch {
            try {
                val url = buildString {
                    append("/v1/users/search?q=")
                    append(java.net.URLEncoder.encode(term, "UTF-8"))
                    if (!cursor.isNullOrBlank()) {
                        append("&cursor=")
                        append(java.net.URLEncoder.encode(cursor, "UTF-8"))
                    }
                }
                val data = cloudRequest(url, session.accessToken)
                val arr = data.optJSONArray("users") ?: JSONArray()
                val page = buildList {
                    for (i in 0 until arr.length()) {
                        val u = arr.getJSONObject(i)
                        add(CloudFriend(
                            u.getString("id"),
                            u.optString("identifier"),
                            u.optString("displayName"),
                            avatarUrl = u.optString("avatarUrl").takeIf { it.isNotBlank() && it != "null" }
                        ))
                    }
                }
                results = if (loadMore) (results + page).distinctBy { it.id } else page
                resultsNextCursor = data.optString("nextCursor").takeIf { it.isNotBlank() && it != "null" }
                resultsHasMore = data.optBoolean("hasMore")
                if (!loadMore && results.isEmpty()) notice = "没有找到匹配的夏小集用户"
            } catch (e: Exception) {
                notice = e.message ?: "搜索失败"
            } finally {
                searching = false
            }
        }
    }

    LaunchedEffect(session.userId, friends, requests, contactsSnapshotKey) {
        ContactsSnapshotCache.put(session.userId, friends, requests)
        val snapshot = withContext(Dispatchers.Default) { encodeContactsSnapshot(friends, requests) }
        withContext(Dispatchers.IO) {
            prefs.edit().putString(contactsSnapshotKey, snapshot).apply()
        }
    }

    LaunchedEffect(session.userId, session.accessToken) {
        supervisorScope {
            // Fetch the friend list and pending requests together so a slow requests endpoint
            // cannot hold back the main "我的好友" list.
            val friendsTask = async {
                try {
                    Result.success(cloudRequest("/v1/friends", session.accessToken))
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Result.failure(error)
                }
            }
            val requestsTask = async {
                try {
                    Result.success(cloudRequest("/v1/friends/requests", session.accessToken))
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Result.failure(error)
                }
            }

            val friendsResult = friendsTask.await()
            friendsResult.onSuccess { data ->
                val arr = data.optJSONArray("friends") ?: JSONArray()
                friends = buildList {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { add(parseCloudFriend(it)) }
                    }
                }
                expandedFriendGroups = setOf("特别关心") + friends.map { it.groupName.ifBlank { "我的好友" } }
            }

            val requestsResult = requestsTask.await()
            requestsResult.onSuccess { data ->
                val requestArray = data.optJSONArray("requests") ?: JSONArray()
                requests = buildList {
                    for (i in 0 until requestArray.length()) {
                        val item = requestArray.optJSONObject(i) ?: continue
                        val sender = item.optJSONObject("sender") ?: continue
                        add(CloudFriendRequest(item.optString("id"), parseCloudFriend(sender)))
                    }
                }
            }

            val errors = listOfNotNull(
                friendsResult.exceptionOrNull()?.message,
                requestsResult.exceptionOrNull()?.message
            )
            if (errors.isNotEmpty()) notice = errors.first()
        }
    }
    val visibleFriends = friends.filter { friend ->
        val term = friendListQuery.trim()
        term.isBlank() || friend.displayName.contains(term, ignoreCase = true) ||
            friend.remark.orEmpty().contains(term, ignoreCase = true) ||
            friend.identifier.contains(term, ignoreCase = true)
    }
    val specialCareFriends = visibleFriends.filter { it.specialCare }
    val friendGroups = visibleFriends.filterNot { it.specialCare }
        .groupBy { it.groupName.ifBlank { "我的好友" } }
        .toSortedMap(compareBy<String> { if (it == "我的好友") 0 else 1 }.thenBy { it })

    Column(Modifier.fillMaxSize().background(AppBg)) {
        Row(Modifier.fillMaxWidth().background(Color(0xFF1A2025)).padding(horizontal = 17.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(session.displayName, 36, avatarColor(session.userId), imageUrl = session.avatarUrl, accessToken = session.accessToken)
            Spacer(Modifier.width(11.dp))
            Text("联系人", color = Ink, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Surface(color = PanelRaised, shape = CircleShape, modifier = Modifier.size(40.dp).clickable { showAdd = true }) {
                Box(contentAlignment = Alignment.Center) { Text("＋", color = Green, fontSize = 25.sp, fontWeight = FontWeight.Medium) }
            }
        }
        OutlinedTextField(
            value = friendListQuery,
            onValueChange = { friendListQuery = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).height(48.dp),
            singleLine = true,
            leadingIcon = { Text("⌕", color = Sub, fontSize = 21.sp) },
            placeholder = { Text("搜索好友昵称或夏小集号", color = Sub, fontSize = 13.sp) },
            shape = RoundedCornerShape(13.dp),
            colors = OutlinedTextFieldDefaults.colors(
                unfocusedBorderColor = Color.Transparent, focusedBorderColor = Color.Transparent,
                unfocusedContainerColor = PanelRaised, focusedContainerColor = PanelRaised,
                unfocusedTextColor = Ink, focusedTextColor = Ink, cursorColor = Green
            )
        )
        Column(Modifier.background(Color(0xFF181D22))) {
            ContactShortcut("新的朋友" + if (requests.isNotEmpty()) "（${requests.size}）" else "", "＋") { showAdd = true }
            DividerLine()
            ContactShortcut("我的二维码", "▦") { onOpenDetail("我的二维码") }
            DividerLine()
            ContactShortcut("扫一扫", "⌗") { onOpenDetail("扫一扫") }
        }
        Row(
            Modifier.fillMaxWidth().background(Color(0xFF14191E)).padding(horizontal = 18.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                Modifier.weight(1f).clickable { friendViewMode = "分组" }.padding(vertical = 9.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("好友", color = Green, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(7.dp))
                Box(Modifier.width(34.dp).height(2.dp).background(Green, RoundedCornerShape(2.dp)))
            }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f).background(AppBg), contentPadding = PaddingValues(bottom = 18.dp)) {
            if (requests.isNotEmpty()) {
                item(key = "friend-requests-title") {
                    Text("新的朋友申请", color = Sub, fontSize = 12.sp, modifier = Modifier.padding(start = 18.dp, top = 13.dp, bottom = 4.dp))
                }
                items(requests, key = { "request-${it.id}" }) { request ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(request.sender.displayName, 42, avatarColor(request.sender.id), imageUrl = request.sender.avatarUrl, accessToken = session.accessToken)
                        Spacer(Modifier.width(11.dp))
                        Column(Modifier.weight(1f)) {
                            Text(request.sender.displayName, color = Ink, fontSize = 14.sp)
                            Text(request.sender.identifier, color = Sub, fontSize = 11.sp)
                        }
                        TextButton(onClick = {
                            scope.launch {
                                try {
                                    cloudRequest("/v1/friends/requests/${request.id}/accept", session.accessToken, "POST", JSONObject())
                                    requests = requests.filterNot { it.id == request.id }
                                    val refreshed = cloudRequest("/v1/friends", session.accessToken)
                                    val refreshedArray = refreshed.optJSONArray("friends") ?: JSONArray()
                                    friends = buildList { for (i in 0 until refreshedArray.length()) add(parseCloudFriend(refreshedArray.getJSONObject(i))) }
                                    expandedFriendGroups = expandedFriendGroups + friends.map { it.groupName.ifBlank { "我的好友" } }
                                    notice = "已添加好友"
                                } catch (e: Exception) { notice = e.message ?: "接受申请失败" }
                            }
                        }) { Text("接受", color = Green) }
                    }
                }
                item { DividerLine() }
            }
            if (friendViewMode == "分组") {
                item(key = "special-care-header") {
                    ContactFriendGroupHeader("特别关心", specialCareFriends.size, "特别关心" in expandedFriendGroups, special = true) {
                        expandedFriendGroups = if ("特别关心" in expandedFriendGroups) expandedFriendGroups - "特别关心" else expandedFriendGroups + "特别关心"
                    }
                }
                if ("特别关心" in expandedFriendGroups) {
                    if (specialCareFriends.isEmpty()) {
                        item(key = "special-care-empty") {
                            Text("还没有特别关心的好友，可在好友右侧菜单中设置", color = Sub, fontSize = 11.sp,
                                modifier = Modifier.padding(start = 46.dp, top = 7.dp, bottom = 12.dp))
                        }
                    } else {
                        items(specialCareFriends, key = { "care-${it.id}" }) { friend ->
                            ContactFriendRow(
                                friend, session, { onCreateChat(friend) }, { friendMenuId = if (friendMenuId == friend.id) null else friend.id }, friendMenuId == friend.id,
                                {
                                    friendMenuId = null; profileTarget = friend; remarkDraft = friend.remark.orEmpty()
                                    groupNameDraft = friend.groupName.ifBlank { "我的好友" }; careDraft = friend.specialCare; blockedDraft = friend.blocked
                                },
                                {
                                    friendMenuId = null
                                    scope.launch {
                                        try {
                                            cloudRequest("/v1/friends/${friend.id}/profile", session.accessToken, "PATCH", JSONObject().put("specialCare", false))
                                            friends = friends.map { if (it.id == friend.id) it.copy(specialCare = false) else it }
                                        } catch (e: Exception) { notice = e.message ?: "设置失败" }
                                    }
                                },
                                {
                                    friendMenuId = null
                                    scope.launch {
                                        try {
                                            cloudRequest("/v1/friends/${friend.id}/profile", session.accessToken, "PATCH", JSONObject().put("blocked", !friend.blocked))
                                            friends = friends.map { if (it.id == friend.id) it.copy(blocked = !it.blocked) else it }
                                        } catch (e: Exception) { notice = e.message ?: "设置失败" }
                                    }
                                },
                                { friendMenuId = null; deleteTarget = friend }
                            )
                        }
                    }
                }
                friendGroups.forEach { (groupName, members) ->
                    item(key = "group-header-$groupName") {
                        ContactFriendGroupHeader(groupName, members.size, groupName in expandedFriendGroups) {
                            expandedFriendGroups = if (groupName in expandedFriendGroups) expandedFriendGroups - groupName else expandedFriendGroups + groupName
                        }
                    }
                    if (groupName in expandedFriendGroups) {
                        items(members, key = { "group-$groupName-${it.id}" }) { friend ->
                            ContactFriendRow(
                                friend, session, { onCreateChat(friend) }, { friendMenuId = if (friendMenuId == friend.id) null else friend.id }, friendMenuId == friend.id,
                                {
                                    friendMenuId = null; profileTarget = friend; remarkDraft = friend.remark.orEmpty()
                                    groupNameDraft = friend.groupName.ifBlank { "我的好友" }; careDraft = friend.specialCare; blockedDraft = friend.blocked
                                },
                                {
                                    friendMenuId = null
                                    scope.launch {
                                        try {
                                            cloudRequest("/v1/friends/${friend.id}/profile", session.accessToken, "PATCH", JSONObject().put("specialCare", true))
                                            friends = friends.map { if (it.id == friend.id) it.copy(specialCare = true) else it }
                                        } catch (e: Exception) { notice = e.message ?: "设置失败" }
                                    }
                                },
                                {
                                    friendMenuId = null
                                    scope.launch {
                                        try {
                                            cloudRequest("/v1/friends/${friend.id}/profile", session.accessToken, "PATCH", JSONObject().put("blocked", !friend.blocked))
                                            friends = friends.map { if (it.id == friend.id) it.copy(blocked = !it.blocked) else it }
                                        } catch (e: Exception) { notice = e.message ?: "设置失败" }
                                    }
                                },
                                { friendMenuId = null; deleteTarget = friend }
                            )
                        }
                    }
                }
            } else if (visibleFriends.isNotEmpty()) {
                items(visibleFriends.sortedBy { it.displayName }, key = { "all-${it.id}" }) { friend ->
                    ContactFriendRow(
                        friend, session, { onCreateChat(friend) }, { friendMenuId = if (friendMenuId == friend.id) null else friend.id }, friendMenuId == friend.id,
                        {
                            friendMenuId = null; profileTarget = friend; remarkDraft = friend.remark.orEmpty()
                            groupNameDraft = friend.groupName.ifBlank { "我的好友" }; careDraft = friend.specialCare; blockedDraft = friend.blocked
                        },
                        {
                            friendMenuId = null
                            scope.launch {
                                try {
                                    cloudRequest("/v1/friends/${friend.id}/profile", session.accessToken, "PATCH", JSONObject().put("specialCare", !friend.specialCare))
                                    friends = friends.map { if (it.id == friend.id) it.copy(specialCare = !it.specialCare) else it }
                                } catch (e: Exception) { notice = e.message ?: "设置失败" }
                            }
                        },
                        {
                            friendMenuId = null
                            scope.launch {
                                try {
                                    cloudRequest("/v1/friends/${friend.id}/profile", session.accessToken, "PATCH", JSONObject().put("blocked", !friend.blocked))
                                    friends = friends.map { if (it.id == friend.id) it.copy(blocked = !it.blocked) else it }
                                } catch (e: Exception) { notice = e.message ?: "设置失败" }
                            }
                        },
                        { friendMenuId = null; deleteTarget = friend }
                    )
                }
            } else {
                item(key = "friends-empty") { EmptyMessage(if (friends.isEmpty()) "还没有好友，点击右上角＋添加朋友" else "没有匹配的好友") }
            }
            if (notice.isNotBlank()) item(key = "contacts-notice") {
                Text(notice, color = Color(0xFFD84A43), fontSize = 12.sp, modifier = Modifier.padding(12.dp))
            }
        }
    }
    if (profileTarget != null) {
        AlertDialog(
            onDismissRequest = { profileTarget = null },
            title = { Text("好友资料设置") },
            text = {
                Column {
                    OutlinedTextField(value = remarkDraft, onValueChange = { remarkDraft = it.take(32) }, label = { Text("好友备注") }, singleLine = true)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = groupNameDraft, onValueChange = { groupNameDraft = it.take(32) }, label = { Text("好友分组") }, singleLine = true)
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = careDraft, onCheckedChange = { careDraft = it })
                        Text("特别关心", color = Ink, fontSize = 13.sp)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = blockedDraft, onCheckedChange = { blockedDraft = it })
                        Text("加入黑名单（屏蔽后续互动）", color = Ink, fontSize = 13.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = profileTarget ?: return@TextButton
                    scope.launch {
                        try {
                            val payload = JSONObject()
                                .put("remark", if (remarkDraft.isBlank()) JSONObject.NULL else remarkDraft.trim())
                                .put("groupName", groupNameDraft.trim().ifBlank { "我的好友" })
                                .put("specialCare", careDraft)
                                .put("blocked", blockedDraft)
                            cloudRequest("/v1/friends/${target.id}/profile", session.accessToken, "PATCH", payload)
                            friends = friends.map {
                                if (it.id == target.id) it.copy(
                                    remark = remarkDraft.trim().ifBlank { null },
                                    groupName = groupNameDraft.trim().ifBlank { "我的好友" },
                                    specialCare = careDraft,
                                    blocked = blockedDraft
                                ) else it
                            }
                            expandedFriendGroups = expandedFriendGroups + groupNameDraft.trim().ifBlank { "我的好友" }
                            notice = "好友资料已保存"
                            profileTarget = null
                        } catch (e: Exception) { notice = e.message ?: "保存失败" }
                    }
                }) { Text("保存", color = Green) }
            },
            dismissButton = { TextButton(onClick = { profileTarget = null }) { Text("取消") } }
        )
    }
    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除好友") },
            text = { Text("确定删除「${deleteTarget?.displayName}」吗？删除后需要重新发送好友申请才能添加。") },
            confirmButton = {
                TextButton(onClick = {
                    val target = deleteTarget ?: return@TextButton
                    scope.launch {
                        try {
                            cloudRequest("/v1/friends/${target.id}", session.accessToken, "DELETE")
                            friends = friends.filterNot { it.id == target.id }
                            notice = "好友已删除"
                        } catch (e: Exception) { notice = e.message ?: "删除失败" }
                        deleteTarget = null
                    }
                }) { Text("删除", color = Color(0xFFD84A43)) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("取消") } }
        )
    }
    if (showAdd) AlertDialog(
        onDismissRequest = { showAdd = false; results = emptyList() },
        title = { Text("添加朋友") },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        results = emptyList()
                        resultsNextCursor = null
                        resultsHasMore = false
                    },
                    singleLine = true,
                    label = { Text("搜索昵称或手机号/邮箱") }
                )
                TextButton(enabled = !searching, onClick = { searchUsers(loadMore = false) }) {
                    Text(if (searching) "搜索中…" else "搜索", color = Green)
                }
                results.forEach { friend ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(friend.displayName, color = Ink, fontSize = 14.sp)
                            Text(friend.identifier, color = Sub, fontSize = 11.sp)
                        }
                        TextButton(onClick = {
                            scope.launch {
                                try {
                                    val response = cloudRequest("/v1/friends/requests", session.accessToken, "POST", JSONObject().put("receiverId", friend.id))
                                    if (response.optBoolean("accepted")) {
                                        val refreshed = cloudRequest("/v1/friends", session.accessToken)
                                        val refreshedArray = refreshed.optJSONArray("friends") ?: JSONArray()
                                        friends = buildList {
                                            for (i in 0 until refreshedArray.length()) {
                                                add(parseCloudFriend(refreshedArray.getJSONObject(i)))
                                            }
                                        }
                                        notice = "你们已互相申请，已经成为好友"
                                    } else {
                                        notice = "好友申请已发送"
                                    }
                                    showAdd = false
                                    results = emptyList()
                                    resultsNextCursor = null
                                    resultsHasMore = false
                                    query = ""
                                } catch (e: Exception) { notice = e.message ?: "申请发送失败" }
                            }
                        }) { Text("添加", color = Green) }
                    }
                }
                if (resultsHasMore) {
                    TextButton(
                        enabled = !searching,
                        onClick = { searchUsers(loadMore = true) },
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    ) {
                        Text(if (searching) "正在加载…" else "加载更多用户", color = Green)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showAdd = false }) { Text("完成") } }
    )
}

@Composable
private fun ContactFriendGroupHeader(
    title: String,
    count: Int,
    expanded: Boolean,
    special: Boolean = false,
    onClick: () -> Unit
) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (expanded) "⌄" else "›", color = Sub, fontSize = 19.sp, modifier = Modifier.width(20.dp))
        if (special) {
            Text("★", color = Color(0xFFFFC75A), fontSize = 14.sp)
            Spacer(Modifier.width(6.dp))
        }
        Text(title, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.weight(1f))
        Text("$count", color = Sub, fontSize = 11.sp)
    }
}

@Composable
private fun ContactFriendRow(
    friend: CloudFriend,
    session: CloudSession,
    onOpen: () -> Unit,
    onMenu: () -> Unit,
    menuExpanded: Boolean,
    onEdit: () -> Unit,
    onToggleCare: () -> Unit,
    onToggleBlocked: () -> Unit,
    onDelete: () -> Unit
) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 18.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(friend.displayName, 46, avatarColor(friend.id), imageUrl = friend.avatarUrl, accessToken = session.accessToken)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(friend.remark?.takeIf { it.isNotBlank() } ?: friend.displayName, color = Ink, fontSize = 15.sp,
                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (friend.specialCare) {
                    Spacer(Modifier.width(5.dp))
                    Text("★", color = Color(0xFFFFC75A), fontSize = 12.sp)
                }
                if (friend.blocked) {
                    Spacer(Modifier.width(5.dp))
                    Text("已屏蔽", color = Color(0xFFD84A43), fontSize = 10.sp)
                }
            }
            Text("夏小集号：${friend.identifier}  ·  ${friend.groupName.ifBlank { "我的好友" }}", color = Sub,
                fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box {
            Text("⋯", color = Sub, fontSize = 23.sp, modifier = Modifier.clickable(onClick = onMenu).padding(start = 8.dp, end = 2.dp))
            DropdownMenu(expanded = menuExpanded, onDismissRequest = onMenu) {
                DropdownMenuItem(text = { Text("好友资料与分组") }, onClick = onEdit)
                DropdownMenuItem(text = { Text(if (friend.specialCare) "取消特别关心" else "设为特别关心") }, onClick = onToggleCare)
                DropdownMenuItem(text = { Text(if (friend.blocked) "取消屏蔽" else "加入黑名单") }, onClick = onToggleBlocked)
                DropdownMenuItem(text = { Text("删除好友", color = Color(0xFFD84A43)) }, onClick = onDelete)
            }
        }
    }
    DividerLine()
}

@Composable
private fun ContactFriendRow(
    friend: CloudFriend,
    session: CloudSession,
    onOpen: () -> Unit,
    onMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    menuExpanded: Boolean,
    onEdit: () -> Unit,
    onToggleBlocked: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 18.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(friend.displayName, 46, avatarColor(friend.id), imageUrl = friend.avatarUrl, accessToken = session.accessToken)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(friend.remark?.takeIf { it.isNotBlank() } ?: friend.displayName, color = Ink, fontSize = 15.sp,
                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (friend.blocked) {
                    Spacer(Modifier.width(6.dp))
                    Text("已屏蔽", color = Color(0xFFD84A43), fontSize = 10.sp)
                }
            }
            Text("夏小集号：${friend.identifier}", color = Sub, fontSize = 11.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box {
            Text("⋯", color = Sub, fontSize = 23.sp,
                modifier = Modifier.clickable(onClick = onMenu).padding(start = 8.dp, end = 2.dp))
            DropdownMenu(expanded = menuExpanded, onDismissRequest = onDismissMenu) {
                DropdownMenuItem(text = { Text("好友资料") }, onClick = onEdit)
                DropdownMenuItem(text = { Text(if (friend.blocked) "取消屏蔽" else "加入黑名单") }, onClick = onToggleBlocked)
                DropdownMenuItem(text = { Text("删除好友", color = Color(0xFFD84A43)) }, onClick = onDelete)
            }
        }
    }
    DividerLine()
}

@Composable
private fun ContactShortcut(title: String, symbol: String, onOpen: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(AppBg).clickable { onOpen(title) }.padding(horizontal = 17.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(34.dp).background(PanelRaised, CircleShape), contentAlignment = Alignment.Center) {
            Text(symbol, color = Green, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        }
        Spacer(Modifier.width(13.dp))
        Text(title, color = Ink, fontSize = 15.sp)
        Spacer(Modifier.weight(1f))
        Text("›", color = Color.LightGray, fontSize = 22.sp)
    }
}

@Composable
private fun DiscoverScreen(
    onOpen: (String) -> Unit
) {
    Column(Modifier.fillMaxSize().background(AppBg)) {
        TopBar("探索")
        Column(Modifier.fillMaxWidth().padding(top = 5.dp)) {
            DiscoverEntry("动态", "好友分享的生活瞬间", "◎") { onOpen("动态") }
            DividerLine()
            DiscoverEntry("视频", "记录并分享短视频", "▷") { onOpen("视频") }
            DividerLine()
            DiscoverEntry("小说", "发现精彩故事与连载作品", "▤") { onOpen("小说") }
            DividerLine()
            DiscoverEntry("短剧", "发现有趣的短剧内容", "▤") { onOpen("短剧") }
            DividerLine()
            DiscoverEntry("小游戏", "和好友一起轻松玩", "◇") { onOpen("小游戏") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PresenceStatusSheet(
    currentStatus: String,
    customPresenceText: String,
    presenceSymbol: String,
    onDismiss: () -> Unit,
    onSelect: (String, String, String) -> Unit
) {
    var editingCustom by remember { mutableStateOf(false) }
    var customDraft by remember(customPresenceText) { mutableStateOf(customPresenceText) }
    var selectedSymbol by remember(presenceSymbol) { mutableStateOf(presenceSymbol) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = White,
        contentColor = Ink,
        dragHandle = {
            Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(width = 34.dp, height = 4.dp).background(Color(0xFF56616A), CircleShape))
            }
        }
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text("在线状态", color = Ink, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
            Text("选择你希望好友看到的状态", color = Sub, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
            listOf("在线", "隐身", "忙碌", "离开", "请勿打扰").forEach { item ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable {
                        onSelect(item, customPresenceText, "●")
                    }.padding(horizontal = 4.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("●", color = if (item == "在线") Green else Sub, fontSize = 13.sp)
                    Spacer(Modifier.width(12.dp))
                    Text(item, color = Ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    if (currentStatus == item) Text("✓", color = Green, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                }
                HorizontalDivider(color = Line, thickness = 0.55.dp)
            }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { editingCustom = !editingCustom }.padding(horizontal = 4.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("✎", color = Green, fontSize = 16.sp)
                Spacer(Modifier.width(12.dp))
                Text("自定义状态", color = Ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
                if (currentStatus == "自定义状态") Text("✓", color = Green, fontSize = 18.sp)
            }
            if (editingCustom) {
                Text("状态图标", color = Sub, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp, bottom = 8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    listOf("●", "◉", "◇", "◆", "○").forEach { symbol ->
                        Box(
                            Modifier.size(40.dp).clip(CircleShape)
                                .background(if (selectedSymbol == symbol) Color(0xFF244536) else PanelRaised)
                                .clickable { selectedSymbol = symbol },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(symbol, color = if (selectedSymbol == symbol) Green else Ink, fontSize = 18.sp)
                        }
                    }
                }
                OutlinedTextField(
                    value = customDraft,
                    onValueChange = { customDraft = it.take(20) },
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    singleLine = true,
                    label = { Text("输入简短状态") },
                    placeholder = { Text("例如：正在开会、稍后回复") }
                )
                Button(
                    onClick = {
                        if (customDraft.isNotBlank()) onSelect("自定义状态", customDraft.trim(), selectedSymbol)
                    },
                    enabled = customDraft.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Green, contentColor = Color(0xFF082116))
                ) { Text("保存状态") }
            }
            Spacer(Modifier.height(18.dp))
        }
    }
}

@Composable
private fun MomentsScreen(
    moments: List<Moment>,
    session: CloudSession,
    onMomentsChange: (List<Moment>) -> Unit,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var showPublish by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var commentTarget by remember { mutableStateOf<String?>(null) }
    var commentDraft by remember { mutableStateOf("") }
    var actionError by remember { mutableStateOf("") }
    var actionBusy by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(AppBg)) {
        TopBar("动态", "发表", onRight = { showPublish = true }, showBack = true, onBack = onBack)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 18.dp)) {
            item {
                Box(
                    Modifier.fillMaxWidth().height(164.dp).background(PanelRaised)
                ) {
                    Column(
                        Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = 16.dp),
                        horizontalAlignment = Alignment.End
                    ) {
                        Text(session.displayName, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text("分享生活中的此刻", color = Sub, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                    Box(Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = 55.dp)) {
                        Avatar(session.displayName, 58, avatarColor(session.userId), imageUrl = session.avatarUrl, accessToken = session.accessToken)
                    }
                }
                Text("好友动态", color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 17.dp, vertical = 15.dp))
                if (actionError.isNotBlank()) {
                    Text(actionError, color = Color(0xFFE18A83), fontSize = 11.sp, modifier = Modifier.padding(horizontal = 17.dp, vertical = 4.dp))
                }
            }
            items(moments, key = { it.id }) { moment ->
                MomentCard(
                    moment = moment,
                    accessToken = session.accessToken,
                    onLike = {
                        if (!actionBusy && !moment.id.startsWith("local-")) {
                            actionBusy = true
                            scope.launch {
                                try {
                                    val result = cloudRequest("/v1/moments/${moment.id}/like", session.accessToken, "POST", JSONObject())
                                    onMomentsChange(moments.map { if (it.id == moment.id) it.copy(liked = result.optBoolean("liked"), likes = result.optInt("likeCount")) else it })
                                    actionError = ""
                                } catch (e: Exception) { actionError = e.message ?: "点赞失败" }
                                finally { actionBusy = false }
                            }
                        }
                    },
                    onComment = { commentTarget = moment.id }
                )
                DividerLine()
            }
            if (moments.isEmpty()) {
                item { EmptyMessage("还没有好友动态") }
            }
        }
    }
    if (showPublish) {
        AlertDialog(
            onDismissRequest = { showPublish = false },
            title = { Text("发表动态") },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 110.dp),
                    placeholder = { Text("记录这一刻…") }
                )
            },
            confirmButton = {
                TextButton(enabled = draft.isNotBlank() && !actionBusy, onClick = {
                    val content = draft.trim()
                    actionBusy = true
                    scope.launch {
                        try {
                            val result = cloudRequest("/v1/moments", session.accessToken, "POST", JSONObject().put("content", content))
                            val item = result.getJSONObject("moment")
                            val author = item.optJSONObject("author")
                            val created = Moment(
                                item.optString("id"),
                                author?.optString("displayName") ?: session.displayName,
                                author?.optString("displayName")?.take(1) ?: "我",
                                item.optString("content"),
                                "刚刚",
                                avatarUrl = author?.optString("avatarUrl")?.takeIf { !it.isNullOrBlank() && it != "null" }
                            )
                            onMomentsChange(listOf(created) + moments)
                            actionError = ""
                            showPublish = false
                            draft = ""
                        } catch (e: Exception) { actionError = e.message ?: "发表失败" }
                        finally { actionBusy = false }
                    }
                }) { Text(if (actionBusy) "正在发表…" else "发表", color = Green) }
            },
            dismissButton = { TextButton(onClick = { showPublish = false }) { Text("取消") } }
        )
    }
    val target = moments.firstOrNull { it.id == commentTarget }
    if (target != null) {
        AlertDialog(
            onDismissRequest = { commentTarget = null },
            title = { Text("评论") },
            text = {
                Column {
                    target.comments.forEach { Text(it, fontSize = 13.sp, color = Sub, modifier = Modifier.padding(vertical = 3.dp)) }
                    OutlinedTextField(value = commentDraft, onValueChange = { commentDraft = it }, placeholder = { Text("写下评论…") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(enabled = commentDraft.isNotBlank() && !actionBusy, onClick = {
                    val content = commentDraft.trim()
                    actionBusy = true
                    scope.launch {
                        try {
                            cloudRequest("/v1/moments/${target.id}/comments", session.accessToken, "POST", JSONObject().put("content", content))
                            onMomentsChange(moments.map { if (it.id == target.id) it.copy(comments = it.comments + "${session.displayName}：$content") else it })
                            actionError = ""
                            commentDraft = ""
                            commentTarget = null
                        } catch (e: Exception) { actionError = e.message ?: "评论失败" }
                        finally { actionBusy = false }
                    }
                }) { Text(if (actionBusy) "发送中…" else "发送", color = Green) }
            },
            dismissButton = { TextButton(onClick = { commentTarget = null }) { Text("关闭") } }
        )
    }
}

@Composable
private fun DiscoverEntry(title: String, subtitle: String, symbol: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(AppBg).clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(PanelRaised),
            contentAlignment = Alignment.Center
        ) { Text(symbol, color = Green, fontSize = 21.sp, fontWeight = FontWeight.Normal) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = Sub, fontSize = 11.sp, modifier = Modifier.padding(top = 3.dp))
        }
        Text("›", color = Sub, fontSize = 23.sp)
    }
}

@Composable
private fun MomentCard(moment: Moment, accessToken: String, onLike: () -> Unit, onComment: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(AppBg).padding(horizontal = 17.dp, vertical = 13.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Avatar(moment.avatar, 42, avatarColor(moment.id), imageUrl = moment.avatarUrl, accessToken = accessToken)
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(moment.name, color = Color(0xFF9BB9D8), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(moment.text, color = Ink, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(moment.time, color = Sub, fontSize = 10.sp)
                    Spacer(Modifier.weight(1f))
                    Text(if (moment.liked) "已赞" else "赞", color = if (moment.liked) Green else Sub, fontSize = 12.sp, modifier = Modifier.clickable(onClick = onLike).padding(horizontal = 9.dp, vertical = 5.dp))
                    Text("评论", color = Sub, fontSize = 12.sp, modifier = Modifier.clickable(onClick = onComment).padding(horizontal = 9.dp, vertical = 5.dp))
                }
                if (moment.likes > 0 || moment.comments.isNotEmpty()) {
                    Spacer(Modifier.height(7.dp))
                    Column(Modifier.fillMaxWidth().background(PanelRaised, RoundedCornerShape(7.dp)).padding(9.dp)) {
                        if (moment.likes > 0) Text("♡  ${moment.likes} 人觉得不错", color = Sub, fontSize = 11.sp)
                        moment.comments.forEach { comment -> Text(comment, color = Ink, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)) }
                    }
                }
            }
        }
    }
}

private fun encodeAiHistory(messages: List<ChatMessage>): String {
    val array = JSONArray()
    messages.takeLast(300).forEach { message ->
        array.put(
            JSONObject()
                .put("text", message.text)
                .put("fromMe", message.fromMe)
                .put("time", message.time)
                .put("id", message.id)
                .put("type", message.type)
                .put("attachmentKey", message.attachmentKey)
                .put("deliveryStatus", message.deliveryStatus)
        )
    }
    return array.toString()
}

private fun decodeAiHistory(raw: String?): List<ChatMessage> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        val array = JSONArray(raw)
        buildList {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                add(
                    ChatMessage(
                        text = item.optString("text"),
                        fromMe = item.optBoolean("fromMe"),
                        time = item.optString("time", "之前"),
                        id = item.optString("id").takeIf { it.isNotBlank() && it != "null" },
                        type = item.optString("type", "TEXT"),
                        attachmentKey = item.optString("attachmentKey").takeIf { it.isNotBlank() && it != "null" },
                        deliveryStatus = item.optString("deliveryStatus", "SENT")
                    )
                )
            }
        }
    }.getOrDefault(emptyList())
}

@Composable
private fun AssistantScreen(
    session: CloudSession,
    historyRefreshSignal: Int = 0,
    initialPrompt: String = "",
    onPromptConsumed: () -> Unit = {}
) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val context = LocalContext.current
    val historyPrefs = remember(session.userId) { context.getSharedPreferences("xia_xiao_ji_local", Context.MODE_PRIVATE) }
    val historyKey = "ai_history_" + session.userId
    val draftKey = "ai_draft_" + session.userId
    var draft by remember(session.userId) { mutableStateOf(initialPrompt.ifBlank { historyPrefs.getString(draftKey, "").orEmpty() }) }
    LaunchedEffect(initialPrompt) { if (initialPrompt.isNotBlank()) { draft = initialPrompt; onPromptConsumed() } }
    var sending by remember { mutableStateOf(false) }
    var aiError by remember { mutableStateOf("") }
    var aiMode by remember { mutableStateOf("chat") }
    var videoDuration by remember { mutableStateOf(5) }
    var videoAspectRatio by remember { mutableStateOf("16:9") }
    var imageSize by remember { mutableStateOf("1024x1024") }
    var videoImageUrl by remember { mutableStateOf("") }
    var showVideoConfirm by remember { mutableStateOf(false) }
    var videoServiceEnabled by remember { mutableStateOf(false) }
    LaunchedEffect(session.accessToken) {
        try {
            val capabilities = cloudRequest("/v1/ai/capabilities", session.accessToken).optJSONObject("capabilities")
            videoServiceEnabled = capabilities?.optBoolean("aiVideo") == true
        } catch (_: Exception) { videoServiceEnabled = false }
    }
    val welcomeMessages = remember {
        listOf(
            ChatMessage("你好，我是夏小集 AI 助手。", false, "现在"),
            ChatMessage("可以直接问答、总结、翻译、智能回复，也可以使用 AI 生图和 AI 生视频。", false, "现在")
        )
    }
    var messages by remember(session.userId) {
        val restored = decodeAiHistory(historyPrefs.getString(historyKey, null))
        mutableStateOf(restored.ifEmpty { welcomeMessages })
    }
    suspend fun refreshCloudAiHistory() {
        val current = cloudRequest("/v1/ai/history", session.accessToken)
        if (!current.optBoolean("initialized")) {
            val legacy = decodeAiHistory(historyPrefs.getString(historyKey, null))
                .filterNot { it.text.startsWith("这次没有连接成功：") }
            val payloadMessages = JSONArray()
            legacy.takeLast(300).forEach { message ->
                payloadMessages.put(
                    JSONObject()
                        .put("role", if (message.fromMe) "user" else "assistant")
                        .put("content", message.text)
                        .put("mode", "chat")
                        .put("type", when (message.type) { "IMAGE" -> "IMAGE"; "FILE" -> "FILE"; else -> "TEXT" })
                        .put("attachmentKey", message.attachmentKey)
                )
            }
            cloudRequest(
                "/v1/ai/history/import",
                session.accessToken,
                "POST",
                JSONObject().put("messages", payloadMessages)
            )
        }
        val latest = cloudRequest("/v1/ai/history", session.accessToken)
        val timeline = mutableListOf<Pair<Long, ChatMessage>>()
        fun timestampOf(raw: String): Long =
            listOf(
                "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
                "yyyy-MM-dd'T'HH:mm:ssXXX",
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                "yyyy-MM-dd'T'HH:mm:ss'Z'"
            ).firstNotNullOfOrNull { pattern ->
                runCatching {
                    java.text.SimpleDateFormat(pattern, Locale.US).apply {
                        isLenient = false
                        if (pattern.endsWith("'Z'")) timeZone = java.util.TimeZone.getTimeZone("UTC")
                    }.parse(raw)?.time
                }.getOrNull()
            } ?: 0L
        val array = latest.optJSONArray("messages") ?: JSONArray()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val rawCreatedAt = item.optString("createdAt")
            val timestamp = timestampOf(rawCreatedAt)
            timeline += timestamp to ChatMessage(
                text = item.optString("content"),
                fromMe = item.optString("role") == "user",
                time = if (rawCreatedAt.isBlank()) "现在" else formatConversationTime(rawCreatedAt),
                id = item.optString("id").takeIf { it.isNotBlank() && it != "null" },
                type = item.optString("type", "TEXT"),
                attachmentKey = item.optString("attachmentKey").takeIf { it.isNotBlank() && it != "null" },
                deliveryStatus = "SENT"
            )
        }

        // Video jobs are account-owned PostgreSQL records. Restore them alongside
        // text/image history so another installation can discover generated work.
        var videoHistory = cloudRequest("/v1/ai/videos", session.accessToken)
        var videoJobs = videoHistory.optJSONArray("jobs") ?: JSONArray()
        val activeJob = (0 until videoJobs.length())
            .mapNotNull { videoJobs.optJSONObject(it) }
            .firstOrNull { it.optString("status") == "WAIT" || it.optString("status") == "RUN" }
        if (activeJob != null) {
            // Job detail polling updates cloud status and the saved video object key.
            runCatching {
                cloudRequest("/v1/ai/video/" + activeJob.optString("id"), session.accessToken)
            }
            videoHistory = cloudRequest("/v1/ai/videos", session.accessToken)
            videoJobs = videoHistory.optJSONArray("jobs") ?: JSONArray()
        }
        for (index in 0 until videoJobs.length()) {
            val job = videoJobs.optJSONObject(index) ?: continue
            val jobId = job.optString("id")
            val createdAt = job.optString("createdAt")
            val timestamp = timestampOf(createdAt)
            val time = if (createdAt.isBlank()) "现在" else formatConversationTime(createdAt)
            val status = job.optString("status")
            val key = job.optString("videoObjectKey").takeIf { it.isNotBlank() && it != "null" }
            val seconds = job.optInt("duration")
            val ratio = job.optString("aspectRatio")
            val resultText = when (status) {
                "DONE" -> "视频已生成（" + seconds + "秒 · " + ratio + "），点击播放。"
                "FAIL" -> "视频生成失败：" + job.optString("failureMessage", "请调整提示词后重试")
                "RUN" -> "视频正在生成，请稍候…"
                else -> "视频任务排队中…"
            }
            timeline += timestamp to ChatMessage(
                text = job.optString("prompt"),
                fromMe = true,
                time = time,
                id = "ai-video-prompt-" + jobId,
                type = "TEXT"
            )
            timeline += (timestamp + 1L) to ChatMessage(
                text = resultText,
                fromMe = false,
                time = time,
                id = "ai-video-result-" + jobId,
                type = if (status == "DONE" && key != null) "FILE" else "TEXT",
                attachmentKey = if (status == "DONE") key else null,
                deliveryStatus = "SENT"
            )
        }
        messages = timeline.sortedBy { it.first }.map { it.second }.ifEmpty { welcomeMessages }
    }
    LaunchedEffect(session.accessToken, historyRefreshSignal) {
        try {
            refreshCloudAiHistory()
        } catch (error: Exception) {
            aiError = error.message ?: "AI 历史记录同步失败，已保留本机记录"
        }
    }
    LaunchedEffect(messages, historyKey) {
        val historySnapshot = withContext(kotlinx.coroutines.Dispatchers.Default) { encodeAiHistory(messages) }
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            historyPrefs.edit().putString(historyKey, historySnapshot).apply()
        }
    }
    // Drafts are small; keep their in-memory preference update immediate so fast navigation cannot lose text.
    SideEffect {
        historyPrefs.edit().putString(draftKey, draft).apply()
    }
    Column(Modifier.fillMaxSize()) {
        TopBar("AI 助手", "新对话", onRight = {
            scope.launch {
                try {
                    cloudRequest("/v1/ai/history", session.accessToken, "DELETE")
                    messages = welcomeMessages
                    draft = ""
                    aiError = ""
                    historyPrefs.edit().remove(draftKey).apply()
                } catch (error: Exception) {
                    aiError = error.message ?: "新对话创建失败，请重试"
                }
            }
        })
        Column(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 16.dp)) {
                items(messages) { message ->
                    MessageBubble(
                        message = message,
                        onOpenAttachment = if (message.type == "LOCATION") ({
                        val address = message.text.substringAfter("：", message.text)
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(address)))) }
                    }) else if (!message.attachmentKey.isNullOrBlank()) ({
                            scope.launch {
                                try {
                                    val result = cloudRequest("/v1/media/download-url?key=" + java.net.URLEncoder.encode(message.attachmentKey, "UTF-8"), session.accessToken)
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(result.getString("url"))))
                                } catch (e: Exception) { aiError = e.message ?: "图片打开失败" }
                            }
                        }) else null
                    )
                }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).background(White).padding(horizontal = 10.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("chat" to "问答", "summary" to "总结", "translate" to "翻译", "smart_reply" to "智能回复", "image" to "AI 生图", "video" to "AI 视频").forEach { (mode, label) ->
                    FilterChip(selected = aiMode == mode, onClick = { aiMode = mode }, label = { Text(label, fontSize = 11.sp) })
                }
            }
            if (aiMode == "image") {
                Column(Modifier.fillMaxWidth().background(White).padding(horizontal = 10.dp, vertical = 6.dp)) {
                    Text("图片比例", color = Sub, fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("1024x1024" to "正方形", "1536x1024" to "横版", "1024x1536" to "竖版").forEach { (size, label) ->
                            FilterChip(selected = imageSize == size, onClick = { imageSize = size }, label = { Text(label, fontSize = 11.sp) })
                        }
                    }
                    Text("使用 Agnes Image 2.5 Flash 生成，生成完成后可打开图片。", color = Sub, fontSize = 10.sp)
                }
            }
            if (aiMode == "video") {
                Column(Modifier.fillMaxWidth().background(White).padding(horizontal = 10.dp, vertical = 6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("时长", color = Sub, fontSize = 11.sp)
                        listOf(5, 8, 10, 12).forEach { seconds -> FilterChip(selected = videoDuration == seconds, onClick = { videoDuration = seconds }, label = { Text("${seconds}秒", fontSize = 11.sp) }) }
                        Spacer(Modifier.width(8.dp))
                        Text("比例", color = Sub, fontSize = 11.sp)
                        listOf("16:9", "9:16", "1:1").forEach { ratio -> FilterChip(selected = videoAspectRatio == ratio, onClick = { videoAspectRatio = ratio }, label = { Text(ratio, fontSize = 10.sp) }) }
                    }
                    OutlinedTextField(value = videoImageUrl, onValueChange = { videoImageUrl = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("可选：公开 HTTPS 图片地址，用于图生视频") })
                    Text(if (videoServiceEnabled) "Agnes Video 2.5 Flash · 720P · 文生视频 / 首帧图生视频" else "视频服务暂不可用，请稍后重试或检查模型权限。", color = Sub, fontSize = 10.sp)
                }
            }
            Row(Modifier.fillMaxWidth().background(White).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(if (aiMode == "video") "描述你想生成的视频…" else "问问夏小集 AI…") },
                    maxLines = 4
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    enabled = !sending && (aiMode != "video" || videoServiceEnabled),
                    onClick = {
                        if (draft.isNotBlank() && !sending) {
                            if (aiMode == "video") {
                                showVideoConfirm = true
                            } else {
                            val q = draft.trim()
                            messages = messages + ChatMessage(q, true, "现在")
                            draft = ""
                            sending = true
                            aiError = ""
                            scope.launch {
                                try {
                                    if (aiMode == "image") {
                                        val imageHistory = JSONArray()
                                        messages.takeLast(20).forEach { message ->
                                            imageHistory.put(
                                                JSONObject()
                                                    .put("role", if (message.fromMe) "user" else "assistant")
                                                    .put("content", message.text)
                                            )
                                        }
                                        val imagePayload = JSONObject()
                                            .put("prompt", q)
                                            .put("size", imageSize)
                                            .put("history", imageHistory)
                                        cloudRequest(
                                            "/v1/ai/image",
                                            session.accessToken,
                                            "POST",
                                            imagePayload,
                                            readTimeoutMs = 300000
                                        )
                                        refreshCloudAiHistory()
                                    } else {
                                        val history = JSONArray()
                                        messages.takeLast(20).forEach { message ->
                                            history.put(JSONObject().put("role", if (message.fromMe) "user" else "assistant").put("content", message.text))
                                        }
                                        val payload = JSONObject().put("prompt", q).put("mode", aiMode).put("history", history)
                                        cloudRequest("/v1/ai/chat", session.accessToken, "POST", payload)
                                        refreshCloudAiHistory()
                                    }
                                } catch (e: Exception) {
                                    aiError = e.message ?: "AI 暂时不可用"
                                    messages = messages + ChatMessage("这次没有连接成功：${aiError}", false, "现在")
                                } finally { sending = false }
                            }
                            }
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 15.dp, vertical = 13.dp)
                ) { Text(if (sending) "处理中…" else if (aiMode == "video") "生成视频" else "发送") }
            }
        }
    }
    if (showVideoConfirm) AlertDialog(
        onDismissRequest = { showVideoConfirm = false },
        title = { Text("确认生成 AI 视频") },
        text = { Text("将调用 Agnes Video 2.5 Flash 生成 ${videoDuration} 秒、${videoAspectRatio}、720P 视频。平台促销、账号额度和计费规则可能变化；提交任务可能消耗额度或产生费用，请以 Agnes 控制台显示为准。") },
        confirmButton = {
            TextButton(enabled = !sending, onClick = {
                showVideoConfirm = false
                val prompt = draft.trim()
                draft = ""
                messages = messages + ChatMessage(prompt, true, "现在")
                sending = true
                scope.launch {
                    try {
                        val videoHistory = JSONArray()
                        messages.takeLast(20).forEach { message ->
                            videoHistory.put(
                                JSONObject()
                                    .put("role", if (message.fromMe) "user" else "assistant")
                                    .put("content", message.text)
                            )
                        }
                        val payload = JSONObject()
                            .put("prompt", prompt)
                            .put("duration", videoDuration)
                            .put("aspectRatio", videoAspectRatio)
                            .put("history", videoHistory)
                        if (videoImageUrl.startsWith("https://")) payload.put("imageUrl", videoImageUrl.trim())
                        messages = messages + ChatMessage("正在连接视频生成服务…", false, "现在")
                        val progressIndex = messages.lastIndex
                        val retryDelays = listOf(30_000L, 60_000L, 120_000L)
                        var created: JSONObject? = null
                        for (attempt in 0..retryDelays.size) {
                            try {
                                created = cloudRequest("/v1/ai/video", session.accessToken, "POST", payload).getJSONObject("job")
                                break
                            } catch (e: Exception) {
                                val errorText = e.message ?: "视频生成暂时不可用"
                                val upstreamBusy = errorText.contains("上游 HTTP 503") || errorText.contains("上游 HTTP 502")
                                if (!upstreamBusy || attempt >= retryDelays.size) throw e
                                val waitMs = retryDelays[attempt]
                                val waitSeconds = waitMs / 1000
                                val waiting = ChatMessage("视频服务当前繁忙，${waitSeconds}秒后自动重试（${attempt + 1}/3）…", false, "现在")
                                messages = messages.toMutableList().also { if (progressIndex in it.indices) it[progressIndex] = waiting }
                                delay(waitMs)
                            }
                        }
                        val createdJob = created ?: throw IllegalStateException("视频服务暂时繁忙，请稍后再试。")
                        val jobId = createdJob.getString("id")
                        messages = messages.toMutableList().also { if (progressIndex in it.indices) it[progressIndex] = ChatMessage("视频任务已提交，正在排队生成…", false, "现在") }
                        var finished = false
                        for (attempt in 0 until 180) {
                            delay(5000)
                            val polled = cloudRequest("/v1/ai/video/$jobId", session.accessToken).getJSONObject("job")
                            val status = polled.optString("status")
                            if (status == "DONE") {
                                val key = polled.optString("key")
                                val completed = ChatMessage("视频已生成，点击播放。", false, "现在", null, "FILE", key)
                                messages = messages.toMutableList().also { if (progressIndex in it.indices) it[progressIndex] = completed }
                                finished = true
                                break
                            }
                            if (status == "FAIL") {
                                val failed = ChatMessage("视频生成失败：" + polled.optString("failureMessage", "请调整提示词后重试"), false, "现在")
                                messages = messages.toMutableList().also { if (progressIndex in it.indices) it[progressIndex] = failed }
                                finished = true
                                break
                            }
                            val progress = ChatMessage(if (status == "WAIT") "视频任务排队中…" else "视频正在生成，请稍候…", false, "现在")
                            messages = messages.toMutableList().also { if (progressIndex in it.indices) it[progressIndex] = progress }
                        }
                        if (!finished) messages = messages.toMutableList().also { if (progressIndex in it.indices) it[progressIndex] = ChatMessage("生成任务仍在云端运行，可稍后重新进入查看任务状态。", false, "现在") }
                    } catch (e: Exception) {
                        aiError = e.message ?: "视频生成暂时不可用"
                        messages = messages + ChatMessage("视频任务未能提交：" + aiError, false, "现在")
                    } finally { sending = false }
                }
            }) { Text("确认生成") }
        },
        dismissButton = { TextButton(onClick = { showVideoConfirm = false }) { Text("取消") } }
    )
}

private data class GroupMember(val id: String, val name: String, val role: String)

@Composable
private fun GroupSettingsScreen(
    conversation: Conversation,
    session: CloudSession,
    onBack: () -> Unit,
    onGroupUpdated: (Conversation) -> Unit
) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var title by remember(conversation.id) { mutableStateOf(conversation.name) }
    var announcement by remember { mutableStateOf("") }
    var members by remember { mutableStateOf(emptyList<GroupMember>()) }
    var friends by remember { mutableStateOf(emptyList<CloudFriend>()) }
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    var isAdmin by remember { mutableStateOf(false) }
    var showInvite by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    suspend fun refreshGroup() {
        val data = cloudRequest("/v1/conversations", session.accessToken)
        val array = data.optJSONArray("conversations") ?: JSONArray()
        val item = (0 until array.length()).map { array.getJSONObject(it) }.firstOrNull { it.optString("id") == conversation.id }
            ?: throw IllegalStateException("找不到这个群聊")
        title = item.optString("title").ifBlank { conversation.name }
        announcement = item.optString("announcement").takeUnless { it == "null" }.orEmpty()
        val memberArray = item.optJSONArray("members") ?: JSONArray()
        members = buildList {
            for (i in 0 until memberArray.length()) {
                val member = memberArray.getJSONObject(i)
                val user = member.optJSONObject("user") ?: continue
                add(GroupMember(user.optString("id"), user.optString("displayName"), member.optString("role", "MEMBER")))
            }
        }
        isAdmin = members.any { it.id == session.userId && it.role == "ADMIN" }
        val friendData = cloudRequest("/v1/friends", session.accessToken)
        val friendArray = friendData.optJSONArray("friends") ?: JSONArray()
        friends = buildList {
            for (i in 0 until friendArray.length()) {
                val friend = parseCloudFriend(friendArray.getJSONObject(i))
                if (members.none { it.id == friend.id } && !friend.blocked) add(friend)
            }
        }
    }
    LaunchedEffect(conversation.id, session.accessToken) {
        try { refreshGroup() } catch (e: Exception) { notice = e.message ?: "群资料加载失败" }
    }
    Column(Modifier.fillMaxSize().background(AppBg)) {
        TopBar("群聊设置", "完成", onRight = onBack, showBack = true, onBack = onBack)
        if (notice.isNotBlank()) Text(notice, color = Color(0xFFD84A43), fontSize = 12.sp, modifier = Modifier.padding(12.dp))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Column(Modifier.fillMaxWidth().background(White).padding(16.dp)) {
                    Text("群聊名称", color = Sub, fontSize = 12.sp)
                    OutlinedTextField(value = title, onValueChange = { title = it }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    Spacer(Modifier.height(14.dp))
                    Text("群公告", color = Sub, fontSize = 12.sp)
                    OutlinedTextField(value = announcement, onValueChange = { announcement = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 90.dp), placeholder = { Text("告诉群成员重要事项…") }, maxLines = 5)
                    Spacer(Modifier.height(10.dp))
                    Button(enabled = isAdmin && !busy && title.isNotBlank(), onClick = {
                        busy = true
                        scope.launch {
                            try {
                                cloudRequest("/v1/conversations/${conversation.id}", session.accessToken, "PATCH", JSONObject().put("title", title.trim()).put("announcement", if (announcement.isBlank()) JSONObject.NULL else announcement.trim()))
                                onGroupUpdated(conversation.copy(name = title.trim(), preview = announcement.trim().ifBlank { conversation.preview }))
                                notice = "群资料已保存"
                            } catch (e: Exception) { notice = e.message ?: "保存失败" }
                            finally { busy = false }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "保存中…" else "保存群资料") }
                    if (!isAdmin) Text("只有群管理员可以修改群名称和公告", color = Sub, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                }
            }
            item {
                Row(Modifier.fillMaxWidth().background(White).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("群成员（${members.size}）", color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    if (isAdmin) Text("邀请好友", color = Green, fontSize = 13.sp, modifier = Modifier.clickable { showInvite = true })
                }
            }
            items(members, key = { it.id }) { member ->
                Row(Modifier.fillMaxWidth().background(White).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(member.name, 40, avatarColor(member.id))
                    Spacer(Modifier.width(10.dp))
                    Text(member.name, color = Ink, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    if (member.role == "ADMIN") Text("管理员", color = Green, fontSize = 11.sp)
                    else if (isAdmin) Text("移出", color = Color(0xFFD84A43), fontSize = 12.sp, modifier = Modifier.clickable {
                        scope.launch {
                            try {
                                cloudRequest("/v1/conversations/${conversation.id}/members/${member.id}", session.accessToken, "DELETE")
                                members = members.filterNot { it.id == member.id }
                                notice = "已移出群成员"
                            } catch (e: Exception) { notice = e.message ?: "操作失败" }
                        }
                    })
                }
                DividerLine()
            }
            item {
                Text("退出群聊", color = Color(0xFFD84A43), fontSize = 14.sp, modifier = Modifier.fillMaxWidth().background(White).clickable {
                    scope.launch {
                        try {
                            cloudRequest("/v1/conversations/${conversation.id}/members/${session.userId}", session.accessToken, "DELETE")
                            onBack()
                        } catch (e: Exception) { notice = e.message ?: "退出失败" }
                    }
                }.padding(16.dp))
            }
        }
    }
    if (showInvite) AlertDialog(
        onDismissRequest = { showInvite = false; selectedIds = emptySet() },
        title = { Text("邀请好友入群") },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(friends, key = { it.id }) { friend ->
                    Row(Modifier.fillMaxWidth().clickable { selectedIds = if (friend.id in selectedIds) selectedIds - friend.id else selectedIds + friend.id }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = friend.id in selectedIds, onCheckedChange = { checked -> selectedIds = if (checked) selectedIds + friend.id else selectedIds - friend.id })
                        Text(friend.remark?.takeIf { it.isNotBlank() } ?: friend.displayName, color = Ink, fontSize = 14.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = selectedIds.isNotEmpty() && !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        val ids = JSONArray()
                        selectedIds.forEach { ids.put(it) }
                        cloudRequest("/v1/conversations/${conversation.id}/members", session.accessToken, "POST", JSONObject().put("userIds", ids))
                        refreshGroup()
                        showInvite = false
                        selectedIds = emptySet()
                        notice = "好友已加入群聊"
                    } catch (e: Exception) { notice = e.message ?: "邀请失败" }
                    finally { busy = false }
                }
            }) { Text("邀请", color = Green) }
        },
        dismissButton = { TextButton(onClick = { showInvite = false }) { Text("取消") } }
    )
}
@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ChatScreen(
    conversation: Conversation,
    initial: List<ChatMessage>,
    session: CloudSession,
    realtimeEvents: kotlinx.coroutines.flow.SharedFlow<String>,
    availableConversations: List<Conversation> = emptyList(),
    onAskAI: (String) -> Unit = {},
    onBack: () -> Unit,
    onGroupSettings: () -> Unit,
    onOpenFavorites: () -> Unit,
    onMessagesLoaded: (List<ChatMessage>) -> Unit,
    onSend: (String, List<ChatMessage>) -> Unit,
    onStartCall: (String) -> Unit
) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val context = LocalContext.current
    val appPrefs = remember(session.userId) { context.getSharedPreferences("xia_xiao_ji_local", Context.MODE_PRIVATE) }
    val chatDraftKey = "chat_draft_${session.userId}_${conversation.id}"
    var draft by remember(conversation.id, session.userId) {
        mutableStateOf(appPrefs.getString(chatDraftKey, "").orEmpty())
    }
    // Draft writes are intentionally small and immediate; large history serialization stays off the UI thread.
    SideEffect {
        appPrefs.edit().putString(chatDraftKey, draft).apply()
    }
    var showEmojiPanel by remember(conversation.id) { mutableStateOf(false) }
    var showChatSettingsDialog by remember(conversation.id) { mutableStateOf(false) }
    var showMorePanel by remember(conversation.id) { mutableStateOf(false) }
    var morePanelPage by remember(conversation.id) { mutableIntStateOf(0) }
    var messages by remember(conversation.id) { mutableStateOf(initial) }
    val messageListState = rememberLazyListState()
    var contextMessage by remember(conversation.id) { mutableStateOf<ChatMessage?>(null) }
    var contextRect by remember(conversation.id) { mutableStateOf(Rect.Zero) }
    var contextMoreExpanded by remember(conversation.id) { mutableStateOf(false) }
    var multiSelectMode by remember(conversation.id) { mutableStateOf(false) }
    var selectedMessageIds by remember(conversation.id) { mutableStateOf(emptySet<String>()) }
    var selectableMessageId by remember(conversation.id) { mutableStateOf<String?>(null) }
    var quotedMessage by remember(conversation.id) { mutableStateOf<ChatMessage?>(null) }
    var translatedMessageIds by remember(conversation.id) { mutableStateOf(emptyMap<String, String>()) }
    var voiceTranscripts by remember(conversation.id) { mutableStateOf(emptyMap<String, String>()) }
    var voiceTranscriptionInProgressIds by remember(conversation.id) { mutableStateOf(emptySet<String>()) }
    var voiceTranscriptionErrors by remember(conversation.id) { mutableStateOf(emptyMap<String, String>()) }
    var forwardingMessage by remember(conversation.id) { mutableStateOf<ChatMessage?>(null) }
    var reminderMessage by remember(conversation.id) { mutableStateOf<ChatMessage?>(null) }
    var showLocationDialog by remember(conversation.id) { mutableStateOf(false) }
    var locationDraft by remember(conversation.id) { mutableStateOf("") }
    var showMusicInviteDialog by remember(conversation.id) { mutableStateOf(false) }
    var pendingFileUri by remember(conversation.id) { mutableStateOf<Uri?>(null) }
    var pendingFileName by remember(conversation.id) { mutableStateOf("") }
    var pendingFileMime by remember(conversation.id) { mutableStateOf("") }
    var pendingFileSize by remember(conversation.id) { mutableLongStateOf(0L) }
    var pendingMediaPreviewBitmap by remember(conversation.id) { mutableStateOf<Bitmap?>(null) }
    var musicTitleDraft by remember(conversation.id) { mutableStateOf("") }
    var musicArtistDraft by remember(conversation.id) { mutableStateOf("") }
    var showScreenShareConsent by remember(conversation.id) { mutableStateOf(false) }
    var showCameraActionDialog by remember(conversation.id) { mutableStateOf(false) }
    var showCapturePreview by remember(conversation.id) { mutableStateOf(false) }
    var capturedPhoto by remember(conversation.id) { mutableStateOf<Bitmap?>(null) }
    var chatRootSize by remember { mutableStateOf(IntSize.Zero) }
    var chatRootOriginInRoot by remember { mutableStateOf(IntOffset.Zero) }
    var voiceSpeed by remember(conversation.id) { mutableFloatStateOf(1f) }
    var speakerMode by remember(conversation.id) { mutableStateOf(false) }
    val clipboardManager = LocalClipboardManager.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    var chatBackgroundUri by remember(conversation.id, session.userId) {
        mutableStateOf(appPrefs.getString("chat_background_${session.userId}_${conversation.id}", null))
    }
    var chatBackgroundBitmap by remember(conversation.id) { mutableStateOf<Bitmap?>(null) }
    var chatError by remember { mutableStateOf("") }
    val cameraCaptureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) {
            capturedPhoto = bitmap
            showCapturePreview = true
            chatError = ""
        } else chatError = "已取消拍摄"
    }
    val videoCaptureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == android.app.Activity.RESULT_OK && uri != null) {
            pendingFileUri = uri
            pendingFileName = "video_" + System.currentTimeMillis() + ".mp4"
            pendingFileMime = context.contentResolver.getType(uri) ?: "video/mp4"
            pendingFileSize = runCatching {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    val index = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                    if (cursor.moveToFirst() && index >= 0 && !cursor.isNull(index)) cursor.getLong(index) else 0L
                } ?: 0L
            }.getOrDefault(0L)
        } else chatError = "已取消录像"
    }
    val screenCaptureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            chatError = "已获得系统录屏授权，但当前通话媒体轨道尚未接入屏幕采集；没有开始向对方共享。"
        } else chatError = "已取消屏幕共享授权"
    }
    val locationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        val allowed = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true || grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (allowed) {
            runCatching {
                val manager = context.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
                val locations = listOf(android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER)
                    .mapNotNull { provider ->
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        ) manager.getLastKnownLocation(provider) else null
                    }
                val location = locations.maxByOrNull { it.time }
                if (location == null) chatError = "系统暂无可用的最近定位，请打开定位服务或使用地图搜索"
                else locationDraft = "当前位置（%.6f, %.6f）".format(location.latitude, location.longitude)
            }.onFailure { chatError = it.message ?: "读取当前位置失败" }
        } else chatError = "未获得定位权限；你仍可手动填写地址或使用地图搜索"
    }
    val backgroundPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            chatBackgroundUri = uri.toString()
            appPrefs.edit().putString("chat_background_${session.userId}_${conversation.id}", uri.toString()).apply()
        }
    }
    LaunchedEffect(chatBackgroundUri) {
        chatBackgroundBitmap = withContext(Dispatchers.IO) {
            runCatching {
                val uri = chatBackgroundUri?.let(Uri::parse) ?: return@runCatching null
                context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) }
            }.getOrNull()
        }
    }
    BackHandler(enabled = contextMessage != null || multiSelectMode || showEmojiPanel || showMorePanel || showChatSettingsDialog) {
        when {
            contextMessage != null -> { contextMessage = null; contextMoreExpanded = false }
            multiSelectMode -> { multiSelectMode = false; selectedMessageIds = emptySet() }
            showChatSettingsDialog -> showChatSettingsDialog = false
            showEmojiPanel -> showEmojiPanel = false
            showMorePanel -> showMorePanel = false
        }
    }
    var sending by remember { mutableStateOf(false) }
    var uploading by remember { mutableStateOf(false) }
    var uploadStatus by remember(conversation.id) { mutableStateOf("") }
    var isRecording by remember { mutableStateOf(false) }
    var voiceMode by remember { mutableStateOf(false) }
    var recordingStartedAt by remember { mutableLongStateOf(0L) }
    var voiceTouchStartY by remember { mutableFloatStateOf(0f) }
    var voiceTouchStartX by remember { mutableFloatStateOf(0f) }
    var voiceGestureMode by remember { mutableStateOf("SEND") }
    var recordingElapsedSeconds by remember { mutableIntStateOf(0) }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordingFile by remember { mutableStateOf<java.io.File?>(null) }
    var activeVoicePlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var activeVoiceMessageId by remember(conversation.id) { mutableStateOf<String?>(null) }
    var showAsrModelDialog by remember { mutableStateOf(false) }
    var showTranscriptDialog by remember { mutableStateOf(false) }
    var transcriptText by remember { mutableStateOf("") }
    var transcribing by remember { mutableStateOf(false) }
    val pendingAsrKey = "pending_voice_text_${session.userId}_${conversation.id}"
    val pendingVoiceKey = "pending_voice_transcript_${session.userId}_${conversation.id}"
    var pendingVoiceMessage by remember(conversation.id, session.userId) {
        val raw = appPrefs.getString(pendingVoiceKey, null)
        val restored = runCatching {
            raw?.let { value ->
                val item = JSONObject(value)
                ChatMessage(
                    text = item.optString("text"),
                    fromMe = item.optBoolean("fromMe", true),
                    time = item.optString("time", "之前"),
                    id = item.optString("id").takeIf { it.isNotBlank() && it != "null" },
                    type = "VOICE",
                    attachmentKey = item.optString("attachmentKey").takeIf { it.isNotBlank() }
                )
            }
        }.getOrNull()
        mutableStateOf(restored)
    }
    var pendingInputAsrStart by remember { mutableStateOf(false) }
    var inputAsrRecording by remember { mutableStateOf(false) }
    var inputAsrRecorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var inputAsrFile by remember { mutableStateOf<java.io.File?>(null) }
    var pendingInputAsrFile by remember(conversation.id, session.userId) {
        val savedPath = appPrefs.getString(pendingAsrKey, null)
        mutableStateOf(savedPath?.let { java.io.File(it) }?.takeIf { it.isFile })
    }
    val asrDownloadStatus by OfflineAsrDownloadManager.status.collectAsState()
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val voicePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        chatError = if (granted) "麦克风权限已开启，请再次点击转文字或按住集声" else "需要麦克风权限才能发送语音"
    }

    fun startInputAsrRecording() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            chatError = "请允许麦克风权限，然后再次点击转文字"
            voicePermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        try {
            val file = java.io.File(context.cacheDir, "input_asr_${System.currentTimeMillis()}.m4a")
            val active = MediaRecorder()
            active.setAudioSource(MediaRecorder.AudioSource.MIC)
            active.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            active.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            active.setAudioSamplingRate(16000)
            active.setAudioEncodingBitRate(64000)
            active.setMaxDuration(60000)
            active.setOutputFile(file.absolutePath)
            active.prepare()
            active.start()
            inputAsrRecorder = active
            inputAsrFile = file
            inputAsrRecording = true
            chatError = "正在录音，再次点击结束；识别结果只填入输入框，不会自动发送"
        } catch (e: Exception) {
            try { inputAsrRecorder?.release() } catch (_: Exception) {}
            inputAsrRecorder = null
            inputAsrRecording = false
            chatError = e.message ?: "无法开始语音识别录音"
        }
    }

    suspend fun transcribeLocalFile(file: java.io.File, appendToDraft: Boolean, targetMessage: ChatMessage? = null) {
        transcribing = true
        chatError = "正在本机离线识别语音…"
        try {
            val recognized = withContext(Dispatchers.IO) { OfflineAsr.transcribe(context, file) }
            if (recognized.isBlank()) {
                val targetId = targetMessage?.let { it.id ?: "local-${it.hashCode()}" }
                if (targetId != null) voiceTranscriptionErrors = voiceTranscriptionErrors + (targetId to "没有识别到清晰语音，请重试")
                chatError = "没有识别到清晰语音，请重试"
            } else if (appendToDraft) {
                draft = if (draft.isBlank()) recognized else draft + recognized
                chatError = "语音已在本机转换为文字，可检查后发送"
            } else if (targetMessage != null) {
                val targetId = targetMessage.id ?: "local-${targetMessage.hashCode()}"
                voiceTranscripts = voiceTranscripts + (targetId to recognized)
                voiceTranscriptionErrors = voiceTranscriptionErrors - targetId
                chatError = "语音转文字完成"
            } else {
                transcriptText = recognized
                showTranscriptDialog = true
                chatError = ""
            }
        } catch (e: Exception) {
            val detail = e.message ?: "离线语音识别失败"
            if (targetMessage != null) {
                val targetId = targetMessage.id ?: "local-${targetMessage.hashCode()}"
                voiceTranscriptionErrors = voiceTranscriptionErrors + (targetId to detail)
            }
            chatError = detail
        } finally {
            transcribing = false
            file.delete()
            appPrefs.edit().remove(pendingAsrKey).apply()
            if (pendingInputAsrFile?.absolutePath == file.absolutePath) pendingInputAsrFile = null
        }
    }

    fun stopInputAsrRecording() {
        if (!inputAsrRecording) return
        try { inputAsrRecorder?.stop() } catch (_: Exception) {}
        try { inputAsrRecorder?.release() } catch (_: Exception) {}
        inputAsrRecorder = null
        inputAsrRecording = false
        val file = inputAsrFile
        inputAsrFile = null
        if (file == null || !file.exists() || file.length() < 500) {
            file?.delete()
            chatError = "录音太短，请重新说一遍"
            return
        }
        scope.launch { transcribeLocalFile(file, appendToDraft = true) }
    }

    fun transcribeVoiceMessage(message: ChatMessage) {
        val key = message.attachmentKey
        val targetId = message.id ?: "local-${message.hashCode()}"
        if (key.isNullOrBlank()) {
            voiceTranscriptionErrors = voiceTranscriptionErrors + (targetId to "找不到这条语音的文件")
            chatError = "找不到这条语音的文件"
            return
        }
        voiceTranscriptionInProgressIds = voiceTranscriptionInProgressIds + targetId
        voiceTranscriptionErrors = voiceTranscriptionErrors - targetId
        scope.launch {
            transcribing = true
            chatError = "正在读取语音文件…"
            var localFile: java.io.File? = null
            try {
                val downloadedVoiceFile = withContext(Dispatchers.IO) {
                    val encodedKey = java.net.URLEncoder.encode(key, "UTF-8")
                    val connection = (java.net.URL(API_BASE_URL + "/v1/media/download?key=" + encodedKey).openConnection() as java.net.HttpURLConnection)
                    try {
                        connection.requestMethod = "GET"
                        connection.connectTimeout = 20000
                        connection.readTimeout = 90000
                        connection.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
                        connection.setRequestProperty("Accept", "audio/mp4, application/octet-stream")
                        val code = connection.responseCode
                        if (code !in 200..299) throw IllegalStateException("语音文件下载失败（HTTP $code）")
                        val file = java.io.File(context.cacheDir, "voice_asr_${message.id ?: System.currentTimeMillis()}.m4a")
                        connection.inputStream.use { input -> file.outputStream().use { output -> input.copyTo(output) } }
                        if (!file.exists() || file.length() < 500) {
                            file.delete()
                            throw IllegalStateException("语音文件为空或已损坏")
                        }
                        file
                    } finally { connection.disconnect() }
                }
                localFile = downloadedVoiceFile
                transcribeLocalFile(downloadedVoiceFile, appendToDraft = false, targetMessage = message)
                if (!voiceTranscripts[targetId].isNullOrBlank()) {
                    appPrefs.edit().remove(pendingVoiceKey).apply()
                    pendingVoiceMessage = null
                }
                localFile = null
            } catch (e: Exception) {
                val detail = e.message ?: "语音转文字失败"
                voiceTranscriptionErrors = voiceTranscriptionErrors + (targetId to detail)
                chatError = detail
            } finally {
                localFile?.delete()
                voiceTranscriptionInProgressIds = voiceTranscriptionInProgressIds - targetId
                transcribing = false
            }
        }
    }
    fun startVoiceRecording() {
        try {
            val file = java.io.File(context.cacheDir, "voice_${System.currentTimeMillis()}.m4a")
            val activeRecorder = MediaRecorder()
            activeRecorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            activeRecorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            activeRecorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            activeRecorder.setAudioSamplingRate(16000)
            activeRecorder.setAudioEncodingBitRate(64000)
            activeRecorder.setMaxDuration(60000)
            activeRecorder.setOutputFile(file.absolutePath)
            activeRecorder.prepare()
            activeRecorder.start()
            recorder = activeRecorder
            recordingFile = file
            recordingStartedAt = System.currentTimeMillis()
            isRecording = true
            chatError = "正在录音，松开发送，上滑取消"
        } catch (e: Exception) {
            try { recorder?.release() } catch (_: Exception) { }
            recorder = null
            isRecording = false
            chatError = e.message ?: "无法开始录音"
        }
    }
    val speechInput = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
            if (spoken.isNotBlank()) draft = if (draft.isBlank()) spoken else draft + spoken
        }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val cursor = context.contentResolver.query(uri, null, null, null, null)
            var displayName = uri.lastPathSegment?.substringAfterLast("/") ?: "文件"
            var byteCount = 0L
            cursor?.use {
                val nameIndex = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                val sizeIndex = it.getColumnIndex(android.provider.OpenableColumns.SIZE)
                if (it.moveToFirst()) {
                    if (nameIndex >= 0) displayName = it.getString(nameIndex) ?: displayName
                    if (sizeIndex >= 0 && !it.isNull(sizeIndex)) byteCount = it.getLong(sizeIndex)
                }
            }
            pendingFileUri = uri
            pendingFileName = displayName.take(120)
            pendingFileMime = context.contentResolver.getType(uri) ?: "application/octet-stream"
            pendingFileSize = byteCount
            chatError = ""
        }
    }
    // Native Android Photo Picker: choose images and videos from the same gallery screen.
    val galleryPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null && !uploading) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val cursor = context.contentResolver.query(uri, null, null, null, null)
            var displayName = uri.lastPathSegment?.substringAfterLast("/") ?: "媒体文件"
            var byteCount = 0L
            cursor?.use {
                val nameIndex = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                val sizeIndex = it.getColumnIndex(android.provider.OpenableColumns.SIZE)
                if (it.moveToFirst()) {
                    if (nameIndex >= 0) displayName = it.getString(nameIndex) ?: displayName
                    if (sizeIndex >= 0 && !it.isNull(sizeIndex)) byteCount = it.getLong(sizeIndex)
                }
            }
            pendingFileUri = uri
            pendingFileName = displayName.take(120)
            pendingFileMime = context.contentResolver.getType(uri) ?: "application/octet-stream"
            pendingFileSize = byteCount
            chatError = ""
        }
    }
    LaunchedEffect(pendingFileUri, pendingFileMime) {
        val uri = pendingFileUri
        pendingMediaPreviewBitmap = if (uri == null) null else withContext(Dispatchers.IO) {
            runCatching {
                when {
                    pendingFileMime.startsWith("image/") -> context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) }
                    pendingFileMime.startsWith("video/") -> {
                        val retriever = android.media.MediaMetadataRetriever()
                        try { retriever.setDataSource(context, uri); retriever.getFrameAtTime(0) } finally { retriever.release() }
                    }
                    else -> null
                }
            }.getOrNull()
        }
    }
    fun finishVoiceRecording(cancel: Boolean = false, convertToText: Boolean = false) {
        if (!isRecording) return
        val duration = ((System.currentTimeMillis() - recordingStartedAt) / 1000L).toInt().coerceAtLeast(1)
        val file = recordingFile
        try { recorder?.stop() } catch (_: Exception) { }
        try { recorder?.release() } catch (_: Exception) { }
        recorder = null
        isRecording = false
        recordingFile = null
        chatError = ""
        if (cancel) {
            file?.delete()
            chatError = "已取消语音"
            return
        }
        if (file == null || !file.exists() || file.length() < 500) {
            file?.delete()
            chatError = "录音太短，请重新录制"
            return
        }
        if (convertToText) {
            if (OfflineAsr.isModelReady(context)) {
                scope.launch { transcribeLocalFile(file, appendToDraft = true) }
            } else {
                pendingInputAsrFile = file
                appPrefs.edit()
                    .putString(pendingAsrKey, file.absolutePath)
                    .remove(pendingVoiceKey)
                    .apply()
                pendingVoiceMessage = null
                pendingInputAsrStart = false
                showAsrModelDialog = true
            }
            return
        }
        scope.launch {
            uploading = true
            var pendingLocalId: String? = null
            var pendingLabel = ""
            try {
                val bytes = withContext(Dispatchers.IO) { file.readBytes() }
                val fileName = "voice_${duration}s.m4a"
                val key = uploadBytesToStorage(
                    session = session,
                    fileName = fileName,
                    contentType = "audio/mp4",
                    bytes = bytes,
                    label = "语音",
                    onStatus = { status -> chatError = status }
                )
                val stored = "[[media:$key|$fileName]]"
                val label = "语音消息 · ${duration}″"
                pendingLabel = label
                val localId = "local-voice-" + java.util.UUID.randomUUID().toString()
                pendingLocalId = localId
                val optimistic = messages + ChatMessage(label, true, "刚刚", localId, "VOICE", key, "SENDING")
                messages = optimistic
                onSend(label, optimistic)
                val response = cloudRequest("/v1/conversations/${conversation.id}/messages", session.accessToken, "POST", JSONObject().put("content", stored).put("type", "VOICE"))
                val sent = response.optJSONObject("message")
                val serverId = sent?.optString("id")?.takeIf { it.isNotBlank() && it != "null" }
                    ?: throw IllegalStateException("服务器未返回语音消息编号")
                val confirmed = messages.map { current ->
                    if (current.id == localId) current.copy(id = serverId, deliveryStatus = "SENT", readRecipientCount = sent.optInt("readRecipientCount"))
                    else current
                }
                messages = mergeChatMessages(confirmed, emptyList())
                onSend(label, messages)
                chatError = ""
            } catch (e: Exception) {
                val failedId = pendingLocalId
                if (failedId != null) {
                    val failed = messages.map { item ->
                        if (item.id == failedId) item.copy(deliveryStatus = "FAILED") else item
                    }
                    messages = failed
                    onSend(pendingLabel, failed)
                }
                chatError = e.message ?: "语音发送失败"
            } finally {
                uploading = false
                file.delete()
            }
        }
    }
    // Release media resources when leaving this conversation.
    DisposableEffect(conversation.id) {
        onDispose {
            try { recorder?.stop() } catch (_: Exception) { }
            try { recorder?.release() } catch (_: Exception) { }
            recordingFile?.delete()
            try { activeVoicePlayer?.release() } catch (_: Exception) { }
            activeVoicePlayer = null
            try { inputAsrRecorder?.stop() } catch (_: Exception) { }
            try { inputAsrRecorder?.release() } catch (_: Exception) { }
            inputAsrFile?.delete()
        }
    }
    // One app-level WebSocket feeds this screen; reconnect events trigger a durable history catch-up.
    LaunchedEffect(realtimeEvents, conversation.id, session.accessToken) {
        realtimeEvents.collect { realtimeEvent ->
        if (realtimeEvent.isBlank()) return@collect
        try {
            val event = JSONObject(realtimeEvent)
            val eventType = event.optString("type")
            if (eventType == "connection.ready") {
                val refreshed = cloudRequest("/v1/conversations/${conversation.id}/messages", session.accessToken)
                val arr = refreshed.optJSONArray("messages") ?: JSONArray()
                val serverMessages = buildList {
                    for (i in 0 until arr.length()) {
                        val item = arr.getJSONObject(i)
                        val parsed = parseMessageContent(item.optString("content"), item.optString("type"))
                        add(ChatMessage(parsed.first, item.optJSONObject("sender")?.optString("id") == session.userId, item.optString("createdAt").take(16).replace("T", " "), item.optString("id"), inferChatMessageType(item.optString("content"), item.optString("type", "TEXT")), parsed.second, readByCount = item.optInt("readByCount"), readRecipientCount = item.optInt("readRecipientCount")))
                    }
                }
                val pendingLocal = messages.filter { it.id?.startsWith("local-") == true || it.deliveryStatus == "FAILED" }
                val reconciled = mergeChatMessages(messages, serverMessages)
                messages = mergeChatMessages(reconciled, pendingLocal)
                onMessagesLoaded(messages)
                cloudRequest("/v1/conversations/${conversation.id}/read", session.accessToken, "POST", JSONObject())
                return@collect
            }
            if (eventType == "message.hidden") {
                val hidden = event.optJSONArray("messageIds") ?: JSONArray()
                val hiddenIds = (0 until hidden.length()).mapNotNull { index ->
                    hidden.optString(index).takeIf { it.isNotBlank() }
                }.toSet()
                if (hiddenIds.isNotEmpty()) {
                    messages = messages.filterNot { it.id in hiddenIds }
                    onMessagesLoaded(messages)
                }
                return@collect
            }
            if (eventType == "conversation.read") {
                if (event.optString("conversationId") != conversation.id || event.optString("userId") == session.userId) return@collect
                // A direct-chat read advances all earlier messages at once.
                // Avoid downloading the entire chat history for a receipt update.
                if (!conversation.group) {
                    // Message.time is currently displayed/stored to minute precision.
                    // Use a strict boundary so a message sent later in the same minute
                    // is never incorrectly marked as read.
                    val readBoundary = event.optString("readAt").take(16).replace("T", " ")
                    if (readBoundary.isNotBlank()) {
                        messages = messages.map { message ->
                            if (message.fromMe &&
                                message.readRecipientCount > 0 &&
                                message.time.length >= 16 &&
                                message.time.take(16) < readBoundary
                            ) message.copy(readByCount = message.readRecipientCount) else message
                        }
                        onMessagesLoaded(messages)
                    }
                } else {
                    // Group read counts depend on each member's server-side receipt.
                    // Keep the authoritative refresh for groups; only direct chats can
                    // be updated locally without losing per-member receipt accuracy.
                    val refreshed = cloudRequest("/v1/conversations/${conversation.id}/messages", session.accessToken)
                    val arr = refreshed.optJSONArray("messages") ?: JSONArray()
                    val loaded = buildList {
                        for (itemIndex in 0 until arr.length()) {
                            val item = arr.getJSONObject(itemIndex)
                            val parsed = parseMessageContent(item.optString("content"), item.optString("type"))
                            add(ChatMessage(
                                parsed.first,
                                item.optJSONObject("sender")?.optString("id") == session.userId,
                                item.optString("createdAt").take(16).replace("T", " "),
                                item.optString("id"),
                                item.optString("type", "TEXT"),
                                parsed.second,
                                readByCount = item.optInt("readByCount"),
                                readRecipientCount = item.optInt("readRecipientCount")
                            ))
                        }
                    }
                    messages = mergeChatMessages(emptyList(), loaded)
                    onMessagesLoaded(messages)
                }
                return@collect
            }
            val item = event.optJSONObject("message") ?: return@collect
            if (item.optString("conversationId") != conversation.id) return@collect
            if (eventType == "message.recalled") {
                val recalledId = item.optString("id")
                messages = messages.map { if (it.id == recalledId) it.copy(text = item.optString("content")) else it }
                onMessagesLoaded(messages)
                return@collect
            }
            if (eventType != "message.created") return@collect
            val parsed = parseMessageContent(item.optString("content"), item.optString("type"))
            val incoming = ChatMessage(parsed.first, item.optString("senderId") == session.userId, item.optString("createdAt").take(16).replace("T", " "), item.optString("id"), inferChatMessageType(item.optString("content"), item.optString("type", "TEXT")), parsed.second)
            messages = mergeChatMessages(messages, listOf(incoming))
            onMessagesLoaded(messages)
            if (!incoming.fromMe) cloudRequest("/v1/conversations/${conversation.id}/read", session.accessToken, "POST", JSONObject())
        } catch (_: Exception) {
            chatError = "实时消息同步暂不可用，正在等待自动补齐"
        }
        }
    }
    LaunchedEffect(conversation.id, session.accessToken) {
        try {
            val data = cloudRequest("/v1/conversations/${conversation.id}/messages", session.accessToken)
            val arr = data.optJSONArray("messages") ?: JSONArray()
            val loaded = buildList {
                for (i in 0 until arr.length()) {
                    val m = arr.getJSONObject(i)
                    val parsedMessage = parseMessageContent(m.optString("content"), m.optString("type"))
                    add(ChatMessage(parsedMessage.first, m.optJSONObject("sender")?.optString("id") == session.userId, m.optString("createdAt").take(16).replace("T", " "), m.optString("id"), inferChatMessageType(m.optString("content"), m.optString("type", "TEXT")), parsedMessage.second, readByCount = m.optInt("readByCount"), readRecipientCount = m.optInt("readRecipientCount")))
                }
            }
            val pendingLocal = messages.filter { it.id?.startsWith("local-") == true || it.deliveryStatus == "FAILED" }
            val reconciled = mergeChatMessages(messages, loaded)
            val restored = mergeChatMessages(reconciled, pendingLocal)
            messages = restored
            onMessagesLoaded(restored)
            cloudRequest("/v1/conversations/${conversation.id}/read", session.accessToken, "POST", JSONObject())
        } catch (e: Exception) { chatError = e.message ?: "消息加载失败" }
    }
    LaunchedEffect(context) {
        OfflineAsrDownloadManager.refresh(context)
    }
    LaunchedEffect(asrDownloadStatus.isReady, pendingInputAsrFile?.absolutePath, pendingInputAsrStart, pendingVoiceMessage?.attachmentKey) {
        if (asrDownloadStatus.isReady) {
            val pendingMessage = pendingVoiceMessage
            val pendingFile = pendingInputAsrFile
            when {
                pendingMessage != null -> {
                    pendingVoiceMessage = null
                    transcribeVoiceMessage(pendingMessage)
                }
                pendingFile != null && pendingFile.isFile -> {
                    pendingInputAsrFile = null
                    appPrefs.edit().remove(pendingAsrKey).apply()
                    transcribeLocalFile(pendingFile, appendToDraft = true)
                }
                pendingInputAsrStart -> {
                    pendingInputAsrStart = false
                    startInputAsrRecording()
                }
            }
        }
    }
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            messageListState.animateScrollToItem(messages.lastIndex)
        }
    }
    LaunchedEffect(isRecording, recordingStartedAt) {
        if (isRecording) {
            while (isRecording) {
                recordingElapsedSeconds = ((System.currentTimeMillis() - recordingStartedAt) / 1000L).toInt().coerceAtLeast(0)
                delay(200)
            }
        } else {
            recordingElapsedSeconds = 0
            voiceGestureMode = "SEND"
        }
    }
    fun messageStableId(message: ChatMessage): String = message.id ?: "local-${message.hashCode()}"
    suspend fun hideMessagesForMe(targets: List<ChatMessage>) {
        if (targets.isEmpty()) return
        val messageIds = targets.mapNotNull { message ->
            message.id?.takeIf { it.isNotBlank() && !it.startsWith("local-") }
        }.distinct()
        if (messageIds.size != targets.size) {
            throw IllegalStateException("所选消息中有内容尚未同步完成，请稍后再删除")
        }
        cloudRequest(
            "/v1/messages/hide",
            session.accessToken,
            "POST",
            JSONObject().put("messageIds", JSONArray(messageIds))
        )
        val hiddenKeys = targets.map(::messageStableId).toSet()
        val remaining = messages.filterNot { messageStableId(it) in hiddenKeys }
        messages = remaining
        onMessagesLoaded(remaining)
    }
    fun closeMessageMenu() {
        contextMessage = null
        contextMoreExpanded = false
    }
    fun captureChatScreenshot() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            chatError = "此 Android 版本暂不支持应用内保存截图"
            return
        }
        val bitmap = try {
            val activity = context as? ComponentActivity
            val view = activity?.window?.decorView ?: throw IllegalStateException("无法访问聊天画面")
            Bitmap.createBitmap(
                view.width.coerceAtLeast(1),
                view.height.coerceAtLeast(1),
                Bitmap.Config.ARGB_8888
            ).also { view.draw(android.graphics.Canvas(it)) }
        } catch (e: Exception) {
            chatError = e.message ?: "截图生成失败"
            return
        }
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "xiaxiaoji_chat_" + System.currentTimeMillis() + ".png")
                        put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/XiaXiaoJi")
                    }
                    val uri = context.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: throw IllegalStateException("无法创建截图文件")
                    try {
                        context.contentResolver.openOutputStream(uri)?.use { output ->
                            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                                throw IllegalStateException("截图保存失败")
                            }
                        } ?: throw IllegalStateException("无法写入截图")
                    } catch (error: Exception) {
                        context.contentResolver.delete(uri, null, null)
                        throw error
                    }
                }
                chatError = "截图已保存到相册 Pictures/XiaXiaoJi"
            } catch (e: Exception) {
                chatError = e.message ?: "截图保存失败"
            } finally {
                bitmap.recycle()
            }
        }
    }
    fun runMessageMenuAction(action: String, message: ChatMessage) {
        closeMessageMenu()
        when (action) {
            "copy" -> {
                clipboardManager.setText(AnnotatedString(message.text))
                chatError = "已复制"
            }
            "forward" -> forwardingMessage = message
            "partial" -> {
                selectableMessageId = messageStableId(message)
                chatError = "已进入文字选择模式，可拖动两端选择柄选中内容并复制"
            }
            "delete" -> scope.launch {
                try {
                    hideMessagesForMe(listOf(message))
                    chatError = "已从你的聊天记录中删除"
                } catch (e: Exception) {
                    chatError = e.message ?: "删除消息失败，请重试"
                }
            }
            "multi" -> {
                multiSelectMode = true
                selectedMessageIds = selectedMessageIds + messageStableId(message)
            }
            "quote" -> {
                quotedMessage = message
                chatError = "已引用这条消息"
            }
            "favorite" -> scope.launch {
                try {
                    cloudRequest("/v1/favorites", session.accessToken, "POST", JSONObject()
                        .put("kind", "MESSAGE").put("content", message.text).put("sourceId", message.id ?: ""))
                    chatError = "已收藏"
                } catch (e: Exception) { chatError = e.message ?: "收藏失败" }
            }
            "translate" -> scope.launch {
                val id = messageStableId(message)
                chatError = "正在翻译…"
                try {
                    val result = cloudRequest("/v1/ai/chat", session.accessToken, "POST",
                        JSONObject().put("prompt", "请将下面内容翻译成简体中文，只给出译文：\n${message.text}").put("mode", "translate"))
                    translatedMessageIds = translatedMessageIds + (id to result.optString("answer", ""))
                    chatError = if (translatedMessageIds[id].isNullOrBlank()) "未返回翻译内容，请重试" else "翻译完成"
                } catch (e: Exception) { chatError = e.message ?: "翻译失败，请稍后重试" }
            }
            "ask_ai" -> onAskAI("请帮我理解这条聊天消息，并给出合适的回复建议：\n${message.text}")
            "transcribe" -> {
                if (transcribing) chatError = "正在识别上一条语音，请稍候"
                else if (OfflineAsr.isModelReady(context)) transcribeVoiceMessage(message)
                else {
                    pendingVoiceMessage = message
                    appPrefs.edit().putString(pendingVoiceKey, JSONObject()
                        .put("text", message.text).put("fromMe", message.fromMe).put("time", message.time)
                        .put("id", message.id).put("attachmentKey", message.attachmentKey).toString()).apply()
                    pendingInputAsrStart = false
                    showAsrModelDialog = true
                }
            }
            "speaker" -> {
                runCatching {
                    val audio = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                    audio.mode = android.media.AudioManager.MODE_IN_COMMUNICATION
                    audio.isSpeakerphoneOn = true
                    speakerMode = true
                }
                chatError = "已切换为免提播放"
            }
            "handset" -> {
                runCatching {
                    val audio = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                    audio.mode = android.media.AudioManager.MODE_IN_COMMUNICATION
                    audio.isSpeakerphoneOn = false
                    speakerMode = false
                }
                chatError = "已切换为听筒播放"
            }
            "speed" -> {
                voiceSpeed = when (voiceSpeed) { 1f -> 1.5f; 1.5f -> 2f; else -> 1f }
                runCatching { activeVoicePlayer?.playbackParams = android.media.PlaybackParams().setSpeed(voiceSpeed) }
                chatError = "语音播放速度：${voiceSpeed}X"
            }
            "remind" -> {
                appPrefs.edit().putString(
                    "chat_reminder_${session.userId}_${conversation.id}_${messageStableId(message)}",
                    message.text.take(400)
                ).apply()
                reminderMessage = message
                chatError = "提醒内容已保存到本机"
            }
            "screenshot" -> captureChatScreenshot()
        }
    }
    fun sendLocationCard() {
        val label = locationDraft.trim()
        if (label.isBlank()) { chatError = "请输入地点名称或地址"; return }
        val content = "位置：$label"
        val localId = "local-location-" + System.currentTimeMillis()
        val optimistic = messages + ChatMessage(content, true, "刚刚", localId, "LOCATION", deliveryStatus = "SENDING")
        messages = optimistic
        onSend(content, optimistic)
        showLocationDialog = false
        locationDraft = ""
        scope.launch {
            try {
                val response = cloudRequest("/v1/conversations/${conversation.id}/messages", session.accessToken, "POST",
                    JSONObject().put("content", content).put("type", "TEXT"))
                val sent = response.optJSONObject("message")
                val confirmed = messages.map { if (it.id == localId) it.copy(id = sent?.optString("id"), deliveryStatus = "SENT") else it }
                messages = confirmed
                onSend(content, confirmed)
                chatError = "位置消息已发送"
            } catch (e: Exception) {
                chatError = e.message ?: "位置消息发送失败"
            }
        }
    }
    fun sendMusicInvite() {
        val song = musicTitleDraft.trim()
        val artist = musicArtistDraft.trim()
        if (song.isBlank()) { chatError = "请先填写歌曲名称"; return }
        val content = "一起听歌邀请：$song" + if (artist.isBlank()) "" else " · $artist"
        val localId = "local-music-" + System.currentTimeMillis()
        val optimistic = messages + ChatMessage(content, true, "刚刚", localId, "MUSIC_INVITE", deliveryStatus = "SENDING")
        messages = optimistic
        onSend(content, optimistic)
        showMusicInviteDialog = false
        musicTitleDraft = ""
        musicArtistDraft = ""
        scope.launch {
            try {
                val response = cloudRequest("/v1/conversations/${conversation.id}/messages", session.accessToken, "POST",
                    JSONObject().put("content", content).put("type", "TEXT"))
                val sent = response.optJSONObject("message")
                val confirmed = messages.map { if (it.id == localId) it.copy(id = sent?.optString("id"), deliveryStatus = "SENT") else it }
                messages = confirmed
                onSend(content, confirmed)
                chatError = "一起听歌邀请已发送；实际同步播放房间暂未接入"
            } catch (e: Exception) { chatError = e.message ?: "邀请发送失败" }
        }
    }
    fun sendPendingFile() {
        val uri = pendingFileUri ?: return
        if (uploading) return
        scope.launch {
            uploading = true
            uploadStatus = "正在读取文件…"
            var localId: String? = null
            var temporaryCopy: java.io.File? = null
            val fileName = pendingFileName.ifBlank { "attachment" }
            try {
                val reportedMime = pendingFileMime.trim().lowercase()
                val extension = fileName.substringAfterLast('.', "").lowercase()
                val mime = if (reportedMime.isNotBlank() && reportedMime != "application/octet-stream" && reportedMime != "binary/octet-stream") {
                    reportedMime
                } else {
                    when (extension) {
                        "jpg", "jpeg" -> "image/jpeg"
                        "png" -> "image/png"
                        "webp" -> "image/webp"
                        "gif" -> "image/gif"
                        "heic" -> "image/heic"
                        "heif" -> "image/heif"
                        "mp4" -> "video/mp4"
                        "mov" -> "video/quicktime"
                        "m4v" -> "video/x-m4v"
                        "3gp" -> "video/3gpp"
                        "3g2" -> "video/3gpp2"
                        "webm" -> "video/webm"
                        "mkv" -> "video/x-matroska"
                        "avi" -> "video/x-msvideo"
                        "mpg", "mpeg" -> "video/mpeg"
                        "mp3" -> "audio/mpeg"
                        "m4a" -> "audio/mp4"
                        "aac" -> "audio/aac"
                        "ogg", "opus" -> "audio/ogg"
                        else -> reportedMime.ifBlank { "application/octet-stream" }
                    }
                }
                // Always spool the selected URI to a cache file first. Android document providers
                // can report an estimated/unknown size; using that value for a signed PUT can truncate
                // the request or make Content-Length disagree with the actual bytes.
                val uploadSize = withContext(Dispatchers.IO) {
                    val copy = java.io.File.createTempFile("chat-upload-", ".bin", context.cacheDir)
                    try {
                        val source = context.contentResolver.openInputStream(uri)
                            ?: throw IllegalStateException("无法读取所选文件")
                        source.use { input ->
                            copy.outputStream().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                var total = 0L
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    if (total > 100L * 1024L * 1024L) {
                                        throw IllegalStateException("文件超过 100MB，请选择较小的视频")
                                    }
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                        temporaryCopy = copy
                        copy.length()
                    } catch (error: Exception) {
                        copy.delete()
                        throw error
                    }
                }
                if (uploadSize <= 0L) {
                    throw IllegalStateException("文件为空，请重新选择")
                }
                val fileToUpload = temporaryCopy ?: throw IllegalStateException("临时文件不存在，请重新选择")
                if (fileToUpload.length() != uploadSize) throw IllegalStateException("本地文件大小发生变化，请重新选择")
                var lastReportedPercent = -1
                val progressLabel = if (mime.startsWith("video/")) "正在上传视频" else "正在上传文件"
                val key = uploadFileToStorage(
                    session = session,
                    fileName = fileName,
                    contentType = mime,
                    file = fileToUpload,
                    onProgress = { sent, total ->
                        val percent = if (total > 0L) ((sent * 100L) / total).toInt().coerceIn(0, 100) else 0
                        if (percent != lastReportedPercent) {
                            lastReportedPercent = percent
                            Handler(Looper.getMainLooper()).post {
                                uploadStatus = progressLabel + "：" + percent + "%"
                            }
                        }
                    },
                    onStatus = { status -> uploadStatus = status }
                )
                uploadStatus = "上传完成，正在保存聊天消息…"
                val sizeLabel = when {
                    uploadSize < 1024L -> "${uploadSize} B"
                    uploadSize < 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f KB", uploadSize / 1024f)
                    else -> String.format(Locale.getDefault(), "%.1f MB", uploadSize / (1024f * 1024f))
                }
                val kind = when {
                    mime.startsWith("image/") -> "IMAGE"
                    mime.startsWith("video/") -> "VIDEO"
                    mime.startsWith("audio/") -> "VOICE"
                    else -> "FILE"
                }
                val messageText = (when (kind) { "IMAGE" -> "图片"; "VIDEO" -> "视频"; else -> "文件" }) + "：$fileName · $sizeLabel"
                localId = "local-file-" + java.util.UUID.randomUUID().toString()
                val optimistic = messages + ChatMessage(messageText, true, "刚刚", localId, kind, key, "SENDING")
                messages = optimistic
                onSend(messageText, optimistic)
                val response = cloudRequest(
                    "/v1/conversations/${conversation.id}/messages",
                    session.accessToken,
                    "POST",
                    JSONObject().put("content", "[[media:$key|$fileName]]").put("type", kind)
                )
                val item = response.optJSONObject("message")
                val serverId = item?.optString("id")?.takeIf { it.isNotBlank() && it != "null" }
                    ?: throw IllegalStateException("服务器未返回消息编号")
                val confirmed = messages.map { current ->
                    if (current.id == localId) current.copy(id = serverId, deliveryStatus = "SENT") else current
                }
                messages = confirmed
                onSend(messageText, confirmed)
                chatError = if (kind == "VIDEO") "视频已发送" else if (kind == "IMAGE") "图片已发送" else "文件已发送"
                uploadStatus = ""
                pendingFileUri = null
                pendingFileName = ""
                pendingFileMime = ""
                pendingFileSize = 0L
            } catch (error: Exception) {
                if (localId != null) {
                    val failed = messages.map { if (it.id == localId) it.copy(deliveryStatus = "FAILED") else it }
                    messages = failed
                    onSend("文件：$fileName", failed)
                }
                val detail = error.message ?: "文件发送失败"
                uploadStatus = "发送失败：$detail"
                chatError = detail
            } finally {
                temporaryCopy?.delete()
                uploading = false
            }
        }
    }
    fun sendCapturedPhoto(bitmap: Bitmap) {
        if (uploading) return
        scope.launch {
            uploading = true
            val fileName = "camera_${System.currentTimeMillis()}.jpg"
            var localId: String? = null
            try {
                val bytes = withContext(Dispatchers.IO) {
                    java.io.ByteArrayOutputStream().use { stream ->
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 88, stream)
                        stream.toByteArray()
                    }
                }
                val key = uploadBytesToStorage(
                    session = session,
                    fileName = fileName,
                    contentType = "image/jpeg",
                    bytes = bytes,
                    label = "拍摄照片",
                    onStatus = { status -> uploadStatus = status }
                )
                val response = cloudRequest("/v1/conversations/${conversation.id}/messages", session.accessToken, "POST",
                    JSONObject().put("content", "[[media:$key|$fileName]]").put("type", "IMAGE"))
                val sent = response.optJSONObject("message")
                val serverId = sent?.optString("id")?.takeIf { it.isNotBlank() && it != "null" }
                    ?: throw IllegalStateException("服务器未返回照片消息编号")
                // The API broadcasts message.created to this sender too. Merge by
                // server ID so a fast WebSocket event cannot append the same photo twice.
                val result = mergeChatMessages(
                    messages,
                    listOf(ChatMessage("图片：$fileName", true, "刚刚", serverId, "IMAGE", key))
                )
                messages = result
                onSend("图片：$fileName", result)
                chatError = "拍摄照片已发送"
                capturedPhoto = null
                showCapturePreview = false
            } catch (e: Exception) {
                chatError = e.message ?: "拍摄照片发送失败"
            } finally { uploading = false }
        }
    }
    Box(
        Modifier.fillMaxSize().background(AppBg)
            .onSizeChanged { chatRootSize = it }
            .onGloballyPositioned {
                val origin = it.positionInRoot()
                chatRootOriginInRoot = IntOffset(origin.x.toInt(), origin.y.toInt())
            }
    ) {
    if (chatBackgroundBitmap != null) {
        Image(
            bitmap = chatBackgroundBitmap!!.asImageBitmap(),
            contentDescription = "聊天背景",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        Box(Modifier.fillMaxSize().background(Color(0xB0101316)))
    }
    Column(Modifier.fillMaxSize().background(if (chatBackgroundBitmap == null) AppBg else Color.Transparent).imePadding()) {
        var chatMenuExpanded by remember { mutableStateOf(false) }
        ChatHeader(
            title = conversation.name,
            isGroup = conversation.group,
            unreadCount = conversation.unread,
            onBack = onBack,
            onSettings = { if (conversation.group) onGroupSettings() else showChatSettingsDialog = true },
            onMore = { chatMenuExpanded = true }
        )
        if (showChatSettingsDialog) {
            AlertDialog(
                onDismissRequest = { showChatSettingsDialog = false },
                title = { Text("聊天设置") },
                text = {
                    Column {
                        Text("聊天背景", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("可以为当前会话单独设置背景图片，也可以恢复默认深色背景。", color = Sub, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { showChatSettingsDialog = false; backgroundPicker.launch(arrayOf("image/*")) }) { Text("选择背景") }
                            TextButton(onClick = {
                                chatBackgroundUri = null
                                chatBackgroundBitmap = null
                                appPrefs.edit().remove("chat_background_${session.userId}_${conversation.id}").apply()
                                showChatSettingsDialog = false
                                chatError = "已恢复默认聊天背景"
                            }) { Text("恢复默认") }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showChatSettingsDialog = false }) { Text("完成") } }
            )
        }
        DropdownMenu(expanded = chatMenuExpanded, onDismissRequest = { chatMenuExpanded = false }) {
            if (conversation.group) DropdownMenuItem(text = { Text("群聊设置") }, onClick = { chatMenuExpanded = false; onGroupSettings() })
            else DropdownMenuItem(text = { Text("聊天信息") }, onClick = { chatMenuExpanded = false })
            DropdownMenuItem(text = { Text("自定义聊天背景") }, onClick = { chatMenuExpanded = false; backgroundPicker.launch(arrayOf("image/*")) })
            DropdownMenuItem(text = { Text("恢复纯色背景") }, onClick = {
                chatMenuExpanded = false
                chatBackgroundUri = null
                chatBackgroundBitmap = null
                appPrefs.edit().remove("chat_background_${session.userId}_${conversation.id}").apply()
            })
        }
        DividerLine()
        if (multiSelectMode) {
            Row(
                Modifier.fillMaxWidth().background(Color(0xFF1D252B)).padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("已选择 ${selectedMessageIds.size} 条", color = Ink, fontSize = 13.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    val selected = messages.filter { messageStableId(it) in selectedMessageIds }
                    scope.launch {
                        try {
                            hideMessagesForMe(selected)
                            selectedMessageIds = emptySet()
                            multiSelectMode = false
                            chatError = "已从你的聊天记录中删除所选消息"
                        } catch (e: Exception) {
                            chatError = e.message ?: "删除消息失败，请重试"
                        }
                    }
                }) { Text("删除", color = Color(0xFFFF8D8D)) }
                TextButton(onClick = { selectedMessageIds = emptySet(); multiSelectMode = false }) { Text("取消") }
            }
        }
        LazyColumn(
            state = messageListState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 13.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(messages) { message ->
                val messageKey = messageStableId(message)
                MessageBubble(
                    message = message,
                    ownName = session.displayName,
                    ownAvatarUrl = session.avatarUrl,
                    peerName = conversation.name,
                    peerAvatarUrl = conversation.avatarUrl,
                    accessToken = session.accessToken,
                    onRetry = if (message.fromMe && message.type == "TEXT" && message.deliveryStatus == "FAILED") ({
                        if (!sending) {
                            sending = true
                            scope.launch {
                                try {
                                    val response = cloudRequest("/v1/conversations/${conversation.id}/messages", session.accessToken, "POST", JSONObject().put("content", message.text))
                                    val sent = response.optJSONObject("message")
                                    val updated = messages.map { current ->
                                        if (current.id == message.id) current.copy(id = sent?.optString("id"), deliveryStatus = "SENT", time = "刚刚", readRecipientCount = sent?.optInt("readRecipientCount") ?: 0) else current
                                    }
                                    messages = updated
                                    onSend(message.text, updated)
                                    chatError = ""
                                } catch (e: Exception) {
                                    chatError = e.message ?: "重试发送失败"
                                } finally { sending = false }
                            }
                        }
                    }) else null,
                    onFavorite = {
                        scope.launch {
                            try {
                                cloudRequest("/v1/favorites", session.accessToken, "POST", JSONObject().put("kind", "MESSAGE").put("content", message.text).put("sourceId", message.id ?: ""))
                                chatError = "已收藏"
                            } catch (e: Exception) { chatError = e.message ?: "收藏失败" }
                        }
                    },
                    onOpenAttachment = if (!message.attachmentKey.isNullOrBlank()) ({
                        scope.launch {
                            try {
                                if (message.type == "VOICE") {
                                    // Download through the authenticated API proxy; do not expose a storage signed URL to the phone.
                                    val voiceFile = withContext(Dispatchers.IO) {
                                        val encodedKey = java.net.URLEncoder.encode(message.attachmentKey, "UTF-8")
                                        val connection = (java.net.URL(API_BASE_URL + "/v1/media/download?key=" + encodedKey).openConnection() as java.net.HttpURLConnection)
                                        try {
                                            connection.requestMethod = "GET"
                                            connection.connectTimeout = 20000
                                            connection.readTimeout = 60000
                                            connection.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
                                            connection.setRequestProperty("Accept", "audio/mp4, application/octet-stream")
                                            val code = connection.responseCode
                                            if (code !in 200..299) {
                                                val detail = (connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }).orEmpty()
                                                throw IllegalStateException("语音文件下载失败（HTTP $code）" + if (detail.isNotBlank()) "：$detail" else "")
                                            }
                                            val file = java.io.File(context.cacheDir, "voice_play_" + (message.id ?: System.currentTimeMillis().toString()) + ".m4a")
                                            connection.inputStream.use { input ->
                                                file.outputStream().use { output -> input.copyTo(output) }
                                            }
                                            if (!file.exists() || file.length() < 500) {
                                                file.delete()
                                                throw IllegalStateException("语音文件为空或已损坏")
                                            }
                                            file
                                        } finally { connection.disconnect() }
                                    }
                                    try { activeVoicePlayer?.release() } catch (_: Exception) { }
                                    activeVoiceMessageId = messageKey
                                    val player = MediaPlayer()
                                    activeVoicePlayer = player
                                    player.setAudioAttributes(
                                        android.media.AudioAttributes.Builder()
                                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                                            .build()
                                    )
                                    player.setDataSource(voiceFile.absolutePath)
                                    player.setOnPreparedListener {
                                        it.setVolume(1f, 1f)
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                            runCatching { it.playbackParams = android.media.PlaybackParams().setSpeed(voiceSpeed) }
                                        }
                                        it.start()
                                    }
                                    player.setOnCompletionListener {
                                        it.release()
                                        voiceFile.delete()
                                        if (activeVoicePlayer === it) {
                                            activeVoicePlayer = null
                                            activeVoiceMessageId = null
                                        }
                                    }
                                    player.setOnErrorListener { mp, what, extra ->
                                        mp.release()
                                        voiceFile.delete()
                                        activeVoicePlayer = null
                                        activeVoiceMessageId = null
                                        chatError = "语音播放失败（" + what + "/" + extra + "）"
                                        true
                                    }
                                    player.prepareAsync()
                                } else if (message.type == "FILE") {
                                    val result = cloudRequest("/v1/media/download-url?key=" + java.net.URLEncoder.encode(message.attachmentKey, "UTF-8"), session.accessToken)
                                    val url = result.getString("url")
                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                    context.startActivity(intent)
                                }
                            } catch (e: Exception) { chatError = e.message ?: "附件打开失败" }
                        }
                    }) else null,
                    onRecall = if (message.fromMe && !message.id.isNullOrBlank() && message.text != "你撤回了一条消息") ({
                        scope.launch {
                            try {
                                cloudRequest("/v1/messages/${message.id}/recall", session.accessToken, "POST", JSONObject())
                                messages = messages.map { if (it.id == message.id) it.copy(text = "你撤回了一条消息") else it }
                                onMessagesLoaded(messages)
                                chatError = ""
                            } catch (e: Exception) { chatError = e.message ?: "撤回失败（仅支持发送后两分钟内）" }
                        }
                    }) else null,
                    onTranscribeVoice = if (message.type == "VOICE") ({
                        if (transcribing) {
                            chatError = "正在识别上一条语音，请稍候"
                        } else if (OfflineAsr.isModelReady(context)) {
                            transcribeVoiceMessage(message)
                        } else {
                            pendingVoiceMessage = message
                            appPrefs.edit().putString(
                                pendingVoiceKey,
                                JSONObject()
                                    .put("text", message.text)
                                    .put("fromMe", message.fromMe)
                                    .put("time", message.time)
                                    .put("id", message.id)
                                    .put("attachmentKey", message.attachmentKey)
                                    .toString()
                            ).apply()
                            pendingInputAsrStart = false
                            showAsrModelDialog = true
                        }
                    }) else null,
                    translatedText = translatedMessageIds[messageKey],
                    voicePlaying = activeVoiceMessageId == messageKey,
                    voiceTranscript = voiceTranscripts[messageKey],
                    voiceTranscribing = messageKey in voiceTranscriptionInProgressIds,
                    voiceTranscriptError = voiceTranscriptionErrors[messageKey],
                    onMusicJoin = { chatError = "邀请卡片已打开；一起听歌实时房间尚未接入" },
                    onCallAgain = if (message.type.startsWith("CALL_")) ({
                        onStartCall(if (message.type == "CALL_VIDEO") "VIDEO" else "AUDIO")
                    }) else null,
                    selected = contextMessage?.let { messageStableId(it) == messageKey } == true,
                    multiSelectMode = multiSelectMode,
                    checked = messageKey in selectedMessageIds,
                    selectableText = selectableMessageId == messageKey,
                    onToggleSelected = {
                        selectedMessageIds = if (messageKey in selectedMessageIds) selectedMessageIds - messageKey else selectedMessageIds + messageKey
                    },
                    onLongPress = { bounds ->
                        if (multiSelectMode) {
                            selectedMessageIds = selectedMessageIds + messageKey
                        } else {
                            contextMessage = message
                            contextRect = Rect(
                                bounds.left - chatRootOriginInRoot.x,
                                bounds.top - chatRootOriginInRoot.y,
                                bounds.right - chatRootOriginInRoot.x,
                                bounds.bottom - chatRootOriginInRoot.y
                            )
                            contextMoreExpanded = false
                            (context as? ComponentActivity)?.window?.decorView?.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        }
                    }
                )
            }
        }
        if (asrDownloadStatus.isDownloading || (!asrDownloadStatus.isReady && asrDownloadStatus.progress > 0)) {
            Text(
                if (asrDownloadStatus.isDownloading) "离线语音模型正在后台下载：${asrDownloadStatus.progress}% · 离开聊天页不会中断"
                else "离线语音模型已缓存约 ${asrDownloadStatus.progress}%，点击麦克风可继续下载",
                color = Color(0xFFE0A45A),
                fontSize = 11.sp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
            )
        }
        if (asrDownloadStatus.error != null) {
            Text("离线语音模型下载未完成：${asrDownloadStatus.error}。再次点击麦克风可继续下载。", color = Color(0xFFD84A43), fontSize = 11.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp))
        }
        if (chatError.isNotBlank()) Text(chatError, color = Color(0xFFD84A43), fontSize = 11.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
        if (quotedMessage != null) {
            Row(
                Modifier.fillMaxWidth().background(Color(0xFF202930)).padding(horizontal = 13.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("引用 ${if (quotedMessage!!.fromMe) "我" else conversation.name}", color = Color(0xFF8EC9FF), fontSize = 10.sp)
                    Text(quotedMessage!!.text, color = Sub, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text("×", color = Sub, fontSize = 19.sp, modifier = Modifier.clickable { quotedMessage = null }.padding(horizontal = 7.dp))
            }
        }
        Row(
            Modifier.fillMaxWidth()
                .background(Color(0xFF1A1B1D))
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Familiar WeChat/QQ pattern: one left toggle switches between keyboard and hold-to-talk.
            Surface(
                color = if (voiceMode) Color(0xFF244838) else PanelRaised,
                shape = CircleShape,
                border = BorderStroke(1.2.dp, if (voiceMode) Green else Color(0xFF5A6670)),
                modifier = Modifier.size(44.dp).clickable(enabled = !uploading && !isRecording) {
                    keyboardController?.hide()
                    focusManager.clearFocus(force = true)
                    voiceMode = !voiceMode
                    showEmojiPanel = false
                    showMorePanel = false
                }
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(if (voiceMode) "⌨" else "◖))", color = if (voiceMode) Color(0xFF8BE4B7) else Color(0xFFE6ECEF), fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.width(5.dp))
            if (voiceMode) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(54.dp)
                        .background(if (isRecording) Color(0xFF3D382C) else PanelRaised, RoundedCornerShape(18.dp))
                        .pointerInteropFilter { event ->
                            when (event.action) {
                                MotionEvent.ACTION_DOWN -> {
                                    voiceTouchStartY = event.rawY
                                    voiceTouchStartX = event.rawX
                                    voiceGestureMode = "SEND"
                                    if (!uploading && !isRecording) {
                                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startVoiceRecording()
                                        else voicePermission.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                    true
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    if (isRecording) {
                                        val density = context.resources.displayMetrics.density
                                        val horizontalTravel = event.rawX - voiceTouchStartX
                                        voiceGestureMode = when {
                                            event.rawY < voiceTouchStartY - 100f * density -> "CANCEL"
                                            horizontalTravel <= -52f * density -> "CANCEL"
                                            horizontalTravel >= 52f * density -> "TEXT"
                                            else -> voiceGestureMode
                                        }
                                    }
                                    true
                                }
                                MotionEvent.ACTION_UP -> {
                                    finishVoiceRecording(cancel = voiceGestureMode == "CANCEL", convertToText = voiceGestureMode == "TEXT")
                                    true
                                }
                                MotionEvent.ACTION_CANCEL -> { finishVoiceRecording(cancel = true); true }
                                else -> true
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                        Text(if (isRecording) "▂ ▅ ▃ ▆" else "♫", color = if (isRecording) Color(0xFFFFD88A) else Color(0xFFB6D7C6), fontSize = 18.sp)
                        Spacer(Modifier.width(9.dp))
                        Text(if (isRecording) "正在集声 · 松手发送" else "按住说话", color = if (isRecording) Color(0xFFFFE7B4) else Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.weight(1f).heightIn(min = 54.dp).onFocusChanged { state ->
                        if (state.isFocused) {
                            voiceMode = false
                            showEmojiPanel = false
                            showMorePanel = false
                        }
                    },
                    placeholder = { Text("发送消息", fontSize = 14.sp, color = Sub) },
                    maxLines = 4,
                    shape = RoundedCornerShape(9.dp),
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                keyboardController?.hide()
                                focusManager.clearFocus(force = true)
                                showMorePanel = false
                                showEmojiPanel = false
                                if (inputAsrRecording) {
                                    stopInputAsrRecording()
                                } else if (OfflineAsr.isModelReady(context)) {
                                    startInputAsrRecording()
                                } else {
                                    pendingVoiceMessage = null
                                    appPrefs.edit().remove(pendingVoiceKey).apply()
                                    pendingInputAsrStart = true
                                    showAsrModelDialog = true
                                }
                            },
                            enabled = !uploading && !transcribing
                        ) {
                            if (inputAsrRecording) Text("■", color = Green, fontSize = 15.sp)
                            else ChatMicGlyph(color = Color(0xFFADB4BA))
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedBorderColor = Color.Transparent,
                        focusedBorderColor = Color.Transparent,
                        unfocusedContainerColor = Color(0xFF292B2E),
                        focusedContainerColor = Color(0xFF292B2E),
                        unfocusedTextColor = Ink,
                        focusedTextColor = Ink,
                        cursorColor = Green
                    )
                )
                Spacer(Modifier.width(7.dp))
                Surface(
                    color = if (showEmojiPanel) Color(0xFF244838) else PanelRaised,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, if (showEmojiPanel) Green else Color(0xFF3B454E)),
                    modifier = Modifier.size(42.dp).clickable(enabled = !uploading && !isRecording) {
                        keyboardController?.hide()
                        focusManager.clearFocus(force = true)
                        voiceMode = false
                        showMorePanel = false
                        showEmojiPanel = !showEmojiPanel
                    }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("☺", color = if (showEmojiPanel) Color(0xFF8BE4B7) else Color(0xFFE5E9EC), fontSize = 24.sp)
                    }
                }
                Spacer(Modifier.width(6.dp))
                if (draft.isBlank()) {
                    Surface(
                        color = if (showMorePanel) Color(0xFF244838) else PanelRaised,
                        shape = CircleShape,
                        border = BorderStroke(1.2.dp, if (showMorePanel) Green else Color(0xFF3B454E)),
                        modifier = Modifier.size(42.dp).clickable(enabled = !uploading && !isRecording) {
                            keyboardController?.hide()
                            focusManager.clearFocus(force = true)
                            voiceMode = false
                            showMorePanel = !showMorePanel
                            morePanelPage = 0
                            showEmojiPanel = false
                        }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(if (uploading) "…" else if (showMorePanel) "×" else "＋", color = if (showMorePanel) Color(0xFF64B8FF) else Green, fontSize = 27.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                } else {
                    Button(
                        onClick = {
                            if (!sending) {
                                val bodyText = draft.trim()
                                val text = quotedMessage?.let { "【引用 ${if (it.fromMe) "我" else conversation.name}：${it.text.take(160)}】\n$bodyText" } ?: bodyText
                                val localId = "local-" + System.currentTimeMillis().toString()
                                val pending = ChatMessage(text, true, "刚刚", localId, deliveryStatus = "SENDING")
                                val optimistic = messages + pending
                                messages = optimistic
                                onSend(text, optimistic)
                                draft = ""
                                quotedMessage = null
                                sending = true
                                scope.launch {
                                    try {
                                        val response = cloudRequest("/v1/conversations/${conversation.id}/messages", session.accessToken, "POST", JSONObject().put("content", text))
                                        val sent = response.optJSONObject("message")
                                        val confirmed = mergeChatMessages(messages.map { current ->
                                            if (current.id == localId) current.copy(id = sent?.optString("id"), deliveryStatus = "SENT", readRecipientCount = sent?.optInt("readRecipientCount") ?: 0) else current
                                        }, emptyList())
                                        messages = confirmed
                                        onSend(text, confirmed)
                                        chatError = ""
                                    } catch (e: Exception) {
                                        val failed = messages.map { current -> if (current.id == localId) current.copy(deliveryStatus = "FAILED") else current }
                                        messages = failed
                                        onSend(text, failed)
                                        chatError = e.message ?: "发送失败，可点击重试"
                                    } finally { sending = false }
                                }
                            }
                        },
                        enabled = !sending,
                        modifier = Modifier.height(42.dp).width(66.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Green, contentColor = Color(0xFF0D1712)),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    ) { Text(if (sending) "…" else "发送", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
        if (showEmojiPanel && !voiceMode) {
            val emojiChoices = listOf(
                "😀", "😁", "😂", "🤣", "😊", "😍", "🥰", "😘",
                "😎", "🤔", "🥺", "😭", "😡", "👍", "👎", "👏",
                "🙏", "❤️", "💕", "💯", "🎉", "🌹", "☀️", "🍀",
                "🐱", "🐶", "🌈", "☕", "🍰", "🎁", "🔥", "✨"
            )
            Column(
                Modifier.fillMaxWidth().background(White).padding(horizontal = 8.dp, vertical = 7.dp)
            ) {
                emojiChoices.chunked(8).forEach { line ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                        line.forEach { emoji ->
                            Text(
                                emoji,
                                fontSize = 25.sp,
                                modifier = Modifier.clickable {
                                    draft += emoji
                                }.padding(horizontal = 5.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
                Text(
                    "点选表情加入消息",
                    color = Sub,
                    fontSize = 10.sp,
                    modifier = Modifier.align(Alignment.End).padding(end = 8.dp, top = 2.dp)
                )
            }
        }
        else if (showMorePanel && !voiceMode) {
            MoreActionsPanel(
                onAction = { action ->
                    showMorePanel = false
                    when (action) {
                        "视频通话" -> onStartCall("VIDEO")
                        "语音通话" -> onStartCall("AUDIO")
                        "拍摄" -> showCameraActionDialog = true
                        "位置" -> showLocationDialog = true
                        "文件" -> filePicker.launch(arrayOf("*/*"))
                        "相册" -> galleryPicker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                        "屏幕共享" -> showScreenShareConsent = true
                        "一起听歌" -> showMusicInviteDialog = true
                        else -> Unit
                    }
                }
            )
        }

    }
    if (contextMessage != null && chatRootSize.width > 0 && chatRootSize.height > 0) {
        val target = contextMessage!!
        val isCallMenu = target.type.startsWith("CALL_")
        val menuWidth = if (isCallMenu) 232.dp else if (target.type == "VOICE") 296.dp else 336.dp
        val menuHeight = when {
            isCallMenu -> 78.dp
            contextMoreExpanded -> 178.dp
            else -> 124.dp
        }
        val menuWidthPx = with(density) { menuWidth.toPx() }
        val menuHeightPx = with(density) { menuHeight.toPx() }
        val edgePx = with(density) { 8.dp.toPx() }
        val safeTopPx = with(density) { 62.dp.toPx() }
        val safeBottomPx = with(density) { 142.dp.toPx() }
        val availableWidth = (chatRootSize.width - edgePx * 2).coerceAtLeast(1f)
        val actualMenuWidthPx = minOf(menuWidthPx, availableWidth)
        val showAbove = contextRect.top > menuHeightPx + safeTopPx + with(density) { 16.dp.toPx() }
        val maxX = (chatRootSize.width - actualMenuWidthPx - edgePx).coerceAtLeast(edgePx)
        val menuX = (contextRect.center.x - actualMenuWidthPx / 2f).coerceIn(edgePx, maxX)
        val maxY = (chatRootSize.height - menuHeightPx - safeBottomPx).coerceAtLeast(safeTopPx)
        val wantedY = if (showAbove) contextRect.top - menuHeightPx - edgePx else contextRect.bottom + edgePx
        val menuY = wantedY.coerceIn(safeTopPx, maxY)
        Box(Modifier.fillMaxSize().background(Color(0x66000000)).clickable { closeMessageMenu() })
        Box(
            Modifier.offset { IntOffset(contextRect.left.toInt(), contextRect.top.toInt()) }
                .width(with(density) { contextRect.width.toDp() })
                .height(with(density) { contextRect.height.toDp() })
                .background(Color(0x447BC8FF), RoundedCornerShape(14.dp))
        )
        AnimatedVisibility(
            visible = true,
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut(),
            modifier = Modifier.offset { IntOffset(menuX.toInt(), menuY.toInt()) }
                .width(with(density) { actualMenuWidthPx.toDp() })
        ) {
            ChatFloatingMenu(
                message = target,
                expanded = contextMoreExpanded,
                pointerAtTop = !showAbove,
                speakerMode = speakerMode,
                voiceSpeed = voiceSpeed,
                onExpand = { contextMoreExpanded = !contextMoreExpanded },
                onAction = { action -> runMessageMenuAction(action, target) }
            )
        }
    }
    if (isRecording) {
        VoiceRecordingOverlay(
            gestureMode = voiceGestureMode,
            elapsedSeconds = recordingElapsedSeconds,
            onCancel = { finishVoiceRecording(cancel = true) },
            onConvertToText = { finishVoiceRecording(convertToText = true) }
        )
    }
    }
    if (reminderMessage != null) {
        AlertDialog(
            onDismissRequest = { reminderMessage = null },
            title = { Text("消息提醒") },
            text = { Text("此消息已保存到本机提醒列表：" + reminderMessage?.text.orEmpty().take(80)) },
            confirmButton = { TextButton(onClick = { reminderMessage = null; chatError = "提醒已保存到本机" }) { Text("知道了") } }
        )
    }
    if (showLocationDialog) {
        AlertDialog(
            onDismissRequest = { showLocationDialog = false },
            title = { Text("发送位置") },
            text = {
                Column {
                    Text("可读取系统最近定位，或手动填写地点并在地图应用中搜索。仅在你点击获取时申请定位权限。", color = Sub, fontSize = 12.sp)
                    OutlinedTextField(value = locationDraft, onValueChange = { locationDraft = it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text("地点或地址") }, singleLine = false)
                    TextButton(onClick = {
                        val fineGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        val coarseGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        if (fineGranted || coarseGranted) {
                            val manager = context.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
                            val location = listOf(android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER)
                                .mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }
                                .maxByOrNull { it.time }
                            if (location == null) chatError = "系统暂无可用的最近定位，请打开定位服务"
                            else locationDraft = "当前位置（%.6f, %.6f）".format(location.latitude, location.longitude)
                        } else locationPermissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    }) { Text("获取当前位置") }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val query = locationDraft.trim()
                    if (query.isNotBlank()) {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(query)))) }
                    } else chatError = "请先输入地点关键词"
                }) { Text("地图搜索") }
                TextButton(onClick = { sendLocationCard() }) { Text("发送位置") }
            },
            dismissButton = { TextButton(onClick = { showLocationDialog = false }) { Text("取消") } }
        )
    }
    if (showMusicInviteDialog) {
        AlertDialog(
            onDismissRequest = { showMusicInviteDialog = false },
            title = { Text("一起听歌") },
            text = {
                Column {
                    Text("填写歌曲信息后，会向当前聊天发送邀请卡片。实时同步播放房间尚未接入。", color = Sub, fontSize = 12.sp)
                    OutlinedTextField(value = musicTitleDraft, onValueChange = { musicTitleDraft = it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text("歌曲名称") }, singleLine = true)
                    OutlinedTextField(value = musicArtistDraft, onValueChange = { musicArtistDraft = it }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp), label = { Text("歌手") }, singleLine = true)
                }
            },
            confirmButton = { TextButton(onClick = { sendMusicInvite() }) { Text("发送邀请") } },
            dismissButton = { TextButton(onClick = { showMusicInviteDialog = false }) { Text("取消") } }
        )
    }
    if (pendingFileUri != null) {
        val extension = pendingFileName.substringAfterLast('.', "").uppercase().ifBlank { "未知格式" }
        val sizeText = when {
            pendingFileSize <= 0L -> "大小未知"
            pendingFileSize < 1024L -> "$pendingFileSize B"
            pendingFileSize < 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f KB", pendingFileSize / 1024f)
            else -> String.format(Locale.getDefault(), "%.1f MB", pendingFileSize / (1024f * 1024f))
        }
        AlertDialog(
            onDismissRequest = { if (!uploading) pendingFileUri = null },
            title = { Text("确认发送文件") },
            text = {
                Column {
                    if (pendingMediaPreviewBitmap != null) {
                        Image(
                            bitmap = pendingMediaPreviewBitmap!!.asImageBitmap(),
                            contentDescription = "待发送媒体预览",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().height(150.dp).padding(bottom = 8.dp)
                        )
                    }
                    Text(pendingFileName, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text("$extension · $sizeText", color = Sub, fontSize = 12.sp, modifier = Modifier.padding(top = 5.dp))
                    Text("文件将发送给当前聊天对象。", color = Sub, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
                    if (uploadStatus.isNotBlank()) {
                        Text(
                            uploadStatus,
                            color = if (uploadStatus.startsWith("发送失败")) Color(0xFFFF9A8D) else Green,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !uploading, onClick = { sendPendingFile() }) {
                    Text(if (uploading) "发送中…" else "确认发送")
                }
            },
            dismissButton = {
                TextButton(enabled = !uploading, onClick = { pendingFileUri = null }) { Text("取消") }
            }
        )
    }
    if (showCameraActionDialog) {
        AlertDialog(
            onDismissRequest = { showCameraActionDialog = false },
            title = { Text("拍摄") },
            text = { Text("选择拍照或录像。系统相机负责申请相机/麦克风权限及前后摄像头切换；录像完成后会返回文件确认页。应用内长按录制进度尚未集成。", color = Sub) },
            confirmButton = {
                TextButton(onClick = { showCameraActionDialog = false; cameraCaptureLauncher.launch(null) }) { Text("拍照") }
                TextButton(onClick = {
                    showCameraActionDialog = false
                    videoCaptureLauncher.launch(Intent(android.provider.MediaStore.ACTION_VIDEO_CAPTURE))
                }) { Text("录制视频") }
            },
            dismissButton = { TextButton(onClick = { showCameraActionDialog = false }) { Text("取消") } }
        )
    }
    if (showCapturePreview && capturedPhoto != null) {
        AlertDialog(
            onDismissRequest = { showCapturePreview = false; capturedPhoto = null },
            title = { Text("拍摄预览") },
            text = {
                Column {
                    Image(bitmap = capturedPhoto!!.asImageBitmap(), contentDescription = "拍摄照片预览", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().height(190.dp))
                    Text("当前使用系统相机拍摄预览图；应用内连续拍摄和视频长按录制尚未接入。", color = Sub, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = {
                TextButton(enabled = !uploading, onClick = { capturedPhoto?.let { sendCapturedPhoto(it) } }) { Text(if (uploading) "发送中…" else "发送") }
                TextButton(onClick = { showCapturePreview = false; capturedPhoto = null; cameraCaptureLauncher.launch(null) }) { Text("重拍") }
            },
            dismissButton = { TextButton(onClick = { showCapturePreview = false; capturedPhoto = null }) { Text("取消") } }
        )
    }
    if (showScreenShareConsent) {
        AlertDialog(
            onDismissRequest = { showScreenShareConsent = false },
            title = { Text("屏幕共享说明") },
            text = { Text("Android 会再次询问是否允许录屏。当前版本尚未把屏幕采集轨道接入实时通话；本次只验证系统授权，不会将屏幕画面发送给对方。") },
            confirmButton = {
                TextButton(onClick = {
                    showScreenShareConsent = false
                    val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
                    screenCaptureLauncher.launch(manager.createScreenCaptureIntent())
                }) { Text("继续到系统授权") }
            },
            dismissButton = { TextButton(onClick = { showScreenShareConsent = false }) { Text("取消") } }
        )
    }
    if (showAsrModelDialog) {
        AlertDialog(
            onDismissRequest = { showAsrModelDialog = false; pendingInputAsrStart = false },
            title = { Text("首次使用离线语音识别") },
            text = {
                Text(
                    if (asrDownloadStatus.isDownloading) "语音模型正在后台下载：${asrDownloadStatus.progress}%。你可以返回其他页面，下载不会中断。"
                    else if (asrDownloadStatus.progress > 0) "已有 ${asrDownloadStatus.progress}% 的模型文件保存在手机上，可以继续下载。"
                    else "需要一次性下载约 223MB 的中文语音模型。建议连接 Wi-Fi。下载完成后，语音识别完全在手机本地运行；下载支持断点续传。"
                )
            },
            confirmButton = {
                TextButton(enabled = !asrDownloadStatus.isDownloading, onClick = {
                    showAsrModelDialog = false
                    OfflineAsrDownloadManager.start(context)
                    chatError = "离线语音模型已开始下载，离开页面后会继续"
                }) { Text(if (asrDownloadStatus.error != null) "继续下载" else "下载并启用") }
            },
            dismissButton = {
                TextButton(onClick = { showAsrModelDialog = false; pendingInputAsrStart = false }) { Text("暂不下载") }
            }
        )
    }

    if (showTranscriptDialog) {
        AlertDialog(
            onDismissRequest = { showTranscriptDialog = false },
            title = { Text("语音转文字") },
            text = { Text(transcriptText, color = Ink, fontSize = 15.sp, lineHeight = 22.sp) },
            confirmButton = {
                TextButton(onClick = {
                    draft = if (draft.isBlank()) transcriptText else draft + transcriptText
                    showTranscriptDialog = false
                    chatError = "识别结果已放入输入框，可检查后发送"
                }) { Text("放入输入框") }
            },
            dismissButton = {
                TextButton(onClick = { showTranscriptDialog = false }) { Text("关闭") }
            }
        )
    }
}


@Composable
private fun CloudflareCallScreen(
    call: ActiveCall,
    accessToken: String,
    onEnd: () -> Unit
) {
    val context = LocalContext.current
    val requiredPermissions = remember(call.mediaType) {
        if (call.mediaType == "VIDEO") arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        else arrayOf(Manifest.permission.RECORD_AUDIO)
    }
    var permissionsGranted by remember(call.callId) { mutableStateOf(false) }
    var permissionMessage by remember(call.callId) { mutableStateOf("需要麦克风权限才能开始通话") }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        permissionsGranted = requiredPermissions.all {
            result[it] == true || ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        if (!permissionsGranted) permissionMessage = "未获得通话所需权限，请在系统设置中允许麦克风" +
            if (call.mediaType == "VIDEO") "和摄像头" else ""
    }
    LaunchedEffect(call.callId, call.status) {
        if (call.status == "ringing") return@LaunchedEffect
        val missing = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) permissionsGranted = true
        else permissionLauncher.launch(missing.toTypedArray())
    }

    var connectionMessage by remember(call.callId) {
        mutableStateOf(if (call.status == "ringing") "正在呼叫，等待好友接听…" else "正在连接 Cloudflare 音视频服务…")
    }
    var retryCounter by remember(call.callId) { mutableIntStateOf(0) }
    var micEnabled by remember(call.callId) { mutableStateOf(true) }
    var cameraEnabled by remember(call.callId) { mutableStateOf(call.mediaType == "VIDEO") }
    var speakerEnabled by remember(call.callId) { mutableStateOf(call.mediaType == "VIDEO") }
    var localVideo by remember(call.callId) { mutableStateOf<VideoTrack?>(null) }
    var remoteVideo by remember(call.callId) { mutableStateOf<VideoTrack?>(null) }
    var localRendererState by remember(call.callId) { mutableStateOf("等待本机视频渲染器") }
    var remoteRendererState by remember(call.callId) { mutableStateOf("等待对方视频渲染器") }

    val client = remember(call.callId, retryCounter) {
        CloudflareSfuCallClient(
            context = context.applicationContext,
            apiBaseUrl = API_BASE_URL,
            accessToken = accessToken,
            callId = call.callId,
            isVideo = call.mediaType == "VIDEO",
            onState = { connectionMessage = it },
            onLocalVideo = { localVideo = it },
            onRemoteVideo = { _, track -> remoteVideo = track }
        )
    }
    LaunchedEffect(client, call.status, permissionsGranted) {
        if (permissionsGranted && call.status != "ringing") client.start()
    }
    DisposableEffect(client) {
        onDispose { client.close() }
    }
    LaunchedEffect(call.callId, permissionsGranted, call.status) {
        val serviceIntent = Intent(context, CallForegroundService::class.java)
        if (permissionsGranted && call.status != "ringing") {
            serviceIntent.putExtra(CallForegroundService.EXTRA_TITLE, call.title)
            serviceIntent.putExtra(CallForegroundService.EXTRA_MEDIA_TYPE, call.mediaType)
            runCatching { ContextCompat.startForegroundService(context, serviceIntent) }
        } else {
            context.stopService(serviceIntent)
        }
    }
    DisposableEffect(call.callId) {
        onDispose { context.stopService(Intent(context, CallForegroundService::class.java)) }
    }
    BackHandler { onEnd() }

    if (!permissionsGranted && call.status != "ringing") {
        Column(
            Modifier.fillMaxSize().background(AppBg).safeDrawingPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(if (call.mediaType == "VIDEO") "视频通话需要麦克风和摄像头权限" else "语音通话需要麦克风权限", color = Ink, fontSize = 18.sp)
            Spacer(Modifier.height(12.dp))
            Text(permissionMessage, color = Sub, fontSize = 13.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(20.dp))
            Button(onClick = { permissionLauncher.launch(requiredPermissions) }) { Text("重新授权") }
            TextButton(onClick = onEnd) { Text("结束通话") }
        }
    } else {
        Column(
            Modifier.fillMaxSize().background(AppBg).safeDrawingPadding().padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(18.dp))
            Text(if (call.mediaType == "VIDEO") "好友视频通话" else "好友语音通话", color = Ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(call.title, color = Sub, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
            Text(connectionMessage, color = if (connectionMessage.contains("失败") || connectionMessage.contains("超时")) Color(0xFFD97736) else Green, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
            if (connectionMessage.contains("失败") || connectionMessage.contains("超时") || connectionMessage.contains("请检查网络")) {
                TextButton(onClick = { retryCounter += 1 }) { Text("重新连接") }
            }
            Spacer(Modifier.height(18.dp))
            if (call.mediaType == "VIDEO") {
                Box(
                    Modifier.weight(1f).fillMaxWidth().background(Color(0xFF20262D), RoundedCornerShape(18.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    if (remoteVideo != null) {
                        CloudflareVideoSurface(
                            track = remoteVideo,
                            client = client,
                            mirror = false,
                            modifier = Modifier.fillMaxSize(),
                            onRendererState = { remoteRendererState = it }
                        )
                    } else {
                        Text("等待好友画面…", color = Sub, fontSize = 14.sp)
                    }
                    if (localVideo != null) {
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(12.dp).width(112.dp).height(160.dp)
                                .clip(RoundedCornerShape(12.dp)).background(Color(0xFF30363D))
                        ) {
                            CloudflareVideoSurface(
                                track = localVideo,
                                client = client,
                                mirror = true,
                                modifier = Modifier.fillMaxSize(),
                                onRendererState = { localRendererState = it }
                            )
                        }
                    }
                }
                Text(
                    "视频渲染：本机 $localRendererState · 对方 $remoteRendererState",
                    color = Sub,
                    fontSize = 10.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 5.dp)
                )
            } else {
                Spacer(Modifier.weight(1f))
                Box(Modifier.size(140.dp).background(Color(0xFF253D35), CircleShape), contentAlignment = Alignment.Center) {
                    Text(call.title.take(1).ifBlank { "友" }, color = Green, fontSize = 56.sp, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.weight(1f))
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(onClick = {
                    micEnabled = !micEnabled
                    client.setMicrophoneEnabled(micEnabled)
                }) { Text(if (micEnabled) "静音" else "开麦") }
                if (call.mediaType == "VIDEO") {
                    FilledTonalButton(onClick = {
                        cameraEnabled = !cameraEnabled
                        client.setCameraEnabled(cameraEnabled)
                    }) { Text(if (cameraEnabled) "关摄像头" else "开摄像头") }
                }
                FilledTonalButton(onClick = {
                    speakerEnabled = !speakerEnabled
                    client.setSpeakerEnabled(speakerEnabled)
                }) { Text(if (speakerEnabled) "听筒" else "扬声器") }
                Button(onClick = onEnd, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFCE3F4B))) {
                    Text("挂断")
                }
            }
        }
    }
}

@Composable
private fun CloudflareVideoSurface(
    track: VideoTrack?,
    client: CloudflareSfuCallClient,
    mirror: Boolean,
    modifier: Modifier = Modifier,
    onRendererState: (String) -> Unit = {}
) {
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val latestRendererState = rememberUpdatedState(onRendererState)
    var renderer by remember { mutableStateOf<TextureViewRenderer?>(null) }
    val scalingType = if (mirror) RendererCommon.ScalingType.SCALE_ASPECT_FIT
        else RendererCommon.ScalingType.SCALE_ASPECT_FILL

    AndroidView(
        modifier = modifier,
        factory = { viewContext ->
            val surfaceFrameReported = AtomicBoolean(false)
            object : TextureViewRenderer(viewContext) {
                override fun onSurfaceTextureAvailable(
                    surface: SurfaceTexture,
                    width: Int,
                    height: Int
                ) {
                    super.onSurfaceTextureAvailable(surface, width, height)
                    mainHandler.post {
                        latestRendererState.value.invoke("显示表面就绪 ${width}×${height}")
                    }
                }

                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                    super.onSurfaceTextureUpdated(surface)
                    if (surfaceFrameReported.compareAndSet(false, true)) {
                        mainHandler.post {
                            latestRendererState.value.invoke("视频首帧已刷新到 TextureView")
                        }
                    }
                }
            }.apply {
                isOpaque = true
                init(client.eglContext, object : RendererCommon.RendererEvents {
                    override fun onFirstFrameRendered() {
                        mainHandler.post {
                            latestRendererState.value.invoke("EGL 已绘制首帧，等待 TextureView 刷新")
                        }
                    }

                    override fun onFrameResolutionChanged(
                        videoWidth: Int,
                        videoHeight: Int,
                        rotation: Int
                    ) {
                        mainHandler.post {
                            latestRendererState.value.invoke("收到 ${videoWidth}×${videoHeight} 视频帧")
                        }
                    }
                })
                setEnableHardwareScaler(true)
                setMirror(mirror)
                setScalingType(scalingType)
                renderer = this
            }
        },
        update = { view ->
            view.isOpaque = true
            view.setMirror(mirror)
            view.setScalingType(scalingType)
        }
    )

    // Release the renderer only after its active video sink has been detached.
    DisposableEffect(renderer) {
        val currentRenderer = renderer
        onDispose { currentRenderer?.release() }
    }

    DisposableEffect(track, renderer) {
        val currentRenderer = renderer
        val currentTrack = track
        if (currentRenderer != null && currentTrack != null) {
            currentTrack.addSink(currentRenderer)
            latestRendererState.value.invoke("TextureView 已连接视频轨道")
        }
        onDispose {
            if (currentRenderer != null && currentTrack != null) {
                currentTrack.removeSink(currentRenderer)
            }
        }
    }
}

@Composable
private fun LiveCallScreen(call: ActiveCall, onEnd: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val requiredPermissions = remember(call.mediaType) {
        if (call.mediaType == "VIDEO") {
            arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        } else {
            arrayOf(Manifest.permission.RECORD_AUDIO)
        }
    }
    var permissionsGranted by remember(call.callId) { mutableStateOf(false) }
    var permissionMessage by remember(call.callId) { mutableStateOf("需要麦克风权限才能开始通话") }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        permissionsGranted = requiredPermissions.all { result[it] == true ||
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
        if (!permissionsGranted) permissionMessage = "未获得通话所需权限，请在系统设置中允许麦克风${if (call.mediaType == "VIDEO") "和摄像头" else ""}"
    }
    LaunchedEffect(call.callId, call.status) {
        // Do not request media permissions or start foreground capture while the call is still ringing.
        if (call.status == "ringing") return@LaunchedEffect
        val missing = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) permissionsGranted = true
        else permissionLauncher.launch(missing.toTypedArray())
    }
    LaunchedEffect(call.callId, call.mediaType, call.title, permissionsGranted) {
        val serviceIntent = Intent(context, CallForegroundService::class.java)
        if (permissionsGranted) {
            serviceIntent.putExtra(CallForegroundService.EXTRA_TITLE, call.title)
            serviceIntent.putExtra(CallForegroundService.EXTRA_MEDIA_TYPE, call.mediaType)
            runCatching { ContextCompat.startForegroundService(context, serviceIntent) }
        } else {
            context.stopService(serviceIntent)
        }
    }
    BackHandler { onEnd() }

    if (!permissionsGranted && call.status != "ringing") {
        Column(
            Modifier.fillMaxSize().background(AppBg).safeDrawingPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(if (call.mediaType == "VIDEO") "视频通话需要麦克风和摄像头权限" else "语音通话需要麦克风权限", color = Ink, fontSize = 18.sp)
            Spacer(Modifier.height(12.dp))
            Text(permissionMessage, color = Sub, fontSize = 13.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(20.dp))
            Button(onClick = { permissionLauncher.launch(requiredPermissions) }) { Text("重新授权") }
            TextButton(onClick = onEnd) { Text("结束通话") }
        }
    } else {
        var connectionMessage by remember(call.callId) {
            mutableStateOf(if (call.status == "ringing") "正在呼叫，等待对方接听…" else "正在连接音视频…")
        }
        var micEnabled by remember(call.callId) { mutableStateOf(true) }
        var cameraEnabled by remember(call.callId) { mutableStateOf(call.mediaType == "VIDEO") }

        RoomScope(
            url = call.roomUrl,
            token = call.token,
            // Do not activate microphone/camera while the caller is still ringing.
            // Media capture begins only after the server confirms at least one participant accepted.
            audio = call.status != "ringing",
            video = call.mediaType == "VIDEO" && call.status != "ringing",
            // Do not join the SFU room until the recipient has accepted the invitation.
            connect = call.status != "ringing",
            onConnected = { connectionMessage = if (call.status == "ringing") "已连接，等待对方加入…" else "通话已接通" },
            onDisconnected = { connectionMessage = "连接已断开" },
            onError = { _, error -> connectionMessage = error?.message ?: "音视频连接失败" }
        ) { room ->
            val trackReferences by rememberTracks()
            Column(
                Modifier.fillMaxSize().background(AppBg).safeDrawingPadding().padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(12.dp))
                Text(if (call.mediaType == "VIDEO") "视频通话" else "语音通话", color = Ink, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                Text(call.title, color = Sub, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
                Text(connectionMessage, color = Green, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                Spacer(Modifier.height(18.dp))
                if (call.mediaType == "VIDEO") {
                    if (trackReferences.isEmpty()) {
                        Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF20262D), RoundedCornerShape(18.dp)), contentAlignment = Alignment.Center) {
                            Text("等待画面…", color = Sub, fontSize = 14.sp)
                        }
                    } else {
                        Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            trackReferences.forEach { reference ->
                                VideoTrackView(
                                    trackReference = reference,
                                    modifier = Modifier.weight(1f).fillMaxWidth()
                                )
                            }
                        }
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.size(132.dp).background(Color(0xFF253D35), CircleShape), contentAlignment = Alignment.Center) {
                        Text(call.title.take(1).ifBlank { "友" }, color = Green, fontSize = 54.sp, fontWeight = FontWeight.Medium)
                    }
                    Text(connectionMessage, color = Sub, fontSize = 13.sp, modifier = Modifier.padding(top = 18.dp))
                    Spacer(Modifier.weight(1f))
                }
                if (call.status != "ringing") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalButton(onClick = {
                            val next = !micEnabled
                            scope.launch {
                                runCatching { room.localParticipant.setMicrophoneEnabled(next) }
                                    .onSuccess {
                                        micEnabled = next
                                        connectionMessage = if (next) "麦克风已开启" else "麦克风已关闭"
                                    }
                                    .onFailure { error ->
                                        connectionMessage = error.message ?: "麦克风切换失败，请检查权限"
                                    }
                            }
                        }) { Text(if (micEnabled) "关闭麦克风" else "打开麦克风") }
                        if (call.mediaType == "VIDEO") {
                            FilledTonalButton(onClick = {
                                val next = !cameraEnabled
                                scope.launch {
                                    runCatching { room.localParticipant.setCameraEnabled(next) }
                                        .onSuccess {
                                            cameraEnabled = next
                                            connectionMessage = if (next) "摄像头已开启" else "摄像头已关闭"
                                        }
                                        .onFailure { error ->
                                            connectionMessage = error.message ?: "摄像头切换失败，请检查权限"
                                        }
                                }
                            }) { Text(if (cameraEnabled) "关闭摄像头" else "打开摄像头") }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = onEnd,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB83F48)),
                    modifier = Modifier.fillMaxWidth().height(50.dp)
                ) { Text("挂断") }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun ChatMicGlyph(color: Color) {
    Canvas(Modifier.size(21.dp)) {
        val stroke = 1.7.dp.toPx()
        drawRoundRect(color, Offset(size.width * 0.37f, size.height * 0.08f), Size(size.width * 0.26f, size.height * 0.52f), CornerRadius(size.width * 0.13f), style = Stroke(width = stroke))
        drawArc(color, 0f, 180f, false, Offset(size.width * 0.22f, size.height * 0.23f), Size(size.width * 0.56f, size.height * 0.55f), style = Stroke(width = stroke, cap = StrokeCap.Round))
        drawLine(color, Offset(size.width * 0.5f, size.height * 0.77f), Offset(size.width * 0.5f, size.height * 0.91f), stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.34f, size.height * 0.92f), Offset(size.width * 0.66f, size.height * 0.92f), stroke, cap = StrokeCap.Round)
    }
}

private data class ChatMenuItem(val key: String, val title: String, val icon: String)

@Composable
private fun ChatFloatingMenu(
    message: ChatMessage,
    expanded: Boolean,
    pointerAtTop: Boolean,
    speakerMode: Boolean,
    voiceSpeed: Float,
    onExpand: () -> Unit,
    onAction: (String) -> Unit
) {
    val callLog = message.type.startsWith("CALL_")
    val voice = message.type == "VOICE"
    val fileLike = message.type in setOf("IMAGE", "VIDEO", "FILE", "LOCATION")
    val firstRow = when {
        callLog -> listOf(
            ChatMenuItem("delete", "删除", "⌫"),
            ChatMenuItem("multi", "多选", "☑"),
            ChatMenuItem("screenshot", "截图", "▣")
        )
        voice -> listOf(
            ChatMenuItem(if (speakerMode) "handset" else "speaker", if (speakerMode) "听筒播放" else "免提播放", "◖"),
            ChatMenuItem("transcribe", "转文字", "文"),
            ChatMenuItem("speed", voiceSpeed.toString().removeSuffix(".0") + "X", "»"),
            ChatMenuItem("delete", "删除", "⌫"),
            ChatMenuItem("multi", "多选", "☑")
        )
        fileLike -> listOf(
            ChatMenuItem("forward", "转发", "➦"),
            ChatMenuItem("delete", "删除", "⌫"),
            ChatMenuItem("multi", "多选", "☑"),
            ChatMenuItem("quote", "引用", "❞"),
            ChatMenuItem("favorite", "收藏", "☆")
        )
        else -> listOf(
            ChatMenuItem("copy", "复制", "▢"),
            ChatMenuItem("forward", "转发", "➦"),
            ChatMenuItem("partial", "部分选中", "↔"),
            ChatMenuItem("delete", "删除", "⌫"),
            ChatMenuItem("multi", "多选", "☑")
        )
    }
    val secondRow = when {
        callLog -> emptyList()
        voice -> listOf(
            ChatMenuItem("favorite", "收藏", "☆"),
            ChatMenuItem("remind", "提醒", "◷"),
            ChatMenuItem("screenshot", "截图", "▣")
        )
        fileLike -> listOf(
            ChatMenuItem("remind", "提醒", "◷"),
            ChatMenuItem("screenshot", "截图", "▣"),
            ChatMenuItem("copy", "复制信息", "▢")
        )
        else -> listOf(
            ChatMenuItem("quote", "引用", "❞"),
            ChatMenuItem("favorite", "收藏", "☆"),
            ChatMenuItem("translate", "翻译", "译"),
            ChatMenuItem("ask_ai", "问小集AI", "✦"),
            ChatMenuItem("more", if (expanded) "收起" else "展开", if (expanded) "⌃" else "⌄")
        )
    }
    val extraRow = when {
        voice -> emptyList()
        fileLike -> emptyList()
        else -> listOf(ChatMenuItem("remind", "提醒", "◷"), ChatMenuItem("screenshot", "截图", "▣"))
    }
    val menuBg = Color(0xFF3B4249)
    Surface(color = menuBg, shape = RoundedCornerShape(13.dp), shadowElevation = 13.dp) {
        Column(Modifier.padding(horizontal = 7.dp, vertical = 7.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                firstRow.forEach { item ->
                    ChatMenuCell(item, onClick = { onAction(item.key) }, modifier = Modifier.weight(1f))
                }
            }
            if (secondRow.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    secondRow.forEach { item ->
                        ChatMenuCell(
                            item,
                            onClick = {
                                if (item.key == "more") onExpand() else onAction(item.key)
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            AnimatedVisibility(visible = expanded && !callLog && extraRow.isNotEmpty(), enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    extraRow.forEach { item ->
                        ChatMenuCell(item, onClick = { onAction(item.key) }, modifier = Modifier.weight(1f))
                    }
                }
            }
            Text(if (pointerAtTop) "▲" else "▼", color = menuBg, fontSize = 13.sp, modifier = Modifier.align(Alignment.CenterHorizontally).height(7.dp))
        }
    }
}

@Composable
private fun ChatMenuCell(item: ChatMenuItem, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(item.icon, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(2.dp))
        Text(item.title, color = Color(0xFFF2F4F5), fontSize = 9.sp, maxLines = 1, softWrap = false)
    }
}

private fun saveChatMediaToGallery(
    context: Context,
    sourceFile: java.io.File,
    mediaType: String,
    suggestedName: String
): String {
    val isVideo = mediaType == "VIDEO"
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
    ) {
        throw SecurityException("需要存储权限才能保存到相册")
    }

    val candidate = suggestedName.substringAfterLast('/').substringAfterLast('\\').trim()
    val safeCandidate = candidate
        .replace(":", "_").replace("*", "_").replace("?", "_")
        .replace("\\", "_").replace("/", "_")
        .replace("\"", "_").replace("<", "_").replace(">", "_").replace("|", "_")
        .take(120)
    val extension = safeCandidate.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val inferredMime = android.webkit.MimeTypeMap.getSingleton()
        .getMimeTypeFromExtension(extension)
        ?.takeIf { if (isVideo) it.startsWith("video/") else it.startsWith("image/") }
    val contentMime = if (inferredMime == null && isVideo) {
        runCatching {
            android.media.MediaMetadataRetriever().let { retriever ->
                try {
                    retriever.setDataSource(sourceFile.absolutePath)
                    retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                } finally { retriever.release() }
            }
        }.getOrNull()
    } else if (inferredMime == null) {
        runCatching {
            android.graphics.BitmapFactory.Options().let { options ->
                options.inJustDecodeBounds = true
                android.graphics.BitmapFactory.decodeFile(sourceFile.absolutePath, options)
                options.outMimeType
            }
        }.getOrNull()
    } else null
    val mimeType = inferredMime ?: contentMime
        ?.takeIf { if (isVideo) it.startsWith("video/") else it.startsWith("image/") }
        ?: if (isVideo) "video/mp4" else "image/jpeg"
    val extensionFromMime = android.webkit.MimeTypeMap.getSingleton()
        .getExtensionFromMimeType(mimeType)
        ?: if (isVideo) "mp4" else "jpg"
    val displayName = if (extension.isNotBlank() && inferredMime != null) {
        safeCandidate
    } else {
        "xiaxiaoji_${if (isVideo) "video" else "image"}_${System.currentTimeMillis()}.$extensionFromMime"
    }

    val collection = if (isVideo) {
        android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    } else {
        android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    }
    val values = android.content.ContentValues().apply {
        put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, displayName)
        put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mimeType)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(
                android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                if (isVideo) "Movies/XiaXiaoJi" else "Pictures/XiaXiaoJi"
            )
            put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
        }
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(collection, values) ?: throw IllegalStateException("无法创建相册文件")
    try {
        resolver.openOutputStream(uri, "w")?.use { output ->
            sourceFile.inputStream().use { input -> input.copyTo(output) }
        } ?: throw IllegalStateException("无法写入相册文件")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val ready = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(uri, ready, null, null)
        }
        return if (isVideo) "视频已保存到 Movies/XiaXiaoJi" else "图片已保存到 Pictures/XiaXiaoJi"
    } catch (error: Exception) {
        resolver.delete(uri, null, null)
        throw error
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    message: ChatMessage,
    onFavorite: (() -> Unit)? = null,
    onRecall: (() -> Unit)? = null,
    onOpenAttachment: (() -> Unit)? = null,
    onTranscribeVoice: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    onCallAgain: (() -> Unit)? = null,
    ownName: String = "我",
    ownAvatarUrl: String? = null,
    peerName: String = "夏",
    peerAvatarUrl: String? = null,
    accessToken: String? = null,
    selected: Boolean = false,
    multiSelectMode: Boolean = false,
    checked: Boolean = false,
    selectableText: Boolean = false,
    translatedText: String? = null,
    voicePlaying: Boolean = false,
    voiceTranscript: String? = null,
    voiceTranscribing: Boolean = false,
    voiceTranscriptError: String? = null,
    onMusicJoin: () -> Unit = {},
    onToggleSelected: () -> Unit = {},
    onLongPress: (Rect) -> Unit = {},
    onBoundsChanged: (Rect) -> Unit = {}
) {
    val mediaContext = LocalContext.current
    var mediaPreviewBitmap by remember(message.attachmentKey) { mutableStateOf<Bitmap?>(null) }
    // Keep the original downloaded file for lossless saving; the Bitmap is only a display thumbnail.
    var mediaPreviewFile by remember(message.attachmentKey) { mutableStateOf<java.io.File?>(null) }
    var mediaLoading by remember(message.attachmentKey) { mutableStateOf(false) }
    var mediaLoadError by remember(message.attachmentKey) { mutableStateOf("") }
    var mediaRetry by remember(message.attachmentKey) { mutableIntStateOf(0) }
    var showMediaViewer by remember(message.attachmentKey) { mutableStateOf(false) }
    var mediaSaveStatus by remember(message.attachmentKey) { mutableStateOf("") }

    // Release decoded preview bitmaps when a message leaves composition or is reloaded.
    DisposableEffect(mediaPreviewBitmap) {
        val bitmapToRelease = mediaPreviewBitmap
        onDispose {
            if (bitmapToRelease != null && !bitmapToRelease.isRecycled) {
                bitmapToRelease.recycle()
            }
        }
    }
    val mediaSaveScope = rememberCoroutineScope()
    val suggestedMediaName = message.text.substringAfter("：", message.text.substringAfter(":", "")).substringBefore(" · ").trim()
    fun saveDownloadedMedia(file: java.io.File) {
        mediaSaveStatus = "正在保存到相册…"
        mediaSaveScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    saveChatMediaToGallery(mediaContext, file, message.type, suggestedMediaName)
                }
                mediaSaveStatus = result
            } catch (error: Exception) {
                mediaSaveStatus = error.message ?: "保存到相册失败"
            }
        }
    }
    val saveMediaPermissionLauncher = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        val file = mediaPreviewFile
        if (granted && file != null) saveDownloadedMedia(file)
        else if (!granted) mediaSaveStatus = "未获得存储权限，无法保存"
    }
    fun requestSaveMedia() {
        val file = mediaPreviewFile
        if (file == null || !file.exists()) {
            mediaSaveStatus = "媒体文件尚未准备完成，请稍后重试"
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(mediaContext, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            saveMediaPermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            saveDownloadedMedia(file)
        }
    }
    LaunchedEffect(message.attachmentKey, message.type, message.deliveryStatus, accessToken, mediaRetry) {
        val key = message.attachmentKey
        if (key.isNullOrBlank() || message.type !in setOf("IMAGE", "VIDEO") || message.deliveryStatus == "SENDING") {
            return@LaunchedEffect
        }
        mediaLoading = true
        mediaLoadError = ""
        try {
            val decoded = withContext(Dispatchers.IO) {
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(key.toByteArray(Charsets.UTF_8))
                    .take(12).joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
                // Version the cache so any previously cached partial downloads are not reused.
                val cacheFile = java.io.File(mediaContext.cacheDir, "chat-media-v2-$digest.bin")
                if (!cacheFile.exists() || cacheFile.length() <= 0L) {
                    val partialFile = java.io.File(mediaContext.cacheDir, "chat-media-v2-$digest.part")
                    partialFile.delete()
                    val encodedKey = java.net.URLEncoder.encode(key, "UTF-8")
                    val connection = (java.net.URL(API_BASE_URL + "/v1/media/download?key=" + encodedKey).openConnection() as java.net.HttpURLConnection)
                    try {
                        connection.requestMethod = "GET"
                        connection.connectTimeout = 20000
                        connection.readTimeout = 90000
                        connection.setRequestProperty("Authorization", "Bearer $accessToken")
                        connection.setRequestProperty("Accept", if (message.type == "VIDEO") "video/*" else "image/*")
                        val code = connection.responseCode
                        if (code !in 200..299) throw IllegalStateException("媒体下载失败（HTTP $code）")
                        val expectedLength = connection.contentLengthLong
                        if (expectedLength > 100L * 1024L * 1024L) throw IllegalStateException("媒体超过 100MB，暂不支持预览")
                        var received = 0L
                        connection.inputStream.use { input ->
                            partialFile.outputStream().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    received += count
                                    if (received > 100L * 1024L * 1024L) throw IllegalStateException("媒体超过 100MB，暂不支持预览")
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                        if (received <= 0L) throw IllegalStateException("媒体文件为空")
                        if (expectedLength > 0L && received != expectedLength) {
                            throw IllegalStateException("媒体下载不完整（收到 $received / $expectedLength 字节），请重试")
                        }
                        if (!partialFile.renameTo(cacheFile)) {
                            partialFile.copyTo(cacheFile, overwrite = true)
                            partialFile.delete()
                        }
                    } catch (error: Exception) {
                        partialFile.delete()
                        throw error
                    } finally {
                        connection.disconnect()
                    }
                }
                try {
                    if (message.type == "IMAGE") {
                        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        android.graphics.BitmapFactory.decodeFile(cacheFile.absolutePath, bounds)
                        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                            throw IllegalStateException("图片格式无法识别")
                        }
                        // Keep enough detail for modern phone screens while bounding memory use.
                        var sample = 1
                        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
                        val options = android.graphics.BitmapFactory.Options().apply {
                            inSampleSize = sample
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                        }
                        val bitmap = android.graphics.BitmapFactory.decodeFile(cacheFile.absolutePath, options)
                            ?: throw IllegalStateException("图片解码失败")

                        // Apply EXIF orientation before measuring or displaying the image.
                        // Many gallery photos store rotation as metadata rather than rotated pixels.
                        val exif = runCatching {
                            androidx.exifinterface.media.ExifInterface(cacheFile.absolutePath)
                        }.getOrNull()
                        val rotation = exif?.rotationDegrees ?: 0
                        val flipped = exif?.isFlipped ?: false
                        val matrix = android.graphics.Matrix().apply {
                            if (flipped) postScale(-1f, 1f)
                            if (rotation != 0) postRotate(rotation.toFloat())
                        }
                        val orientedBitmap = if (flipped || rotation != 0) {
                            runCatching {
                                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                            }.getOrNull() ?: bitmap
                        } else bitmap
                        if (orientedBitmap !== bitmap && !bitmap.isRecycled) bitmap.recycle()
                        Pair(orientedBitmap, cacheFile)
                    } else {
                        val retriever = android.media.MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(cacheFile.absolutePath)
                            val frame = retriever.getFrameAtTime(0L, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                ?: throw IllegalStateException("视频封面解码失败，请重试")
                            Pair(frame, cacheFile)
                        } finally {
                            retriever.release()
                        }
                    }
                } catch (error: Exception) {
                    // Do not keep a corrupt cached file; the next retry must fetch it again.
                    cacheFile.delete()
                    throw error
                }
            }
            mediaPreviewBitmap = decoded.first
            mediaPreviewFile = decoded.second
        } catch (error: Exception) {
            mediaLoadError = error.message ?: "媒体加载失败"
        } finally {
            mediaLoading = false
        }
    }
    var bubbleBounds by remember(message.id) { mutableStateOf(Rect.Zero) }
    var waveformPhase by remember(message.id) { mutableIntStateOf(0) }
    LaunchedEffect(voicePlaying) {
        if (voicePlaying) {
            while (true) {
                delay(180)
                waveformPhase = (waveformPhase + 1) % 7
            }
        } else waveformPhase = 0
    }
    val isCall = message.type.startsWith("CALL_")
    val isVoice = message.type == "VOICE"
    val isMine = message.fromMe
    val bubbleColor = if (selected) Color(0xFF315F82) else Color(0xFF30363C)
    Row(
        Modifier.fillMaxWidth().onGloballyPositioned { onBoundsChanged(it.boundsInRoot()) },
        horizontalArrangement = if (isMine) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top
    ) {
        if (!isMine) {
            Avatar(peerName, 34, Color(0xFFB7C5D8), imageUrl = peerAvatarUrl, accessToken = accessToken)
            Spacer(Modifier.width(8.dp))
        } else if (multiSelectMode) {
            Checkbox(checked = checked, onCheckedChange = { onToggleSelected() }, modifier = Modifier.size(32.dp))
        }
        Column(
            horizontalAlignment = if (isMine) Alignment.End else Alignment.Start,
            modifier = Modifier.widthIn(max = 285.dp)
        ) {
            Surface(
                color = if (isMine && !isCall && !isVoice && !selected) Color(0xFF39464D) else bubbleColor,
                shape = RoundedCornerShape(15.dp),
                border = if (selected) BorderStroke(1.dp, Color(0xFF7BC7FF)) else null,
                modifier = Modifier.onGloballyPositioned { bubbleBounds = it.boundsInRoot() }
                    .then(
                        if (selectableText) Modifier
                        else Modifier.combinedClickable(
                            onClick = {
                                when {
                                    multiSelectMode -> onToggleSelected()
                                    message.type == "MUSIC_INVITE" -> onMusicJoin()
                                    message.type.startsWith("CALL_") -> onCallAgain?.invoke()
                                    message.type == "IMAGE" || message.type == "VIDEO" -> {
                                        if (mediaPreviewBitmap != null || mediaPreviewFile != null) showMediaViewer = true
                                        else mediaRetry += 1
                                    }
                                    else -> onOpenAttachment?.invoke()
                                }
                            },
                            onLongClick = { onLongPress(bubbleBounds) }
                        )
                    )
            ) {
                when {
                    isCall -> Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(if (message.type == "CALL_VIDEO") "▣" else "☎", color = Green, fontSize = 20.sp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(if (message.type == "CALL_VIDEO") "视频通话" else "语音通话", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text(message.text, color = Sub, fontSize = 11.sp)
                            Text("点击重新呼叫", color = Color(0xFF6FC9A2), fontSize = 10.sp)
                        }
                    }
                    isVoice -> {
                        val seconds = Regex("(\\d+)").find(message.text)?.groupValues?.getOrNull(1) ?: "?"
                        Row(Modifier.padding(horizontal = 13.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(if (voicePlaying) "Ⅱ" else "▶", color = Color(0xFFE8EEF1), fontSize = 15.sp)
                            Spacer(Modifier.width(10.dp))
                            Row(
                                modifier = Modifier.width(76.dp).height(24.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceEvenly
                            ) {
                                val baseHeights = listOf(5, 9, 15, 8, 17, 11, 6)
                                baseHeights.forEachIndexed { index, base ->
                                    val height = if (voicePlaying) base + ((index + waveformPhase) % 3) * 3 else base
                                    Box(
                                        Modifier.width(3.dp).height(height.dp)
                                            .background(if (voicePlaying) Color(0xFF7CE0B2) else Color(0xFFB9D5C8), RoundedCornerShape(3.dp))
                                    )
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            Text("${seconds}″", color = Ink, fontSize = 12.sp)
                        }
                    }
                    message.type == "MUSIC_INVITE" -> Row(Modifier.padding(horizontal = 13.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("♫", color = Color(0xFF9CCBFF), fontSize = 23.sp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("一起听歌邀请", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text(message.text.substringAfter("：", message.text), color = Sub, fontSize = 11.sp, maxLines = 1)
                            Text("加入", color = Color(0xFF9CCBFF), fontSize = 11.sp, modifier = Modifier.clickable(onClick = onMusicJoin).padding(top = 4.dp))
                        }
                    }
                    message.type == "LOCATION" -> Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("⌖", color = Green, fontSize = 24.sp)
                        Spacer(Modifier.width(9.dp))
                        Column {
                            Text(message.text.substringAfter("：", message.text), color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("位置分享", color = Sub, fontSize = 10.sp)
                        }
                    }
                    message.type == "FILE" -> Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("▤", color = Color(0xFF8DC6FF), fontSize = 25.sp)
                        Spacer(Modifier.width(9.dp))
                        Column {
                            Text(message.text.substringAfter("：", message.text), color = Ink, fontSize = 13.sp, maxLines = 2)
                            Text("文件消息", color = Sub, fontSize = 10.sp)
                        }
                    }
                    message.type == "IMAGE" -> {
                        if (mediaPreviewBitmap != null) {
                            val thumbnail = mediaPreviewBitmap!!
                            val ratio = (thumbnail.width.toFloat() / thumbnail.height.coerceAtLeast(1)).coerceIn(0.15f, 8f)
                            val thumbnailWidth = if (ratio >= 1f) 220.dp else 220.dp * ratio
                            val thumbnailHeight = if (ratio >= 1f) 220.dp / ratio else 220.dp
                            Image(
                                bitmap = thumbnail.asImageBitmap(),
                                contentDescription = "聊天图片",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.padding(3.dp).size(thumbnailWidth, thumbnailHeight)
                                    .clip(RoundedCornerShape(11.dp))
                            )
                        } else {
                            Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("▧", color = Color(0xFF8DC6FF), fontSize = 24.sp)
                                Spacer(Modifier.width(9.dp))
                                Column {
                                    Text(if (mediaLoading) "图片加载中…" else if (mediaLoadError.isNotBlank()) "图片加载失败，点击重试" else "图片消息", color = Ink, fontSize = 13.sp)
                                    if (mediaLoadError.isNotBlank()) Text(mediaLoadError, color = Sub, fontSize = 10.sp, maxLines = 1)
                                }
                            }
                        }
                    }
                    message.type == "VIDEO" -> {
                        val thumbnail = mediaPreviewBitmap
                        val ratio = if (thumbnail != null) {
                            (thumbnail.width.toFloat() / thumbnail.height.coerceAtLeast(1)).coerceIn(0.15f, 8f)
                        } else 16f / 9f
                        val thumbnailWidth = if (ratio >= 1f) 220.dp else 220.dp * ratio
                        val thumbnailHeight = if (ratio >= 1f) 220.dp / ratio else 220.dp
                        Box(
                            Modifier.padding(3.dp).size(thumbnailWidth, thumbnailHeight)
                                .clip(RoundedCornerShape(11.dp)).background(Color(0xFF151B20)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (thumbnail != null) {
                                Image(
                                    bitmap = thumbnail.asImageBitmap(),
                                    contentDescription = "视频封面",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Text(if (mediaLoading) "视频加载中…" else if (mediaLoadError.isNotBlank()) "视频加载失败" else "视频消息", color = Sub, fontSize = 12.sp)
                            }
                            Box(Modifier.size(44.dp).background(Color(0xB8000000), CircleShape), contentAlignment = Alignment.Center) {
                                Text("▶", color = Color.White, fontSize = 19.sp)
                            }
                            Text(
                                "点击播放",
                                color = Color.White,
                                fontSize = 10.sp,
                                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp)
                                    .background(Color(0x99000000), RoundedCornerShape(5.dp)).padding(horizontal = 7.dp, vertical = 3.dp)
                            )
                        }
                    }
                    else -> {
                        val body: @Composable () -> Unit = {
                            Text(
                                message.text,
                                color = Color(0xFFE8EDF0),
                                fontSize = 14.sp,
                                lineHeight = 20.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                            )
                        }
                        if (selectableText) SelectionContainer { body() } else body()
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(message.time, color = Color(0xFF89949C), fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp))
                if (isMine && message.deliveryStatus == "SENT" && message.readRecipientCount > 0) {
                    val readLabel = if (message.readRecipientCount == 1) {
                        if (message.readByCount > 0) "已读" else "未读"
                    } else "已读 ${message.readByCount}/${message.readRecipientCount}"
                    Text("  $readLabel", color = if (message.readByCount >= message.readRecipientCount) Green else Sub, fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp))
                }
                if (isMine && message.deliveryStatus == "SENDING") Text("  发送中", color = Sub, fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp))
                if (isMine && message.deliveryStatus == "FAILED" && onRetry != null) {
                    Text("  发送失败 · 重试", color = Color(0xFFD84A43), fontSize = 10.sp, modifier = Modifier.clickable(onClick = onRetry).padding(start = 4.dp, top = 4.dp))
                }
            }
            if (isVoice && voiceTranscribing) {
                Surface(color = Color(0xFF202930), shape = RoundedCornerShape(10.dp), modifier = Modifier.padding(top = 6.dp)) {
                    Text("正在识别语音…", color = Sub, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp))
                }
            }
            if (isVoice && !voiceTranscriptError.isNullOrBlank()) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp).background(Color(0xFF35292A), RoundedCornerShape(9.dp)).padding(horizontal = 9.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("识别失败：$voiceTranscriptError", color = Color(0xFFFFB2AA), fontSize = 10.sp, modifier = Modifier.weight(1f))
                    Text("重试", color = Color(0xFF8CCBFF), fontSize = 11.sp, modifier = Modifier.clickable { onTranscribeVoice?.invoke() }.padding(start = 8.dp))
                }
            }
            if (isVoice && !voiceTranscript.isNullOrBlank()) {
                Surface(color = Color(0xFF202930), shape = RoundedCornerShape(10.dp), modifier = Modifier.padding(top = 6.dp)) {
                    Text("转文字：$voiceTranscript", color = Color(0xFFD4E0E7), fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp))
                }
            }
            if (!translatedText.isNullOrBlank()) {
                Surface(color = Color(0xFF1E2A32), shape = RoundedCornerShape(10.dp), modifier = Modifier.padding(top = 6.dp)) {
                    Text("翻译：$translatedText", color = Color(0xFFBFD7E8), fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp))
                }
            }
        }
        if (isMine) {
            Spacer(Modifier.width(8.dp))
            Avatar(ownName, 34, Color(0xFFD7C6B9), imageUrl = ownAvatarUrl, accessToken = accessToken)
        } else if (multiSelectMode) {
            Checkbox(checked = checked, onCheckedChange = { onToggleSelected() }, modifier = Modifier.size(32.dp))
        }
    }
    if (showMediaViewer) {
        val playableFile = mediaPreviewFile
        var videoAspectRatio by remember(playableFile) { mutableFloatStateOf(16f / 9f) }
        val videoViewState = remember(playableFile) { mutableStateOf<android.widget.VideoView?>(null) }
        var imageScale by remember(playableFile) { mutableFloatStateOf(1f) }
        var imageOffset by remember(playableFile) { mutableStateOf(Offset.Zero) }
        val imageTransformState = rememberTransformableState { zoomChange, panChange, _ ->
            val nextScale = (imageScale * zoomChange).coerceIn(1f, 5f)
            imageScale = nextScale
            imageOffset = if (nextScale > 1.01f) imageOffset + panChange else Offset.Zero
        }
        LaunchedEffect(playableFile, message.type) {
            if (message.type == "VIDEO" && playableFile != null && playableFile.exists()) {
                val ratio = withContext(Dispatchers.IO) {
                    val retriever = android.media.MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(playableFile.absolutePath)
                        val width = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toFloatOrNull() ?: 16f
                        val height = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toFloatOrNull() ?: 9f
                        val rotation = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                        val rawRatio = width / height.coerceAtLeast(1f)
                        if (rotation == 90 || rotation == 270) 1f / rawRatio else rawRatio
                    } finally {
                        retriever.release()
                    }
                }
                if (ratio.isFinite() && ratio > 0.05f) videoAspectRatio = ratio
            }
        }
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { showMediaViewer = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
        ) {
            androidx.compose.runtime.DisposableEffect(playableFile) {
                onDispose { videoViewState.value?.stopPlayback() }
            }
            Column(Modifier.fillMaxSize().background(Color.Black)) {
                Row(
                    Modifier.fillMaxWidth().background(Color(0xFF101317)).padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("×", color = Color.White, fontSize = 30.sp, modifier = Modifier.clickable { showMediaViewer = false })
                    Spacer(Modifier.weight(1f))
                    Text(
                        "保存",
                        color = if (playableFile != null) Color.White else Sub,
                        fontSize = 15.sp,
                        modifier = Modifier.clickable(enabled = playableFile != null) { requestSaveMedia() }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    )
                }
                BoxWithConstraints(
                    Modifier.weight(1f).fillMaxWidth().background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    if (message.type == "IMAGE" && mediaPreviewBitmap != null) {
                        Image(
                            bitmap = mediaPreviewBitmap!!.asImageBitmap(),
                            contentDescription = "图片全屏预览",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 8.dp)
                                .graphicsLayer {
                                    scaleX = imageScale
                                    scaleY = imageScale
                                    translationX = imageOffset.x
                                    translationY = imageOffset.y
                                }
                                .transformable(state = imageTransformState)
                                .pointerInput(playableFile) {
                                    detectTapGestures(
                                        onDoubleTap = {
                                            if (imageScale > 1.01f) {
                                                imageScale = 1f
                                                imageOffset = Offset.Zero
                                            } else {
                                                imageScale = 2f
                                                imageOffset = Offset.Zero
                                            }
                                        }
                                    )
                                }
                        )
                    } else if (playableFile != null && playableFile.exists()) {
                        val availableRatio = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else 16f / 9f
                        val videoWidth = if (videoAspectRatio >= availableRatio) maxWidth else maxHeight * videoAspectRatio
                        val videoHeight = if (videoAspectRatio >= availableRatio) maxWidth / videoAspectRatio else maxHeight
                        AndroidView(
                            factory = { viewContext ->
                                android.widget.VideoView(viewContext).apply {
                                    videoViewState.value = this
                                    setVideoPath(playableFile.absolutePath)
                                    val controller = android.widget.MediaController(viewContext)
                                    controller.setAnchorView(this)
                                    setMediaController(controller)
                                    setOnPreparedListener { player ->
                                        player.isLooping = false
                                        player.start()
                                    }
                                    setOnErrorListener { _, what, extra ->
                                        mediaSaveStatus = "视频播放失败（$what/$extra）"
                                        true
                                    }
                                }
                            },
                            modifier = Modifier.size(videoWidth, videoHeight)
                        )
                    } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(if (mediaLoading) "媒体正在准备，请稍候…" else "媒体暂时无法播放，请点击重试", color = Color.White, fontSize = 13.sp)
                        }
                    }
                }
                if (mediaSaveStatus.isNotBlank()) {
                    Text(
                        mediaSaveStatus,
                        color = if (mediaSaveStatus.contains("失败") || mediaSaveStatus.contains("未获得")) Color(0xFFFFA8A0) else Color(0xFFD7E2E8),
                        fontSize = 12.sp,
                        modifier = Modifier.fillMaxWidth().background(Color(0xFF101317)).padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun MeScreen(
    displayName: String,
    accountId: String,
    bio: String,
    avatarUrl: String?,
    accessToken: String,
    onLogout: () -> Unit,
    onOpen: (String) -> Unit
) {
    Column(Modifier.fillMaxSize().background(AppBg).verticalScroll(rememberScrollState())) {
        Box(
            Modifier.fillMaxWidth().height(282.dp).background(
                Brush.linearGradient(listOf(Color(0xFF173E35), Color(0xFF233D48), Color(0xFF171D25)))
            )
        ) {
            Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 15.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("个人中心", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    Text("✧", color = Color(0xFF9DE7C5), fontSize = 23.sp)
                }
                Spacer(Modifier.height(13.dp))
                Text("把日常，聊成故事。", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                Text("在这里，收藏每一次真诚的相遇", color = Color(0xFFC4D6D0), fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                Spacer(Modifier.height(16.dp))
                Surface(color = Color(0xFF252E34), shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpen("个人资料") }.padding(horizontal = 15.dp, vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Avatar(displayName, 58, Color(0xFF347A68), imageUrl = avatarUrl, accessToken = accessToken)
                        Spacer(Modifier.width(13.dp))
                        Column(Modifier.weight(1f)) {
                            Text(displayName, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(5.dp))
                            Text("小集号  $accountId", color = Color(0xFFB0BBC1), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(bio.ifBlank { "编辑个人名片 · 展示你的独特态度" }, color = Color(0xFF8FDDB8), fontSize = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                        }
                        Text("›", color = Color(0xFFB9C8C5), fontSize = 25.sp)
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 13.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            ProfileQuickAction("收藏", "☆", Modifier.weight(1f)) { onOpen("收藏") }
            ProfileQuickAction("个人资料", "⌁", Modifier.weight(1f)) { onOpen("个人资料") }
            ProfileQuickAction("设置", "⚙", Modifier.weight(1f)) { onOpen("设置") }
        }
        Text("账户与偏好", color = Sub, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 17.dp, top = 2.dp, bottom = 8.dp))
        ProfileRow("我的二维码", "分享二维码，让好友找到你", "▦") { onOpen("我的二维码") }
        ProfileRow("账号资料", "昵称与个人名片", "✎") { onOpen("个人资料") }
        ProfileRow("我的收藏", "珍藏消息和重要内容", "☆") { onOpen("收藏") }
        ProfileRow("设置与隐私", "通知、账号和个人隐私", "⚙") { onOpen("设置") }
        ProfileRow("退出登录", "安全退出当前账号", "↪") { onLogout() }
        Spacer(Modifier.height(12.dp))
        Text("夏小集 · 把心意好好收藏", color = Color(0xFF707B83), fontSize = 10.sp, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 12.dp))
    }
}

@Composable
private fun ProfileQuickAction(title: String, symbol: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(color = White, shape = RoundedCornerShape(15.dp), modifier = modifier.clickable(onClick = onClick)) {
        Column(Modifier.padding(vertical = 13.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(symbol, color = Green, fontSize = 22.sp)
            Spacer(Modifier.height(5.dp))
            Text(title, color = Ink, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun ProfileRow(title: String, subtitle: String, symbol: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).background(White, RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(horizontal = 15.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).background(PanelRaised, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
            Text(symbol, color = Green, fontSize = 17.sp)
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Ink, fontSize = 15.sp)
            Text(subtitle, color = Sub, fontSize = 11.sp)
        }
        Text("›", color = Color.LightGray, fontSize = 22.sp)
    }
}

private data class PreparedAvatar(val bitmap: Bitmap, val jpegBytes: ByteArray)

private fun decodeAvatarBitmap(context: Context, uri: Uri): Bitmap {
    // Some OEM photo providers return temporary content:// URIs. Copy the
    // granted stream into app cache so no transient URI permission is needed.
    val temp = java.io.File.createTempFile("xiaxiaoji-avatar-", ".img", context.cacheDir)
    try {
        var copiedBytes = 0L
        var copied = false
        fun copyStream(input: java.io.InputStream) {
            temp.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    copiedBytes += count
                    if (copiedBytes > 40L * 1024 * 1024) {
                        throw IllegalStateException("所选图片超过 40MB，请选择较小的图片")
                    }
                    output.write(buffer, 0, count)
                }
            }
            copied = copiedBytes > 0L
        }

        var streamError: Exception? = null
        try {
            context.contentResolver.openInputStream(uri)?.use { copyStream(it) }
                ?: throw IllegalStateException("系统照片选择器没有提供图片读取流")
        } catch (error: Exception) {
            streamError = error
            temp.delete()
            temp.createNewFile()
            copiedBytes = 0L
            copied = false
        }

        if (!copied) {
            try {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                    java.io.FileInputStream(descriptor.fileDescriptor).use { copyStream(it) }
                } ?: throw IllegalStateException("系统无法打开所选照片")
            } catch (fallbackError: Exception) {
                val reason = fallbackError.message ?: streamError?.message ?: "文件不可访问"
                throw IllegalStateException("读取所选照片失败，请重新选择图片：$reason", fallbackError)
            }
        }

        if (!copied || temp.length() <= 0L) {
            throw IllegalStateException("所选文件为空或不是有效图片，请重新选择")
        }

        // Use the platform decoder on Android 9+ for supported HEIF/HEIC,
        // AVIF, WebP variants and EXIF orientation; keep the bitmap in software.
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(temp)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val largestSide = maxOf(info.size.width, info.size.height)
                if (largestSide > 1280) {
                    val scale = 1280f / largestSide.toFloat()
                    decoder.setTargetSize(
                        (info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1)
                    )
                }
            }
        }

        // Android 7-8 fallback: downsample before allocating the bitmap.
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(temp.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalStateException("当前系统无法解码此图片格式，请另选 JPG、PNG 或 WebP 图片")
        }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1280) sample *= 2
        val options = android.graphics.BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return android.graphics.BitmapFactory.decodeFile(temp.absolutePath, options)
            ?: throw IllegalStateException("图片解码失败，请换一张图片重试")
    } finally {
        temp.delete()
    }
}

private fun prepareAvatarUpload(context: Context, uri: Uri): PreparedAvatar {
    val bitmap = try {
        decodeAvatarBitmap(context, uri)
    } catch (error: Exception) {
        throw IllegalStateException(error.message ?: "无法读取所选图片，请重新选择", error)
    }
    val output = java.io.ByteArrayOutputStream()
    var quality = 88
    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) {
        throw IllegalStateException("头像图片转换失败，请重新选择照片")
    }
    while (output.size() > 4 * 1024 * 1024 && quality > 58) {
        output.reset()
        quality -= 8
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) {
            throw IllegalStateException("头像图片压缩失败，请重新选择照片")
        }
    }
    if (output.size() > 4 * 1024 * 1024) throw IllegalStateException("头像图片过大，请选择较小的图片")
    if (output.size() <= 0) throw IllegalStateException("头像图片转换结果为空，请重试")
    return PreparedAvatar(bitmap, output.toByteArray())
}

internal object MediaUploadPolicy {
    const val SERVER_UPLOAD_PATH = "/v1/media/upload"
    const val STREAM_CONTENT_TYPE = "application/octet-stream"

    fun serverUploadUrl(baseUrl: String): String = baseUrl.trimEnd('/') + SERVER_UPLOAD_PATH

    fun shouldRetryHttpStatus(statusCode: Int): Boolean =
        statusCode in setOf(403, 408, 425, 429, 500, 502, 503, 504)
}

private data class ObjectStorageUploadResult(val statusCode: Int, val responseBody: String)

private class StorageUploadException(
    val statusCode: Int,
    message: String
) : IllegalStateException(message)

private fun storageUploadFailureMessage(label: String, statusCode: Int, responseBody: String): String {
    val jsonMessage = runCatching {
        JSONObject(responseBody).optString("message").takeIf { it.isNotBlank() && it != "null" }
    }.getOrNull()
    val storageStatus = runCatching {
        JSONObject(responseBody).optInt("storageStatus").takeIf { it > 0 }
    }.getOrNull()
    val code = Regex("<Code>([^<]+)</Code>", RegexOption.IGNORE_CASE)
        .find(responseBody)?.groupValues?.getOrNull(1)
    val xmlMessage = Regex("<Message>([^<]+)</Message>", RegexOption.IGNORE_CASE)
        .find(responseBody)?.groupValues?.getOrNull(1)
    val detail = jsonMessage
        ?: listOfNotNull(code, xmlMessage).joinToString("：")
            .ifBlank { responseBody.trim().replace(Regex("\\s+"), " ").take(180) }
    val upstream = storageStatus?.let { "（存储服务 HTTP " + it + "）" }.orEmpty()
    return label + "（HTTP " + statusCode + (if (detail.isBlank()) "" else "，" + detail + upstream) + "）"
}

private fun isRetryableAvatarUploadError(error: Throwable): Boolean {
    if (error is StorageUploadException) {
        return MediaUploadPolicy.shouldRetryHttpStatus(error.statusCode)
    }
    if (error is java.io.IOException || error is java.net.SocketTimeoutException) return true
    val message = error.message.orEmpty().lowercase(Locale.ROOT)
    return listOf(
        "408", "425", "429", "500", "502", "503", "504",
        "timeout", "timed out", "connection reset", "failed to connect",
        "rate limit", "retry in", "网络中断", "连接失败"
    ).any(message::contains)
}

// Avatars and chat camera photos use the same HTTP/1.1 upload path.
private suspend fun uploadBytesToStorage(
    session: CloudSession,
    fileName: String,
    contentType: String,
    bytes: ByteArray,
    label: String,
    onStatus: (String) -> Unit
): String {
    if (bytes.isEmpty()) throw IllegalStateException(label + "内容为空，请重新选择")
    var lastFailure: Throwable? = null
    for (attempt in 0 until 3) {
        try {
            onStatus(if (attempt == 0) "正在申请" + label + "上传地址…" else "正在重新申请" + label + "上传地址（第 " + (attempt + 1) + " 次）…")
            val signed = cloudRequest(
                "/v1/media/upload-url",
                session.accessToken,
                "POST",
                JSONObject().put("fileName", fileName).put("contentType", contentType).put("size", bytes.size),
                readTimeoutMs = 30000
            )
            val key = signed.getString("key")
            val uploadTicket = signed.optString("uploadTicket").takeIf { it.isNotBlank() && it != "null" }
                ?: throw IllegalStateException("服务器没有返回安全上传凭证，请稍后重试")
            val result = withContext(Dispatchers.IO) {
                val request = Request.Builder()
                    .url(MediaUploadPolicy.serverUploadUrl(API_BASE_URL))
                    .header("Authorization", "Bearer " + session.accessToken)
                    .header("X-Upload-Ticket", uploadTicket)
                    .header("X-Upload-Content-Type", contentType)
                    .put(bytes.toRequestBody(MediaUploadPolicy.STREAM_CONTENT_TYPE.toMediaTypeOrNull()))
                    .build()
                mediaUploadHttpClient.newCall(request).execute().use { response ->
                    ObjectStorageUploadResult(response.code, response.body?.string().orEmpty())
                }
            }
            if (result.statusCode in 200..299) {
                val storedKey = runCatching { JSONObject(result.responseBody).optString("key") }.getOrDefault("")
                if (storedKey == key) return key
                throw IllegalStateException("服务器没有确认文件保存成功，请重试")
            }
            throw StorageUploadException(
                result.statusCode,
                storageUploadFailureMessage(label + "服务器转存失败", result.statusCode, result.responseBody)
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!isRetryableAvatarUploadError(error) || attempt == 2) throw error
            lastFailure = error
        }
        onStatus(label + "上传线路暂时不稳定，正在自动重试…")
        delay(700L * (attempt + 1))
    }
    throw IllegalStateException(lastFailure?.message ?: label + "上传失败，请检查网络后重试", lastFailure)
}

// Gallery images, videos and files stream from an app-owned cache file to the
// authenticated API proxy, then the server streams each chunk to object storage.
private suspend fun uploadFileToStorage(
    session: CloudSession,
    fileName: String,
    contentType: String,
    file: java.io.File,
    onProgress: (Long, Long) -> Unit,
    onStatus: (String) -> Unit
): String {
    val fileSize = file.length()
    if (!file.isFile || fileSize <= 0L) throw IllegalStateException("文件为空，请重新选择")
    var lastFailure: Throwable? = null
    for (attempt in 0 until 3) {
        try {
            onStatus(if (attempt == 0) "正在申请上传地址…" else "正在重新申请上传地址（第 " + (attempt + 1) + " 次）…")
            val signed = cloudRequest(
                "/v1/media/upload-url",
                session.accessToken,
                "POST",
                JSONObject().put("fileName", fileName).put("contentType", contentType).put("size", fileSize),
                readTimeoutMs = 30000
            )
            val key = signed.getString("key")
            val uploadTicket = signed.optString("uploadTicket").takeIf { it.isNotBlank() && it != "null" }
                ?: throw IllegalStateException("服务器没有返回安全上传凭证，请稍后重试")
            val result = withContext(Dispatchers.IO) {
                onProgress(0L, fileSize)
                val body = ProgressFileRequestBody(file, MediaUploadPolicy.STREAM_CONTENT_TYPE.toMediaTypeOrNull(), onProgress)
                val request = Request.Builder()
                    .url(MediaUploadPolicy.serverUploadUrl(API_BASE_URL))
                    .header("Authorization", "Bearer " + session.accessToken)
                    .header("X-Upload-Ticket", uploadTicket)
                    .header("X-Upload-Content-Type", contentType)
                    .put(body)
                    .build()
                mediaUploadHttpClient.newCall(request).execute().use { response ->
                    ObjectStorageUploadResult(response.code, response.body?.string().orEmpty())
                }
            }
            if (result.statusCode in 200..299) {
                val storedKey = runCatching { JSONObject(result.responseBody).optString("key") }.getOrDefault("")
                if (storedKey == key) return key
                throw IllegalStateException("服务器没有确认文件保存成功，请重试")
            }
            throw StorageUploadException(
                result.statusCode,
                storageUploadFailureMessage("服务器转存文件失败", result.statusCode, result.responseBody)
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!isRetryableAvatarUploadError(error) || attempt == 2) throw error
            lastFailure = error
        }
        onStatus("上传线路暂时不稳定，正在重新申请安全上传地址…")
        delay(700L * (attempt + 1))
    }
    throw IllegalStateException(lastFailure?.message ?: "文件上传失败，请检查网络后重试", lastFailure)
}

private suspend fun uploadAvatarToStorage(
    session: CloudSession,
    prepared: PreparedAvatar,
    onStatus: (String) -> Unit
): String = uploadBytesToStorage(
    session = session,
    fileName = "profile-avatar.jpg",
    contentType = "image/jpeg",
    bytes = prepared.jpegBytes,
    label = "头像",
    onStatus = onStatus
)
@Composable
private fun ProfileEditorScreen(
    session: CloudSession,
    profileRefreshSignal: Int = 0,
    onBack: () -> Unit,
    onOpenQrCode: () -> Unit,
    onSaved: (String, String, String?) -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var displayName by remember(session.userId) { mutableStateOf(session.displayName) }
    var bio by remember(session.userId) { mutableStateOf(session.bio) }
    var gender by remember(session.userId) { mutableStateOf("") }
    var region by remember(session.userId) { mutableStateOf("") }
    var avatarUrl by remember(session.userId) { mutableStateOf(session.avatarUrl) }
    var selectedAvatar by remember { mutableStateOf<Bitmap?>(null) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var uploadingAvatar by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var editDialog by remember { mutableStateOf<String?>(null) }
    var editValue by remember { mutableStateOf("") }

    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && !uploadingAvatar && !saving) {
            scope.launch {
                uploadingAvatar = true
                notice = "正在处理头像图片…"
                try {
                    val prepared = withContext(Dispatchers.IO) { prepareAvatarUpload(context, uri) }
                    val key = uploadAvatarToStorage(session, prepared) { status ->
                        notice = status
                    }
                    notice = "照片已上传，正在同步账号资料…"
                    val uploadedAvatar = API_BASE_URL + "/v1/users/" + session.userId + "/avatar?key=" +
                        java.net.URLEncoder.encode(key, "UTF-8")
                    val updatedProfile = cloudRequest(
                        "/v1/me/avatar",
                        session.accessToken,
                        "PATCH",
                        JSONObject().put("avatarUrl", uploadedAvatar)
                    )
                    val savedUser = updatedProfile.optJSONObject("user")
                    savedUser?.let { user ->
                        displayName = user.optString("displayName", displayName)
                        bio = user.optString("bio", bio)
                        gender = user.optString("gender", gender)
                        region = user.optString("region", region)
                    }
                    val savedAvatar = savedUser?.optString("avatarUrl")
                        ?.takeIf { it.isNotBlank() && it != "null" } ?: uploadedAvatar
                    avatarUrl = savedAvatar
                    selectedAvatar = prepared.bitmap
                    withContext(Dispatchers.IO) {
                        AvatarBitmapCache.persist(
                            context.applicationContext,
                            AvatarBitmapCache.key(savedAvatar, session.accessToken),
                            savedAvatar,
                            prepared.bitmap
                        )
                    }
                    onSaved(displayName.trim(), bio.trim(), savedAvatar)
                    notice = "头像更换成功"
                } catch (e: Exception) {
                    notice = e.message ?: "头像上传失败"
                } finally {
                    uploadingAvatar = false
                }
            }
        }
    }

    LaunchedEffect(session.accessToken, profileRefreshSignal) {
        try {
            val data = cloudRequest("/v1/me", session.accessToken).optJSONObject("user")
            if (data != null) {
                displayName = data.optString("displayName", session.displayName)
                bio = data.optString("bio", session.bio)
                gender = data.optString("gender")
                region = data.optString("region")
                avatarUrl = data.optString("avatarUrl").takeIf { it.isNotBlank() && it != "null" }
                selectedAvatar = null
            }
        } catch (e: Exception) {
            notice = e.message ?: "资料加载失败"
        } finally {
            loading = false
        }
    }

    fun openEditor(field: String, currentValue: String) {
        editDialog = field
        editValue = currentValue
    }

    fun saveEditedField() {
        val field = editDialog ?: return
        val value = editValue.trim()
        if (value.isBlank() && field !in setOf("地区", "性别")) {
            notice = if (field == "名字") "名字不能为空" else "个性签名不能为空"
            return
        }
        val nextName = if (field == "名字") value.take(32) else displayName
        val nextBio = if (field == "签名") value.take(300) else bio
        val nextGender = if (field == "性别") {
            if (value == "未设置") "" else value
        } else gender
        val nextRegion = if (field == "地区") value.take(80) else region
        saving = true
        scope.launch {
            try {
                cloudRequest(
                    "/v1/me",
                    session.accessToken,
                    "PATCH",
                    JSONObject()
                        .put("displayName", nextName)
                        .put("bio", nextBio)
                        .put("gender", nextGender)
                        .put("region", nextRegion)
                        .put("avatarUrl", avatarUrl ?: JSONObject.NULL)
                )
                displayName = nextName
                bio = nextBio
                gender = nextGender
                region = nextRegion
                onSaved(nextName, nextBio, avatarUrl)
                editDialog = null
                notice = "${field}已保存"
            } catch (e: Exception) {
                notice = e.message ?: "保存失败"
            } finally {
                saving = false
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Color(0xFF101112))) {
        TopBar("个人资料", showBack = true, onBack = onBack)
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
            Column(Modifier.fillMaxWidth().background(Color(0xFF17191B))) {
                ProfileInfoRow(
                    title = "头像",
                    minHeight = 82.dp,
                    onClick = {
                        if (!uploadingAvatar && !saving) {
                            avatarPicker.launch(
                                androidx.activity.result.PickVisualMediaRequest(
                                    ActivityResultContracts.PickVisualMedia.ImageOnly
                                )
                            )
                        }
                    },
                    trailing = {
                        Avatar(
                            displayName,
                            48,
                            avatarColor(session.userId),
                            imageUrl = avatarUrl,
                            accessToken = session.accessToken,
                            bitmapOverride = selectedAvatar
                        )
                    }
                )
                ProfileInfoDivider()
                ProfileInfoRow(
                    title = "名字",
                    value = displayName,
                    onClick = { openEditor("名字", displayName) }
                )
                ProfileInfoDivider()
                ProfileInfoRow(
                    title = "性别",
                    value = gender.ifBlank { "未设置" },
                    onClick = { openEditor("性别", gender.ifBlank { "未设置" }) }
                )
                ProfileInfoDivider()
                ProfileInfoRow(
                    title = "地区",
                    value = region.ifBlank { "未设置" },
                    onClick = { openEditor("地区", region) }
                )
                ProfileInfoDivider()
                ProfileInfoRow(title = "夏小集号", value = session.identifier)
                ProfileInfoDivider()
                ProfileInfoRow(
                    title = "我的二维码",
                    onClick = onOpenQrCode,
                    trailing = { Text("▦", color = Color(0xFF8A8D90), fontSize = 22.sp) }
                )
                ProfileInfoDivider()
                ProfileInfoRow(title = "拍一拍", value = "")
                ProfileInfoDivider()
                ProfileInfoRow(
                    title = "签名",
                    value = bio.ifBlank { "未填写" },
                    onClick = { openEditor("签名", bio) }
                )
            }

            Spacer(Modifier.height(9.dp))
            Column(Modifier.fillMaxWidth().background(Color(0xFF17191B))) {
                ProfileInfoRow(title = "来电铃声", value = "默认铃声")
            }

            if (notice.isNotBlank()) {
                Text(
                    notice,
                    color = if (notice.contains("失败") || notice.contains("不能为空")) Color(0xFFD86B65) else Green,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
                )
            }
            if (uploadingAvatar || saving || loading) {
                Text(
                    when {
                        uploadingAvatar -> "头像上传中…"
                        saving -> "正在保存…"
                        else -> "正在加载资料…"
                    },
                    color = Sub,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                )
            }
        }
    }

    if (editDialog != null) {
        AlertDialog(
            onDismissRequest = { if (!saving) editDialog = null },
            title = { Text("修改" + editDialog.orEmpty()) },
            text = {
                if (editDialog == "性别") {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        listOf("男", "女", "其他", "未设置").forEach { option ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable(enabled = !saving) { editValue = option }
                                    .padding(vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = editValue == option,
                                    onClick = { editValue = option },
                                    enabled = !saving
                                )
                                Text(option, color = Ink, fontSize = 14.sp)
                            }
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = editValue,
                        onValueChange = {
                            editValue = it.take(
                                when (editDialog) {
                                    "名字" -> 32
                                    "地区" -> 80
                                    else -> 300
                                }
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = editDialog != "签名",
                        maxLines = if (editDialog == "签名") 5 else 1,
                        enabled = !saving,
                        placeholder = {
                            Text(
                                when (editDialog) {
                                    "名字" -> "请输入名字"
                                    "地区" -> "例如：新加坡 中央区"
                                    else -> "写一句个性签名"
                                }
                            )
                        }
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = !saving, onClick = { saveEditedField() }) {
                    Text(if (saving) "保存中…" else "保存")
                }
            },
            dismissButton = {
                TextButton(enabled = !saving, onClick = { editDialog = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun ProfileInfoRow(
    title: String,
    value: String = "",
    minHeight: androidx.compose.ui.unit.Dp = 62.dp,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val interaction = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Row(
        Modifier.fillMaxWidth().then(interaction).heightIn(min = minHeight).padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = Color(0xFFE4E5E6), fontSize = 16.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        if (trailing != null) {
            trailing()
        } else {
            Text(
                value,
                color = Color(0xFF898D91),
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 205.dp)
            )
        }
        Spacer(Modifier.width(8.dp))
        Text("›", color = Color(0xFF666A6E), fontSize = 22.sp)
    }
}

@Composable
private fun ProfileInfoDivider() {
    Box(
        Modifier.fillMaxWidth().padding(start = 24.dp).height(0.6.dp)
            .background(Color(0xFF252729))
    )
}

@Composable
private fun FavoritesScreen(session: CloudSession, onBack: () -> Unit) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var favorites by remember { mutableStateOf(emptyList<JSONObject>()) }
    var notice by remember { mutableStateOf("") }
    LaunchedEffect(session.accessToken) {
        try {
            val data = cloudRequest("/v1/favorites", session.accessToken)
            val array = data.optJSONArray("favorites") ?: JSONArray()
            favorites = buildList { for (i in 0 until array.length()) add(array.getJSONObject(i)) }
        } catch (e: Exception) { notice = e.message ?: "收藏加载失败" }
    }
    Column(Modifier.fillMaxSize().background(AppBg)) {
        TopBar("我的收藏", showBack = true, onBack = onBack)
        if (notice.isNotBlank()) Text(notice, color = Color(0xFFD84A43), fontSize = 12.sp, modifier = Modifier.padding(12.dp))
        if (favorites.isEmpty()) EmptyMessage("还没有收藏内容")
        else LazyColumn {
            items(favorites, key = { it.optString("id") }) { favorite ->
                Row(Modifier.fillMaxWidth().background(White).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(favorite.optString("kind"), color = Green, fontSize = 11.sp)
                        Text(favorite.optString("content"), color = Ink, fontSize = 14.sp)
                        Text(favorite.optString("createdAt").take(16).replace("T", " "), color = Sub, fontSize = 10.sp)
                    }
                    Text("删除", color = Color(0xFFD84A43), fontSize = 12.sp, modifier = Modifier.clickable {
                        scope.launch {
                            try {
                                cloudRequest("/v1/favorites/" + favorite.optString("id"), session.accessToken, "DELETE")
                                favorites = favorites.filterNot { it.optString("id") == favorite.optString("id") }
                            } catch (e: Exception) { notice = e.message ?: "删除失败" }
                        }
                    }.padding(8.dp))
                }
                DividerLine()
            }
        }
    }
}

@Composable
private fun SettingsScreen(
    prefs: android.content.SharedPreferences,
    storagePrefix: String,
    session: CloudSession,
    privacyRefreshSignal: Int = 0,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var notifications by remember { mutableStateOf(prefs.getBoolean(storagePrefix + "_notifications", true)) }
    var sounds by remember { mutableStateOf(prefs.getBoolean(storagePrefix + "_message_sounds", true)) }
    var privacy by remember { mutableStateOf(prefs.getBoolean(storagePrefix + "_profile_public", true)) }
    var privacyLoading by remember { mutableStateOf(true) }
    var privacySaving by remember { mutableStateOf(false) }
    var privacyNotice by remember { mutableStateOf("") }
    LaunchedEffect(session.accessToken, privacyRefreshSignal) {
        try {
            val profile = cloudRequest("/v1/me", session.accessToken).optJSONObject("user")
            if (profile != null) {
                val migrated = profile.optBoolean("profilePrivacyMigrated", true)
                if (!migrated) {
                    // Preserve the setting saved by older app versions on this
                    // device, but let the server atomically accept it only once.
                    val legacyChoice = privacy
                    val migration = cloudRequest(
                        "/v1/me/privacy/migrate",
                        session.accessToken,
                        "POST",
                        JSONObject().put("profilePublic", legacyChoice)
                    )
                    val migratedProfile = migration.optJSONObject("user") ?: profile
                    privacy = migratedProfile.optBoolean("profilePublic", legacyChoice)
                } else {
                    privacy = profile.optBoolean("profilePublic", true)
                }
                prefs.edit().putBoolean(storagePrefix + "_profile_public", privacy).apply()
                privacyNotice = ""
            }
        } catch (error: Exception) {
            privacyNotice = error.message ?: "隐私设置同步失败，当前显示的是本机缓存"
        } finally {
            privacyLoading = false
        }
    }
    var notificationPermissionMessage by remember { mutableStateOf("") }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationPermissionMessage = if (granted) {
            "系统通知权限已开启"
        } else {
            "系统通知权限未开启，后台消息和来电可能无法显示"
        }
    }
    val runtimeNotificationPermissionGranted = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    val systemNotificationsEnabled = runtimeNotificationPermissionGranted &&
        NotificationManagerCompat.from(context).areNotificationsEnabled()

    Column(Modifier.fillMaxSize().background(AppBg).verticalScroll(rememberScrollState())) {
        TopBar("设置", showBack = true, onBack = onBack)
        Column(Modifier.fillMaxWidth().background(White)) {
            SettingToggleRow("新消息通知", "允许应用显示消息提醒", notifications) { notifications = it; prefs.edit().putBoolean(storagePrefix + "_notifications", it).apply() }
            DividerLine()
            SettingToggleRow("消息提示音", "控制应用内消息提示音开关", sounds) { sounds = it; prefs.edit().putBoolean(storagePrefix + "_message_sounds", it).apply() }
            DividerLine()
            SettingToggleRow(
                "个人资料可见",
                if (privacySaving) "正在同步账号隐私设置…" else "关闭后，陌生人无法通过搜索发现你或查看头像；好友不受影响",
                privacy,
                enabled = !privacyLoading && !privacySaving
            ) { visible ->
                if (!privacyLoading && !privacySaving && visible != privacy) {
                    val previous = privacy
                    privacy = visible
                    privacySaving = true
                    privacyNotice = ""
                    scope.launch {
                        try {
                            val result = cloudRequest(
                                "/v1/me",
                                session.accessToken,
                                "PATCH",
                                JSONObject().put("profilePublic", visible)
                            )
                            val saved = result.optJSONObject("user")?.optBoolean("profilePublic", visible) ?: visible
                            privacy = saved
                            prefs.edit().putBoolean(storagePrefix + "_profile_public", saved).apply()
                            privacyNotice = if (saved) "资料可见范围已恢复为公开" else "隐私设置已同步，陌生人无法搜索或查看你的头像"
                        } catch (error: Exception) {
                            privacy = previous
                            privacyNotice = error.message ?: "保存失败，已恢复原设置"
                        } finally {
                            privacySaving = false
                        }
                    }
                }
            }
            if (privacyNotice.isNotBlank()) {
                Text(
                    privacyNotice,
                    color = if (privacyNotice.contains("失败") || privacyNotice.contains("无法")) Sub else Green,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
            }
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
                .background(White, RoundedCornerShape(18.dp)).padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!systemNotificationsEnabled) {
                Text(
                    notificationPermissionMessage.ifBlank { "系统通知权限尚未开启，允许后才能在后台显示消息和来电提醒。" },
                    color = Color(0xFFFFB46B),
                    fontSize = 12.sp
                )
                OutlinedButton(
                    onClick = {
                        if (Build.VERSION.SDK_INT >= 33 && !runtimeNotificationPermissionGranted) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            runCatching {
                                context.startActivity(
                                    Intent("android.settings.APP_NOTIFICATION_SETTINGS")
                                        .putExtra("android.provider.extra.APP_PACKAGE", context.packageName)
                                )
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("开启系统通知权限") }
            } else {
                Text("系统通知权限：已开启", color = Green, fontSize = 12.sp)
            }
        }
        Text("通知显示仍受 Android 系统权限和省电策略影响。", color = Sub, fontSize = 11.sp, modifier = Modifier.padding(16.dp))
        AppUpdateSettingsSection()
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Ink, fontSize = 14.sp)
            Text(subtitle, color = Sub, fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}
private fun createFriendQrBitmap(payload: String): Bitmap {
    val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 640, 640)
    val bitmap = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
    for (y in 0 until matrix.height) {
        for (x in 0 until matrix.width) {
            bitmap.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        }
    }
    return bitmap
}

private fun extractFriendIdentifier(rawValue: String): String? {
    val raw = rawValue.trim()
    if (raw.isBlank()) return null
    return runCatching {
        when {
            raw.startsWith("{") -> {
                val payload = JSONObject(raw)
                if (payload.optString("type") == "xiaxiaoji_friend") {
                    payload.optString("identifier").takeIf { it.isNotBlank() }
                } else null
            }
            raw.startsWith("xiaxiaoji://friend", ignoreCase = true) ->
                Uri.parse(raw).getQueryParameter("identifier")?.takeIf { it.isNotBlank() }
            raw.startsWith("http://", true) || raw.startsWith("https://", true) -> null
            else -> raw.takeIf { it.length in 2..100 && !it.contains(10.toChar()) }
        }
    }.getOrNull()
}

@Composable
private fun MyQrCodeScreen(session: CloudSession, onBack: () -> Unit) {
    val payload = remember(session.userId, session.identifier, session.displayName) {
        JSONObject()
            .put("type", "xiaxiaoji_friend")
            .put("userId", session.userId)
            .put("identifier", session.identifier)
            .put("displayName", session.displayName)
            .toString()
    }
    val qrBitmap = remember(payload) { runCatching { createFriendQrBitmap(payload) }.getOrNull() }
    Column(Modifier.fillMaxSize().background(AppBg)) {
        TopBar("我的二维码", showBack = true, onBack = onBack)
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 26.dp)
                .background(White, RoundedCornerShape(24.dp)).padding(horizontal = 22.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Avatar(session.displayName, 58, avatarColor(session.userId), imageUrl = session.avatarUrl, accessToken = session.accessToken)
            Spacer(Modifier.height(10.dp))
            Text(session.displayName, color = Ink, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
            Text("夏小集号：${session.identifier}", color = Sub, fontSize = 12.sp, modifier = Modifier.padding(top = 5.dp))
            Spacer(Modifier.height(22.dp))
            if (qrBitmap != null) {
                Image(
                    bitmap = qrBitmap.asImageBitmap(),
                    contentDescription = "夏小集好友二维码",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.size(244.dp).background(Color.White, RoundedCornerShape(12.dp)).padding(10.dp)
                )
            } else {
                Text("二维码生成失败，请稍后重试", color = Color(0xFFD84A43), fontSize = 12.sp)
            }
            Spacer(Modifier.height(18.dp))
            Text("扫一扫上面的二维码，加我为好友", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text("二维码仅用于夏小集好友识别", color = Sub, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        }
        Text("让每一次相遇，都从一次扫码开始。", color = Sub, fontSize = 11.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
    }
}

@Composable
private fun QrScanScreen(session: CloudSession, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scanning by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("扫描夏小集好友二维码，即可查找并添加好友") }
    var scannedFriend by remember { mutableStateOf<CloudFriend?>(null) }
    var sendingRequest by remember { mutableStateOf(false) }
    var manualIdentifier by remember { mutableStateOf("") }

    fun searchScannedIdentifier(identifier: String) {
        searching = true
        notice = "已识别账号，正在查找用户…"
        scope.launch {
            try {
                val encoded = java.net.URLEncoder.encode(identifier, "UTF-8")
                val data = cloudRequest("/v1/users/search?q=" + encoded, session.accessToken)
                val array = data.optJSONArray("users") ?: JSONArray()
                val matches = buildList {
                    for (index in 0 until array.length()) {
                        val item = array.getJSONObject(index)
                        add(CloudFriend(item.optString("id"), item.optString("identifier"), item.optString("displayName"), avatarUrl = item.optString("avatarUrl").takeIf { it.isNotBlank() && it != "null" }))
                    }
                }
                val target = matches.firstOrNull { it.identifier.equals(identifier, ignoreCase = true) }
                when {
                    target == null -> notice = "没有找到对应账号，请检查二维码是否属于夏小集"
                    target.id == session.userId -> notice = "这是你自己的二维码，无需添加自己"
                    else -> {
                        scannedFriend = target
                        notice = "已找到好友账号，请确认是否发送申请"
                    }
                }
            } catch (e: Exception) {
                notice = e.message ?: "识别账号失败，请重试"
            } finally {
                searching = false
            }
        }
    }

    fun startScan() {
        if (scanning || searching) return
        scanning = true
        notice = "正在打开扫码器…"
        runCatching {
            GmsBarcodeScanning.getClient(context).startScan()
                .addOnSuccessListener { barcode ->
                    scanning = false
                    val raw = barcode.rawValue.orEmpty()
                    val identifier = extractFriendIdentifier(raw)
                    if (identifier == null) {
                        notice = "这不是有效的夏小集好友二维码"
                    } else {
                        searchScannedIdentifier(identifier)
                    }
                }
                .addOnCanceledListener {
                    scanning = false
                    notice = "已取消扫码"
                }
                .addOnFailureListener { error ->
                    scanning = false
                    notice = error.message ?: "扫码服务暂不可用，请确认手机已安装并更新 Google Play 服务"
                }
        }.onFailure {
            scanning = false
            notice = it.message ?: "无法启动扫码器"
        }
    }

    Column(Modifier.fillMaxSize().background(AppBg)) {
        TopBar("扫一扫", showBack = true, onBack = onBack)
        Column(
            Modifier.fillMaxWidth().padding(20.dp).background(White, RoundedCornerShape(22.dp)).padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier.size(94.dp).background(PanelRaised, RoundedCornerShape(24.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text("▦", color = Green, fontSize = 52.sp)
            }
            Spacer(Modifier.height(14.dp))
            Text("扫码添加好友", color = Ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text("对准好友的夏小集二维码，识别后可确认发送好友申请", color = Sub, fontSize = 12.sp, textAlign = TextAlign.Center, lineHeight = 18.sp, modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(18.dp))
            Button(
                onClick = { startScan() },
                enabled = !scanning && !searching,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text(if (scanning) "正在打开…" else if (searching) "正在查找…" else "开始扫描二维码", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            Text(notice, color = if (scannedFriend != null) Green else Sub, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 14.dp))
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text("扫码无法使用？也可以输入对方夏小集号", color = Sub, fontSize = 11.sp)
            OutlinedTextField(
                value = manualIdentifier,
                onValueChange = { manualIdentifier = it },
                modifier = Modifier.fillMaxWidth().padding(top = 7.dp),
                singleLine = true,
                placeholder = { Text("输入夏小集号", color = Sub) }
            )
            Button(
                onClick = { searchScannedIdentifier(manualIdentifier.trim()) },
                enabled = manualIdentifier.trim().length >= 2 && !searching && !scanning,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
            ) {
                Text("查找账号")
            }
        }
        scannedFriend?.let { friend ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp).background(White, RoundedCornerShape(16.dp)).padding(15.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Avatar(friend.displayName, 48, avatarColor(friend.id), imageUrl = friend.avatarUrl, accessToken = session.accessToken)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(friend.displayName, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(friend.identifier, color = Sub, fontSize = 11.sp)
                }
                Button(
                    enabled = !sendingRequest,
                    onClick = {
                        sendingRequest = true
                        scope.launch {
                            try {
                                cloudRequest("/v1/friends/requests", session.accessToken, "POST", JSONObject().put("receiverId", friend.id))
                                notice = "已向 ${friend.displayName} 发送好友申请"
                                scannedFriend = null
                            } catch (e: Exception) {
                                notice = e.message ?: "好友申请发送失败"
                            } finally {
                                sendingRequest = false
                            }
                        }
                    }
                ) {
                    Text(if (sendingRequest) "发送中…" else "添加好友")
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("也可以在「好友」页面打开「我的二维码」，让别人扫描你。", color = Sub, fontSize = 11.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp))
    }
}

private data class NovelBookCard(val id: String, val title: String, val author: String, val description: String, val category: String, val chapterCount: Int)

@Composable
private fun NovelHomeScreen(session: CloudSession, onBack: () -> Unit, onOpenBook: (String) -> Unit, onOpenQimaoFreeBooks: () -> Unit) {
    var books by remember { mutableStateOf<List<NovelBookCard>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var notice by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    suspend fun load() {
        loading = true
        try {
            val path = "/v1/novels?limit=40" +
                (if (query.isBlank()) "" else "&q=" + java.net.URLEncoder.encode(query.trim(), "UTF-8")) +
                (if (category.isBlank()) "" else "&category=" + java.net.URLEncoder.encode(category, "UTF-8"))
            val response = cloudRequest(path, session.accessToken)
            val array = response.optJSONArray("books") ?: JSONArray()
            books = buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    add(NovelBookCard(item.optString("id"), item.optString("title"), item.optString("author"), item.optString("description"), item.optString("category"), item.optInt("chapterCount")))
                }
            }
            notice = if (books.isEmpty()) "目前还没有可在夏小集内阅读的已授权小说。平台接入状态请查看下方列表。" else null
        } catch (e: Exception) { notice = e.message ?: "小说书库加载失败" }
        finally { loading = false }
    }
    LaunchedEffect(session.userId) { load() }
    Column(Modifier.fillMaxSize().background(AppBg)) {
        TopBar("小说", showBack = true, onBack = onBack)
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(14.dp)).background(White)
                .clickable(onClick = onOpenQimaoFreeBooks).padding(15.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("七猫中文网 · 免费书库", color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text("官方免费作品筛选页，在夏小集内直接阅读", color = Sub, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                }
                Text("打开免费书库  ›", color = Color(0xFF222222), fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
        Text(
            "仅浏览官方标记为免费的作品；付费章节不会解锁，也不会绕过平台限制。",
            color = Sub, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp)
        )
        OutlinedTextField(value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), placeholder = { Text("搜索书名或作者") }, singleLine = true, trailingIcon = {
            TextButton(onClick = { scope.launch { load() } }) { Text("搜索") }
        })
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("全部", "玄幻", "仙侠", "都市", "言情", "悬疑", "科幻").forEach { label ->
                FilterChip(selected = (if (label == "全部") category.isBlank() else category == label), onClick = {
                    category = if (label == "全部") "" else label; scope.launch { load() }
                }, label = { Text(label) })
            }
        }

        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text("免费阅读来源", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("优先展示无需会员即可阅读的正版内容；广告支持的免费服务保留原平台规则。", color = Sub, fontSize = 11.sp, modifier = Modifier.padding(top = 3.dp, bottom = 8.dp))
            listOf(
                "七猫中文网免费区" to "已找到官方网页免费书库 · 可在夏小集内打开",
                "七猫免费小说 App 书库" to "广告支持免费阅读 · 暂无完整官方网页阅读入口",
                "番茄小说" to "网页有部分正文；全本免费阅读目前需官方 App",
                "起点读书" to "仅免费区与限时免费作品；VIP章节不解锁",
                "百度阅读" to "优先筛选官方免费书目 · 仍需逐项核验",
                "盐言故事" to "仅可阅读官方开放的免费内容"
            ).forEachIndexed { index, item ->
                Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text((index + 1).toString(), color = Sub, fontSize = 12.sp, modifier = Modifier.width(24.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.first, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(item.second, color = Sub, fontSize = 11.sp)
                    }
                    Text("未授权", color = Sub, fontSize = 11.sp)
                }
                if (index < 5) HorizontalDivider(color = Line)
            }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        if (notice != null) Text(notice!!, color = Sub, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().padding(24.dp))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(books, key = { it.id }) { book ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(White).clickable { onOpenBook(book.id) }.padding(14.dp)) {
                    Text(book.title, color = Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text(book.author + " · " + book.category + " · " + book.chapterCount + "章", color = Sub, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                    if (book.description.isNotBlank()) Text(book.description, color = Sub, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun QimaoFreeBooksScreen(onBack: () -> Unit) {
    val webViewState = remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loadFailed by remember { mutableStateOf(false) }

    BackHandler {
        val current = webViewState.value
        if (current != null && current.canGoBack()) current.goBack() else onBack()
    }

    Column(Modifier.fillMaxSize().background(AppBg)) {
        Row(
            Modifier.fillMaxWidth().background(White).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("‹ 返回", color = Ink, fontSize = 15.sp, modifier = Modifier.clickable {
                val current = webViewState.value
                if (current != null && current.canGoBack()) current.goBack() else onBack()
            })
            Text("七猫中文网 · 免费书库", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            Text("官方来源", color = Sub, fontSize = 11.sp)
        }
        Text(
            "这里打开的是七猫官方网页的免费作品筛选页。夏小集不复制或缓存正文，不屏蔽广告，不解锁 VIP 内容。",
            color = Sub, fontSize = 11.sp,
            modifier = Modifier.fillMaxWidth().background(White).padding(start = 16.dp, end = 16.dp, bottom = 10.dp)
        )
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (loadFailed) {
            Text("网页暂时无法加载。请检查网络后重试。", color = Sub, fontSize = 13.sp,
                modifier = Modifier.fillMaxWidth().padding(16.dp))
        }
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = { context ->
                WebView(context).apply {
                    webViewState.value = this
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.loadsImagesAutomatically = true
                    settings.javaScriptCanOpenWindowsAutomatically = false
                    settings.setSupportMultipleWindows(false)
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    setBackgroundColor(android.graphics.Color.WHITE)
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                            val uri = request?.url ?: return true
                            val host = uri.host.orEmpty().lowercase()
                            return uri.scheme != "https" || !(host == "wtzw.com" || host.endsWith(".wtzw.com"))
                        }
                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                            loading = true
                            loadFailed = false
                        }
                        override fun onPageFinished(view: WebView?, url: String?) {
                            loading = false
                        }
                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: android.webkit.WebResourceError?
                        ) {
                            if (request?.isForMainFrame == true) {
                                loading = false
                                loadFailed = true
                            }
                        }
                    }
                    loadUrl("https://www.wtzw.com/shuku.html?is_vip=0")
                }
            },
            update = { view ->
                if (webViewState.value !== view) webViewState.value = view
            }
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewState.value?.let { view ->
                view.stopLoading()
                view.webViewClient = WebViewClient()
                view.destroy()
            }
            webViewState.value = null
        }
    }
}

@Composable
private fun NovelDetailScreen(session: CloudSession, bookId: String, onBack: () -> Unit, onRead: (Int) -> Unit) {
    var title by remember { mutableStateOf("小说详情") }
    var author by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var chapters by remember { mutableStateOf<List<Pair<Int, String>>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var notice by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(bookId) {
        try {
            val detail = cloudRequest("/v1/novels/" + bookId, session.accessToken).getJSONObject("book")
            title = detail.optString("title"); author = detail.optString("author"); description = detail.optString("description")
            val list = cloudRequest("/v1/novels/" + bookId + "/chapters", session.accessToken).optJSONArray("chapters") ?: JSONArray()
            chapters = buildList { for (i in 0 until list.length()) { val c = list.optJSONObject(i) ?: continue; add(c.optInt("chapterNumber") to c.optString("title")) } }
        } catch (e: Exception) { notice = e.message ?: "加载小说详情失败" } finally { loading = false }
    }
    Column(Modifier.fillMaxSize().background(AppBg)) {
        TopBar(title, showBack = true, onBack = onBack)
        Column(Modifier.fillMaxWidth().background(White).padding(18.dp)) {
            Text(title, color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(author, color = Sub, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            Text(description, color = Ink, fontSize = 14.sp, modifier = Modifier.padding(top = 12.dp))
            Button(onClick = { scope.launch { runCatching { cloudRequest("/v1/novels/" + bookId + "/shelf", session.accessToken, "POST", JSONObject()) }.onSuccess { notice = "已加入书架" }.onFailure { notice = it.message } } }) { Text("加入书架") }
        }
        Text("目录", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(16.dp))
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (notice != null) Text(notice!!, color = Sub, modifier = Modifier.padding(horizontal = 16.dp))
        LazyColumn { items(chapters) { chapter ->
            Row(Modifier.fillMaxWidth().clickable { onRead(chapter.first) }.padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("第" + chapter.first + "章  " + chapter.second, color = Ink, modifier = Modifier.weight(1f)); Text("›", color = Sub)
            }; HorizontalDivider(color = Line)
        } }
    }
}

@Composable
private fun NovelReaderScreen(session: CloudSession, bookId: String, chapterNumber: Int, onBack: () -> Unit, onChapterChange: (Int) -> Unit) {
    var title by remember(chapterNumber) { mutableStateOf("正在加载章节…") }
    var content by remember(chapterNumber) { mutableStateOf("") }
    var error by remember(chapterNumber) { mutableStateOf<String?>(null) }
    LaunchedEffect(bookId, chapterNumber) {
        try {
            val chapter = cloudRequest("/v1/novels/" + bookId + "/chapters/" + chapterNumber, session.accessToken).getJSONObject("chapter")
            title = chapter.optString("title"); content = chapter.optString("content")
            cloudRequest("/v1/novels/" + bookId + "/progress", session.accessToken, "PUT", JSONObject().put("chapterId", chapter.optString("id")).put("chapterNumber", chapterNumber).put("paragraphIndex", 0))
        } catch (e: Exception) { error = e.message ?: "章节加载失败" }
    }
    Column(Modifier.fillMaxSize().background(Color(0xFFF4F0E8))) {
        Row(Modifier.fillMaxWidth().background(Color(0xFFEAE4D8)).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("‹ 返回", color = Color(0xFF34312C), modifier = Modifier.clickable { onBack() })
            Text(title, color = Color(0xFF34312C), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
            Text("目录", color = Color(0xFF34312C), modifier = Modifier.clickable { onBack() })
        }
        if (error != null) Text(error!!, color = Color.Red, modifier = Modifier.padding(20.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 22.dp)) {
            Text(title, color = Color(0xFF28251F), fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 20.dp))
            Text(content, color = Color(0xFF302D27), fontSize = 18.sp, lineHeight = 32.sp)
        }
        Row(Modifier.fillMaxWidth().background(Color(0xFFEAE4D8)).padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { if (chapterNumber > 1) onChapterChange(chapterNumber - 1) }) { Text("上一章") }
            TextButton(onClick = { onChapterChange(chapterNumber + 1) }) { Text("下一章") }
        }
    }
}

@Composable
private fun SimpleDetailScreen(title: String, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().background(AppBg)) {
        TopBar(title, showBack = true, onBack = onBack)
        LocalPreviewNote()
        Column(Modifier.fillMaxSize().background(White).padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(title, color = Ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            Text("这一模块的原生页面入口已建立，具体服务尚未接入。", color = Sub, fontSize = 13.sp)
        }
    }
}

@Composable
private fun MoreActionsPanel(onAction: (String) -> Unit) {
    val actions = listOf(
        "语音通话" to "☎",
        "视频通话" to "▣",
        "位置" to "⌖",
        "文件" to "▤",
        "拍摄" to "◉",
        "屏幕共享" to "▣",
        "一起听歌" to "♫",
        "相册" to "▧"
    )
    Column(
        Modifier.fillMaxWidth().background(Color(0xFF151A1F)).padding(horizontal = 12.dp, vertical = 13.dp)
    ) {
        actions.chunked(4).forEach { rowItems ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                rowItems.forEach { (title, symbol) ->
                    Column(
                        Modifier.weight(1f).height(104.dp).clip(RoundedCornerShape(13.dp))
                            .clickable { onAction(title) }.padding(vertical = 7.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            Modifier.size(54.dp).background(Color(0xFF293139), RoundedCornerShape(14.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(symbol, color = Color(0xFFE4E9EC), fontSize = 24.sp, fontWeight = FontWeight.Medium)
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(title, color = Color(0xFFD1D8DD), fontSize = 11.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}
@Composable
private fun VoiceRecordingOverlay(
    gestureMode: String,
    elapsedSeconds: Int,
    onCancel: () -> Unit,
    onConvertToText: () -> Unit
) {
    Box(Modifier.fillMaxSize().background(Color(0xD9080A0D))) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.weight(0.65f))
            Surface(
                color = Color(0xFF35B982),
                shape = RoundedCornerShape(25.dp),
                modifier = Modifier.size(width = 174.dp, height = 118.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        listOf(8, 13, 21, 15, 28, 37, 24, 42, 31, 19, 34, 23, 12, 7).forEach { bar ->
                            Box(
                                Modifier.padding(horizontal = 1.5.dp).width(3.dp).height(bar.dp)
                                    .background(Color(0xFF175A42), RoundedCornerShape(50))
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("正在收集你的声音", color = Color(0xFF15543E), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.height(22.dp))
            Text(
                when (gestureMode) {
                    "CANCEL" -> "松手 取消录音"
                    "TEXT" -> "松手转为文字"
                    else -> "松手 发送语音"
                },
                color = if (gestureMode == "TEXT") Color(0xFF8BE4B7) else Color(0xFFE7EAED),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text("${elapsedSeconds}″", color = Color(0xFFAEB7BE), fontSize = 13.sp, modifier = Modifier.padding(top = 7.dp))
            Spacer(Modifier.height(8.dp))
            Text(
                if (gestureMode == "TEXT") "识别后放入输入框，不会自动发送"
                else "向左滑动取消  ·  向右滑动转文字",
                color = Color(0xFF929DA6),
                fontSize = 11.sp
            )
            Spacer(Modifier.weight(1f))
            Row(
                Modifier.fillMaxWidth().padding(bottom = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    color = if (gestureMode == "CANCEL") Color(0xFF713D43) else Color(0xFF252A30),
                    shape = RoundedCornerShape(60.dp),
                    modifier = Modifier.weight(1f).height(82.dp).clickable(onClick = onCancel)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("取消", color = if (gestureMode == "CANCEL") Color.White else Color(0xFFD6DCE1), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Surface(
                    color = if (gestureMode == "TEXT") Color(0xFF2B7658) else Color(0xFF252A30),
                    shape = RoundedCornerShape(60.dp),
                    modifier = Modifier.weight(1f).height(82.dp).clickable(onClick = onConvertToText)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("转文字", color = if (gestureMode == "TEXT") Color.White else Color(0xFFD6DCE1), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun MainTabGlyph(tab: MainTab, tint: Color) {
    Canvas(Modifier.size(25.dp)) {
        val sw = 1.8.dp.toPx()
        val w = size.width
        val h = size.height
        when (tab) {
            MainTab.Messages -> {
                drawRoundRect(
                    tint,
                    topLeft = Offset(w * 0.10f, h * 0.12f),
                    size = Size(w * 0.80f, h * 0.62f),
                    cornerRadius = CornerRadius(w * 0.16f),
                    style = Stroke(sw)
                )
                drawLine(tint, Offset(w * 0.28f, h * 0.72f), Offset(w * 0.19f, h * 0.91f), sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.19f, h * 0.91f), Offset(w * 0.48f, h * 0.72f), sw, cap = StrokeCap.Round)
            }
            MainTab.Contacts -> {
                drawCircle(tint, radius = w * 0.15f, center = Offset(w * 0.40f, h * 0.28f), style = Stroke(sw))
                drawArc(tint, 205f, 130f, false, Offset(w * 0.12f, h * 0.43f), Size(w * 0.60f, h * 0.48f), style = Stroke(sw))
                drawCircle(tint, radius = w * 0.10f, center = Offset(w * 0.75f, h * 0.40f), style = Stroke(sw))
            }
            MainTab.Discover -> {
                drawCircle(tint, radius = w * 0.35f, center = Offset(w * 0.50f, h * 0.50f), style = Stroke(sw))
                drawLine(tint, Offset(w * 0.50f, h * 0.50f), Offset(w * 0.72f, h * 0.26f), sw, cap = StrokeCap.Round)
                drawCircle(tint, radius = w * 0.045f, center = Offset(w * 0.50f, h * 0.50f))
            }
            MainTab.Assistant -> {
                val cx = w * 0.50f
                val cy = h * 0.50f
                drawLine(tint, Offset(cx, h * 0.06f), Offset(cx, h * 0.34f), sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(cx, h * 0.66f), Offset(cx, h * 0.94f), sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.06f, cy), Offset(w * 0.34f, cy), sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.66f, cy), Offset(w * 0.94f, cy), sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.18f, h * 0.18f), Offset(w * 0.38f, h * 0.38f), sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.62f, h * 0.62f), Offset(w * 0.82f, h * 0.82f), sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.82f, h * 0.18f), Offset(w * 0.62f, h * 0.38f), sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.38f, h * 0.62f), Offset(w * 0.18f, h * 0.82f), sw, cap = StrokeCap.Round)
            }
            MainTab.Me -> {
                drawCircle(tint, radius = w * 0.15f, center = Offset(w * 0.50f, h * 0.27f), style = Stroke(sw))
                drawArc(tint, 200f, 140f, false, Offset(w * 0.15f, h * 0.42f), Size(w * 0.70f, h * 0.52f), style = Stroke(sw))
            }
        }
    }
}

@Composable
private fun BottomNavigationBar(selected: MainTab, onSelect: (MainTab) -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(62.dp).background(Color(0xFF121212)).padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceAround,
        verticalAlignment = Alignment.CenterVertically
    ) {
        MainTab.values().forEach { tab ->
            val active = selected == tab
            Column(
                Modifier.weight(1f).fillMaxHeight().clickable { onSelect(tab) },
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                MainTabGlyph(tab, if (active) Green else Color(0xFF8A8A8A))
                Spacer(Modifier.height(3.dp))
                Text(tab.title, color = if (active) Green else Color(0xFF8A8A8A), fontSize = 11.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

private object AvatarBitmapCache {
    private const val MAX_DISK_CACHE_BYTES = 64L * 1024L * 1024L

    private val maxCacheKb = ((Runtime.getRuntime().maxMemory() / 1024L) / 12L)
        .coerceIn(4L * 1024L, 24L * 1024L)
        .toInt()

    private val memory = object : android.util.LruCache<String, Bitmap>(maxCacheKb) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    private val requestLocks = ConcurrentHashMap<String, Mutex>()

    fun key(imageUrl: String?, accessToken: String?): String? {
        if (imageUrl.isNullOrBlank()) return null
        return "$imageUrl|${accessToken?.hashCode() ?: 0}"
    }

    fun get(key: String?): Bitmap? = key?.let(memory::get)

    fun put(key: String?, bitmap: Bitmap): Bitmap {
        if (key.isNullOrBlank() || bitmap.isRecycled) return bitmap
        val maxEdge = 384
        val largestSide = maxOf(bitmap.width, bitmap.height)
        val cachedBitmap = if (largestSide > maxEdge) {
            val scale = maxEdge.toFloat() / largestSide.toFloat()
            runCatching {
                Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale).toInt().coerceAtLeast(1),
                    (bitmap.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            }.getOrDefault(bitmap)
        } else bitmap
        memory.put(key, cachedBitmap)
        return cachedBitmap
    }

    private fun diskFile(context: Context, imageUrl: String): java.io.File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(imageUrl.toByteArray(Charsets.UTF_8))
        val name = digest.joinToString("") { byte -> "%02x".format(byte) }
        val directory = java.io.File(context.noBackupFilesDir, "avatar-cache")
        return java.io.File(directory, "$name.jpg")
    }

    private fun writeDiskCache(context: Context, imageUrl: String, bitmap: Bitmap) {
        if (bitmap.isRecycled) return
        runCatching {
            val target = diskFile(context, imageUrl)
            val directory = target.parentFile ?: return
            if (!directory.exists() && !directory.mkdirs()) return
            val temporary = java.io.File(directory, target.name + ".tmp")
            val wrote = temporary.outputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 88, output)
            }
            if (wrote && temporary.length() > 0L) {
                if (target.exists()) target.delete()
                if (!temporary.renameTo(target)) temporary.delete()
                target.setLastModified(System.currentTimeMillis())
            } else {
                temporary.delete()
            }

            val cachedFiles = directory.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".jpg") }
                ?.sortedBy { it.lastModified() }
                .orEmpty()
            var totalBytes = cachedFiles.sumOf { it.length() }
            for (file in cachedFiles) {
                if (totalBytes <= MAX_DISK_CACHE_BYTES) break
                val length = file.length()
                if (file.delete()) totalBytes -= length
            }
        }
    }

    fun persist(context: Context, key: String?, imageUrl: String, bitmap: Bitmap) {
        val cached = put(key, bitmap)
        writeDiskCache(context.applicationContext, imageUrl, cached)
    }

    suspend fun load(context: Context, key: String, imageUrl: String, accessToken: String?): Bitmap? {
        memory.get(key)?.let { return it }
        val lock = requestLocks.getOrPut(key) { Mutex() }
        return try {
            lock.withLock {
                memory.get(key)?.let { return@withLock it }
                withContext(Dispatchers.IO) {
                    val appContext = context.applicationContext
                    val file = diskFile(appContext, imageUrl)
                    val diskBitmap = if (file.isFile) {
                        runCatching { android.graphics.BitmapFactory.decodeFile(file.absolutePath) }
                            .getOrNull()
                            ?.also { file.setLastModified(System.currentTimeMillis()) }
                    } else null

                    val image = diskBitmap ?: runCatching {
                        val connection = java.net.URL(imageUrl).openConnection() as java.net.HttpURLConnection
                        try {
                            connection.connectTimeout = 7000
                            connection.readTimeout = 10000
                            connection.useCaches = true
                            connection.setRequestProperty("Accept", "image/*")
                            if (!accessToken.isNullOrBlank()) {
                                connection.setRequestProperty("Authorization", "Bearer $accessToken")
                            }
                            if (connection.responseCode !in 200..299) null
                            else if (connection.contentLengthLong > 8L * 1024 * 1024) null
                            else connection.inputStream.use { android.graphics.BitmapFactory.decodeStream(it) }
                        } finally {
                            connection.disconnect()
                        }
                    }.getOrNull()

                    image?.let {
                        val cached = put(key, it)
                        if (diskBitmap == null) writeDiskCache(appContext, imageUrl, cached)
                        cached
                    }
                }
            }
        } finally {
            if (!lock.isLocked) requestLocks.remove(key, lock)
        }
    }
}

@Composable
private fun Avatar(
    text: String,
    size: Int,
    color: Color,
    imageUrl: String? = null,
    accessToken: String? = null,
    bitmapOverride: Bitmap? = null
) {
    val context = LocalContext.current
    val cacheKey = remember(imageUrl, accessToken) { AvatarBitmapCache.key(imageUrl, accessToken) }
    var remoteBitmap by remember(cacheKey) {
        mutableStateOf(AvatarBitmapCache.get(cacheKey))
    }
    LaunchedEffect(cacheKey, imageUrl, accessToken) {
        val url = imageUrl
        val key = cacheKey
        if (url.isNullOrBlank() || key == null) {
            remoteBitmap = null
        } else {
            val cached = AvatarBitmapCache.get(key)
            remoteBitmap = cached ?: AvatarBitmapCache.load(context.applicationContext, key, url, accessToken)
        }
    }
    val bitmap = bitmapOverride ?: remoteBitmap
    Box(
        Modifier.size(size.dp).background(color, CircleShape).clip(CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "$text 的头像",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clip(CircleShape)
            )
        } else {
            Text(text.take(1), color = Color.White, fontSize = (size / 2.5).sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun DividerLine() {
    HorizontalDivider(color = Line, thickness = 0.7.dp)
}

@Composable
private fun EmptyMessage(text: String) {
    Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) {
        Text(text, color = Sub, fontSize = 13.sp)
    }
}

private fun avatarColor(key: String): Color {
    val colors = listOf(Color(0xFF347A68), Color(0xFF6F668D), Color(0xFF9A735A), Color(0xFF426E8A), Color(0xFF8B8060))
    return colors[(key.hashCode().absoluteValueCompat()) % colors.size]
}

private fun Int.absoluteValueCompat(): Int = if (this == Int.MIN_VALUE) 0 else kotlin.math.abs(this)


/*
 * Local persistence for the first usable Android build.
 * This is device-only storage, not a replacement for a synced server database.
 */
private fun loadConversations(prefs: android.content.SharedPreferences, storageKey: String = "conversations"): List<Conversation> {
    val raw = prefs.getString(storageKey, null) ?: return initialConversations
    return runCatching {
        val array = JSONArray(raw)
        buildList {
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                add(
                    Conversation(
                        id = item.optString("id"),
                        name = item.optString("name"),
                        preview = item.optString("preview"),
                        time = item.optString("time"),
                        avatar = item.optString("avatar"),
                        unread = item.optInt("unread"),
                        group = item.optBoolean("group")
                    )
                )
            }
        }.ifEmpty { initialConversations }
    }.getOrDefault(initialConversations)
}

private fun encodeConversations(items: List<Conversation>): String {
    val array = JSONArray()
    items.forEach { item ->
        array.put(
            JSONObject()
                .put("id", item.id)
                .put("name", item.name)
                .put("preview", item.preview)
                .put("time", item.time)
                .put("avatar", item.avatar)
                .put("unread", item.unread)
                .put("group", item.group)
                .put("avatarUrl", item.avatarUrl)
        )
    }
    return array.toString()
}

private fun loadMessages(prefs: android.content.SharedPreferences, storageKey: String = "messages"): Map<String, List<ChatMessage>> {
    val raw = prefs.getString(storageKey, null) ?: return initialMessages
    return runCatching {
        val root = JSONObject(raw)
        val result = mutableMapOf<String, List<ChatMessage>>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val array = root.optJSONArray(key) ?: JSONArray()
            val messages = buildList {
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    add(
                        ChatMessage(
                            text = item.optString("text"),
                            fromMe = item.optBoolean("fromMe"),
                            time = item.optString("time")
                        )
                    )
                }
            }
            result[key] = messages
        }
        if (result.isEmpty()) initialMessages else result
    }.getOrDefault(initialMessages)
}

private fun encodeMessages(items: Map<String, List<ChatMessage>>): String {
    val root = JSONObject()
    items.forEach { (key, messages) ->
        val array = JSONArray()
        messages.forEach { message ->
            array.put(
                JSONObject()
                    .put("text", message.text)
                    .put("fromMe", message.fromMe)
                    .put("time", message.time)
            )
        }
        root.put(key, array)
    }
    return root.toString()
}


private fun inferChatMessageType(content: String, storedType: String): String {
    if (storedType != "TEXT") return storedType
    return when {
        content.startsWith("位置：") -> "LOCATION"
        content.startsWith("一起听歌邀请：") -> "MUSIC_INVITE"
        else -> storedType
    }
}

private fun parseMessageContent(content: String, type: String): Pair<String, String?> {
    if (type !in setOf("IMAGE", "VIDEO", "VOICE", "FILE") || !content.startsWith("[[media:") || !content.endsWith("]]")) return content to null
    val body = content.removePrefix("[[media:").removeSuffix("]]")
    val separator = body.indexOf("|")
    if (separator <= 0) return content to null
    val key = body.substring(0, separator)
    val name = body.substring(separator + 1)
    val label = when (type) {
        "IMAGE" -> "图片：$name"
        "VOICE" -> {
            val seconds = Regex("voice_(\\d+)s", RegexOption.IGNORE_CASE).find(name)?.groupValues?.getOrNull(1)
            if (seconds != null) "语音消息 · ${seconds}″" else "语音：$name"
        }
        "VIDEO" -> "视频：$name"
        else -> "文件：$name"
    }
    return label to key
}

private fun parseCloudMoment(item: JSONObject): Moment {
    val author = item.optJSONObject("author")
    val commentArray = item.optJSONArray("comments") ?: JSONArray()
    val comments = buildList {
        for (i in 0 until commentArray.length()) {
            val comment = commentArray.optJSONObject(i) ?: continue
            val user = comment.optJSONObject("user")
            add((user?.optString("displayName") ?: "用户") + "：" + comment.optString("content"))
        }
    }
    return Moment(
        id = item.optString("id"),
        name = author?.optString("displayName") ?: "夏小集用户",
        avatar = author?.optString("displayName")?.take(1) ?: "夏",
        avatarUrl = author?.optString("avatarUrl")?.takeIf { !it.isNullOrBlank() && it != "null" },
        text = item.optString("content"),
        time = item.optString("createdAt").take(16).replace("T", " "),
        likes = item.optInt("likeCount"),
        liked = item.optBoolean("likedByMe"),
        comments = comments
    )
}

private fun loadMoments(prefs: android.content.SharedPreferences, storageKey: String = "moments"): List<Moment> {
    val raw = prefs.getString(storageKey, null) ?: return initialMoments
    return runCatching {
        val array = JSONArray(raw)
        buildList {
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                val commentArray = item.optJSONArray("comments") ?: JSONArray()
                val comments = buildList {
                    for (j in 0 until commentArray.length()) add(commentArray.optString(j))
                }
                add(
                    Moment(
                        id = item.optString("id", "local-$i"),
                        name = item.optString("name"),
                        avatar = item.optString("avatar"),
                        text = item.optString("text"),
                        time = item.optString("time"),
                        likes = item.optInt("likes"),
                        liked = item.optBoolean("liked"),
                        comments = comments
                    )
                )
            }
        }.ifEmpty { initialMoments }
    }.getOrDefault(initialMoments)
}

private fun encodeMoments(items: List<Moment>): String {
    val array = JSONArray()
    items.forEach { moment ->
        val comments = JSONArray()
        moment.comments.forEach { comments.put(it) }
        array.put(
            JSONObject()
                .put("id", moment.id)
                .put("name", moment.name)
                .put("avatar", moment.avatar)
                .put("text", moment.text)
                .put("time", moment.time)
                .put("likes", moment.likes)
                .put("liked", moment.liked)
                .put("comments", comments)
        )
    }
    return array.toString()
}

private val initialMoments = listOf(
    Moment("demo-1", "林间晚风", "林", "把忙碌放慢一点，给生活留一点空白。", "今天 09:42", 3),
    Moment("demo-2", "小周", "周", "周末想去海边走走，看看日落。", "昨天 18:20", 6),
    Moment("demo-3", "夏小集体验账号", "夏", "不求满世界相识，只愿一颗真心相知。", "昨天 12:06", 2)
)

