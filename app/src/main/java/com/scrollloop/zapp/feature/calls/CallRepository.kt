package com.scrollloop.zapp.feature.calls

import com.scrollloop.zapp.core.model.CallLog
import com.scrollloop.zapp.core.model.ConversationParticipant
import com.scrollloop.zapp.core.model.Profile
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.realtime.PostgresAction
import io.github.jan.supabase.realtime.RealtimeChannel
import io.github.jan.supabase.realtime.broadcast
import io.github.jan.supabase.realtime.broadcastFlow
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.postgresChangeFlow
import io.github.jan.supabase.realtime.realtime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.webrtc.PeerConnection
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class SignalingSdpDto(
    val type: String = "offer",
    val sdp: String = ""
)

@Serializable
data class SignalingIceCandidateDto(
    val candidate: String = "",
    val sdpMid: String? = null,
    val sdpMLineIndex: Int = 0
)

@Serializable
data class OfferBroadcastPayload(
    val callId: String,
    val callLogId: String? = null,
    val conversationId: String,
    val caller: Profile,
    val kind: String = "voice",
    val sdp: SignalingSdpDto
)

@Serializable
data class CancelBroadcastPayload(
    val callId: String
)

@Serializable
data class AnswerBroadcastPayload(
    val callId: String,
    val sdp: SignalingSdpDto
)

@Serializable
data class IceBroadcastPayload(
    val callId: String,
    val fromUserId: String = "",
    val candidate: SignalingIceCandidateDto
)

@Serializable
data class HangupBroadcastPayload(
    val callId: String
)

@Serializable
data class RejectBroadcastPayload(
    val callId: String,
    val reason: String? = null
)

sealed interface IncomingCallSignal {
    data class Offer(val payload: OfferBroadcastPayload) : IncomingCallSignal
    data class Cancel(val payload: CancelBroadcastPayload) : IncomingCallSignal
}

sealed interface SessionCallSignal {
    data class Answer(val payload: AnswerBroadcastPayload) : SessionCallSignal
    data class IceCandidate(val payload: IceBroadcastPayload) : SessionCallSignal
    data class Hangup(val payload: HangupBroadcastPayload) : SessionCallSignal
    data class Reject(val payload: RejectBroadcastPayload) : SessionCallSignal
}

data class CallLogWithUsers(
    val log: CallLog,
    val caller: Profile?,
    val callee: Profile?
)

@Serializable
private data class CallLogInsertPayload(
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("caller_id") val callerId: String,
    @SerialName("callee_id") val calleeId: String,
    val kind: String,
    val status: String,
    @SerialName("duration_seconds") val durationSeconds: Int = 0,
    @SerialName("call_id") val callId: String,
    @SerialName("offer_sdp") val offerSdp: JsonObject? = null
)

@Serializable
private data class CallMessageInsertPayload(
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("sender_id") val senderId: String,
    val kind: String = "call",
    val content: String,
    val status: String = "sent"
)

@Serializable
private data class CallMessageContent(
    val kind: String,
    val status: String,
    val durationSeconds: Int
)

/**
 * Handles Supabase Realtime WebRTC signaling (matching Zapp Web CallProvider.tsx) and call_logs CRUD.
 */
@Singleton
class CallRepository @Inject constructor(
    private val supabase: SupabaseClient
) {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
    }

    private var activeSessionChannel: RealtimeChannel? = null
    private val pushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pushHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    fun currentUserId(): String? = supabase.auth.currentUserOrNull()?.id

    suspend fun fetchProfile(userId: String): Profile? = runCatching {
        supabase.from("profiles")
            .select {
                filter { eq("id", userId) }
                limit(1)
            }
            .decodeList<Profile>()
            .firstOrNull()
    }.getOrNull()

    suspend fun resolvePeerForConversation(
        conversationId: String,
        currentUserId: String
    ): Profile? = runCatching {
        val participants = supabase.from("conversation_participants")
            .select {
                filter {
                    eq("conversation_id", conversationId)
                    neq("user_id", currentUserId)
                }
                limit(1)
            }
            .decodeList<ConversationParticipant>()
        val peerId = participants.firstOrNull()?.userId ?: return@runCatching null
        fetchProfile(peerId)
    }.getOrNull()

    fun observeIncomingCalls(userId: String): Flow<IncomingCallSignal> = callbackFlow {
        val channel = supabase.channel("calls:user:$userId") {
            broadcast {
                receiveOwnBroadcasts = false
            }
        }

        val offerJobs = listOf("call:offer", "offer").map { event ->
            launch {
                channel.broadcastFlow<JsonObject>(event).collect { raw ->
                    runCatching { json.decodeFromJsonElement(OfferBroadcastPayload.serializer(), raw) }
                        .onSuccess { trySend(IncomingCallSignal.Offer(it)) }
                }
            }
        }
        val cancelJobs = listOf("call:cancel", "cancel").map { event ->
            launch {
                channel.broadcastFlow<JsonObject>(event).collect { raw ->
                    runCatching { json.decodeFromJsonElement(CancelBroadcastPayload.serializer(), raw) }
                        .onSuccess { trySend(IncomingCallSignal.Cancel(it)) }
                }
            }
        }

        runCatching {
            supabase.realtime.connect()
            channel.subscribe(blockUntilSubscribed = true)
        }

        awaitClose {
            offerJobs.forEach { it.cancel() }
            cancelJobs.forEach { it.cancel() }
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                runCatching { supabase.realtime.removeChannel(channel) }
            }
        }
    }

    fun observeSessionChannel(callId: String): Flow<SessionCallSignal> = callbackFlow {
        leaveSessionChannel()
        val channel = supabase.channel("call:session:$callId") {
            broadcast {
                receiveOwnBroadcasts = false
            }
        }
        activeSessionChannel = channel

        val jobs = listOf(
            listOf("call:answer", "answer") to { raw: JsonObject ->
                json.decodeFromJsonElement(AnswerBroadcastPayload.serializer(), raw)
                    .let { SessionCallSignal.Answer(it) }
            },
            listOf("call:ice", "ice-candidate") to { raw: JsonObject ->
                json.decodeFromJsonElement(IceBroadcastPayload.serializer(), raw)
                    .let { SessionCallSignal.IceCandidate(it) }
            },
            listOf("call:hangup", "hangup") to { raw: JsonObject ->
                json.decodeFromJsonElement(HangupBroadcastPayload.serializer(), raw)
                    .let { SessionCallSignal.Hangup(it) }
            },
            listOf("call:reject", "reject") to { raw: JsonObject ->
                json.decodeFromJsonElement(RejectBroadcastPayload.serializer(), raw)
                    .let { SessionCallSignal.Reject(it) }
            }
        ).flatMap { (events, mapper) ->
            events.map { event ->
                launch {
                    channel.broadcastFlow<JsonObject>(event).collect { raw ->
                        runCatching { mapper(raw) }.onSuccess { trySend(it) }
                    }
                }
            }
        }

        runCatching {
            supabase.realtime.connect()
            channel.subscribe(blockUntilSubscribed = true)
        }

        awaitClose {
            jobs.forEach { it.cancel() }
            val current = activeSessionChannel
            if (current === channel) {
                activeSessionChannel = null
            }
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                runCatching { supabase.realtime.removeChannel(channel) }
            }
        }
    }

    suspend fun leaveSessionChannel() {
        val channel = activeSessionChannel ?: return
        activeSessionChannel = null
        runCatching { supabase.realtime.removeChannel(channel) }
    }

    suspend fun sendOffer(calleeId: String, payload: OfferBroadcastPayload) {
        val payloadJson = json.encodeToJsonElement(OfferBroadcastPayload.serializer(), payload).jsonObject
        sendOneOffBroadcast("calls:user:$calleeId", "call:offer", payloadJson)
        triggerCallPushAsync(calleeId, payload)
    }

    private fun triggerCallPushAsync(calleeId: String, payload: OfferBroadcastPayload) {
        val accessToken = supabase.auth.currentAccessTokenOrNull() ?: return
        val callerName = payload.caller.displayName.ifBlank { payload.caller.username }.ifBlank { "Zapp" }
        val bodyText = if (payload.kind == "video") "Incoming video call" else "Incoming voice call"
        val deepUrl = payload.callLogId?.takeIf { it.isNotBlank() }?.let {
            "/chat/${payload.conversationId}?incomingCall=$it"
        } ?: "/chat/${payload.conversationId}"

        pushScope.launch {
            runCatching {
                val jsonBody = buildJsonObject {
                    put("conversationId", payload.conversationId)
                    put("recipientIds", JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive(calleeId))))
                    put("title", callerName)
                    put("body", bodyText)
                    put("url", deepUrl)
                    put("tag", "zapp-call-${payload.callId}")
                    put("kind", "call")
                    payload.callLogId?.takeIf { it.isNotBlank() }?.let { put("callLogId", it) }
                }.toString()

                val req = Request.Builder()
                    .url("https://zapp.scrollloop.com/api/push/send")
                    .header("Authorization", "Bearer $accessToken")
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()

                pushHttpClient.newCall(req).execute().close()
            }
        }
    }

    suspend fun sendCancel(calleeId: String, callId: String) {
        val payloadJson = buildJsonObject { put("callId", callId) }
        sendOneOffBroadcast("calls:user:$calleeId", "call:cancel", payloadJson)
    }

    suspend fun sendAnswer(callId: String, sdp: SignalingSdpDto) {
        val payloadJson = json.encodeToJsonElement(
            AnswerBroadcastPayload.serializer(),
            AnswerBroadcastPayload(callId = callId, sdp = sdp)
        ).jsonObject
        sendSessionBroadcast(callId, "call:answer", payloadJson)
    }

    suspend fun sendIceCandidate(callId: String, fromUserId: String, candidate: IceCandidateSignal) {
        val payloadJson = json.encodeToJsonElement(
            IceBroadcastPayload.serializer(),
            IceBroadcastPayload(
                callId = callId,
                fromUserId = fromUserId,
                candidate = SignalingIceCandidateDto(
                    candidate = candidate.candidate,
                    sdpMid = candidate.sdpMid,
                    sdpMLineIndex = candidate.sdpMLineIndex
                )
            )
        ).jsonObject
        sendSessionBroadcast(callId, "call:ice", payloadJson)
    }

    suspend fun sendHangup(callId: String) {
        val payloadJson = buildJsonObject { put("callId", callId) }
        sendSessionBroadcast(callId, "call:hangup", payloadJson)
    }

    suspend fun sendReject(callId: String, reason: String = "declined") {
        val payloadJson = buildJsonObject {
            put("callId", callId)
            put("reason", reason)
        }
        sendSessionBroadcast(callId, "call:reject", payloadJson)
    }

    private suspend fun sendSessionBroadcast(callId: String, event: String, payload: JsonObject) {
        val channel = activeSessionChannel
        if (channel != null && channel.status.value == RealtimeChannel.Status.SUBSCRIBED) {
            runCatching { channel.broadcast(event, payload) }
                .onSuccess { return }
        }
        sendOneOffBroadcast("call:session:$callId", event, payload)
    }

    private suspend fun sendOneOffBroadcast(topic: String, event: String, payload: JsonObject) {
        runCatching {
            supabase.realtime.connect()
            val existing = supabase.realtime.subscriptions[topic]
            if (existing != null && existing.status.value == RealtimeChannel.Status.SUBSCRIBED) {
                existing.broadcast(event, payload)
                return
            }
            val channel = supabase.channel(topic) {
                broadcast {
                    receiveOwnBroadcasts = false
                }
            }
            withTimeoutOrNull(3000) {
                channel.subscribe(blockUntilSubscribed = false)
                channel.status.filter { it == RealtimeChannel.Status.SUBSCRIBED }.first()
            }
            channel.broadcast(event, payload)
            delay(150)
            supabase.realtime.removeChannel(channel)
        }
    }

    suspend fun createCallLog(
        conversationId: String,
        callerId: String,
        calleeId: String,
        kind: String,
        callId: String,
        offerSdp: SignalingSdpDto? = null
    ): CallLog? = runCatching {
        val offerJson = offerSdp?.let {
            buildJsonObject {
                put("type", it.type)
                put("sdp", it.sdp)
            }
        }
        supabase.from("call_logs")
            .insert(
                CallLogInsertPayload(
                    conversationId = conversationId,
                    callerId = callerId,
                    calleeId = calleeId,
                    kind = kind,
                    status = "ringing",
                    durationSeconds = 0,
                    callId = callId,
                    offerSdp = offerJson
                )
            ) {
                select()
            }
            .decodeSingle<CallLog>()
    }.getOrNull()

    suspend fun updateCallLogOffer(callLogId: String, offerSdp: SignalingSdpDto) {
        runCatching {
            val offerJson = buildJsonObject {
                put("type", offerSdp.type)
                put("sdp", offerSdp.sdp)
            }
            supabase.from("call_logs").update({
                set("offer_sdp", offerJson)
            }) {
                filter { eq("id", callLogId) }
            }
        }
    }

    suspend fun markCallConnected(callLogId: String) {
        runCatching {
            supabase.from("call_logs").update({
                set("status", "connected")
            }) {
                filter { eq("id", callLogId) }
            }
        }
    }

    suspend fun markCallEnded(
        callLogId: String?,
        conversationId: String,
        senderId: String,
        kind: String,
        finalStatus: String,
        durationSeconds: Int
    ) {
        if (callLogId != null) {
            runCatching {
                supabase.from("call_logs").update({
                    set("status", finalStatus)
                    set("duration_seconds", durationSeconds)
                    set("ended_at", Instant.now().toString())
                    setToNull("offer_sdp")
                }) {
                    filter { eq("id", callLogId) }
                }
            }
        }
        runCatching {
            val content = json.encodeToString(
                CallMessageContent(
                    kind = kind,
                    status = finalStatus,
                    durationSeconds = durationSeconds
                )
            )
            supabase.from("messages").insert(
                CallMessageInsertPayload(
                    conversationId = conversationId,
                    senderId = senderId,
                    kind = "call",
                    content = content,
                    status = "sent"
                )
            )
        }
    }

    suspend fun fetchPendingIncomingCall(userId: String): Pair<CallLog, Profile>? = runCatching {
        val cutoff = Instant.now().minusSeconds(60).toString()
        val rows = supabase.from("call_logs")
            .select {
                filter {
                    eq("callee_id", userId)
                    eq("status", "ringing")
                    gte("started_at", cutoff)
                }
                order("started_at", Order.DESCENDING)
                limit(1)
            }
            .decodeList<CallLog>()
        val row = rows.firstOrNull() ?: return@runCatching null
        if (row.callId.isNullOrBlank() || row.offerSdp == null) return@runCatching null
        val caller = fetchProfile(row.callerId) ?: Profile(
            id = row.callerId,
            username = "user",
            displayName = "Zapp User"
        )
        row to caller
    }.getOrNull()

    suspend fun fetchCallLogs(userId: String): List<CallLogWithUsers> = withContext(Dispatchers.IO) {
        val logs = supabase.from("call_logs")
            .select {
                filter {
                    or {
                        eq("caller_id", userId)
                        eq("callee_id", userId)
                    }
                }
                order("started_at", Order.DESCENDING)
                limit(100)
            }
            .decodeList<CallLog>()

        if (logs.isEmpty()) return@withContext emptyList()

        val userIds = logs.flatMap { listOf(it.callerId, it.calleeId) }
            .filter { it.isNotBlank() }
            .distinct()

        val profileById = if (userIds.isNotEmpty()) {
            runCatching {
                supabase.from("profiles")
                    .select {
                        filter { isIn("id", userIds) }
                    }
                    .decodeList<Profile>()
                    .associateBy { it.id }
            }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }

        logs.map { log ->
            CallLogWithUsers(
                log = log,
                caller = profileById[log.callerId],
                callee = profileById[log.calleeId]
            )
        }
    }

    fun observeCallLogsChanges(userId: String): Flow<Unit> = callbackFlow {
        val channel = supabase.channel("call-logs:$userId")
        val job = launch {
            channel.postgresChangeFlow<PostgresAction>(schema = "public") {
                table = "call_logs"
            }.map { Unit }.collect { trySend(Unit) }
        }
        runCatching {
            supabase.realtime.connect()
            channel.subscribe(blockUntilSubscribed = true)
        }
        awaitClose {
            job.cancel()
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                runCatching { supabase.realtime.removeChannel(channel) }
            }
        }
    }

    suspend fun fetchIceServers(): List<PeerConnection.IceServer> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL("https://zapp.scrollloop.com/api/turn/credentials").openConnection() as HttpURLConnection).apply {
                connectTimeout = 3500
                readTimeout = 3500
                requestMethod = "GET"
            }
            if (conn.responseCode in 200..299) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val root = json.parseToJsonElement(body).jsonObject
                val serversArr = root["iceServers"] as? JsonArray
                val parsed = serversArr?.mapNotNull { el ->
                    val obj = el.jsonObject
                    val urlsEl = obj["urls"] ?: return@mapNotNull null
                    val urls = when (urlsEl) {
                        is JsonArray -> urlsEl.jsonArray.map { it.jsonPrimitive.content }
                        else -> listOf(urlsEl.jsonPrimitive.content)
                    }.filter { it.isNotBlank() }
                    if (urls.isEmpty()) return@mapNotNull null
                    val builder = PeerConnection.IceServer.builder(urls)
                    obj["username"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let {
                        builder.setUsername(it)
                    }
                    obj["credential"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let {
                        builder.setPassword(it)
                    }
                    builder.createIceServer()
                }.orEmpty()
                if (parsed.isNotEmpty()) return@withContext parsed
            }
        }
        WebRtcCallManager.defaultIceServers()
    }
}
