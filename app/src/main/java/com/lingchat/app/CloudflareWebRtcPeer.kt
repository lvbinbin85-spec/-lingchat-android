package com.lingchat.app

import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SessionDescription

/**
 * Small native WebRTC peer wrapper for the Cloudflare Realtime SFU migration.
 *
 * This class deliberately does not connect to Cloudflare or replace the current
 * LiveKit call flow yet. The backend must first provide an authorized SFU
 * session and ICE configuration; the caller then drives SDP and ICE through the
 * authenticated signaling/API layer.
 */
internal class CloudflareWebRtcPeer(
    factory: PeerConnectionFactory,
    iceServers: List<PeerConnection.IceServer>,
    private val onIceCandidate: (IceCandidate) -> Unit,
    private val onConnectionState: (PeerConnection.PeerConnectionState) -> Unit
) : AutoCloseable {

    private val peerConnection: PeerConnection

    init {
        val configuration = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        peerConnection = requireNotNull(
            factory.createPeerConnection(configuration, object : PeerConnection.Observer {
                override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
                override fun onStandardizedIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
                override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
                    onConnectionState(state)
                }
                override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
                override fun onIceCandidate(candidate: IceCandidate) {
                    this@CloudflareWebRtcPeer.onIceCandidate(candidate)
                }
                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
                override fun onAddStream(stream: org.webrtc.MediaStream) = Unit
                override fun onRemoveStream(stream: org.webrtc.MediaStream) = Unit
                override fun onDataChannel(channel: org.webrtc.DataChannel) = Unit
                override fun onRenegotiationNeeded() = Unit
                override fun onAddTrack(receiver: org.webrtc.RtpReceiver, streams: Array<out org.webrtc.MediaStream>) = Unit
                override fun onTrack(transceiver: org.webrtc.RtpTransceiver) = Unit
            })
        ) { "Unable to create WebRTC PeerConnection" }
    }

    fun createOffer(
        constraints: MediaConstraints = MediaConstraints(),
        onSuccess: (SessionDescription) -> Unit,
        onFailure: (String) -> Unit
    ) {
        peerConnection.createOffer(object : SdpObserverAdapter() {
            override fun onCreateSuccess(description: SessionDescription) {
                peerConnection.setLocalDescription(object : SdpObserverAdapter() {
                    override fun onSetSuccess() = onSuccess(description)
                    override fun onSetFailure(error: String) = onFailure(error)
                }, description)
            }

            override fun onCreateFailure(error: String) = onFailure(error)
        }, constraints)
    }

    fun applyRemoteDescription(
        description: SessionDescription,
        onSuccess: () -> Unit,
        onFailure: (String) -> Unit
    ) {
        peerConnection.setRemoteDescription(object : SdpObserverAdapter() {
            override fun onSetSuccess() = onSuccess()
            override fun onSetFailure(error: String) = onFailure(error)
        }, description)
    }

    fun addRemoteIceCandidate(candidate: IceCandidate): Boolean =
        peerConnection.addIceCandidate(candidate)

    override fun close() {
        peerConnection.close()
        peerConnection.dispose()
    }
}

private open class SdpObserverAdapter : org.webrtc.SdpObserver {
    override fun onCreateSuccess(description: SessionDescription) = Unit
    override fun onSetSuccess() = Unit
    override fun onCreateFailure(error: String) = Unit
    override fun onSetFailure(error: String) = Unit
}
