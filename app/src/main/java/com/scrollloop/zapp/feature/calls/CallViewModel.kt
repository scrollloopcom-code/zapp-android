package com.scrollloop.zapp.feature.calls

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.scrollloop.zapp.core.model.Profile
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonPrimitive
import org.webrtc.EglBase
import org.webrtc.PeerConnection
import java.util.UUID
import javax.inject.Inject

enum class CallDirection { OUTGOING, INCOMING }

enum class ActiveCallStatus { RINGING, CONNECTING, CONNECTED, ENDED }

data class ActiveCallUi(
    val callId: String,
    val callLogId: String?,
    val conversationId: String,
    val direction: CallDirection,
    val kind: String,
    val status: ActiveCallStatus,
    val peer: Profile,
    val connectedAtMs: Long? = null,
    val durationSeconds: Int = 0,
    val error: String? = null
)

data class CallsUiState(
    val currentUserId: String? = null,
    val activeCall: ActiveCallUi? = null,
    val callLogs: List<CallLogWithUsers> = emptyList(),
    val isLoadingLogs: Boolean = true,
    val logsError: String? = null
)

@HiltViewModel
class CallViewModel @Inject constructor(
    private val callRepository: CallRepository,
    val webRtcManager: WebRtcCallManager,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(CallsUiState(currentUserId = callRepository.currentUserId()))
    val uiState: StateFlow<CallsUiState> = _uiState.asStateFlow()

    val isMuted: StateFlow<Boolean> = webRtcManager.isMuted
    val isCameraOff: StateFlow<Boolean> = webRtcManager.isCameraOff
    val isSpeakerOn: StateFlow<Boolean> = webRtcManager.isSpeakerOn
    val isFrontCamera: StateFlow<Boolean> = webRtcManager.isFrontCamera
    val hasRemoteVideo: StateFlow<Boolean> = webRtcManager.hasRemoteVideo

    val eglBaseContext: EglBase.Context
        get() = webRtcManager.getEglBaseContext()

    private var pendingOfferSdp: SignalingSdpDto? = null
    private val pendingRemoteIce = mutableListOf<IceCandidateSignal>()
    private val localIceCache = mutableListOf<IceCandidateSignal>()

    private var incomingListenerJob: Job? = null
    private var logsObserverJob: Job? = null
    private var sessionListenerJob: Job? = null
    private var iceForwardJob: Job? = null
    private var durationTimerJob: Job? = null
    private var ringTimeoutJob: Job? = null
    private var toneJob: Job? = null
    private var toneGenerator: ToneGenerator? = null

    init {
        observeForegroundHangup()
        observeConnectionState()
        refreshCallLogs()
        startListeningForIncomingCalls()
    }

    private fun observeForegroundHangup() {
        viewModelScope.launch {
            CallForegroundService.hangupRequests.collect {
                val active = _uiState.value.activeCall ?: return@collect
                if (active.direction == CallDirection.INCOMING && active.status == ActiveCallStatus.RINGING) {
                    declineCall()
                } else {
                    endCall()
                }
            }
        }
    }

    private fun observeConnectionState() {
        viewModelScope.launch {
            webRtcManager.connectionState.collect { state ->
                if (state == PeerConnection.PeerConnectionState.FAILED) {
                    delay(3500)
                    if (webRtcManager.connectionState.value == PeerConnection.PeerConnectionState.FAILED &&
                        _uiState.value.activeCall != null
                    ) {
                        endCall()
                    }
                }
            }
        }
    }

    fun startListeningForIncomingCalls() {
        val userId = callRepository.currentUserId() ?: return
        _uiState.update { it.copy(currentUserId = userId) }
        if (incomingListenerJob?.isActive == true) return

        incomingListenerJob = viewModelScope.launch {
            callRepository.observeIncomingCalls(userId).collect { signal ->
                when (signal) {
                    is IncomingCallSignal.Offer -> handleIncomingOffer(signal.payload)
                    is IncomingCallSignal.Cancel -> {
                        val active = _uiState.value.activeCall
                        if (active != null && active.callId == signal.payload.callId &&
                            active.status == ActiveCallStatus.RINGING
                        ) {
                            cleanupResources()
                        }
                    }
                }
            }
        }

        logsObserverJob = viewModelScope.launch {
            callRepository.observeCallLogsChanges(userId).collect {
                refreshCallLogs()
            }
        }

        viewModelScope.launch {
            if (_uiState.value.activeCall != null) return@launch
            val pending = callRepository.fetchPendingIncomingCall(userId) ?: return@launch
            val (row, caller) = pending
            val offerType = row.offerSdp?.get("type")?.jsonPrimitive?.content ?: "offer"
            val offerSdp = row.offerSdp?.get("sdp")?.jsonPrimitive?.content ?: return@launch
            handleIncomingOffer(
                OfferBroadcastPayload(
                    callId = row.callId ?: return@launch,
                    callLogId = row.id,
                    conversationId = row.conversationId,
                    caller = caller,
                    kind = row.kind,
                    sdp = SignalingSdpDto(type = offerType, sdp = offerSdp)
                )
            )
        }
    }

    private fun handleIncomingOffer(payload: OfferBroadcastPayload) {
        val current = _uiState.value.activeCall
        if (current != null) {
            if (current.callId != payload.callId) {
                viewModelScope.launch {
                    callRepository.sendReject(payload.callId, reason = "busy")
                }
            }
            return
        }

        pendingOfferSdp = payload.sdp
        pendingRemoteIce.clear()
        localIceCache.clear()

        // Voice -> Earpiece (false), Video -> Speaker (true)
        webRtcManager.setSpeakerEnabled(payload.kind == "video")

        val active = ActiveCallUi(
            callId = payload.callId,
            callLogId = payload.callLogId,
            conversationId = payload.conversationId,
            direction = CallDirection.INCOMING,
            kind = payload.kind,
            status = ActiveCallStatus.RINGING,
            peer = payload.caller
        )
        _uiState.update { it.copy(activeCall = active) }

        subscribeSession(payload.callId)
        startToneLoop(isIncoming = true)
        CallForegroundService.start(
            context = context,
            peerName = payload.caller.displayName.ifBlank { payload.caller.username },
            kind = payload.kind,
            statusText = if (payload.kind == "video") "Incoming video call" else "Incoming voice call"
        )
    }

    fun startCall(
        conversationId: String,
        kind: String = "voice",
        callee: Profile? = null
    ) {
        val userId = callRepository.currentUserId() ?: return
        if (_uiState.value.activeCall != null) return

        viewModelScope.launch {
            val peer = callee ?: callRepository.resolvePeerForConversation(conversationId, userId)
            if (peer == null) {
                _uiState.update {
                    it.copy(
                        activeCall = ActiveCallUi(
                            callId = UUID.randomUUID().toString(),
                            callLogId = null,
                            conversationId = conversationId,
                            direction = CallDirection.OUTGOING,
                            kind = kind,
                            status = ActiveCallStatus.ENDED,
                            peer = Profile(id = "", username = "user", displayName = "Zapp User"),
                            error = "Could not find recipient for this conversation."
                        )
                    )
                }
                delay(2200)
                cleanupResources()
                return@launch
            }

            if (peer.isSystemAccount) return@launch

            val callId = UUID.randomUUID().toString()
            pendingOfferSdp = null
            pendingRemoteIce.clear()
            localIceCache.clear()

            val initial = ActiveCallUi(
                callId = callId,
                callLogId = null,
                conversationId = conversationId,
                direction = CallDirection.OUTGOING,
                kind = kind,
                status = ActiveCallStatus.RINGING,
                peer = peer
            )
            _uiState.update { it.copy(activeCall = initial, currentUserId = userId) }

            CallForegroundService.start(
                context = context,
                peerName = peer.displayName.ifBlank { peer.username },
                kind = kind,
                statusText = "Calling..."
            )

            runCatching {
                val iceServers = callRepository.fetchIceServers()
                webRtcManager.startSession(isVideo = kind == "video", iceServers = iceServers)
                subscribeSession(callId)
                collectLocalIce(callId, userId)

                val offerSignal = webRtcManager.createOffer()
                val offer = SignalingSdpDto(type = offerSignal.type, sdp = offerSignal.sdp)
                val log = callRepository.createCallLog(
                    conversationId = conversationId,
                    callerId = userId,
                    calleeId = peer.id,
                    kind = kind,
                    callId = callId,
                    offerSdp = offer
                )

                _uiState.update { state ->
                    val current = state.activeCall
                    if (current?.callId == callId) {
                        state.copy(activeCall = current.copy(callLogId = log?.id))
                    } else state
                }

                val myProfile = callRepository.fetchProfile(userId) ?: Profile(
                    id = userId,
                    username = "user",
                    displayName = "Zapp User"
                )

                callRepository.sendOffer(
                    calleeId = peer.id,
                    payload = OfferBroadcastPayload(
                        callId = callId,
                        callLogId = log?.id,
                        conversationId = conversationId,
                        caller = myProfile,
                        kind = kind,
                        sdp = offer
                    )
                )

                startToneLoop(isIncoming = false)
                startRingTimeout(callId, peer.id)
            }.onFailure { err ->
                _uiState.update { state ->
                    val cur = state.activeCall
                    if (cur?.callId == callId) {
                        state.copy(
                            activeCall = cur.copy(
                                status = ActiveCallStatus.ENDED,
                                error = err.message ?: "Failed to start call"
                            )
                        )
                    } else state
                }
                delay(2200)
                cleanupResources()
            }
        }
    }

    fun acceptCall() {
        val active = _uiState.value.activeCall ?: return
        val offer = pendingOfferSdp ?: return
        val userId = callRepository.currentUserId() ?: return
        if (active.direction != CallDirection.INCOMING) return

        stopToneLoop()
        _uiState.update {
            it.copy(activeCall = active.copy(status = ActiveCallStatus.CONNECTING))
        }

        viewModelScope.launch {
            runCatching {
                val iceServers = callRepository.fetchIceServers()
                webRtcManager.startSession(isVideo = active.kind == "video", iceServers = iceServers)
                collectLocalIce(active.callId, userId)

                webRtcManager.setRemoteDescription(offer.type, offer.sdp)
                flushPendingRemoteIce()

                val answerSignal = webRtcManager.createAnswer()
                val answer = SignalingSdpDto(type = answerSignal.type, sdp = answerSignal.sdp)
                callRepository.sendAnswer(active.callId, answer)

                active.callLogId?.let { callRepository.markCallConnected(it) }

                val connectedAt = System.currentTimeMillis()
                _uiState.update { state ->
                    val cur = state.activeCall ?: return@update state
                    state.copy(
                        activeCall = cur.copy(
                            status = ActiveCallStatus.CONNECTED,
                            connectedAtMs = connectedAt
                        )
                    )
                }
                startDurationTimer(connectedAt)
                CallForegroundService.start(
                    context = context,
                    peerName = active.peer.displayName.ifBlank { active.peer.username },
                    kind = active.kind,
                    statusText = if (active.kind == "video") "Video call in progress" else "Voice call in progress"
                )
            }.onFailure { err ->
                _uiState.update { state ->
                    val cur = state.activeCall ?: return@update state
                    state.copy(
                        activeCall = cur.copy(
                            status = ActiveCallStatus.ENDED,
                            error = err.message ?: "Failed to accept call"
                        )
                    )
                }
                delay(2200)
                cleanupResources()
            }
        }
    }

    fun declineCall() {
        val active = _uiState.value.activeCall ?: return
        val userId = callRepository.currentUserId()
        stopToneLoop()
        viewModelScope.launch {
            callRepository.sendReject(active.callId, reason = "declined")
            if (userId != null) {
                callRepository.markCallEnded(
                    callLogId = active.callLogId,
                    conversationId = active.conversationId,
                    senderId = userId,
                    kind = active.kind,
                    finalStatus = "declined",
                    durationSeconds = 0
                )
            }
            cleanupResources()
            refreshCallLogs()
        }
    }

    fun endCall() {
        val active = _uiState.value.activeCall ?: return
        val userId = callRepository.currentUserId()
        stopToneLoop()
        ringTimeoutJob?.cancel()

        val durationSec = if (active.status == ActiveCallStatus.CONNECTED && active.connectedAtMs != null) {
            ((System.currentTimeMillis() - active.connectedAtMs) / 1000L).toInt().coerceAtLeast(0)
        } else 0
        val finalStatus = if (active.status == ActiveCallStatus.CONNECTED) "ended" else "missed"

        viewModelScope.launch {
            if (active.status == ActiveCallStatus.RINGING && active.direction == CallDirection.OUTGOING) {
                callRepository.sendCancel(active.peer.id, active.callId)
            }
            callRepository.sendHangup(active.callId)
            if (userId != null) {
                callRepository.markCallEnded(
                    callLogId = active.callLogId,
                    conversationId = active.conversationId,
                    senderId = userId,
                    kind = active.kind,
                    finalStatus = finalStatus,
                    durationSeconds = durationSec
                )
            }
            cleanupResources()
            refreshCallLogs()
        }
    }

    fun toggleMute() {
        webRtcManager.toggleMute()
    }

    fun toggleSpeaker() {
        webRtcManager.toggleSpeaker()
    }

    fun toggleCamera() {
        webRtcManager.toggleCamera()
    }

    fun switchCamera() {
        webRtcManager.switchCamera()
    }

    fun refreshCallLogs() {
        val userId = callRepository.currentUserId() ?: run {
            _uiState.update { it.copy(isLoadingLogs = false) }
            return
        }
        viewModelScope.launch {
            runCatching {
                callRepository.fetchCallLogs(userId)
            }.onSuccess { logs ->
                _uiState.update {
                    it.copy(
                        currentUserId = userId,
                        callLogs = logs,
                        isLoadingLogs = false,
                        logsError = null
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingLogs = false,
                        logsError = err.message
                    )
                }
            }
        }
    }

    private fun subscribeSession(callId: String) {
        sessionListenerJob?.cancel()
        sessionListenerJob = viewModelScope.launch {
            val myUserId = callRepository.currentUserId().orEmpty()
            callRepository.observeSessionChannel(callId).collect { signal ->
                val active = _uiState.value.activeCall ?: return@collect
                when (signal) {
                    is SessionCallSignal.Answer -> {
                        if (signal.payload.callId != active.callId) return@collect
                        stopToneLoop()
                        ringTimeoutJob?.cancel()
                        runCatching {
                            if (!webRtcManager.hasRemoteDescription()) {
                                webRtcManager.setRemoteDescription(
                                    signal.payload.sdp.type,
                                    signal.payload.sdp.sdp
                                )
                                flushPendingRemoteIce()
                            }
                            localIceCache.toList().forEach { ice ->
                                callRepository.sendIceCandidate(callId, myUserId, ice)
                            }
                            active.callLogId?.let { callRepository.markCallConnected(it) }
                            val connectedAt = System.currentTimeMillis()
                            _uiState.update { state ->
                                val cur = state.activeCall ?: return@update state
                                state.copy(
                                    activeCall = cur.copy(
                                        status = ActiveCallStatus.CONNECTED,
                                        connectedAtMs = connectedAt
                                    )
                                )
                            }
                            startDurationTimer(connectedAt)
                            CallForegroundService.start(
                                context = context,
                                peerName = active.peer.displayName.ifBlank { active.peer.username },
                                kind = active.kind,
                                statusText = if (active.kind == "video") "Video call in progress" else "Voice call in progress"
                            )
                        }.onFailure { err ->
                            _uiState.update { state ->
                                val cur = state.activeCall ?: return@update state
                                state.copy(
                                    activeCall = cur.copy(
                                        status = ActiveCallStatus.ENDED,
                                        error = err.message ?: "Connection error"
                                    )
                                )
                            }
                            delay(2000)
                            cleanupResources()
                        }
                    }
                    is SessionCallSignal.IceCandidate -> {
                        if (signal.payload.callId != active.callId ||
                            signal.payload.fromUserId == myUserId
                        ) return@collect
                        val ice = IceCandidateSignal(
                            sdpMid = signal.payload.candidate.sdpMid,
                            sdpMLineIndex = signal.payload.candidate.sdpMLineIndex,
                            candidate = signal.payload.candidate.candidate
                        )
                        if (webRtcManager.hasRemoteDescription()) {
                            webRtcManager.addIceCandidate(ice)
                        } else {
                            pendingRemoteIce.add(ice)
                        }
                    }
                    is SessionCallSignal.Reject -> {
                        if (signal.payload.callId != active.callId) return@collect
                        if (signal.payload.reason == "busy" && active.direction == CallDirection.OUTGOING) {
                            callRepository.markCallEnded(
                                callLogId = active.callLogId,
                                conversationId = active.conversationId,
                                senderId = myUserId,
                                kind = active.kind,
                                finalStatus = "missed",
                                durationSeconds = 0
                            )
                        }
                        cleanupResources()
                        refreshCallLogs()
                    }
                    is SessionCallSignal.Hangup -> {
                        if (signal.payload.callId != active.callId) return@collect
                        cleanupResources()
                        refreshCallLogs()
                    }
                }
            }
        }
    }

    private fun collectLocalIce(callId: String, userId: String) {
        iceForwardJob?.cancel()
        iceForwardJob = viewModelScope.launch {
            webRtcManager.localIceCandidates.collect { candidate ->
                localIceCache.add(candidate)
                callRepository.sendIceCandidate(callId, userId, candidate)
            }
        }
    }

    private fun flushPendingRemoteIce() {
        val queued = pendingRemoteIce.toList()
        pendingRemoteIce.clear()
        queued.forEach { webRtcManager.addIceCandidate(it) }
    }

    private fun startDurationTimer(connectedAtMs: Long) {
        durationTimerJob?.cancel()
        durationTimerJob = viewModelScope.launch {
            while (isActive) {
                val secs = ((System.currentTimeMillis() - connectedAtMs) / 1000L)
                    .toInt()
                    .coerceAtLeast(0)
                _uiState.update { state ->
                    val cur = state.activeCall ?: return@update state
                    if (cur.status == ActiveCallStatus.CONNECTED) {
                        state.copy(activeCall = cur.copy(durationSeconds = secs))
                    } else state
                }
                delay(1000)
            }
        }
    }

    private fun startRingTimeout(callId: String, calleeId: String) {
        ringTimeoutJob?.cancel()
        ringTimeoutJob = viewModelScope.launch {
            delay(60_000L)
            val current = _uiState.value.activeCall ?: return@launch
            if (current.callId == callId && current.status == ActiveCallStatus.RINGING) {
                val userId = callRepository.currentUserId()
                if (userId != null) {
                    callRepository.markCallEnded(
                        callLogId = current.callLogId,
                        conversationId = current.conversationId,
                        senderId = userId,
                        kind = current.kind,
                        finalStatus = "missed",
                        durationSeconds = 0
                    )
                }
                callRepository.sendCancel(calleeId, callId)
                cleanupResources()
                refreshCallLogs()
            }
        }
    }

    private fun startToneLoop(isIncoming: Boolean) {
        stopToneLoop()
        toneJob = viewModelScope.launch {
            runCatching {
                val streamType = if (isIncoming) AudioManager.STREAM_RING else AudioManager.STREAM_VOICE_CALL
                val volume = if (isIncoming) 75 else 55
                val gen = ToneGenerator(streamType, volume)
                toneGenerator = gen
                while (isActive) {
                    if (isIncoming) {
                        gen.startTone(ToneGenerator.TONE_SUP_RINGTONE, 900)
                        delay(2200)
                    } else {
                        gen.startTone(ToneGenerator.TONE_SUP_DIAL, 600)
                        delay(3000)
                    }
                }
            }
        }
    }

    private fun stopToneLoop() {
        toneJob?.cancel()
        toneJob = null
        runCatching {
            toneGenerator?.stopTone()
            toneGenerator?.release()
        }
        toneGenerator = null
    }

    private fun cleanupResources() {
        stopToneLoop()
        ringTimeoutJob?.cancel()
        durationTimerJob?.cancel()
        iceForwardJob?.cancel()
        sessionListenerJob?.cancel()
        pendingOfferSdp = null
        pendingRemoteIce.clear()
        localIceCache.clear()
        CallForegroundService.stop(context)

        viewModelScope.launch {
            callRepository.leaveSessionChannel()
            webRtcManager.disposeCall()
        }

        _uiState.update { it.copy(activeCall = null) }
    }

    override fun onCleared() {
        super.onCleared()
        stopToneLoop()
        CallForegroundService.stop(context)
        viewModelScope.launch {
            callRepository.leaveSessionChannel()
            webRtcManager.disposeCall()
        }
    }
}
