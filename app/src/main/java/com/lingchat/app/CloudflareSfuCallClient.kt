package com.lingchat.app

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import livekit.org.webrtc.Camera2Enumerator
import livekit.org.webrtc.Camera1Enumerator
import livekit.org.webrtc.CameraEnumerator
import livekit.org.webrtc.CapturerObserver
import livekit.org.webrtc.VideoFrame
import livekit.org.webrtc.CameraVideoCapturer
import livekit.org.webrtc.DefaultVideoDecoderFactory
import livekit.org.webrtc.DefaultVideoEncoderFactory
import livekit.org.webrtc.EglBase
import livekit.org.webrtc.MediaConstraints
import livekit.org.webrtc.PeerConnection
import livekit.org.webrtc.PeerConnectionFactory
import livekit.org.webrtc.RtpReceiver
import livekit.org.webrtc.RtpTransceiver
import livekit.org.webrtc.SdpObserver
import livekit.org.webrtc.SessionDescription
import livekit.org.webrtc.SurfaceTextureHelper
import livekit.org.webrtc.VideoTrack
import livekit.org.webrtc.audio.JavaAudioDeviceModule
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Native Android Cloudflare Realtime SFU transport.
 *
 * This client is intentionally not selected by the call UI until the backend
 * advertises Cloudflare as the active transport and two-device tests pass.
 */
internal class CloudflareSfuCallClient(
    context: Context,
    private val apiBaseUrl: String,
    private val accessToken: String,
    private val callId: String,
    private val isVideo: Boolean,
    private val onState: (String) -> Unit,
    private val onLocalVideo: (VideoTrack?) -> Unit,
    private val onRemoteVideo: (String, VideoTrack?) -> Unit
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()
    private val egl = EglBase.create()
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val previousAudioMode = audioManager.mode
    private val previousSpeakerState = audioManager.isSpeakerphoneOn
    private var factory: PeerConnectionFactory? = null
    private var audioModule: JavaAudioDeviceModule? = null
    private var publishPc: PeerConnection? = null
    private var subscribePc: PeerConnection? = null
    private var audioSource: livekit.org.webrtc.AudioSource? = null
    private var audioTrack: livekit.org.webrtc.AudioTrack? = null
    private var videoSource: livekit.org.webrtc.VideoSource? = null
    private var camera: livekit.org.webrtc.VideoCapturer? = null
    private var textureHelper: SurfaceTextureHelper? = null
    private var localVideo: VideoTrack? = null
    private val remoteOwnerByMid = mutableMapOf<String, String>()
    private val pendingRemoteVideoByMid = mutableMapOf<String, VideoTrack>()
    @Volatile private var publishIceConnected = CountDownLatch(1)
    @Volatile private var subscribeIceConnected = CountDownLatch(1)
    @Volatile private var remoteAudioTrackReceived = CountDownLatch(1)
    @Volatile private var remoteVideoTrackReceived = CountDownLatch(1)
    private var configuredIceServers: List<PeerConnection.IceServer> = emptyList()
    @Volatile private var turnRelayAvailable = false
    @Volatile private var closed = false
    @Volatile private var started = false
    @Volatile private var microphoneEnabled = true
    @Volatile private var cameraEnabled = true
    @Volatile private var speakerEnabled = isVideo

    val eglContext: EglBase.Context get() = egl.eglBaseContext

    fun start() {
        if (started || closed) return
        started = true
        executor.execute {
            var lastError: Exception? = null
            for (attempt in 0 until 3) {
                if (closed) return@execute
                try {
                    if (attempt > 0) {
                        publishState("网络恢复中，正在重建媒体会话（第 ${attempt + 1}/3 次）…")
                        disposeAttemptResources()
                        publishIceConnected = CountDownLatch(1)
                        subscribeIceConnected = CountDownLatch(1)
                        remoteAudioTrackReceived = CountDownLatch(1)
                        remoteVideoTrackReceived = CountDownLatch(1)
                        Thread.sleep(attempt * 1500L)
                    } else {
                        publishState("正在获取安全网络连接配置…")
                    }
                    configureIceServers()
                    publishState(if (turnRelayAvailable) "已启用 Cloudflare TURN 中继，正在连接…" else "TURN 尚未配置，正在尝试 STUN 直连…")
                    initializeMedia()
                    setAudioRoute(speakerEnabled)
                    publishTracks()
                    subscribeToPeer()
                    publishState("好友音视频媒体链路已建立")
                    monitorConnection()
                    return@execute
                } catch (error: Exception) {
                    if (closed) return@execute
                    lastError = error
                    if (attempt < 2) {
                        publishState("连接中断，准备自动重连…")
                    }
                }
            }
            publishState("Cloudflare 通话连接失败：${lastError?.message ?: "网络错误"}，请检查网络后重试")
        }
    }

    private fun monitorConnection() {
        while (!closed) {
            val publishState = publishPc?.iceConnectionState()
                ?: throw IllegalStateException("本机媒体连接已关闭")
            val subscribeState = subscribePc?.iceConnectionState()
                ?: throw IllegalStateException("好友媒体连接已关闭")
            val states = listOf(publishState, subscribeState)
            if (states.any { it == PeerConnection.IceConnectionState.FAILED || it == PeerConnection.IceConnectionState.CLOSED }) {
                throw IllegalStateException("检测到媒体链路断开")
            }
            if (states.any { it == PeerConnection.IceConnectionState.DISCONNECTED }) {
                publishState("网络不稳定，正在等待链路恢复…")
                Thread.sleep(8000)
                if (closed) return
                val publishAfterGrace = publishPc?.iceConnectionState()
                val subscribeAfterGrace = subscribePc?.iceConnectionState()
                if (publishAfterGrace != PeerConnection.IceConnectionState.CONNECTED &&
                    publishAfterGrace != PeerConnection.IceConnectionState.COMPLETED ||
                    subscribeAfterGrace != PeerConnection.IceConnectionState.CONNECTED &&
                    subscribeAfterGrace != PeerConnection.IceConnectionState.COMPLETED
                ) throw IllegalStateException("网络恢复超时")
            } else {
                Thread.sleep(1000)
            }
        }
    }

    private fun disposeAttemptResources() {
        runCatching { camera?.stopCapture() }
        runCatching { camera?.dispose() }
        camera = null
        runCatching { publishPc?.close() }
        runCatching { publishPc?.dispose() }
        runCatching { subscribePc?.close() }
        runCatching { subscribePc?.dispose() }
        publishPc = null
        subscribePc = null
        runCatching { localVideo?.dispose() }
        localVideo = null
        runCatching { audioTrack?.dispose() }
        audioTrack = null
        runCatching { audioSource?.dispose() }
        audioSource = null
        runCatching { videoSource?.dispose() }
        videoSource = null
        runCatching { textureHelper?.dispose() }
        textureHelper = null
        runCatching { factory?.dispose() }
        factory = null
        runCatching { audioModule?.release() }
        audioModule = null
        synchronized(remoteOwnerByMid) {
            remoteOwnerByMid.clear()
            pendingRemoteVideoByMid.clear()
        }
        mainHandler.post {
            if (!closed) {
                onLocalVideo(null)
            }
        }
    }

    private fun initializeMedia() {
        synchronized(FACTORY_LOCK) {
            if (!factoryInitialized) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(appContext)
                        .createInitializationOptions()
                )
                factoryInitialized = true
            }
        }
        audioModule = JavaAudioDeviceModule.builder(appContext).createAudioDeviceModule()
        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(audioModule)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
        val constraints = MediaConstraints()
        audioSource = factory?.createAudioSource(constraints)
            ?: throw IllegalStateException("无法创建麦克风音频源")
        audioTrack = audioSource?.let { factory?.createAudioTrack("xiaxiaoji-sfu-audio", it) }
            ?: throw IllegalStateException("无法创建麦克风轨道")
        audioTrack?.setEnabled(true)

        if (isVideo) {
            // Create and enable the track before starting camera capture so early frames
            // cannot be lost before the media track exists.
            val source = factory?.createVideoSource(false)
                ?: throw IllegalStateException("无法创建视频源")
            val track = factory?.createVideoTrack("xiaxiaoji-sfu-video", source)
                ?: throw IllegalStateException("无法创建本地视频轨道")
            track.setEnabled(cameraEnabled)
            videoSource = source
            localVideo = track

            val enumerators: List<CameraEnumerator> = listOf(
                Camera2Enumerator(appContext),
                Camera1Enumerator(true)
            )
            var lastCameraError: String? = null
            var started = false
            for (enumerator in enumerators) {
                val names = enumerator.deviceNames.sortedByDescending { enumerator.isFrontFacing(it) }
                for (name in names) {
                    val capturer = runCatching { enumerator.createCapturer(name, null) }.getOrNull() ?: continue
                    val helper = runCatching {
                        SurfaceTextureHelper.create("XiaXiaoJiCloudflareCamera", egl.eglBaseContext)
                    }.getOrNull()
                    if (helper == null) {
                        runCatching { capturer.dispose() }
                        continue
                    }
                    try {
                        val upstreamObserver = source.capturerObserver
                        val observer = object : CapturerObserver {
                            override fun onCapturerStarted(success: Boolean) {
                                upstreamObserver.onCapturerStarted(success)
                                publishState(if (success) "Cloudflare 本机摄像头已启动，等待首帧…" else "Cloudflare 本机摄像头启动失败")
                            }

                            override fun onCapturerStopped() {
                                upstreamObserver.onCapturerStopped()
                            }

                            override fun onFrameCaptured(frame: VideoFrame) {
                                upstreamObserver.onFrameCaptured(frame)
                            }
                        }
                        capturer.initialize(helper, appContext, observer)
                        capturer.startCapture(640, 480, 24)
                        camera = capturer
                        textureHelper = helper
                        started = true
                        publishState("已打开${if (enumerator.isFrontFacing(name)) "前置" else "后置"}摄像头（${name}）")
                        mainHandler.post { if (!closed) onLocalVideo(track) }
                        break
                    } catch (error: Exception) {
                        lastCameraError = error.message ?: error.javaClass.simpleName
                        runCatching { capturer.stopCapture() }
                        runCatching { capturer.dispose() }
                        runCatching { helper.dispose() }
                    }
                }
                if (started) break
            }
            if (!started) {
                localVideo = null
                videoSource = null
                runCatching { track.dispose() }
                runCatching { source.dispose() }
                throw IllegalStateException(
                    "前后摄像头均无法启动" + (lastCameraError?.let { "：$it" } ?: "，请检查系统摄像头权限")
                )
            }
        }
    }

    private fun newPeerConnection(
        onRemoteTrack: ((String, livekit.org.webrtc.MediaStreamTrack?) -> Unit)? = null,
        onIceState: ((PeerConnection.IceConnectionState) -> Unit)? = null
    ): PeerConnection {
        val ice = configuredIceServers.ifEmpty {
            listOf(PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer())
        }
        val config = PeerConnection.RTCConfiguration(ice).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        }
        return factory?.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                onIceState?.invoke(state)
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> publishState("媒体连接已建立，正在确认音视频…")
                    PeerConnection.IceConnectionState.DISCONNECTED -> publishState("网络波动，正在恢复 Cloudflare 连接…")
                    PeerConnection.IceConnectionState.FAILED -> publishState("媒体连接失败，请检查网络后重试")
                    else -> Unit
                }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
            override fun onIceCandidate(candidate: livekit.org.webrtc.IceCandidate) {
                val candidateType = Regex("""\btyp\s+(host|srflx|relay)\b""")
                    .find(candidate.sdp)?.groupValues?.getOrNull(1) ?: "unknown"
                Log.d(RTC_LOG_TAG, "Local ICE candidate gathered: type=$candidateType")
            }
            override fun onIceCandidatesRemoved(candidates: Array<out livekit.org.webrtc.IceCandidate>) = Unit
            override fun onAddStream(stream: livekit.org.webrtc.MediaStream) = Unit
            override fun onRemoveStream(stream: livekit.org.webrtc.MediaStream) = Unit
            override fun onDataChannel(channel: livekit.org.webrtc.DataChannel) = Unit
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver, mediaStreams: Array<out livekit.org.webrtc.MediaStream>) = Unit
            override fun onTrack(transceiver: RtpTransceiver) {
                onRemoteTrack?.invoke(transceiver.mid.orEmpty(), transceiver.receiver.track())
            }
        }) ?: throw IllegalStateException("无法创建 Cloudflare WebRTC PeerConnection")
    }

    private fun publishTracks() {
        val session = api("POST", "/v1/calls/$callId/sfu/session", JSONObject().put("purpose", "publish"))
        val sessionId = session.getString("sessionId")
        val pc = newPeerConnection(onIceState = { state ->
            if (state == PeerConnection.IceConnectionState.CONNECTED || state == PeerConnection.IceConnectionState.COMPLETED) publishIceConnected.countDown()
        })
        publishPc = pc
        audioTrack?.let { pc.addTrack(it, listOf("xiaxiaoji-sfu-stream")) }
        if (isVideo) localVideo?.let { pc.addTrack(it, listOf("xiaxiaoji-sfu-stream")) }

        val offer = createDescription(pc, offer = true)
        setDescription(pc, offer, local = true)
        awaitIceGathering(pc)
        val gatheredOffer = pc.localDescription ?: throw IllegalStateException("本地 SDP 尚未准备好")
        val tracks = parseLocalTrackMids(gatheredOffer.description)
        if ((0 until tracks.length()).none { tracks.optJSONObject(it)?.optString("trackName") == "microphone" }) {
            throw IllegalStateException("未能识别本地麦克风媒体轨道")
        }
        val response = api(
            "POST",
            "/v1/calls/$callId/sfu/publish",
            JSONObject()
                .put("sessionId", sessionId)
                .put("sessionDescription", JSONObject().put("type", "offer").put("sdp", gatheredOffer.description))
                .put("tracks", tracks)
        )
        val answer = response.getJSONObject("sessionDescription")
        setDescription(
            pc,
            SessionDescription(SessionDescription.Type.ANSWER, answer.getString("sdp")),
            local = false
        )
    }

    private fun subscribeToPeer() {
        var publicationsReady = false
        for (attempt in 0 until 45) {
            if (closed) throw IllegalStateException("通话已结束")
            val status = try {
                api("GET", "/v1/calls/$callId/sfu/remote-publication")
            } catch (_: Exception) {
                null
            }
            if (status?.optBoolean("ready", false) == true) {
                publicationsReady = true
                break
            }
            if (attempt < 44) Thread.sleep(1000)
        }
        if (!publicationsReady) throw IllegalStateException("好友媒体尚未准备好，请稍后重试")

        val session = api("POST", "/v1/calls/$callId/sfu/session", JSONObject().put("purpose", "subscribe"))
        val sessionId = session.getString("sessionId")
        val pc = newPeerConnection(onRemoteTrack = { mid, track ->
            if (track?.kind() == "audio") remoteAudioTrackReceived.countDown()
            if (track is VideoTrack) {
                val ownerId = synchronized(remoteOwnerByMid) {
                    val owner = remoteOwnerByMid[mid]
                    if (owner == null) pendingRemoteVideoByMid[mid] = track
                    owner
                }
                if (ownerId != null) {
                    remoteVideoTrackReceived.countDown()
                    mainHandler.post { if (!closed) onRemoteVideo(ownerId, track) }
                }
            }
        }, onIceState = { state ->
            if (state == PeerConnection.IceConnectionState.CONNECTED || state == PeerConnection.IceConnectionState.COMPLETED) subscribeIceConnected.countDown()
        })
        subscribePc = pc
        val offerResponse = api(
            "POST",
            "/v1/calls/$callId/sfu/subscribe",
            JSONObject().put("sessionId", sessionId)
        )
        val remoteTracks = offerResponse.optJSONArray("tracks") ?: JSONArray()
        val pendingVideoDeliveries = synchronized(remoteOwnerByMid) {
            for (index in 0 until remoteTracks.length()) {
                val item = remoteTracks.optJSONObject(index) ?: continue
                val mid = item.optString("mid")
                val userId = item.optString("userId")
                if (mid.isNotBlank() && userId.isNotBlank()) remoteOwnerByMid[mid] = userId
            }
            val ready = pendingRemoteVideoByMid.mapNotNull { (mid, track) ->
                remoteOwnerByMid[mid]?.let { owner -> Triple(mid, owner, track) }
            }
            ready.forEach { pendingRemoteVideoByMid.remove(it.first) }
            ready
        }
        pendingVideoDeliveries.forEach { (_, ownerId, track) ->
            remoteVideoTrackReceived.countDown()
            mainHandler.post { if (!closed) onRemoteVideo(ownerId, track) }
        }
        val remoteOffer = offerResponse.getJSONObject("sessionDescription")
        setDescription(
            pc,
            SessionDescription(SessionDescription.Type.OFFER, remoteOffer.getString("sdp")),
            local = false
        )
        val answer = createDescription(pc, offer = false)
        setDescription(pc, answer, local = true)
        awaitIceGathering(pc)
        val gatheredAnswer = pc.localDescription ?: throw IllegalStateException("接收端 SDP 尚未准备好")
        api(
            "POST",
            "/v1/calls/$callId/sfu/renegotiate",
            JSONObject()
                .put("sessionId", sessionId)
                .put("sessionDescription", JSONObject().put("type", "answer").put("sdp", gatheredAnswer.description))
        )
        if (!publishIceConnected.await(25, TimeUnit.SECONDS)) throw IllegalStateException("本机到 Cloudflare 的媒体链路连接超时")
        if (!subscribeIceConnected.await(25, TimeUnit.SECONDS)) throw IllegalStateException("好友媒体链路连接超时，请检查网络或稍后重试")
        if (!remoteAudioTrackReceived.await(15, TimeUnit.SECONDS)) throw IllegalStateException("媒体链路已建立，但尚未收到好友语音轨道")
        if (isVideo && !remoteVideoTrackReceived.await(15, TimeUnit.SECONDS)) {
            throw IllegalStateException("媒体网络已连接，但未收到好友视频轨道；请检查好友摄像头是否已采集并发布视频")
        }
    }

    private fun parseLocalTrackMids(sdp: String): JSONArray {
        val result = JSONArray()
        var currentKind: String? = null
        var currentMid: String? = null
        fun append() {
            val kind = currentKind ?: return
            val mid = currentMid ?: return
            if (kind == "audio" || kind == "video") {
                result.put(JSONObject().put("mid", mid).put("trackName", if (kind == "audio") "microphone" else "camera"))
            }
        }
        sdp.lineSequence().forEach { line ->
            if (line.startsWith("m=")) {
                append()
                currentKind = line.removePrefix("m=").substringBefore(' ').lowercase()
                currentMid = null
            } else if (line.startsWith("a=mid:")) {
                currentMid = line.removePrefix("a=mid:").trim()
            }
        }
        append()
        return result
    }

    private fun createDescription(pc: PeerConnection, offer: Boolean): SessionDescription {
        val latch = CountDownLatch(1)
        val value = AtomicReference<SessionDescription?>()
        val error = AtomicReference<String?>()
        val observer = object : SdpObserver {
            override fun onCreateSuccess(description: SessionDescription) {
                value.set(description)
                latch.countDown()
            }
            override fun onSetSuccess() = Unit
            override fun onCreateFailure(message: String) {
                error.set(message)
                latch.countDown()
            }
            override fun onSetFailure(message: String) {
                error.set(message)
                latch.countDown()
            }
        }
        if (offer) pc.createOffer(observer, MediaConstraints()) else pc.createAnswer(observer, MediaConstraints())
        if (!latch.await(20, TimeUnit.SECONDS)) throw IllegalStateException("创建 SDP 超时")
        error.get()?.let { throw IllegalStateException(it) }
        return value.get() ?: throw IllegalStateException("创建 SDP 失败")
    }

    private fun setDescription(pc: PeerConnection, description: SessionDescription, local: Boolean) {
        val latch = CountDownLatch(1)
        val error = AtomicReference<String?>()
        val observer = object : SdpObserver {
            override fun onCreateSuccess(value: SessionDescription) = Unit
            override fun onSetSuccess() { latch.countDown() }
            override fun onCreateFailure(message: String) {
                error.set(message)
                latch.countDown()
            }
            override fun onSetFailure(message: String) {
                error.set(message)
                latch.countDown()
            }
        }
        if (local) pc.setLocalDescription(observer, description) else pc.setRemoteDescription(observer, description)
        if (!latch.await(20, TimeUnit.SECONDS)) throw IllegalStateException("设置 SDP 超时")
        error.get()?.let { throw IllegalStateException(it) }
    }

    private fun awaitIceGathering(pc: PeerConnection) {
        val latch = CountDownLatch(1)
        val observer = object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
                if (state == PeerConnection.IceGatheringState.COMPLETE) latch.countDown()
            }
            override fun onIceCandidate(candidate: livekit.org.webrtc.IceCandidate) = Unit
            override fun onIceCandidatesRemoved(candidates: Array<out livekit.org.webrtc.IceCandidate>) = Unit
            override fun onAddStream(stream: livekit.org.webrtc.MediaStream) = Unit
            override fun onRemoveStream(stream: livekit.org.webrtc.MediaStream) = Unit
            override fun onDataChannel(channel: livekit.org.webrtc.DataChannel) = Unit
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver, mediaStreams: Array<out livekit.org.webrtc.MediaStream>) = Unit
            override fun onTrack(transceiver: RtpTransceiver) = Unit
        }
        // The active observer already receives gathering callbacks. Polling the state
        // avoids replacing it and handles the case where gathering completed quickly.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(18)
        while (!closed && System.nanoTime() < deadline) {
            if (pc.iceGatheringState() == PeerConnection.IceGatheringState.COMPLETE) return
            Thread.sleep(100)
        }
        if (pc.iceGatheringState() != PeerConnection.IceGatheringState.COMPLETE) {
            throw IllegalStateException("ICE 候选收集超时")
        }
    }

    private fun configureIceServers() {
        val response = api("GET", "/v1/calls/$callId/sfu/ice-servers")
        val rawServers = response.optJSONArray("iceServers") ?: JSONArray()
        var turnUrlCount = 0
        var authenticatedTurnUrlCount = 0
        val parsed = buildList {
            for (index in 0 until rawServers.length()) {
                val item = rawServers.optJSONObject(index) ?: continue
                val urlsValue = item.opt("urls")
                val urls = when (urlsValue) {
                    is String -> listOf(urlsValue)
                    is JSONArray -> (0 until urlsValue.length()).mapNotNull {
                        urlsValue.optString(it).takeIf(String::isNotBlank)
                    }
                    else -> emptyList()
                }
                val username = item.optString("username").takeIf { it.isNotBlank() && it != "null" }
                val credential = item.optString("credential").takeIf { it.isNotBlank() && it != "null" }
                urls.forEach { url ->
                    val isTurn = url.startsWith("turn:", ignoreCase = true) ||
                        url.startsWith("turns:", ignoreCase = true)
                    if (isTurn) {
                        turnUrlCount += 1
                        if (username != null && credential != null) authenticatedTurnUrlCount += 1
                    }
                    val builder = PeerConnection.IceServer.builder(url)
                    if (username != null) builder.setUsername(username)
                    if (credential != null) builder.setPassword(credential)
                    add(builder.createIceServer())
                }
            }
        }
        if (parsed.isEmpty()) throw IllegalStateException("服务器没有返回有效的 ICE 网络配置")
        if (response.optBoolean("turnConfigured", false) && authenticatedTurnUrlCount == 0) {
            throw IllegalStateException("服务器声明已配置 TURN，但没有返回带短期凭证的 TURN 地址")
        }
        configuredIceServers = parsed
        turnRelayAvailable = authenticatedTurnUrlCount > 0
        Log.i(
            RTC_LOG_TAG,
            "ICE configuration loaded: servers=${parsed.size}, turnUrls=$turnUrlCount, authenticatedTurnUrls=$authenticatedTurnUrlCount"
        )
    }

    private fun api(method: String, path: String, payload: JSONObject? = null): JSONObject {
        val url = apiBaseUrl.trimEnd('/') + path
        val builder = Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $accessToken")
        if (method == "GET") builder.get() else {
            val body = (payload ?: JSONObject()).toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            builder.method(method, body)
        }
        http.newCall(builder.build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val code = runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty()
                throw IllegalStateException(code.ifBlank { "通话服务请求失败（${response.code}）" })
            }
            return if (body.isBlank()) JSONObject() else JSONObject(body)
        }
    }

    fun setMicrophoneEnabled(enabled: Boolean) {
        microphoneEnabled = enabled
        audioTrack?.setEnabled(enabled)
    }

    fun setCameraEnabled(enabled: Boolean) {
        cameraEnabled = enabled
        localVideo?.setEnabled(enabled)
    }

    fun setSpeakerEnabled(enabled: Boolean) {
        speakerEnabled = enabled
        setAudioRoute(enabled)
    }

    private fun setAudioRoute(speaker: Boolean) {
        runCatching {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = speaker
        }
    }

    private fun publishState(message: String) {
        mainHandler.post { if (!closed) onState(message) }
    }

    fun close() {
        if (closed) return
        closed = true
        executor.shutdownNow()
        runCatching { camera?.stopCapture() }
        runCatching { camera?.dispose() }
        camera = null
        mainHandler.post {
            onLocalVideo(null)
            synchronized(remoteOwnerByMid) {
                remoteOwnerByMid.values.toSet()
            }.forEach { onRemoteVideo(it, null) }
            synchronized(remoteOwnerByMid) {
                pendingRemoteVideoByMid.clear()
            }
        }
        runCatching { publishPc?.close() }
        runCatching { publishPc?.dispose() }
        runCatching { subscribePc?.close() }
        runCatching { subscribePc?.dispose() }
        publishPc = null
        subscribePc = null
        runCatching { localVideo?.dispose() }
        runCatching { audioTrack?.dispose() }
        runCatching { audioSource?.dispose() }
        runCatching { videoSource?.dispose() }
        runCatching { textureHelper?.dispose() }
        runCatching { factory?.dispose() }
        runCatching { audioModule?.release() }
        runCatching {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = previousSpeakerState
            audioManager.mode = previousAudioMode
        }
        runCatching { egl.release() }
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    companion object {
        private const val RTC_LOG_TAG = "LingChatRTC"
        private val FACTORY_LOCK = Any()
        @Volatile private var factoryInitialized = false
    }
}
