package com.zdtd.chat.call

import android.content.Context
import android.media.AudioManager
import com.zdtd.chat.core.CallIce
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera1Enumerator
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack

internal enum class RtcLink { CHECKING, CONNECTED, DISCONNECTED, FAILED }

internal interface CallLink {
    fun offer()
    fun receiveOffer(sdp: String)
    fun receiveAnswer(sdp: String)
    fun receiveIce(candidate: CallIce)
    fun close()
}

internal interface CallMedia {
    val eglContext: EglBase.Context?
    val localVideo: VideoTrack?
    fun link(description: (answer: Boolean, sdp: String) -> Unit, ice: (CallIce) -> Unit, status: (RtcLink) -> Unit, video: (VideoTrack?) -> Unit): CallLink?
    fun mute(muted: Boolean)
    fun speaker(on: Boolean)
    fun camera(on: Boolean): Boolean
    fun close()
}

private val rtcIceServers = listOf(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())

/** One microphone/encoder source per call, shared by the room's bounded mesh. No TURN or media relay. */
internal class RtcMedia(private val context: Context, private val group: Boolean, private val main: (() -> Unit) -> Unit) : CallMedia {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val oldMode = audioManager?.mode
    @Suppress("DEPRECATION") private val oldSpeaker = audioManager?.isSpeakerphoneOn
    private val egl = EglBase.create()
    private val factory: PeerConnectionFactory
    private val audioSource: AudioSource
    private val audioTrack: AudioTrack
    private val videoSource: VideoSource?
    override val localVideo: VideoTrack?
    override val eglContext get() = egl.eglBaseContext
    private var capturer: CameraVideoCapturer? = null
    private var capturerThread: SurfaceTextureHelper? = null

    init {
        try {
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
            factory = PeerConnectionFactory.builder()
                .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, false))
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
                .createPeerConnectionFactory()
            audioSource = factory.createAudioSource(MediaConstraints())
            audioTrack = factory.createAudioTrack("zdt-audio", audioSource)
            videoSource = if (group) factory.createVideoSource(false) else null
            localVideo = videoSource?.let { factory.createVideoTrack("zdt-video", it).apply { setEnabled(false) } }
        } catch (failure: Throwable) {
            egl.release()
            throw failure
        }
        runCatching { audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION }
        speaker(group)
    }

    override fun link(description: (Boolean, String) -> Unit, ice: (CallIce) -> Unit, status: (RtcLink) -> Unit, video: (VideoTrack?) -> Unit): CallLink? {
        val result = RtcLinkHandle(main, description, ice, status, video)
        val config = PeerConnection.RTCConfiguration(rtcIceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        }
        val pc = factory.createPeerConnection(config, result.observer) ?: return null
        result.pc = pc
        pc.addTrack(audioTrack, listOf("zdt-media"))
        localVideo?.let { pc.addTrack(it, listOf("zdt-media")) }
        return result
    }

    override fun mute(muted: Boolean) { audioTrack.setEnabled(!muted) }

    @Suppress("DEPRECATION")
    override fun speaker(on: Boolean) { runCatching { audioManager?.isSpeakerphoneOn = on } }

    override fun camera(on: Boolean): Boolean {
        val source = videoSource ?: return false
        val track = localVideo ?: return false
        if (!on) { track.setEnabled(false); stopCamera(); return true }
        if (capturer != null) return true
        return runCatching {
            val cameras = if (Camera2Enumerator.isSupported(context)) Camera2Enumerator(context) else Camera1Enumerator(true)
            val name = cameras.deviceNames.firstOrNull { cameras.isFrontFacing(it) } ?: cameras.deviceNames.firstOrNull() ?: return false
            val camera = cameras.createCapturer(name, null) ?: return false
            capturer = camera
            val thread = SurfaceTextureHelper.create("zdt-camera", egl.eglBaseContext) ?: error("camera texture unavailable")
            capturerThread = thread
            camera.initialize(thread, context, source.capturerObserver)
            camera.startCapture(640, 360, 20)
            track.setEnabled(true)
            true
        }.getOrElse { stopCamera(); false }
    }

    private fun stopCamera() {
        val current = capturer
        capturer = null
        runCatching { current?.stopCapture() }
        runCatching { current?.dispose() }
        capturerThread?.dispose()
        capturerThread = null
    }

    @Suppress("DEPRECATION")
    override fun close() {
        stopCamera()
        localVideo?.dispose(); videoSource?.dispose()
        audioTrack.dispose(); audioSource.dispose()
        factory.dispose(); egl.release()
        runCatching {
            if (oldSpeaker != null) audioManager?.isSpeakerphoneOn = oldSpeaker
            if (oldMode != null) audioManager?.mode = oldMode
        }
    }
}

/** Trickle ICE keeps LAN candidates useful even when the STUN server cannot be contacted. */
private class RtcLinkHandle(
    private val main: (() -> Unit) -> Unit,
    private val description: (Boolean, String) -> Unit,
    private val ice: (CallIce) -> Unit,
    private val status: (RtcLink) -> Unit,
    private val video: (VideoTrack?) -> Unit,
) : CallLink {
    var pc: PeerConnection? = null
    private var offering = false
    private var remoteSet = false
    private var remoteApplied = false
    private var closed = false
    private var localSet = false
    private val queuedIce = LinkedHashSet<CallIce>()
    private val seenIce = LinkedHashSet<CallIce>()

    val observer = object : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceCandidate(candidate: IceCandidate) {
            val value = CallIce(candidate.sdpMid.orEmpty(), candidate.sdpMLineIndex, candidate.sdp)
            if (CallIce.decode(value.encode()) != null) main { if (!closed) ice(value) }
        }
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
        override fun onAddStream(stream: MediaStream) = Unit
        override fun onRemoveStream(stream: MediaStream) = Unit
        override fun onDataChannel(channel: DataChannel) = Unit
        override fun onRenegotiationNeeded() = Unit
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) { if (state == PeerConnection.IceGatheringState.COMPLETE) main { emitDescription() } }
        override fun onTrack(transceiver: RtpTransceiver) {
            val track = transceiver.receiver.track() as? VideoTrack ?: return
            main { if (!closed) video(track) }
        }
        override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
            main { if (!closed) status(when (state) {
                PeerConnection.PeerConnectionState.CONNECTED -> RtcLink.CONNECTED
                PeerConnection.PeerConnectionState.DISCONNECTED -> RtcLink.DISCONNECTED
                PeerConnection.PeerConnectionState.FAILED, PeerConnection.PeerConnectionState.CLOSED -> RtcLink.FAILED
                else -> RtcLink.CHECKING
            }) }
        }
    }

    private fun emitDescription() {
        val active = pc ?: return
        if (closed || !localSet) return
        val local = active.localDescription ?: return
        // Candidates use their own trickle messages. Keep SDP small and avoid coupling a valid
        // offer to every candidate (for example TCP hints an older client may ignore).
        val sdp = local.description.lineSequence().map { it.trimEnd('\r') }.filterNot {
            it.startsWith("a=candidate:") || it == "a=end-of-candidates"
        }.joinToString("\r\n")
        description(local.type == SessionDescription.Type.ANSWER, sdp)
    }

    private fun makeSdp(answer: Boolean) {
        val handler = object : SdpActions() {
            override fun onCreateSuccess(value: SessionDescription) {
                main {
                    pc?.setLocalDescription(object : SdpActions() {
                        override fun onSetSuccess() { main { localSet = true; emitDescription() } }
                    }, value)
                }
            }
        }
        if (answer) pc?.createAnswer(handler, MediaConstraints()) else pc?.createOffer(handler, MediaConstraints())
    }

    override fun offer() {
        if (closed || offering) return
        offering = true
        makeSdp(false)
    }

    override fun receiveOffer(sdp: String) = setRemote(sdp, answer = false)
    override fun receiveAnswer(sdp: String) = setRemote(sdp, answer = true)

    override fun receiveIce(candidate: CallIce) {
        if (closed || seenIce.size >= 32 || !seenIce.add(candidate)) return
        if (remoteApplied) applyIce(candidate) else queuedIce.add(candidate)
    }

    private fun applyIce(candidate: CallIce) {
        pc?.addIceCandidate(IceCandidate(candidate.mid.ifEmpty { null }, candidate.index, candidate.value))
    }

    private fun setRemote(sdp: String, answer: Boolean) {
        if (closed || remoteSet || offering != answer) return
        remoteSet = true
        pc?.setRemoteDescription(object : SdpActions() {
            override fun onSetSuccess() { main {
                if (!closed) {
                    remoteApplied = true
                    queuedIce.forEach(::applyIce)
                    queuedIce.clear()
                    if (!answer) makeSdp(true)
                }
            } }
        }, SessionDescription(if (answer) SessionDescription.Type.ANSWER else SessionDescription.Type.OFFER, sdp))
    }

    override fun close() {
        closed = true
        pc?.dispose()
        pc = null
    }

    private open inner class SdpActions : SdpObserver {
        override fun onCreateSuccess(value: SessionDescription) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String) { fail() }
        override fun onSetFailure(error: String) { fail() }
        private fun fail() { main { if (!closed) status(RtcLink.FAILED) } }
    }
}
