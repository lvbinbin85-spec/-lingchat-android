package com.lingchat.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.PixelCopy
import android.view.View
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import livekit.org.webrtc.Camera1Enumerator
import livekit.org.webrtc.Camera2Enumerator
import livekit.org.webrtc.CameraEnumerator
import livekit.org.webrtc.CameraVideoCapturer
import livekit.org.webrtc.DefaultVideoDecoderFactory
import livekit.org.webrtc.DefaultVideoEncoderFactory
import livekit.org.webrtc.EglBase
import livekit.org.webrtc.EglRenderer
import livekit.org.webrtc.IceCandidate
import livekit.org.webrtc.MediaConstraints
import livekit.org.webrtc.MediaStream
import livekit.org.webrtc.PeerConnection
import livekit.org.webrtc.PeerConnectionFactory
import livekit.org.webrtc.RtpReceiver
import livekit.org.webrtc.RtpTransceiver
import livekit.org.webrtc.StatsObserver
import livekit.org.webrtc.StatsReport
import livekit.org.webrtc.SdpObserver
import livekit.org.webrtc.SessionDescription
import io.livekit.android.renderer.TextureViewRenderer
import livekit.org.webrtc.RendererCommon
import livekit.org.webrtc.SurfaceTextureHelper
import livekit.org.webrtc.VideoFrame
import livekit.org.webrtc.CapturerObserver
import livekit.org.webrtc.VideoSink
import livekit.org.webrtc.VideoTrack
import livekit.org.webrtc.audio.JavaAudioDeviceModule
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger

private val CallBg = Color(0xFF111418)
private val CallText = Color(0xFFF2F4F5)
private val CallSub = Color(0xFF9AA3AB)
private val CallAccent = Color(0xFF35C98A)

internal class P2pCallClient(
    context: Context,
    private val callId: String,
    private val signalingUrl: String,
    private val signalToken: String,
    private val iceServersJson: String,
    private val isCaller: Boolean,
    private val isVideo: Boolean,
    private val onState: (String) -> Unit,
    private val onRemoteEnded: () -> Unit,
    private val onRemoteVideo: (VideoTrack?) -> Unit,
    private val onLocalVideo: (VideoTrack?) -> Unit,
    private val onLocalVideoDiagnostic: (String) -> Unit,
    private val onRemoteVideoDiagnostic: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val httpClient = OkHttpClient.Builder()
        .pingInterval(25, TimeUnit.SECONDS)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    private val egl = EglBase.create()
    private val pendingCandidates = CopyOnWriteArrayList<IceCandidate>()
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val previousAudioMode = audioManager.mode
    private val previousSpeakerState = audioManager.isSpeakerphoneOn
    private var factory: PeerConnectionFactory? = null
    private var audioDeviceModule: JavaAudioDeviceModule? = null
    private var peerConnection: PeerConnection? = null
    private var audioSource: livekit.org.webrtc.AudioSource? = null
    private var audioTrack: livekit.org.webrtc.AudioTrack? = null
    private var videoSource: livekit.org.webrtc.VideoSource? = null
    private var localTrack: VideoTrack? = null
    private var cameraCapturer: livekit.org.webrtc.VideoCapturer? = null
    private var textureHelper: SurfaceTextureHelper? = null
    private var monitoredRemoteVideo: VideoTrack? = null
    private val localCameraFrames = AtomicLong(0)
    private val remoteVideoFrames = AtomicLong(0)
    private val localRendererDisplayed = AtomicBoolean(false)
    private val remoteRendererDisplayed = AtomicBoolean(false)
    private val localFrameMonitor = object : VideoSink {
        override fun onFrame(frame: VideoFrame) {
            val count = localCameraFrames.incrementAndGet()
            if (count == 1L) {
                mainHandler.removeCallbacks(cameraCaptureWatchdog)
                publishState("本机摄像头已输出第一帧，正在发送视频")
            }
            if (count == 30L || count == 90L) {
                val diagnostic = describeVideoFrame(frame)
                mainHandler.post { if (!closed) onLocalVideoDiagnostic(diagnostic) }
            }
        }
    }
    private val remoteFrameMonitor = object : VideoSink {
        override fun onFrame(frame: VideoFrame) {
            val count = remoteVideoFrames.incrementAndGet()
            if (count == 1L) publishState("已收到对方视频解码帧")
            if (count == 30L || count == 90L) {
                val diagnostic = describeVideoFrame(frame)
                mainHandler.post { if (!closed) onRemoteVideoDiagnostic(diagnostic) }
            }
        }
    }
    private val cameraCaptureWatchdog = Runnable {
        if (!closed && isVideo && localCameraFrames.get() == 0L) {
            publishState("摄像头权限已通过、采集器已启动，但 8 秒内没有输出视频帧；请检查系统摄像头开关、相机占用和设备相机兼容性")
        }
    }

    private fun describeVideoFrame(frame: VideoFrame): String {
        val buffer = runCatching { frame.buffer.toI420() }.getOrNull()
            ?: return "收到帧但无法读取像素"
        return try {
            val width = buffer.width
            val height = buffer.height
            val yPlane = buffer.dataY
            val stride = buffer.strideY
            if (width <= 0 || height <= 0 || stride < width) {
                return "分辨率无效 ${width}x${height}"
            }
            var total = 0L
            var samples = 0
            // Sample a small grid from the luma plane to detect a black source/decoder.
            for (row in 1..7) {
                for (column in 1..7) {
                    val x = (width * column / 8).coerceIn(0, width - 1)
                    val y = (height * row / 8).coerceIn(0, height - 1)
                    total += yPlane.get(y * stride + x).toInt() and 0xFF
                    samples++
                }
            }
            val averageLuma = if (samples == 0) 0 else (total / samples).toInt()
            val imageState = if (averageLuma <= 18) "像素接近全黑" else "像素有亮度"
            "${width}x${height}，平均亮度 ${averageLuma}/255，${imageState}"
        } finally {
            buffer.release()
        }
    }
    private var videoStatsMonitoring = false
    private var videoStatsStartedAt = 0L
    private var videoStatsDiagnosticReported = false
    private var socket: WebSocket? = null
    private var closed = false
    private var started = false
    private var remoteHangupReceived = false
    private var reconnectAttempt = 0
    private var reconnectScheduled = false
    private var iceRestartCount = 0
    private var restartScheduled = false
    private var restartRequested = false
    private var speakerEnabled = isVideo
    private var microphoneEnabled = true
    private var audioStatsMonitoring = false
    private var audioStatsStartedAt = 0L
    private var audioStatsReported = false
    private val audioStatsPoll: Runnable = object : Runnable {
        override fun run() {
            if (closed || !audioStatsMonitoring) return
            val pc = peerConnection ?: return
            pc.getStats(object : StatsObserver {
                override fun onComplete(reports: Array<StatsReport>) {
                    var receivedAudioPackets = 0L
                    var receivedAudioBytes = 0L
                    reports.filter { it.type == "ssrc" || it.type == "inbound-rtp" }.forEach { report ->
                        var isAudio = false
                        var packets = 0L
                        var bytes = 0L
                        report.values.forEach { value ->
                            when (value.name) {
                                "mediaType", "kind" -> isAudio = value.value.toString().equals("audio", ignoreCase = true)
                                "packetsReceived" -> packets = value.value.toString().toLongOrNull() ?: 0L
                                "bytesReceived" -> bytes = value.value.toString().toLongOrNull() ?: 0L
                            }
                        }
                        if (isAudio) {
                            receivedAudioPackets += packets
                            receivedAudioBytes += bytes
                        }
                    }
                    mainHandler.post {
                        if (closed || !audioStatsMonitoring) return@post
                        if (receivedAudioPackets > 0L || receivedAudioBytes > 0L) {
                            if (!audioStatsReported) {
                                audioStatsReported = true
                                publishState("通话已连接，已检测到对方音频数据")
                            }
                        } else if (!audioStatsReported &&
                            android.os.SystemClock.elapsedRealtime() - audioStatsStartedAt >= 15_000L
                        ) {
                            publishState("连接已建立，但暂未检测到对方音频数据；请检查麦克风和网络")
                        }
                        mainHandler.postDelayed(audioStatsPoll, 3_000L)
                    }
                }
            }, null)
        }
    }
    private var cameraEnabled = isVideo

    val eglContext: EglBase.Context get() = egl.eglBaseContext
    val localVideoTrack: VideoTrack? get() = localTrack
    @Volatile var remoteVideoTrack: VideoTrack? = null
        private set

    fun start() {
        if (started || closed) return
        started = true
        try {
            initializeMediaAndPeer()
            setAudioRoute(speakerEnabled)
            connectSignaling()
        } catch (error: Exception) {
            publishState("通话初始化失败：${error.message ?: "未知错误"}")
        }
    }

    private fun initializeMediaAndPeer() {
        synchronized(FACTORY_LOCK) {
            if (!factoryInitialized) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(appContext)
                        .createInitializationOptions()
                )
                factoryInitialized = true
            }
        }
        audioDeviceModule = JavaAudioDeviceModule.builder(appContext).createAudioDeviceModule()
        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(audioDeviceModule)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()

        val constraints = MediaConstraints()
        audioSource = factory?.createAudioSource(constraints)
        audioTrack = audioSource?.let { factory?.createAudioTrack("xiaxiaoji-audio", it) }
        audioTrack?.setEnabled(true)

        if (isVideo) createCameraTrack()

        val parsedIceServers = runCatching { JSONArray(iceServersJson) }.getOrElse { JSONArray() }
        var turnUrlCount = 0
        var authenticatedTurnUrlCount = 0
        val configuredIceServers = buildList {
            for (index in 0 until parsedIceServers.length()) {
                val item = parsedIceServers.optJSONObject(index) ?: continue
                val urlsValue = item.opt("urls")
                val urls = when (urlsValue) {
                    is String -> listOf(urlsValue)
                    is JSONArray -> (0 until urlsValue.length()).mapNotNull { urlsValue.optString(it).takeIf(String::isNotBlank) }
                    else -> emptyList()
                }
                val username = item.optString("username").takeIf { it.isNotBlank() && it != "null" }
                val credential = item.optString("credential").takeIf { it.isNotBlank() && it != "null" }
                urls.forEach { url ->
                    val isTurn = url.startsWith("turn:", ignoreCase = true) ||
                        url.startsWith("turns:", ignoreCase = true)
                    if (isTurn) {
                        turnUrlCount++
                        if (username != null && credential != null) authenticatedTurnUrlCount++
                    }
                    val builder = PeerConnection.IceServer.builder(url)
                    if (username != null) builder.setUsername(username)
                    if (credential != null) builder.setPassword(credential)
                    add(builder.createIceServer())
                }
            }
        }
        publishState(
            when {
                authenticatedTurnUrlCount > 0 -> "已收到 $authenticatedTurnUrlCount 个带临时凭证的 TURN 地址，正在建立跨网络媒体连接…"
                turnUrlCount > 0 -> "检测到 TURN 地址但没有完整临时凭证，跨网络穿透可能失败…"
                configuredIceServers.isEmpty() -> "服务端没有下发 ICE 地址，正在使用 STUN 直连兜底…"
                else -> "当前仅收到 STUN 直连地址；不同网络之间可能需要 TURN 中继…"
            }
        )
        val iceServers = configuredIceServers.ifEmpty { listOf(PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer()) }
        val configuration = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        peerConnection = factory?.createPeerConnection(configuration, createPeerObserver())
            ?: throw IllegalStateException("无法创建 WebRTC 连接")
        audioTrack?.let { peerConnection?.addTrack(it, listOf("xiaxiaoji-stream")) }
        localTrack?.let { peerConnection?.addTrack(it, listOf("xiaxiaoji-stream")) }
    }

    private fun createCameraTrack() {
        val mediaFactory = factory ?: throw IllegalStateException("视频引擎尚未初始化")
        val source = mediaFactory.createVideoSource(false)
        videoSource = source
        // Attach the track before starting capture so the first frames have a live sink.
        val track = mediaFactory.createVideoTrack("xiaxiaoji-video", source)
        localTrack = track
        track.setEnabled(true)
        track.addSink(localFrameMonitor)

        val camera2 = Camera2Enumerator(appContext)
        val camera1 = Camera1Enumerator(true)
        val enumerators: List<CameraEnumerator> = listOf(camera2, camera1)
        var lastCameraError: String? = null
        for (enumerator in enumerators) {
            val names = enumerator.deviceNames.sortedByDescending { enumerator.isFrontFacing(it) }
            for (name in names) {
                val capturer = runCatching { enumerator.createCapturer(name, null) }.getOrNull() ?: continue
                val helper = runCatching { SurfaceTextureHelper.create("XiaXiaoJiCamera", egl.eglBaseContext) }.getOrNull()
                if (helper == null) {
                    runCatching { capturer.dispose() }
                    continue
                }
                try {
                    val upstreamObserver = source.capturerObserver
                    val captureObserver = object : CapturerObserver {
                        override fun onCapturerStarted(success: Boolean) {
                            upstreamObserver.onCapturerStarted(success)
                            publishState(
                                if (success) "Android 摄像头采集器已成功启动，正在等待首帧…"
                                else "Android 摄像头采集器启动失败；请检查系统摄像头权限和相机隐私开关"
                            )
                        }

                        override fun onCapturerStopped() {
                            upstreamObserver.onCapturerStopped()
                            publishState("Android 摄像头采集器已停止")
                        }

                        override fun onFrameCaptured(frame: VideoFrame) {
                            upstreamObserver.onFrameCaptured(frame)
                        }
                    }
                    capturer.initialize(helper, appContext, captureObserver)
                    capturer.startCapture(640, 480, 24)
                    cameraCapturer = capturer
                    textureHelper = helper
                    mainHandler.post { if (!closed) onLocalVideo(track) }
                    mainHandler.removeCallbacks(cameraCaptureWatchdog)
                    mainHandler.postDelayed(cameraCaptureWatchdog, 8_000L)
                    publishState(
                        "已打开${if (enumerator.isFrontFacing(name)) "前置" else "后置"}摄像头（${name}），等待实际画面帧…"
                    )
                    return
                } catch (error: Exception) {
                    lastCameraError = error.message ?: error.javaClass.simpleName
                    runCatching { capturer.stopCapture() }
                    runCatching { capturer.dispose() }
                    runCatching { helper.dispose() }
                }
            }
        }
        throw IllegalStateException(
            "前后摄像头均无法启动" + (lastCameraError?.let { "：$it" } ?: "，请检查系统摄像头权限")
        )
    }

    private fun createPeerObserver() = object : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
            when (state) {
                PeerConnection.IceConnectionState.CONNECTED,
                PeerConnection.IceConnectionState.COMPLETED -> {
                    iceRestartCount = 0
                    restartScheduled = false
                    restartRequested = false
                    publishState("通话已接通（ICE 网络链路已连接），正在确认视频发送、接收和显示…")
                    startAudioStatsMonitoring()
                    if (isVideo) startVideoStatsMonitoring()
                }
                PeerConnection.IceConnectionState.DISCONNECTED -> {
                    stopAudioStatsMonitoring()
                    publishState("网络波动，正在尝试恢复连接…")
                    requestIceRestart()
                }
                PeerConnection.IceConnectionState.FAILED -> {
                    stopAudioStatsMonitoring()
                    publishState("连接失败，正在尝试重新协商…")
                    requestIceRestart()
                }
                PeerConnection.IceConnectionState.CLOSED -> publishState("通话连接已关闭")
                else -> Unit
            }
        }
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
        override fun onIceCandidate(candidate: IceCandidate) {
            sendSignal(
                JSONObject()
                    .put("type", "ice")
                    .put("candidate", candidate.sdp)
                    .put("sdpMid", candidate.sdpMid)
                    .put("sdpMLineIndex", candidate.sdpMLineIndex)
            )
        }
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
        override fun onAddStream(stream: MediaStream) {
            stream.videoTracks.firstOrNull()?.let(::setRemoteVideo)
        }
        override fun onRemoveStream(stream: MediaStream) {
            setRemoteVideo(null)
        }
        override fun onDataChannel(channel: livekit.org.webrtc.DataChannel) = Unit
        override fun onRenegotiationNeeded() = Unit
        override fun onAddTrack(receiver: RtpReceiver, mediaStreams: Array<out MediaStream>) {
            (receiver.track() as? VideoTrack)?.let(::setRemoteVideo)
        }
        override fun onTrack(transceiver: RtpTransceiver) {
            (transceiver.receiver.track() as? VideoTrack)?.let(::setRemoteVideo)
        }
    }

    private fun setRemoteVideo(track: VideoTrack?) {
        if (monitoredRemoteVideo !== track) {
            monitoredRemoteVideo?.removeSink(remoteFrameMonitor)
            monitoredRemoteVideo = track
            track?.setEnabled(true)
            track?.addSink(remoteFrameMonitor)
        }
        remoteVideoTrack = track
        mainHandler.post {
            onRemoteVideo(track)
            if (track != null) onState("已收到对方视频轨道，正在等待视频帧…")
        }
    }

    private fun connectSignaling() {
        if (closed) return
        val base = signalingUrl.trimEnd('/')
            .replaceFirst("https://", "wss://")
            .replaceFirst("http://", "ws://")
        val request = Request.Builder()
            .url("$base/ws/$callId")
            .header("Authorization", "Bearer $signalToken")
            .build()
        socket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                reconnectAttempt = 0
                reconnectScheduled = false
                publishState("信令已连接，正在协商音视频…")
                if (isCaller) {
                    if (peerConnection?.localDescription == null) {
                        createOffer()
                    } else {
                        // A signaling reconnect can miss restart/ICE messages while offline.
                        // Refresh ICE negotiation so both peers converge on the current session.
                        scheduleIceRestart()
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleSignal(text)
            }

            override fun onFailure(webSocket: WebSocket, error: Throwable, response: Response?) {
                publishState("信令连接中断：${error.message ?: "网络错误"}")
                scheduleReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!closed) {
                    publishState("信令连接已断开，正在重连…")
                    scheduleReconnect()
                }
            }
        })
    }

    private fun scheduleReconnect() {
        if (closed || reconnectScheduled) return
        reconnectScheduled = true
        val delay = (1000L shl reconnectAttempt.coerceAtMost(5)).coerceAtMost(30_000L)
        reconnectAttempt = (reconnectAttempt + 1).coerceAtMost(5)
        mainHandler.postDelayed({
            reconnectScheduled = false
            if (!closed) connectSignaling()
        }, delay)
    }

    private fun handleSignal(raw: String) {
        val event = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val payload = event.optJSONObject("payload") ?: JSONObject()
        when (event.optString("type")) {
            "offer" -> {
                val sdp = payload.optString("sdp")
                if (sdp.isNotBlank()) setRemoteDescription(SessionDescription(SessionDescription.Type.OFFER, sdp)) {
                    createAnswer()
                }
            }
            "answer" -> {
                val sdp = payload.optString("sdp")
                if (sdp.isNotBlank()) setRemoteDescription(SessionDescription(SessionDescription.Type.ANSWER, sdp)) {}
            }
            "ice" -> {
                val candidate = payload.optString("candidate")
                if (candidate.isNotBlank()) {
                    val ice = IceCandidate(
                        payload.optString("sdpMid").takeIf { it.isNotBlank() && it != "null" },
                        payload.optInt("sdpMLineIndex"),
                        candidate
                    )
                    if (peerConnection?.remoteDescription != null) peerConnection?.addIceCandidate(ice)
                    else pendingCandidates.add(ice)
                }
            }
            "restart" -> {
                if (isCaller) scheduleIceRestart()
            }
            "hangup" -> {
                remoteHangupReceived = true
                mainHandler.post { onRemoteEnded() }
            }
            "peer.disconnected" -> publishState("对方网络暂时断开，等待重新连接…")
        }
    }

    private fun setRemoteDescription(description: SessionDescription, afterSet: () -> Unit) {
        val pc = peerConnection ?: return
        pc.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(description: SessionDescription) = Unit
            override fun onSetSuccess() {
                while (pendingCandidates.isNotEmpty()) {
                    val candidate = pendingCandidates.removeAt(0)
                    pc.addIceCandidate(candidate)
                }
                afterSet()
            }
            override fun onCreateFailure(error: String) = publishState("远端描述创建失败：$error")
            override fun onSetFailure(error: String) = publishState("远端描述设置失败：$error")
        }, description)
    }

    private fun createOffer(iceRestart: Boolean = false) {
        val pc = peerConnection ?: return
        val constraints = MediaConstraints()
        if (iceRestart) constraints.mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
        pc.createOffer(createSdpObserver(), constraints)
    }

    private fun requestIceRestart() {
        if (closed || restartRequested) return
        if (isCaller) {
            scheduleIceRestart()
        } else {
            restartRequested = true
            sendSignal(JSONObject().put("type", "restart"))
        }
    }

    private fun scheduleIceRestart() {
        if (closed || restartScheduled) return
        if (iceRestartCount >= 2) {
            publishState("仍无法建立直连；当前免费配置没有 TURN 中继，请检查双方网络")
            return
        }
        restartScheduled = true
        mainHandler.postDelayed({
            restartScheduled = false
            if (closed || peerConnection == null) return@postDelayed
            iceRestartCount += 1
            createOffer(iceRestart = true)
        }, 1800L)
    }

    private fun createAnswer() {
        val pc = peerConnection ?: return
        pc.createAnswer(createSdpObserver(), MediaConstraints())
    }

    private fun createSdpObserver() = object : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) {
            peerConnection?.setLocalDescription(object : SdpObserver {
                override fun onCreateSuccess(value: SessionDescription) = Unit
                override fun onSetSuccess() {
                    val type = if (description.type == SessionDescription.Type.OFFER) "offer" else "answer"
                    sendSignal(JSONObject().put("type", type).put("sdp", description.description))
                }
                override fun onCreateFailure(error: String) = publishState("本地描述创建失败：$error")
                override fun onSetFailure(error: String) = publishState("本地描述设置失败：$error")
            }, description)
        }
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String) = publishState("无法创建通话连接：$error")
        override fun onSetFailure(error: String) = publishState("无法设置通话连接：$error")
    }

    private fun sendSignal(message: JSONObject) {
        val current = socket
        if (current == null || closed) return
        if (!current.send(message.toString())) publishState("信令暂不可用，正在尝试恢复…")
    }

    fun setMicrophoneEnabled(enabled: Boolean) {
        microphoneEnabled = enabled
        audioTrack?.setEnabled(enabled)
    }

    fun setCameraEnabled(enabled: Boolean) {
        cameraEnabled = enabled
        localTrack?.setEnabled(enabled)
    }

    fun setSpeakerEnabled(enabled: Boolean) {
        speakerEnabled = enabled
        setAudioRoute(enabled)
    }

    fun switchCamera() {
        (cameraCapturer as? CameraVideoCapturer)?.switchCamera(null)
    }

    private fun setAudioRoute(speaker: Boolean) {
        runCatching {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = speaker
        }
    }

    private fun startAudioStatsMonitoring() {
        if (closed || audioStatsMonitoring) return
        audioStatsMonitoring = true
        audioStatsStartedAt = android.os.SystemClock.elapsedRealtime()
        audioStatsReported = false
        mainHandler.removeCallbacks(audioStatsPoll)
        mainHandler.post(audioStatsPoll)
    }

    private fun stopAudioStatsMonitoring() {
        audioStatsMonitoring = false
        mainHandler.removeCallbacks(audioStatsPoll)
    }

    private val videoStatsPoll: Runnable = object : Runnable {
        override fun run() {
            if (closed || !videoStatsMonitoring) return
            val pc = peerConnection ?: return
            pc.getStats(object : StatsObserver {
                override fun onComplete(reports: Array<StatsReport>) {
                    var inboundBytes = 0L
                    var inboundFrames = 0L
                    var outboundBytes = 0L
                    var outboundFrames = 0L
                    reports.filter { it.type == "ssrc" || it.type == "inbound-rtp" || it.type == "outbound-rtp" }
                        .forEach { report ->
                            var isVideo = false
                            report.values.forEach { value ->
                                if (value.name == "mediaType" || value.name == "kind") {
                                    isVideo = value.value.toString().equals("video", ignoreCase = true)
                                }
                            }
                            if (!isVideo) return@forEach
                            report.values.forEach { value ->
                                val number = value.value.toString().toLongOrNull() ?: 0L
                                when (value.name) {
                                    "bytesReceived" -> inboundBytes += number
                                    "framesReceived", "framesDecoded" -> inboundFrames = maxOf(inboundFrames, number)
                                    "bytesSent" -> outboundBytes += number
                                    "framesEncoded" -> outboundFrames = maxOf(outboundFrames, number)
                                }
                            }
                        }
                    mainHandler.post {
                        if (closed || !videoStatsMonitoring) return@post
                        val elapsed = android.os.SystemClock.elapsedRealtime() - videoStatsStartedAt
                        if (!videoStatsDiagnosticReported && elapsed >= 12_000L) {
                            videoStatsDiagnosticReported = true
                            val diagnostic = when {
                                localCameraFrames.get() == 0L ->
                                    "视频诊断：本机摄像头没有输出画面帧，请检查摄像头权限或是否被其他应用占用"
                                outboundBytes == 0L && outboundFrames == 0L ->
                                    "视频诊断：本机摄像头已采集画面，但没有视频数据发出"
                                inboundBytes == 0L && inboundFrames == 0L ->
                                    "视频诊断：本机视频已采集并发送，但尚未收到对方视频数据"
                                inboundFrames == 0L ->
                                    "视频诊断：已收到对方视频数据，但解码器尚未输出画面"
                                remoteVideoFrames.get() == 0L ->
                                    "视频诊断：对方视频已解码，但渲染器尚未收到可显示帧"
                                !remoteRendererDisplayed.get() ->
                                    "视频诊断：对方视频帧已到达，但尚未确认 EGL 输出和远端 Surface 非黑像素"
                                !localRendererDisplayed.get() ->
                                    "视频诊断：对方 Surface 已确认非黑画面，但本机预览尚未完成 EGL 输出和 Surface 像素核验"
                                else ->
                                    "视频诊断：本机与远端 Surface 均已抽样确认非黑画面"
                            }
                            onState(diagnostic)
                        }
                        mainHandler.postDelayed(videoStatsPoll, 3_000L)
                    }
                }
            }, null)
        }
    }

    private fun startVideoStatsMonitoring() {
        if (closed || videoStatsMonitoring) return
        videoStatsMonitoring = true
        videoStatsStartedAt = android.os.SystemClock.elapsedRealtime()
        videoStatsDiagnosticReported = false
        mainHandler.removeCallbacks(videoStatsPoll)
        mainHandler.postDelayed(videoStatsPoll, 3_000L)
    }

    /**
     * Mark a renderer as displayed only after PixelCopy has sampled non-black
     * pixels from its actual SurfaceView buffer. RendererEvents.onFirstFrameRendered
     * fires before SurfaceViewRenderer forwards the frame to EglRenderer, so it
     * must never be treated as proof that anything reached the display surface.
     */
    fun markRendererDisplayed(isLocal: Boolean) {
        if (closed) return
        val displayed = if (isLocal) localRendererDisplayed else remoteRendererDisplayed
        if (!displayed.compareAndSet(false, true)) return
        val message = when {
            localRendererDisplayed.get() && remoteRendererDisplayed.get() ->
                "本机与远端 Surface 缓冲区均已抽样确认非黑画面"
            isLocal -> "本机预览 Surface 已确认非黑画面，正在等待对方画面核验"
            else -> "对方 Surface 已确认非黑画面，正在等待本机预览核验"
        }
        publishState(message)
    }

    private fun publishState(message: String) {
        mainHandler.post { if (!closed) onState(message) }
    }

    fun close(sendHangup: Boolean) {
        if (closed) return
        closed = true
        if (sendHangup && !remoteHangupReceived) {
            runCatching { socket?.send(JSONObject().put("type", "hangup").toString()) }
        }
        runCatching { socket?.close(1000, "Call ended") }
        socket = null
        audioStatsMonitoring = false
        videoStatsMonitoring = false
        mainHandler.removeCallbacks(audioStatsPoll)
        mainHandler.removeCallbacks(videoStatsPoll)
        mainHandler.removeCallbacks(cameraCaptureWatchdog)
        monitoredRemoteVideo?.removeSink(remoteFrameMonitor)
        monitoredRemoteVideo = null
        localTrack?.removeSink(localFrameMonitor)
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { cameraCapturer?.stopCapture() }
        runCatching { cameraCapturer?.dispose() }
        cameraCapturer = null
        setRemoteVideo(null)
        runCatching { peerConnection?.close() }
        runCatching { peerConnection?.dispose() }
        peerConnection = null
        mainHandler.post { onLocalVideo(null) }
        runCatching { localTrack?.dispose() }
        runCatching { audioTrack?.dispose() }
        runCatching { audioSource?.dispose() }
        runCatching { videoSource?.dispose() }
        runCatching { textureHelper?.dispose() }
        runCatching { factory?.dispose() }
        runCatching { audioDeviceModule?.release() }
        runCatching {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = previousSpeakerState
            audioManager.mode = previousAudioMode
        }
        runCatching { egl.release() }
        httpClient.dispatcher.executorService.shutdown()
        httpClient.connectionPool.evictAll()
    }

    companion object {
        private val FACTORY_LOCK = Any()
        @Volatile private var factoryInitialized = false
    }
}

@Composable
internal fun P2pCallScreen(
    callId: String,
    signalingUrl: String,
    signalToken: String,
    iceServersJson: String,
    title: String,
    mediaType: String,
    isCaller: Boolean,
    callStatus: String,
    onEnd: () -> Unit
) {
    val context = LocalContext.current
    val callAccepted = !isCaller || callStatus in setOf("accepted", "connecting", "connected")
    val requiredPermissions = remember(mediaType) {
        if (mediaType == "VIDEO") arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        else arrayOf(Manifest.permission.RECORD_AUDIO)
    }
    // Android 17 gates Wi-Fi/Ethernet LAN peer connections behind a runtime permission.
    // Keep it optional: public STUN/TURN paths should still be attempted when declined.
    val shouldRequestLocalNetworkPermission =
        Build.VERSION.SDK_INT >= 37 && context.applicationInfo.targetSdkVersion >= 37
    val requestedPermissions = remember(mediaType, shouldRequestLocalNetworkPermission) {
        if (shouldRequestLocalNetworkPermission) {
            requiredPermissions + "android.permission.ACCESS_LOCAL_NETWORK"
        } else {
            requiredPermissions
        }
    }
    var localNetworkPermissionGranted by remember(callId) {
        mutableStateOf(
            !shouldRequestLocalNetworkPermission ||
                ContextCompat.checkSelfPermission(context, "android.permission.ACCESS_LOCAL_NETWORK") == PackageManager.PERMISSION_GRANTED
        )
    }
    var permissionsGranted by remember(callId) { mutableStateOf(false) }
    var permissionMessage by remember(callId) { mutableStateOf("通话需要麦克风权限") }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        permissionsGranted = requiredPermissions.all {
            result[it] == true || ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        localNetworkPermissionGranted = !shouldRequestLocalNetworkPermission ||
            result["android.permission.ACCESS_LOCAL_NETWORK"] == true ||
            ContextCompat.checkSelfPermission(context, "android.permission.ACCESS_LOCAL_NETWORK") == PackageManager.PERMISSION_GRANTED
        if (!permissionsGranted) {
            permissionMessage = "未获得麦克风或摄像头权限，请在系统设置中允许后重试"
        }
    }
    LaunchedEffect(callId, callAccepted) {
        if (!callAccepted) return@LaunchedEffect
        val missing = requestedPermissions.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) permissionsGranted = true else permissionLauncher.launch(missing.toTypedArray())
    }

    var connectionState by remember(callId) {
        mutableStateOf(if (callAccepted) "正在初始化点对点通话…" else "正在呼叫，等待对方接听…")
    }
    var remoteTrack by remember(callId) { mutableStateOf<VideoTrack?>(null) }
    var localTrack by remember(callId) { mutableStateOf<VideoTrack?>(null) }
    var remoteRendererState by remember(callId) { mutableStateOf("等待远端渲染器") }
    var localRendererState by remember(callId) { mutableStateOf("等待本机渲染器") }
    var localRawFramePixels by remember(callId) { mutableStateOf("等待摄像头帧") }
    var remoteRawFramePixels by remember(callId) { mutableStateOf("等待对方视频帧") }
    var micOn by remember(callId) { mutableStateOf(true) }
    var speakerOn by remember(callId) { mutableStateOf(mediaType == "VIDEO") }
    var cameraOn by remember(callId) { mutableStateOf(mediaType == "VIDEO") }
    var elapsedSeconds by remember(callId) { mutableStateOf(0) }
    val client = remember(callId, signalingUrl, signalToken, callAccepted, permissionsGranted) {
        if (callAccepted && permissionsGranted) {
            P2pCallClient(
                context = context,
                callId = callId,
                signalingUrl = signalingUrl,
                signalToken = signalToken,
                iceServersJson = iceServersJson,
                isCaller = isCaller,
                isVideo = mediaType == "VIDEO",
                onState = { connectionState = it },
                onRemoteEnded = onEnd,
                onRemoteVideo = { remoteTrack = it },
                onLocalVideo = { localTrack = it },
                onLocalVideoDiagnostic = { localRawFramePixels = it },
                onRemoteVideoDiagnostic = { remoteRawFramePixels = it }
            )
        } else null
    }
    LaunchedEffect(callAccepted) {
        connectionState = if (callAccepted) "正在初始化点对点通话…" else "正在呼叫，等待对方接听…"
    }
    LaunchedEffect(callId, callAccepted, permissionsGranted, mediaType, title) {
        val serviceIntent = Intent(context, CallForegroundService::class.java)
        if (callAccepted && permissionsGranted) {
            serviceIntent.putExtra(CallForegroundService.EXTRA_TITLE, title)
            serviceIntent.putExtra(CallForegroundService.EXTRA_MEDIA_TYPE, mediaType)
            runCatching { ContextCompat.startForegroundService(context, serviceIntent) }
                .onFailure { connectionState = "后台通话服务启动失败：${it.message ?: "未知错误"}" }
        } else {
            context.stopService(serviceIntent)
        }
    }
    DisposableEffect(callId) {
        onDispose { context.stopService(Intent(context, CallForegroundService::class.java)) }
    }
    BackHandler { onEnd() }
    DisposableEffect(client) {
        client?.start()
        onDispose { client?.close(sendHangup = true) }
    }
    LaunchedEffect(connectionState) {
        while (connectionState.startsWith("通话已接通")) {
            kotlinx.coroutines.delay(1000)
            elapsedSeconds += 1
        }
    }

    when {
        !callAccepted -> {
            Column(
                Modifier.fillMaxSize().background(CallBg).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(Modifier.size(132.dp).background(Color(0xFF253D35), CircleShape), contentAlignment = Alignment.Center) {
                    Text(title.take(1).ifBlank { "友" }, color = CallAccent, fontSize = 54.sp, fontWeight = FontWeight.Medium)
                }
                Text(title, color = CallText, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 18.dp))
                Text(if (mediaType == "VIDEO") "正在呼叫视频通话…" else "正在呼叫语音通话…", color = CallSub, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
                Button(onClick = onEnd, modifier = Modifier.fillMaxWidth().padding(top = 40.dp).height(52.dp)) { Text("取消呼叫") }
            }
        }
        !permissionsGranted -> {
            Column(
                Modifier.fillMaxSize().background(CallBg).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text("需要通话权限", color = CallText, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Text(permissionMessage, color = CallSub, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 12.dp))
                Button(onClick = { permissionLauncher.launch(requestedPermissions) }, modifier = Modifier.padding(top = 20.dp)) { Text("重新授权") }
                FilledTonalButton(onClick = onEnd, modifier = Modifier.padding(top = 8.dp)) { Text("结束通话") }
            }
        }
        else -> {
            val activeClient = client
            if (activeClient == null) {
                Column(Modifier.fillMaxSize().background(CallBg), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Text("正在准备通话…", color = CallText)
                }
            } else {
                Column(
                    Modifier.fillMaxSize().background(CallBg).padding(horizontal = 18.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(if (mediaType == "VIDEO") "视频通话" else "语音通话", color = CallText, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                    Text(title, color = CallSub, fontSize = 14.sp, modifier = Modifier.padding(top = 5.dp))
                    Text(connectionState, color = if (connectionState.startsWith("通话已接通")) CallAccent else CallSub, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
                    if (!localNetworkPermissionGranted) {
                        Text(
                            "本地网络权限未开启，同一 Wi-Fi 直连可能受限；仍会尝试公网连接",
                            color = CallSub,
                            fontSize = 11.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 5.dp)
                        )
                    }
                    if (elapsedSeconds > 0) Text(String.format(Locale.getDefault(), "%02d:%02d", elapsedSeconds / 60, elapsedSeconds % 60), color = CallSub, fontSize = 12.sp, modifier = Modifier.padding(top = 5.dp))
                    if (mediaType == "VIDEO") {
                        Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 14.dp)) {
                            if (remoteTrack == null) {
                                Box(
                                    Modifier.fillMaxSize()
                                        .background(Color(0xFF20262D), RoundedCornerShape(18.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("等待对方画面…", color = CallSub)
                                }
                            }
                            SharedVideoCallSurface(
                                remoteTrack = remoteTrack,
                                localTrack = localTrack,
                                eglContext = activeClient.eglContext,
                                modifier = Modifier.fillMaxSize(),
                                onRemoteRendererState = { remoteRendererState = it },
                                onLocalRendererState = { localRendererState = it },
                                onRemoteFirstFrameRendered = {
                                    activeClient.markRendererDisplayed(isLocal = false)
                                    connectionState = "对方 Surface 最终显示缓冲区已确认非黑画面"
                                },
                                onLocalFirstFrameRendered = {
                                    activeClient.markRendererDisplayed(isLocal = true)
                                    connectionState = "本机预览 Surface 最终显示缓冲区已确认非黑画面"
                                }
                            )
                        }
                    } else {
                        Spacer(Modifier.weight(1f))
                        Box(Modifier.size(132.dp).background(Color(0xFF253D35), CircleShape), contentAlignment = Alignment.Center) {
                            Text(title.take(1).ifBlank { "友" }, color = CallAccent, fontSize = 54.sp, fontWeight = FontWeight.Medium)
                        }
                        Spacer(Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalButton(onClick = { micOn = !micOn; activeClient.setMicrophoneEnabled(micOn) }, modifier = Modifier.weight(1f)) { Text(if (micOn) "静音" else "开麦") }
                        FilledTonalButton(onClick = { speakerOn = !speakerOn; activeClient.setSpeakerEnabled(speakerOn) }, modifier = Modifier.weight(1f)) { Text(if (speakerOn) "听筒" else "扬声器") }
                        if (mediaType == "VIDEO") {
                            FilledTonalButton(onClick = { cameraOn = !cameraOn; activeClient.setCameraEnabled(cameraOn) }, modifier = Modifier.weight(1f)) { Text(if (cameraOn) "关摄像头" else "开摄像头") }
                        }
                    }
                    if (mediaType == "VIDEO") {
                        FilledTonalButton(onClick = { activeClient.switchCamera() }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("切换前后摄像头") }
                    }
                    Button(onClick = onEnd, modifier = Modifier.fillMaxWidth().height(52.dp).padding(top = 8.dp)) { Text("挂断") }
                    Text(
                        "原始帧亮度：本机 $localRawFramePixels · 对方 $remoteRawFramePixels",
                        color = CallSub,
                        fontSize = 10.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                    Text(
                        "视频渲染器：本机 $localRendererState · 对方 $remoteRendererState",
                        color = CallSub,
                        fontSize = 10.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 3.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun SharedVideoCallSurface(
    remoteTrack: VideoTrack?,
    localTrack: VideoTrack?,
    eglContext: EglBase.Context,
    modifier: Modifier = Modifier,
    onRemoteRendererState: (String) -> Unit,
    onLocalRendererState: (String) -> Unit,
    onRemoteFirstFrameRendered: () -> Unit,
    onLocalFirstFrameRendered: () -> Unit
) {
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val latestRemoteState = rememberUpdatedState(onRemoteRendererState)
    val latestLocalState = rememberUpdatedState(onLocalRendererState)
    val latestRemoteFirstFrame = rememberUpdatedState(onRemoteFirstFrameRendered)
    val latestLocalFirstFrame = rememberUpdatedState(onLocalFirstFrameRendered)
    var remoteRenderer by remember { mutableStateOf<TextureViewRenderer?>(null) }
    var localRenderer by remember { mutableStateOf<TextureViewRenderer?>(null) }

    val remoteSnapshotPending = remember { AtomicBoolean(false) }
    val localSnapshotPending = remember { AtomicBoolean(false) }
    val remoteSnapshotAttempts = remember { AtomicInteger(0) }
    val localSnapshotAttempts = remember { AtomicInteger(0) }
    val remoteSurfaceConfirmed = remember { AtomicBoolean(false) }
    val localSurfaceConfirmed = remember { AtomicBoolean(false) }
    val maxEglAttempts = 5

    fun verifyTexturePixels(
        view: TextureViewRenderer,
        label: String,
        report: (String) -> Unit,
        surfaceConfirmed: AtomicBoolean,
        onSurfaceConfirmed: () -> Unit,
        onFinished: () -> Unit,
        retryAttempt: Int = 0
    ) {
        val maxRetries = 5
        val retryDelaysMs = longArrayOf(250L, 450L, 750L, 1_200L, 1_800L)

        fun retryOrFinish(message: String) {
            if (retryAttempt < maxRetries) {
                val delay = retryDelaysMs[retryAttempt]
                report("$label $message；${delay}ms 后重试（第 ${retryAttempt + 1}/$maxRetries 次）")
                mainHandler.postDelayed({
                    if (view.isAttachedToWindow) {
                        verifyTexturePixels(
                            view,
                            label,
                            report,
                            surfaceConfirmed,
                            onSurfaceConfirmed,
                            onFinished,
                            retryAttempt + 1
                        )
                    } else {
                        report("$label TextureView 已离开窗口，停止最终显示像素核验")
                        onFinished()
                    }
                }, delay)
            } else {
                report("$label $message；已达到 TextureView 像素核验重试上限")
                onFinished()
            }
        }

        if (view.width <= 0 || view.height <= 0 || !view.isAvailable || !view.isAttachedToWindow) {
            retryOrFinish(
                "TextureView 最终显示层尚未就绪：尺寸=${view.width}×${view.height}，textureAvailable=${view.isAvailable}，attached=${view.isAttachedToWindow}"
            )
            return
        }

        val bitmap = runCatching {
            Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        }.getOrElse {
            report("$label TextureView 像素采样位图创建失败：${it.message ?: it.javaClass.simpleName}")
            onFinished()
            return
        }

        try {
            PixelCopy.request(
                view,
                bitmap,
                { result ->
                    try {
                        when {
                            result == PixelCopy.ERROR_SOURCE_NO_DATA -> {
                                retryOrFinish("TextureView 尚无已提交的最终显示缓冲帧（PixelCopy result=3）")
                            }
                            result == PixelCopy.ERROR_TIMEOUT -> {
                                retryOrFinish("读取 TextureView 最终显示缓冲帧超时（PixelCopy result=2）")
                            }
                            result != PixelCopy.SUCCESS -> {
                                retryOrFinish("TextureView 最终显示像素采样失败（PixelCopy result=$result）")
                            }
                            else -> {
                                var totalLuma = 0L
                                var litSamples = 0
                                var samples = 0
                                for (row in 1..5) {
                                    for (column in 1..5) {
                                        val x = (bitmap.width * column / 6).coerceIn(0, bitmap.width - 1)
                                        val y = (bitmap.height * row / 6).coerceIn(0, bitmap.height - 1)
                                        val pixel = bitmap.getPixel(x, y)
                                        val red = android.graphics.Color.red(pixel)
                                        val green = android.graphics.Color.green(pixel)
                                        val blue = android.graphics.Color.blue(pixel)
                                        val luma = (red * 299 + green * 587 + blue * 114) / 1000
                                        totalLuma += luma
                                        if (luma > 24) litSamples++
                                        samples++
                                    }
                                }
                                val average = if (samples == 0) 0 else (totalLuma / samples).toInt()
                                val visible = average > 18 && litSamples >= 3
                                if (visible) {
                                    if (surfaceConfirmed.compareAndSet(false, true)) {
                                        report(
                                            "$label TextureView 最终显示像素：平均亮度 $average/255，亮点 $litSamples/$samples；已确认非黑画面"
                                        )
                                        onSurfaceConfirmed()
                                    }
                                    onFinished()
                                } else {
                                    retryOrFinish(
                                        "TextureView 已返回显示缓冲帧但像素仍接近全黑：平均亮度 $average/255，亮点 $litSamples/$samples"
                                    )
                                }
                            }
                        }
                    } finally {
                        if (!bitmap.isRecycled) bitmap.recycle()
                    }
                },
                mainHandler
            )
        } catch (error: Exception) {
            if (!bitmap.isRecycled) bitmap.recycle()
            retryOrFinish("TextureView 像素采样异常：${error.message ?: error.javaClass.simpleName}")
        }
    }

    /**
     * Arm the GL frame listener from TextureViewRenderer.onFrame, before forwarding
     * that same frame to EglRenderer. This preserves Handler FIFO order: listener
     * registration is queued before the render task, so the first eligible frame
     * cannot race ahead of listener installation.
     */
    fun armEglOutputSnapshot(
        view: TextureViewRenderer,
        label: String,
        report: (String) -> Unit,
        pending: AtomicBoolean,
        attempts: AtomicInteger,
        surfaceConfirmed: AtomicBoolean,
        onSurfaceConfirmed: () -> Unit
    ) {
        if (surfaceConfirmed.get() || attempts.get() >= maxEglAttempts) return
        if (!pending.compareAndSet(false, true)) return

        val callbackReceived = AtomicBoolean(false)
        val timeoutReported = AtomicBoolean(false)
        lateinit var timeout: Runnable

        val listener = EglRenderer.FrameListener { renderedBitmap ->
            if (!callbackReceived.compareAndSet(false, true)) {
                renderedBitmap?.recycle()
            } else {
                mainHandler.removeCallbacks(timeout)
                if (renderedBitmap == null) {
                    val count = attempts.incrementAndGet()
                    mainHandler.post {
                        pending.set(false)
                        report("$label EGL 已回调但没有返回帧快照；重试计数 $count/$maxEglAttempts")
                    }
                } else {
                    var totalLuma = 0L
                    var litSamples = 0
                    var samples = 0
                    for (row in 1..5) {
                        for (column in 1..5) {
                            val x = (renderedBitmap.width * column / 6).coerceIn(0, renderedBitmap.width - 1)
                            val y = (renderedBitmap.height * row / 6).coerceIn(0, renderedBitmap.height - 1)
                            val pixel = renderedBitmap.getPixel(x, y)
                            val red = android.graphics.Color.red(pixel)
                            val green = android.graphics.Color.green(pixel)
                            val blue = android.graphics.Color.blue(pixel)
                            val luma = (red * 299 + green * 587 + blue * 114) / 1000
                            totalLuma += luma
                            if (luma > 24) litSamples++
                            samples++
                        }
                    }
                    val average = if (samples == 0) 0 else (totalLuma / samples).toInt()
                    val visible = average > 18 && litSamples >= 3
                    renderedBitmap.recycle()
                    mainHandler.post {
                        if (visible) {
                            report(
                                "$label EGL 绘制后帧快照：平均亮度 $average/255，亮点 $litSamples/$samples；正在核验 TextureView 最终显示缓冲区"
                            )
                            verifyTexturePixels(
                                view = view,
                                label = label,
                                report = report,
                                surfaceConfirmed = surfaceConfirmed,
                                onSurfaceConfirmed = onSurfaceConfirmed,
                                onFinished = {
                                    pending.set(false)
                                    if (!surfaceConfirmed.get()) attempts.incrementAndGet()
                                }
                            )
                        } else {
                            val count = attempts.incrementAndGet()
                            pending.set(false)
                            report(
                                "$label EGL 已返回绘制后快照但图像接近全黑：平均亮度 $average/255，亮点 $litSamples/$samples；重试计数 $count/$maxEglAttempts"
                            )
                        }
                    }
                }
            }
        }

        timeout = Runnable {
            if (!callbackReceived.get() && timeoutReported.compareAndSet(false, true)) {
                val available = runCatching { view.isAvailable }.getOrDefault(false)
                val surfaceTexturePresent = runCatching { view.surfaceTexture != null }.getOrDefault(false)
                report(
                    "$label EGL 尚未回送绘制后快照：TextureView available=$available，surfaceTexture=$surfaceTexturePresent，" +
                        "view=${view.width}×${view.height}，attached=${view.isAttachedToWindow}；监听已提前注册，等待真正完成 swap 的帧"
                )
            }
        }

        // Critical ordering: this runs from onFrame() before super.onFrame(frame).
        view.addFrameListener(listener, 0.25f)
        mainHandler.postDelayed(timeout, 2_500L)
    }

    fun createRemoteRenderer(viewContext: Context): TextureViewRenderer {
        val rendererFrameReported = AtomicBoolean(false)
        val textureUpdatedReported = AtomicBoolean(false)
        val frameCount = AtomicInteger(0)
        val renderer = object : TextureViewRenderer(viewContext) {
            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                mainHandler.post {
                    latestRemoteState.value(
                        "对方 TextureView 已挂载：${width}×${height}，父容器 ${(parent as? View)?.width ?: 0}×${(parent as? View)?.height ?: 0}，available=$isAvailable"
                    )
                }
            }

            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                mainHandler.post {
                    latestRemoteState.value("对方 TextureView 尺寸 ${w}×${h}，available=$isAvailable")
                }
            }

            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                super.onSurfaceTextureAvailable(surface, width, height)
                mainHandler.post {
                    latestRemoteState.value("对方 TextureView SurfaceTexture 已创建：${width}×${height}")
                }
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                super.onSurfaceTextureUpdated(surface)
                if (textureUpdatedReported.compareAndSet(false, true)) {
                    mainHandler.post {
                        latestRemoteState.value("对方 TextureView 已收到首个 SurfaceTexture 更新回调")
                    }
                }
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                val released = super.onSurfaceTextureDestroyed(surface)
                mainHandler.post {
                    latestRemoteState.value("对方 TextureView SurfaceTexture 已销毁")
                }
                return released
            }

            override fun onFrame(frame: VideoFrame) {
                val count = frameCount.incrementAndGet()
                if (rendererFrameReported.compareAndSet(false, true)) {
                    mainHandler.post {
                        latestRemoteState.value(
                            "对方 TextureViewRenderer 收到首帧 ${frame.buffer.width}×${frame.buffer.height}；view=${width}×${height}；available=$isAvailable"
                        )
                    }
                }
                if (!remoteSurfaceConfirmed.get()) {
                    armEglOutputSnapshot(
                        this,
                        "对方",
                        latestRemoteState.value,
                        remoteSnapshotPending,
                        remoteSnapshotAttempts,
                        remoteSurfaceConfirmed
                    ) { latestRemoteFirstFrame.value() }
                }
                super.onFrame(frame)
            }
        }
        renderer.init(eglContext, object : RendererCommon.RendererEvents {
            override fun onFirstFrameRendered() {
                mainHandler.post {
                    latestRemoteState.value("对方帧已进入 TextureViewRenderer；正在检查 EGL 绘制后快照")
                }
            }

            override fun onFrameResolutionChanged(videoWidth: Int, videoHeight: Int, rotation: Int) {
                mainHandler.post {
                    latestRemoteState.value(
                        "对方 TextureView 收到 ${videoWidth}×${videoHeight} 分辨率；rotation=$rotation，帧数=${frameCount.get()}"
                    )
                }
            }
        })
        renderer.setMirror(false)
        renderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
        renderer.disableFpsReduction()
        return renderer
    }

    fun createLocalRenderer(viewContext: Context): TextureViewRenderer {
        val rendererFrameReported = AtomicBoolean(false)
        val textureUpdatedReported = AtomicBoolean(false)
        val frameCount = AtomicInteger(0)
        val renderer = object : TextureViewRenderer(viewContext) {
            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                mainHandler.post {
                    latestLocalState.value(
                        "本机预览 TextureView 已挂载：${width}×${height}，父容器 ${(parent as? View)?.width ?: 0}×${(parent as? View)?.height ?: 0}，available=$isAvailable"
                    )
                }
            }

            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                mainHandler.post {
                    latestLocalState.value("本机预览 TextureView 尺寸 ${w}×${h}，available=$isAvailable")
                }
            }

            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                super.onSurfaceTextureAvailable(surface, width, height)
                mainHandler.post {
                    latestLocalState.value("本机 TextureView SurfaceTexture 已创建：${width}×${height}")
                }
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                super.onSurfaceTextureUpdated(surface)
                if (textureUpdatedReported.compareAndSet(false, true)) {
                    mainHandler.post {
                        latestLocalState.value("本机 TextureView 已收到首个 SurfaceTexture 更新回调")
                    }
                }
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                val released = super.onSurfaceTextureDestroyed(surface)
                mainHandler.post {
                    latestLocalState.value("本机 TextureView SurfaceTexture 已销毁")
                }
                return released
            }

            override fun onFrame(frame: VideoFrame) {
                val count = frameCount.incrementAndGet()
                if (rendererFrameReported.compareAndSet(false, true)) {
                    mainHandler.post {
                        latestLocalState.value(
                            "本机 TextureViewRenderer 收到首帧 ${frame.buffer.width}×${frame.buffer.height}；view=${width}×${height}；available=$isAvailable"
                        )
                    }
                }
                if (!localSurfaceConfirmed.get()) {
                    armEglOutputSnapshot(
                        this,
                        "本机",
                        latestLocalState.value,
                        localSnapshotPending,
                        localSnapshotAttempts,
                        localSurfaceConfirmed
                    ) { latestLocalFirstFrame.value() }
                }
                super.onFrame(frame)
            }
        }
        renderer.init(eglContext, object : RendererCommon.RendererEvents {
            override fun onFirstFrameRendered() {
                mainHandler.post {
                    latestLocalState.value("本机视频帧已进入 TextureViewRenderer；正在检查 EGL 绘制后快照")
                }
            }

            override fun onFrameResolutionChanged(videoWidth: Int, videoHeight: Int, rotation: Int) {
                mainHandler.post {
                    latestLocalState.value(
                        "本机 TextureView 收到 ${videoWidth}×${videoHeight} 分辨率；rotation=$rotation，帧数=${frameCount.get()}"
                    )
                }
            }
        })
        renderer.setMirror(true)
        renderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        renderer.disableFpsReduction()
        return renderer
    }

    AndroidView(
        factory = { viewContext ->
            val density = viewContext.resources.displayMetrics.density
            FrameLayout(viewContext).apply {
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                clipChildren = true
                clipToPadding = true

                val remote = createRemoteRenderer(viewContext)
                val local = createLocalRenderer(viewContext).apply {
                    elevation = 4f * density
                    visibility = View.VISIBLE
                }

                addView(
                    remote,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
                addView(
                    local,
                    FrameLayout.LayoutParams(
                        (112f * density).toInt(),
                        (156f * density).toInt(),
                        Gravity.TOP or Gravity.END
                    ).apply {
                        topMargin = (10f * density).toInt()
                        rightMargin = (10f * density).toInt()
                    }
                )
                remoteRenderer = remote
                localRenderer = local
            }
        },
        update = { host ->
            val remote = host.getChildAt(0) as? TextureViewRenderer
            val local = host.getChildAt(1) as? TextureViewRenderer

            val previousLocalTrack = local?.tag as? VideoTrack
            if (local != null && previousLocalTrack !== localTrack) {
                previousLocalTrack?.removeSink(local)
                if (localTrack != null) {
                    localTrack.addSink(local)
                    local.disableFpsReduction()
                    local.requestLayout()
                    local.invalidate()
                    latestLocalState.value("本机摄像头轨道已绑定到独立 TextureViewRenderer 预览层")
                }
                local.tag = localTrack
            }

            remote?.apply {
                visibility = if (remoteTrack != null) View.VISIBLE else View.INVISIBLE
                setMirror(false)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
            }
            local?.apply {
                visibility = View.VISIBLE
                setMirror(true)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                disableFpsReduction()
                requestLayout()
                invalidate()
            }
            local?.bringToFront()
        },
        modifier = modifier
    )

    DisposableEffect(remoteRenderer, localRenderer) {
        val currentRemote = remoteRenderer
        val currentLocal = localRenderer
        onDispose {
            currentLocal?.let { renderer ->
                (renderer.tag as? VideoTrack)?.removeSink(renderer)
                renderer.tag = null
                renderer.release()
            }
            currentRemote?.release()
        }
    }

    DisposableEffect(remoteTrack, remoteRenderer) {
        val currentTrack = remoteTrack
        val currentRenderer = remoteRenderer
        if (currentTrack != null && currentRenderer != null) {
            currentTrack.addSink(currentRenderer)
            latestRemoteState.value("对方视频轨道已绑定到主画面 TextureViewRenderer")
        }
        onDispose {
            if (currentTrack != null && currentRenderer != null) {
                currentTrack.removeSink(currentRenderer)
            }
        }
    }
}
