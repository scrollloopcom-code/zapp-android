package com.scrollloop.zapp.feature.calls

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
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
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.CopyOnWriteArraySet
import javax.inject.Inject
import javax.inject.Singleton

data class IceCandidateSignal(
    val sdpMid: String?,
    val sdpMLineIndex: Int,
    val candidate: String
)

data class SdpSignal(
    val type: String,
    val sdp: String
)

/**
 * Manages Stream WebRTC PeerConnection, camera/mic media tracks, VideoSinks, and Android AudioManager routing.
 */
@Singleton
class WebRtcCallManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mediaLock = Mutex()

    private var eglBase: EglBase? = null
    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var audioDeviceModule: JavaAudioDeviceModule? = null

    private var peerConnection: PeerConnection? = null
    private var audioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null
    private var videoSource: VideoSource? = null
    private var localVideoTrack: VideoTrack? = null
    private var remoteVideoTrack: VideoTrack? = null
    private var videoCapturer: CameraVideoCapturer? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null

    private var audioFocusRequest: AudioFocusRequest? = null
    private var previousAudioMode: Int = AudioManager.MODE_NORMAL
    private var previousSpeakerState: Boolean = false
    private var audioConfigured = false

    private val localSinks = CopyOnWriteArraySet<VideoSink>()
    private val remoteSinks = CopyOnWriteArraySet<VideoSink>()

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private val _isCameraOff = MutableStateFlow(false)
    val isCameraOff: StateFlow<Boolean> = _isCameraOff.asStateFlow()

    private val _isSpeakerOn = MutableStateFlow(false)
    val isSpeakerOn: StateFlow<Boolean> = _isSpeakerOn.asStateFlow()

    private val _isFrontCamera = MutableStateFlow(true)
    val isFrontCamera: StateFlow<Boolean> = _isFrontCamera.asStateFlow()

    private val _hasRemoteVideo = MutableStateFlow(false)
    val hasRemoteVideo: StateFlow<Boolean> = _hasRemoteVideo.asStateFlow()

    private val _connectionState = MutableStateFlow(PeerConnection.PeerConnectionState.NEW)
    val connectionState: StateFlow<PeerConnection.PeerConnectionState> = _connectionState.asStateFlow()

    private val _localIceCandidates = MutableSharedFlow<IceCandidateSignal>(extraBufferCapacity = 64)
    val localIceCandidates: SharedFlow<IceCandidateSignal> = _localIceCandidates.asSharedFlow()

    @Synchronized
    fun getEglBaseContext(): EglBase.Context {
        if (eglBase == null) {
            eglBase = EglBase.create()
        }
        return eglBase!!.eglBaseContext
    }

    @Synchronized
    private fun ensureFactory(): PeerConnectionFactory {
        peerConnectionFactory?.let { return it }

        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )

        val eglCtx = getEglBaseContext()
        val adm = JavaAudioDeviceModule.builder(context)
            .setUseHardwareAcousticEchoCanceler(JavaAudioDeviceModule.isBuiltInAcousticEchoCancelerSupported())
            .setUseHardwareNoiseSuppressor(JavaAudioDeviceModule.isBuiltInNoiseSuppressorSupported())
            .createAudioDeviceModule()
        audioDeviceModule = adm

        val encoderFactory = DefaultVideoEncoderFactory(eglCtx, true, true)
        val decoderFactory = DefaultVideoDecoderFactory(eglCtx)

        return PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)
            .createPeerConnectionFactory()
            .also { peerConnectionFactory = it }
    }

    /**
     * Configures AudioManager for VoIP. Defaults to Earpiece for voice calls and Speaker for video calls.
     */
    fun configureAudioForCall(isVideo: Boolean) {
        if (!audioConfigured) {
            previousAudioMode = audioManager.mode
            @Suppress("DEPRECATION")
            previousSpeakerState = audioManager.isSpeakerphoneOn
            audioConfigured = true
        }
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val focusReq = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener { }
            .build()
        audioFocusRequest = focusReq
        audioManager.requestAudioFocus(focusReq)

        setSpeakerEnabled(isVideo)
    }

    fun setSpeakerEnabled(enabled: Boolean) {
        _isSpeakerOn.value = enabled
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val targetType = if (enabled) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            } else {
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            }
            val device = audioManager.availableCommunicationDevices.firstOrNull {
                it.type == targetType
            }
            if (device != null) {
                audioManager.setCommunicationDevice(device)
            } else if (!enabled) {
                audioManager.clearCommunicationDevice()
            }
        }
        @Suppress("DEPRECATION")
        audioManager.isSpeakerphoneOn = enabled
    }

    fun toggleSpeaker(): Boolean {
        val next = !_isSpeakerOn.value
        setSpeakerEnabled(next)
        return next
    }

    fun toggleMute(): Boolean {
        val next = !_isMuted.value
        _isMuted.value = next
        localAudioTrack?.setEnabled(!next)
        audioDeviceModule?.setMicrophoneMute(next)
        return next
    }

    fun toggleCamera(): Boolean {
        val next = !_isCameraOff.value
        _isCameraOff.value = next
        localVideoTrack?.setEnabled(!next)
        return next
    }

    fun switchCamera() {
        val capturer = videoCapturer ?: return
        capturer.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                _isFrontCamera.value = isFrontCamera
            }

            override fun onCameraSwitchError(errorDescription: String?) = Unit
        })
    }

    fun attachLocalSink(sink: VideoSink) {
        if (localSinks.add(sink)) {
            localVideoTrack?.addSink(sink)
        }
    }

    fun detachLocalSink(sink: VideoSink) {
        if (localSinks.remove(sink)) {
            localVideoTrack?.removeSink(sink)
        }
    }

    fun attachRemoteSink(sink: VideoSink) {
        if (remoteSinks.add(sink)) {
            remoteVideoTrack?.addSink(sink)
        }
    }

    fun detachRemoteSink(sink: VideoSink) {
        if (remoteSinks.remove(sink)) {
            remoteVideoTrack?.removeSink(sink)
        }
    }

    suspend fun startSession(
        isVideo: Boolean,
        iceServers: List<PeerConnection.IceServer> = defaultIceServers()
    ) = mediaLock.withLock {
        disposeCallInternal()
        configureAudioForCall(isVideo)

        val factory = ensureFactory()
        _isMuted.value = false
        _isCameraOff.value = false
        _isFrontCamera.value = true
        _hasRemoteVideo.value = false
        _connectionState.value = PeerConnection.PeerConnectionState.NEW

        val audioConstraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
        }
        val aSource = factory.createAudioSource(audioConstraints)
        audioSource = aSource
        val aTrack = factory.createAudioTrack("zapp_audio_0", aSource).apply {
            setEnabled(true)
        }
        localAudioTrack = aTrack

        if (isVideo) {
            val capturer = createCameraCapturer()
            if (capturer != null) {
                videoCapturer = capturer
                val helper = SurfaceTextureHelper.create("ZappCaptureThread", getEglBaseContext())
                surfaceTextureHelper = helper
                val vSource = factory.createVideoSource(capturer.isScreencast)
                videoSource = vSource
                capturer.initialize(helper, context, vSource.capturerObserver)
                runCatching { capturer.startCapture(640, 480, 24) }

                val vTrack = factory.createVideoTrack("zapp_video_0", vSource).apply {
                    setEnabled(true)
                }
                localVideoTrack = vTrack
                localSinks.forEach { vTrack.addSink(it) }
            }
        }

        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceCandidatePoolSize = 4
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

        val pc = factory.createPeerConnection(rtcConfig, peerObserver)
            ?: throw IllegalStateException("Failed to create WebRTC PeerConnection")
        peerConnection = pc

        val streamIds = listOf("zapp_stream")
        pc.addTrack(aTrack, streamIds)
        localVideoTrack?.let { pc.addTrack(it, streamIds) }
    }

    suspend fun createOffer(): SdpSignal {
        val pc = peerConnection ?: throw IllegalStateException("PeerConnection not initialized")
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(
                MediaConstraints.KeyValuePair(
                    "OfferToReceiveVideo",
                    if (localVideoTrack != null) "true" else "false"
                )
            )
        }
        val rawOffer = awaitCreateSdp { observer -> pc.createOffer(observer, constraints) }
        val tunedSdp = SessionDescription(
            rawOffer.type,
            optimizeSdpForLowBandwidth(rawOffer.description)
        )
        runCatching {
            awaitSetSdp { observer -> pc.setLocalDescription(observer, tunedSdp) }
        }.getOrElse {
            awaitSetSdp { observer -> pc.setLocalDescription(observer, rawOffer) }
        }
        val finalDesc = pc.localDescription ?: rawOffer
        return SdpSignal(
            type = finalDesc.type.canonicalForm(),
            sdp = finalDesc.description
        )
    }

    suspend fun createAnswer(): SdpSignal {
        val pc = peerConnection ?: throw IllegalStateException("PeerConnection not initialized")
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        }
        val rawAnswer = awaitCreateSdp { observer -> pc.createAnswer(observer, constraints) }
        val tunedSdp = SessionDescription(
            rawAnswer.type,
            optimizeSdpForLowBandwidth(rawAnswer.description)
        )
        runCatching {
            awaitSetSdp { observer -> pc.setLocalDescription(observer, tunedSdp) }
        }.getOrElse {
            awaitSetSdp { observer -> pc.setLocalDescription(observer, rawAnswer) }
        }
        val finalDesc = pc.localDescription ?: rawAnswer
        return SdpSignal(
            type = finalDesc.type.canonicalForm(),
            sdp = finalDesc.description
        )
    }

    suspend fun setRemoteDescription(type: String, sdp: String) {
        val pc = peerConnection ?: return
        val sdpType = SessionDescription.Type.fromCanonicalForm(type.lowercase())
        val desc = SessionDescription(sdpType, sdp)
        awaitSetSdp { observer -> pc.setRemoteDescription(observer, desc) }
    }

    fun addIceCandidate(signal: IceCandidateSignal) {
        val pc = peerConnection ?: return
        val candidate = IceCandidate(signal.sdpMid ?: "", signal.sdpMLineIndex, signal.candidate)
        pc.addIceCandidate(candidate)
    }

    fun hasRemoteDescription(): Boolean = peerConnection?.remoteDescription != null

    suspend fun disposeCall() = mediaLock.withLock {
        disposeCallInternal()
    }

    private fun disposeCallInternal() {
        remoteSinks.forEach { sink -> remoteVideoTrack?.removeSink(sink) }
        remoteVideoTrack = null
        _hasRemoteVideo.value = false

        localSinks.forEach { sink -> localVideoTrack?.removeSink(sink) }
        runCatching { videoCapturer?.stopCapture() }
        runCatching { videoCapturer?.dispose() }
        videoCapturer = null

        runCatching { surfaceTextureHelper?.dispose() }
        surfaceTextureHelper = null

        runCatching { localVideoTrack?.dispose() }
        localVideoTrack = null
        runCatching { videoSource?.dispose() }
        videoSource = null

        runCatching { localAudioTrack?.dispose() }
        localAudioTrack = null
        runCatching { audioSource?.dispose() }
        audioSource = null

        runCatching { peerConnection?.close() }
        runCatching { peerConnection?.dispose() }
        peerConnection = null

        _connectionState.value = PeerConnection.PeerConnectionState.CLOSED
        _isMuted.value = false
        _isCameraOff.value = false
        _isSpeakerOn.value = false

        restoreAudio()
    }

    private fun restoreAudio() {
        if (!audioConfigured) return
        audioConfigured = false
        audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        audioFocusRequest = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { audioManager.clearCommunicationDevice() }
        }
        @Suppress("DEPRECATION")
        audioManager.isSpeakerphoneOn = previousSpeakerState
        audioManager.mode = previousAudioMode
    }

    private fun createCameraCapturer(): CameraVideoCapturer? {
        val enumerator = Camera2Enumerator(context)
        val devices = enumerator.deviceNames
        val front = devices.firstOrNull { enumerator.isFrontFacing(it) }
        val back = devices.firstOrNull { !enumerator.isFrontFacing(it) }
        val ordered = listOfNotNull(front, back)
        for (name in ordered) {
            val capturer = enumerator.createCapturer(name, null)
            if (capturer != null) {
                _isFrontCamera.value = enumerator.isFrontFacing(name)
                return capturer
            }
        }
        return null
    }

    private val peerObserver = object : PeerConnection.Observer {
        override fun onSignalingChange(newState: PeerConnection.SignalingState?) = Unit

        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
            if (newState == PeerConnection.IceConnectionState.FAILED) {
                runCatching { peerConnection?.restartIce() }
            }
        }

        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) = Unit

        override fun onIceCandidate(candidate: IceCandidate?) {
            candidate ?: return
            _localIceCandidates.tryEmit(
                IceCandidateSignal(
                    sdpMid = candidate.sdpMid,
                    sdpMLineIndex = candidate.sdpMLineIndex,
                    candidate = candidate.sdp
                )
            )
        }

        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
        override fun onAddStream(stream: MediaStream?) {
            val track = stream?.videoTracks?.firstOrNull() ?: return
            attachRemoteVideoTrack(track)
        }

        override fun onRemoveStream(stream: MediaStream?) = Unit
        override fun onDataChannel(dataChannel: DataChannel?) = Unit
        override fun onRenegotiationNeeded() = Unit

        override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {
            val track = receiver?.track() as? VideoTrack ?: return
            attachRemoteVideoTrack(track)
        }

        override fun onTrack(transceiver: RtpTransceiver?) {
            val track = transceiver?.receiver?.track() as? VideoTrack ?: return
            attachRemoteVideoTrack(track)
        }

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
            if (newState != null) {
                _connectionState.value = newState
            }
        }
    }

    private fun attachRemoteVideoTrack(track: VideoTrack) {
        remoteSinks.forEach { remoteVideoTrack?.removeSink(it) }
        remoteVideoTrack = track
        track.setEnabled(true)
        remoteSinks.forEach { track.addSink(it) }
        _hasRemoteVideo.value = true
    }

    private suspend fun awaitCreateSdp(block: (SdpObserver) -> Unit): SessionDescription {
        val deferred = CompletableDeferred<SessionDescription>()
        block(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                if (sdp != null) deferred.complete(sdp)
                else deferred.completeExceptionally(IllegalStateException("Null SDP created"))
            }

            override fun onCreateFailure(error: String?) {
                deferred.completeExceptionally(IllegalStateException(error ?: "SDP create failed"))
            }

            override fun onSetSuccess() = Unit
            override fun onSetFailure(error: String?) = Unit
        })
        return deferred.await()
    }

    private suspend fun awaitSetSdp(block: (SdpObserver) -> Unit) {
        val deferred = CompletableDeferred<Unit>()
        block(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) = Unit
            override fun onCreateFailure(error: String?) = Unit
            override fun onSetSuccess() {
                deferred.complete(Unit)
            }

            override fun onSetFailure(error: String?) {
                deferred.completeExceptionally(IllegalStateException(error ?: "SDP set failed"))
            }
        })
        deferred.await()
    }

    companion object {
        fun defaultIceServers(): List<PeerConnection.IceServer> = listOf(
            PeerConnection.IceServer.builder(
                listOf(
                    "stun:stun.l.google.com:19302",
                    "stun:stun1.l.google.com:19302",
                    "stun:stun.cloudflare.com:3478"
                )
            ).createIceServer(),
            PeerConnection.IceServer.builder(
                listOf(
                    "turn:openrelay.metered.ca:80",
                    "turn:openrelay.metered.ca:443",
                    "turns:openrelay.metered.ca:443"
                )
            )
                .setUsername("openrelayproject")
                .setPassword("openrelayproject")
                .createIceServer()
        )

        fun optimizeSdpForLowBandwidth(sdp: String): String {
            val opusRegex = Regex("""a=rtpmap:(\d+) opus/48000/2""", RegexOption.IGNORE_CASE)
            val match = opusRegex.find(sdp) ?: return sdp
            val pt = match.groupValues[1]
            val fmtpRegex = Regex("""a=fmtp:$pt ([^\r\n]+)""", RegexOption.IGNORE_CASE)
            return if (fmtpRegex.containsMatchIn(sdp)) {
                fmtpRegex.replace(sdp) { m ->
                    var next = m.groupValues[1]
                    if (!next.contains("usedtx=", ignoreCase = true)) next += ";usedtx=1"
                    if (!next.contains("maxaveragebitrate=", ignoreCase = true)) next += ";maxaveragebitrate=24000"
                    "a=fmtp:$pt $next"
                }
            } else {
                sdp
            }
        }
    }
}
