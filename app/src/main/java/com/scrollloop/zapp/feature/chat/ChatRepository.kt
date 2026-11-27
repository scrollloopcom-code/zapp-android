package com.scrollloop.zapp.feature.chat

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.scrollloop.zapp.core.database.CachedConversationDao
import com.scrollloop.zapp.core.database.CachedConversationEntity
import com.scrollloop.zapp.core.database.CachedMessageDao
import com.scrollloop.zapp.core.database.CachedMessageEntity
import com.scrollloop.zapp.core.model.Announcement
import com.scrollloop.zapp.core.model.Conversation
import com.scrollloop.zapp.core.model.ConversationParticipant
import com.scrollloop.zapp.core.model.Message
import com.scrollloop.zapp.core.model.MessageReaction
import com.scrollloop.zapp.core.model.Profile
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Count
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.query.filter.FilterOperator
import io.github.jan.supabase.realtime.PostgresAction
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.postgresChangeFlow
import io.github.jan.supabase.realtime.realtime
import io.github.jan.supabase.storage.storage
import io.ktor.http.ContentType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
private data class MessageInsertPayload(
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("sender_id") val senderId: String,
    @SerialName("reply_to_id") val replyToId: String? = null,
    val kind: String,
    val content: String? = null,
    @SerialName("media_url") val mediaUrl: String? = null,
    @SerialName("media_storage_path") val mediaStoragePath: String? = null,
    @SerialName("file_name") val fileName: String? = null,
    @SerialName("file_size") val fileSize: Long? = null,
    val status: String = "sent"
)

@Serializable
private data class ReactionInsertPayload(
    @SerialName("message_id") val messageId: String,
    @SerialName("user_id") val userId: String,
    val reaction: String
)

@Serializable
private data class StarredInsertPayload(
    @SerialName("user_id") val userId: String,
    @SerialName("message_id") val messageId: String
)

@Serializable
private data class StarredMessageIdRow(
    @SerialName("message_id") val messageId: String
)

@Serializable
private data class HiddenMessageInsertPayload(
    @SerialName("message_id") val messageId: String,
    @SerialName("user_id") val userId: String
)

@Serializable
private data class HiddenMessageIdRow(
    @SerialName("message_id") val messageId: String
)

@Serializable
private data class BlockedUserRow(
    @SerialName("blocker_id") val blockerId: String,
    @SerialName("blocked_id") val blockedId: String
)

@Singleton
class ChatRepository @Inject constructor(
    private val supabase: SupabaseClient,
    private val conversationDao: CachedConversationDao,
    private val messageDao: CachedMessageDao,
    private val offlineQueueManager: OfflineQueueManager,
    @ApplicationContext private val context: Context
) {
    private val pushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pushHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build()
    }
    @Volatile
    private var cachedSenderLabel: Pair<String, String>? = null

    fun currentUserId(): String? = supabase.auth.currentUserOrNull()?.id

    fun observeCachedConversations(): Flow<List<CachedConversationEntity>> =
        conversationDao.observeConversations()

    fun observeCachedMessages(conversationId: String): Flow<List<CachedMessageEntity>> =
        messageDao.observeMessages(conversationId)

    suspend fun fetchConversations(): List<ConversationItem> {
        val uid = currentUserId() ?: return emptyList()

        val myParticipants = supabase.from("conversation_participants")
            .select {
                filter { eq("user_id", uid) }
            }
            .decodeList<ConversationParticipant>()

        if (myParticipants.isEmpty()) {
            conversationDao.clearAll()
            return emptyList()
        }

        val conversationIds = myParticipants.map { it.conversationId }.distinct()

        val conversations = supabase.from("conversations")
            .select {
                filter { isIn("id", conversationIds) }
            }
            .decodeList<Conversation>()
            .associateBy { it.id }

        val allParticipants = supabase.from("conversation_participants")
            .select {
                filter { isIn("conversation_id", conversationIds) }
            }
            .decodeList<ConversationParticipant>()

        val userIds = allParticipants.map { it.userId }.distinct()
        val profilesById = if (userIds.isNotEmpty()) {
            supabase.from("profiles")
                .select {
                    filter { isIn("id", userIds) }
                }
                .decodeList<Profile>()
                .associateBy { it.id }
        } else {
            emptyMap()
        }

        val participantsByConv = allParticipants.groupBy { it.conversationId }

        val recentMessages = runCatching {
            supabase.from("messages")
                .select {
                    filter { isIn("conversation_id", conversationIds) }
                    order("created_at", Order.DESCENDING)
                    limit(200)
                }
                .decodeList<Message>()
        }.getOrDefault(emptyList())

        val latestByConv = mutableMapOf<String, Message>()
        for (msg in recentMessages) {
            if (!latestByConv.containsKey(msg.conversationId)) {
                latestByConv[msg.conversationId] = msg
            }
        }

        val items = myParticipants.mapNotNull { myPart ->
            val conv = conversations[myPart.conversationId] ?: return@mapNotNull null
            val convParticipants = participantsByConv[conv.id].orEmpty()
            val convProfiles = convParticipants.mapNotNull { profilesById[it.userId] }
            val otherUser = if (conv.type == "direct") {
                convProfiles.firstOrNull { it.id != uid }
                    ?: convProfiles.firstOrNull { it.id == uid }
            } else {
                null
            }
            val lastMessage = latestByConv[conv.id]
            val title = when (conv.type) {
                "direct" -> otherUser?.displayName?.ifBlank { otherUser.username }
                    ?: conv.name
                    ?: "Chat"
                else -> conv.name?.ifBlank { "Group" } ?: "Group"
            }
            val avatarUrl = if (conv.type == "direct") otherUser?.avatarUrl else conv.avatarUrl
            val preview = ChatFormatters.formatMessagePreview(lastMessage)
            val lastAt = lastMessage?.createdAt ?: conv.updatedAt
            val isMuted = myPart.mutedUntil?.let { until ->
                runCatching { Instant.parse(until).isAfter(Instant.now()) }.getOrDefault(false)
            } ?: false

            ConversationItem(
                conversation = conv,
                currentParticipant = myPart,
                otherUser = otherUser,
                participants = convProfiles,
                lastMessage = lastMessage,
                title = title,
                avatarUrl = avatarUrl,
                lastMessagePreview = preview.ifBlank { null },
                lastMessageAt = lastAt,
                unreadCount = myPart.unreadCount,
                isPinned = myPart.isPinned,
                isArchived = myPart.isArchived,
                isMuted = isMuted
            )
        }.sortedWith(
            compareByDescending<ConversationItem> { it.isPinned }
                .thenByDescending { it.lastMessageAt ?: it.conversation.updatedAt }
        )

        conversationDao.upsertAll(
            items.map { item ->
                CachedConversationEntity(
                    id = item.id,
                    type = item.type,
                    title = item.title,
                    avatarUrl = item.avatarUrl,
                    lastMessagePreview = item.lastMessagePreview,
                    lastMessageAt = item.lastMessageAt,
                    unreadCount = item.unreadCount,
                    isPinned = item.isPinned,
                    isArchived = item.isArchived,
                    updatedAt = item.lastMessageAt ?: item.conversation.updatedAt
                )
            }
        )

        return items
    }

    suspend fun fetchConversationDetails(conversationId: String): ConversationItem? {
        val uid = currentUserId() ?: return null
        val conv = supabase.from("conversations")
            .select {
                filter { eq("id", conversationId) }
            }
            .decodeSingleOrNull<Conversation>() ?: return null

        val participants = supabase.from("conversation_participants")
            .select {
                filter { eq("conversation_id", conversationId) }
            }
            .decodeList<ConversationParticipant>()

        val myPart = participants.firstOrNull { it.userId == uid }
            ?: ConversationParticipant(conversationId = conversationId, userId = uid)

        val userIds = participants.map { it.userId }.distinct()
        val profiles = if (userIds.isNotEmpty()) {
            supabase.from("profiles")
                .select { filter { isIn("id", userIds) } }
                .decodeList<Profile>()
        } else {
            emptyList()
        }

        val otherUser = if (conv.type == "direct") {
            profiles.firstOrNull { it.id != uid } ?: profiles.firstOrNull { it.id == uid }
        } else null

        val title = when (conv.type) {
            "direct" -> otherUser?.displayName?.ifBlank { otherUser.username }
                ?: conv.name
                ?: "Chat"
            else -> conv.name?.ifBlank { "Group" } ?: "Group"
        }
        val avatarUrl = if (conv.type == "direct") otherUser?.avatarUrl else conv.avatarUrl
        val isMuted = myPart.mutedUntil?.let { until ->
            runCatching { Instant.parse(until).isAfter(Instant.now()) }.getOrDefault(false)
        } ?: false

        return ConversationItem(
            conversation = conv,
            currentParticipant = myPart,
            otherUser = otherUser,
            participants = profiles,
            lastMessage = null,
            title = title,
            avatarUrl = avatarUrl,
            lastMessagePreview = null,
            lastMessageAt = conv.updatedAt,
            unreadCount = myPart.unreadCount,
            isPinned = myPart.isPinned,
            isArchived = myPart.isArchived,
            isMuted = isMuted
        )
    }

    suspend fun fetchMessages(conversationId: String, limit: Int = 60): List<ChatMessageItem> {
        val uid = currentUserId() ?: return emptyList()

        val rawMessages = supabase.from("messages")
            .select {
                filter { eq("conversation_id", conversationId) }
                order("created_at", Order.DESCENDING)
                limit(limit.toLong())
            }
            .decodeList<Message>()
            .reversed()

        val messageIds = rawMessages.map { it.id }
        val hiddenIds = if (messageIds.isNotEmpty()) {
            runCatching {
                supabase.from("message_hidden_users")
                    .select {
                        filter {
                            eq("user_id", uid)
                            isIn("message_id", messageIds)
                        }
                    }
                    .decodeList<HiddenMessageIdRow>()
                    .map { it.messageId }
                    .toSet()
            }.getOrDefault(emptySet())
        } else emptySet()

        val visibleMessages = rawMessages.filterNot { hiddenIds.contains(it.id) }
        val visibleIds = visibleMessages.map { it.id }

        val reactionsByMessage = if (visibleIds.isNotEmpty()) {
            runCatching {
                supabase.from("message_reactions")
                    .select {
                        filter { isIn("message_id", visibleIds) }
                    }
                    .decodeList<MessageReaction>()
                    .groupBy { it.messageId }
            }.getOrDefault(emptyMap())
        } else emptyMap()

        val starredIds = if (visibleIds.isNotEmpty()) {
            runCatching {
                supabase.from("starred_messages")
                    .select {
                        filter {
                            eq("user_id", uid)
                            isIn("message_id", visibleIds)
                        }
                    }
                    .decodeList<StarredMessageIdRow>()
                    .map { it.messageId }
                    .toSet()
            }.getOrDefault(emptySet())
        } else emptySet()

        val senderIds = visibleMessages.mapNotNull { it.senderId }.distinct()
        val profilesById = if (senderIds.isNotEmpty()) {
            runCatching {
                supabase.from("profiles")
                    .select { filter { isIn("id", senderIds) } }
                    .decodeList<Profile>()
                    .associateBy { it.id }
            }.getOrDefault(emptyMap())
        } else emptyMap()

        val messagesById = visibleMessages.associateBy { it.id }
        val missingReplyIds = visibleMessages.mapNotNull { it.replyToId }
            .distinct()
            .filterNot { messagesById.containsKey(it) }

        val extraReplies = if (missingReplyIds.isNotEmpty()) {
            runCatching {
                supabase.from("messages")
                    .select { filter { isIn("id", missingReplyIds) } }
                    .decodeList<Message>()
                    .associateBy { it.id }
            }.getOrDefault(emptyMap())
        } else emptyMap()

        val allReplies = messagesById + extraReplies

        messageDao.upsertAll(
            visibleMessages.map { msg ->
                CachedMessageEntity(
                    id = msg.id,
                    conversationId = msg.conversationId,
                    senderId = msg.senderId,
                    kind = msg.kind,
                    content = msg.content,
                    mediaUrl = msg.mediaUrl,
                    fileName = msg.fileName,
                    status = msg.status,
                    isDeletedEveryone = msg.isDeletedEveryone,
                    createdAt = msg.createdAt
                )
            }
        )

        val pendingForConv = offlineQueueManager.getAll()
            .filter { it.conversationId == conversationId }
            .map { pending ->
                val pendingMsg = Message(
                    id = pending.localId,
                    conversationId = pending.conversationId,
                    senderId = pending.senderId,
                    replyToId = pending.replyToId,
                    kind = pending.kind,
                    content = pending.content,
                    mediaUrl = pending.localFilePath,
                    fileName = pending.fileName,
                    fileSize = pending.fileSize,
                    status = "pending",
                    createdAt = pending.createdAt
                )
                ChatMessageItem(
                    message = pendingMsg,
                    sender = profilesById[uid],
                    isMine = true
                )
            }

        val serverItems = visibleMessages.map { msg ->
            val reply = msg.replyToId?.let { allReplies[it] }
            val replySender = reply?.senderId?.let { profilesById[it]?.displayName }
            ChatMessageItem(
                message = msg,
                sender = msg.senderId?.let { profilesById[it] },
                replyTo = reply,
                replyToSenderName = replySender,
                reactions = reactionsByMessage[msg.id].orEmpty(),
                isStarredByMe = starredIds.contains(msg.id),
                isMine = msg.senderId == uid
            )
        }

        return (serverItems + pendingForConv).sortedBy { it.message.createdAt }
    }

    suspend fun fetchActiveAnnouncement(): Announcement? {
        val rows = runCatching {
            supabase.from("announcements")
                .select {
                    filter {
                        eq("is_active", true)
                        eq("deliver_banner", true)
                    }
                    order("created_at", Order.DESCENDING)
                    limit(5)
                }
                .decodeList<Announcement>()
        }.getOrDefault(emptyList())

        val now = Instant.now()
        return rows.firstOrNull { row ->
            val exp = row.bannerExpiresAt
            if (exp.isNullOrBlank()) true
            else runCatching { Instant.parse(exp).isAfter(now) }.getOrDefault(true)
        }
    }

    fun subscribeToHomeRealtime(scope: CoroutineScope, onUpdate: () -> Unit): Job {
        return scope.launch {
            val channel = supabase.channel("android-home-${UUID.randomUUID().toString().take(8)}")
            try {
                val msgFlow = channel.postgresChangeFlow<PostgresAction>(schema = "public") {
                    table = "messages"
                }
                val convFlow = channel.postgresChangeFlow<PostgresAction>(schema = "public") {
                    table = "conversations"
                }
                val partFlow = channel.postgresChangeFlow<PostgresAction>(schema = "public") {
                    table = "conversation_participants"
                }

                msgFlow.onEach { onUpdate() }.launchIn(this)
                convFlow.onEach { onUpdate() }.launchIn(this)
                partFlow.onEach { onUpdate() }.launchIn(this)

                runCatching { channel.subscribe() }
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    runCatching { supabase.realtime.removeChannel(channel) }
                }
            }
        }
    }

    fun subscribeToConversationRealtime(
        conversationId: String,
        scope: CoroutineScope,
        onUpdate: () -> Unit
    ): Job {
        return scope.launch {
            val channel = supabase.channel("android-chat-$conversationId-${UUID.randomUUID().toString().take(6)}")
            try {
                val msgFlow = channel.postgresChangeFlow<PostgresAction>(schema = "public") {
                    table = "messages"
                    filter("conversation_id", FilterOperator.EQ, conversationId)
                }
                val reactFlow = channel.postgresChangeFlow<PostgresAction>(schema = "public") {
                    table = "message_reactions"
                }
                val blockFlow = channel.postgresChangeFlow<PostgresAction>(schema = "public") {
                    table = "blocked_users"
                }

                msgFlow.onEach { onUpdate() }.launchIn(this)
                reactFlow.onEach { onUpdate() }.launchIn(this)
                blockFlow.onEach { onUpdate() }.launchIn(this)

                runCatching { channel.subscribe() }
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    runCatching { supabase.realtime.removeChannel(channel) }
                }
            }
        }
    }

    suspend fun unsubscribeChannel(topic: String) {
        val existing = supabase.realtime.subscriptions[topic] ?: return
        runCatching { supabase.realtime.removeChannel(existing) }
    }

    suspend fun sendTextMessage(
        conversationId: String,
        content: String,
        replyToId: String? = null
    ) {
        val uid = currentUserId() ?: error("Please sign in first.")
        val clean = content.trim()
        if (clean.isEmpty()) return

        try {
            val inserted = supabase.from("messages")
                .insert(
                    MessageInsertPayload(
                        conversationId = conversationId,
                        senderId = uid,
                        replyToId = replyToId,
                        kind = "text",
                        content = clean,
                        status = "sent"
                    )
                ) {
                    select()
                }
                .decodeSingle<Message>()

            messageDao.upsertAll(
                listOf(
                    CachedMessageEntity(
                        id = inserted.id,
                        conversationId = inserted.conversationId,
                        senderId = inserted.senderId,
                        kind = inserted.kind,
                        content = inserted.content,
                        mediaUrl = inserted.mediaUrl,
                        fileName = inserted.fileName,
                        status = inserted.status,
                        isDeletedEveryone = inserted.isDeletedEveryone,
                        createdAt = inserted.createdAt
                    )
                )
            )
            triggerRemotePushAsync(conversationId = conversationId, bodyPreview = clean.take(200))
        } catch (_: Throwable) {
            offlineQueueManager.enqueue(
                PendingOutgoingMessage(
                    localId = "local-${UUID.randomUUID()}",
                    conversationId = conversationId,
                    senderId = uid,
                    kind = "text",
                    content = clean,
                    replyToId = replyToId,
                    createdAt = Instant.now().toString()
                )
            )
        }
    }

    suspend fun sendMediaMessage(
        conversationId: String,
        kind: String,
        uri: Uri,
        caption: String? = null,
        replyToId: String? = null
    ) {
        val uid = currentUserId() ?: error("Please sign in first.")
        val mimeType = context.contentResolver.getType(uri)
        val fileName = resolveFileName(uri, kind)
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("Could not read selected file.")
        val fileSize = bytes.size.toLong()

        try {
            val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(100)
            val storagePath = "$conversationId/${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}-$safeName"
            val bucket = supabase.storage.from("chat-media")
            bucket.upload(storagePath, bytes) {
                mimeType?.let { mime ->
                    runCatching { contentType = ContentType.parse(mime) }
                }
                upsert = false
            }
            val publicUrl = bucket.publicUrl(storagePath)

            val inserted = supabase.from("messages")
                .insert(
                    MessageInsertPayload(
                        conversationId = conversationId,
                        senderId = uid,
                        replyToId = replyToId,
                        kind = kind,
                        content = caption?.trim()?.ifEmpty { null },
                        mediaUrl = publicUrl,
                        mediaStoragePath = storagePath,
                        fileName = fileName,
                        fileSize = fileSize,
                        status = "sent"
                    )
                ) {
                    select()
                }
                .decodeSingle<Message>()

            messageDao.upsertAll(
                listOf(
                    CachedMessageEntity(
                        id = inserted.id,
                        conversationId = inserted.conversationId,
                        senderId = inserted.senderId,
                        kind = inserted.kind,
                        content = inserted.content,
                        mediaUrl = inserted.mediaUrl,
                        fileName = inserted.fileName,
                        status = inserted.status,
                        isDeletedEveryone = inserted.isDeletedEveryone,
                        createdAt = inserted.createdAt
                    )
                )
            )
            val preview = buildMediaPushPreview(kind, caption, fileName)
            triggerRemotePushAsync(conversationId = conversationId, bodyPreview = preview)
        } catch (_: Throwable) {
            val offlineDir = File(context.filesDir, "offline_media").apply { mkdirs() }
            val cachedFile = File(offlineDir, "${UUID.randomUUID()}_$fileName")
            cachedFile.writeBytes(bytes)
            offlineQueueManager.enqueue(
                PendingOutgoingMessage(
                    localId = "local-${UUID.randomUUID()}",
                    conversationId = conversationId,
                    senderId = uid,
                    kind = kind,
                    content = caption?.trim()?.ifEmpty { null },
                    replyToId = replyToId,
                    localFilePath = cachedFile.absolutePath,
                    fileName = fileName,
                    fileSize = fileSize,
                    mimeType = mimeType,
                    createdAt = Instant.now().toString()
                )
            )
        }
    }

    suspend fun sendVoiceNote(
        conversationId: String,
        audioFile: File,
        replyToId: String? = null
    ) {
        val uid = currentUserId() ?: error("Please sign in first.")
        if (!audioFile.exists()) return
        val bytes = audioFile.readBytes()
        val fileName = audioFile.name
        val fileSize = bytes.size.toLong()

        try {
            val storagePath = "$conversationId/${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}-$fileName"
            val bucket = supabase.storage.from("chat-media")
            bucket.upload(storagePath, bytes) {
                contentType = ContentType.parse("audio/mp4")
                upsert = false
            }
            val publicUrl = bucket.publicUrl(storagePath)

            supabase.from("messages")
                .insert(
                    MessageInsertPayload(
                        conversationId = conversationId,
                        senderId = uid,
                        replyToId = replyToId,
                        kind = "audio",
                        mediaUrl = publicUrl,
                        mediaStoragePath = storagePath,
                        fileName = fileName,
                        fileSize = fileSize,
                        status = "sent"
                    )
                )
            runCatching { audioFile.delete() }
            triggerRemotePushAsync(conversationId = conversationId, bodyPreview = "🎤 Voice message")
        } catch (_: Throwable) {
            val offlineDir = File(context.filesDir, "offline_media").apply { mkdirs() }
            val cachedFile = File(offlineDir, "${UUID.randomUUID()}_$fileName")
            cachedFile.writeBytes(bytes)
            runCatching { audioFile.delete() }
            offlineQueueManager.enqueue(
                PendingOutgoingMessage(
                    localId = "local-${UUID.randomUUID()}",
                    conversationId = conversationId,
                    senderId = uid,
                    kind = "audio",
                    replyToId = replyToId,
                    localFilePath = cachedFile.absolutePath,
                    fileName = fileName,
                    fileSize = fileSize,
                    mimeType = "audio/mp4",
                    createdAt = Instant.now().toString()
                )
            )
        }
    }

    suspend fun togglePin(conversationId: String, pin: Boolean) {
        val uid = currentUserId() ?: return
        if (pin) {
            val countResult = supabase.from("conversation_participants")
                .select {
                    count(Count.EXACT)
                    filter {
                        eq("user_id", uid)
                        eq("is_pinned", true)
                        neq("conversation_id", conversationId)
                    }
                }
            val pinnedCount = countResult.countOrNull() ?: 0L
            require(pinnedCount < MAX_PINNED_CHATS) {
                "You can pin up to $MAX_PINNED_CHATS chats."
            }
        }
        supabase.from("conversation_participants").update({
            set("is_pinned", pin)
        }) {
            filter {
                eq("conversation_id", conversationId)
                eq("user_id", uid)
            }
        }
    }

    suspend fun toggleArchive(conversationId: String, archive: Boolean) {
        val uid = currentUserId() ?: return
        supabase.from("conversation_participants").update({
            set("is_archived", archive)
            if (archive) set("is_pinned", false)
        }) {
            filter {
                eq("conversation_id", conversationId)
                eq("user_id", uid)
            }
        }
    }

    suspend fun muteChat(conversationId: String, mutedUntilIso: String?) {
        val uid = currentUserId() ?: return
        supabase.from("conversation_participants").update({
            if (mutedUntilIso != null) set("muted_until", mutedUntilIso)
            else setToNull("muted_until")
        }) {
            filter {
                eq("conversation_id", conversationId)
                eq("user_id", uid)
            }
        }
    }

    suspend fun markConversationRead(conversationId: String) {
        val uid = currentUserId() ?: return
        val nowIso = Instant.now().toString()

        runCatching {
            supabase.from("conversation_participants").update({
                set("unread_count", 0)
            }) {
                filter {
                    eq("conversation_id", conversationId)
                    eq("user_id", uid)
                }
            }
        }

        runCatching {
            supabase.from("messages").update({
                set("status", "read")
                set("read_at", nowIso)
            }) {
                filter {
                    eq("conversation_id", conversationId)
                    neq("sender_id", uid)
                    neq("status", "read")
                }
            }
        }
    }

    suspend fun toggleReaction(messageId: String, emoji: String, existingReactions: List<MessageReaction>) {
        val uid = currentUserId() ?: return
        if (messageId.startsWith("local-")) return

        val hadSame = existingReactions.any { it.userId == uid && it.reaction == emoji }
        runCatching {
            supabase.from("message_reactions").delete {
                filter {
                    eq("message_id", messageId)
                    eq("user_id", uid)
                }
            }
        }
        if (!hadSame) {
            supabase.from("message_reactions").insert(
                ReactionInsertPayload(
                    messageId = messageId,
                    userId = uid,
                    reaction = emoji
                )
            )
        }
    }

    suspend fun toggleStar(messageId: String, currentlyStarred: Boolean) {
        val uid = currentUserId() ?: return
        if (messageId.startsWith("local-")) return

        if (currentlyStarred) {
            supabase.from("starred_messages").delete {
                filter {
                    eq("user_id", uid)
                    eq("message_id", messageId)
                }
            }
        } else {
            supabase.from("starred_messages").upsert(
                StarredInsertPayload(userId = uid, messageId = messageId)
            ) {
                onConflict = "user_id,message_id"
            }
        }
    }

    suspend fun deleteForEveryone(messageId: String) {
        val uid = currentUserId() ?: return
        if (messageId.startsWith("local-")) return

        supabase.from("messages").update({
            set("is_deleted_everyone", true)
            setToNull("content")
            setToNull("media_url")
            setToNull("media_thumbnail_url")
            setToNull("file_name")
            setToNull("file_size")
            setToNull("link_preview")
        }) {
            filter {
                eq("id", messageId)
                eq("sender_id", uid)
            }
        }
    }

    suspend fun deleteForMe(messageId: String) {
        val uid = currentUserId() ?: return
        if (messageId.startsWith("local-")) {
            offlineQueueManager.remove(messageId)
            return
        }
        supabase.from("message_hidden_users").upsert(
            HiddenMessageInsertPayload(messageId = messageId, userId = uid)
        ) {
            onConflict = "message_id,user_id"
        }
    }

    suspend fun getBlockStatus(otherUserId: String): Pair<Boolean, Boolean> {
        val uid = currentUserId() ?: return false to false
        val rows = runCatching {
            supabase.from("blocked_users")
                .select {
                    filter {
                        or {
                            and {
                                eq("blocker_id", uid)
                                eq("blocked_id", otherUserId)
                            }
                            and {
                                eq("blocker_id", otherUserId)
                                eq("blocked_id", uid)
                            }
                        }
                    }
                }
                .decodeList<BlockedUserRow>()
        }.getOrDefault(emptyList())

        val blockedByMe = rows.any { it.blockerId == uid }
        val blockedByPeer = rows.any { it.blockerId == otherUserId }
        return blockedByMe to blockedByPeer
    }

    suspend fun blockUser(otherUserId: String) {
        val uid = currentUserId() ?: return
        supabase.from("blocked_users").upsert(
            BlockedUserRow(blockerId = uid, blockedId = otherUserId)
        ) {
            onConflict = "blocker_id,blocked_id"
        }
    }

    suspend fun unblockUser(otherUserId: String) {
        val uid = currentUserId() ?: return
        supabase.from("blocked_users").delete {
            filter {
                eq("blocker_id", uid)
                eq("blocked_id", otherUserId)
            }
        }
    }

    private fun resolveFileName(uri: Uri, kind: String): String {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameIdx >= 0 && cursor.moveToFirst()) {
                val name = cursor.getString(nameIdx)
                if (!name.isNullOrBlank()) return name
            }
        }
        val stamp = System.currentTimeMillis()
        return when (kind) {
            "image" -> "photo-$stamp.jpg"
            "video" -> "video-$stamp.mp4"
            "audio" -> "voice-$stamp.m4a"
            else -> "document-$stamp"
        }
    }

    private fun buildMediaPushPreview(kind: String, caption: String?, fileName: String): String {
        val trimmedCaption = caption?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmedCaption != null) return trimmedCaption.take(200)
        return when (kind) {
            "image" -> "📷 Photo"
            "video" -> "🎥 Video"
            "audio" -> "🎤 Voice message"
            else -> "📄 $fileName"
        }
    }

    private fun triggerRemotePushAsync(conversationId: String, bodyPreview: String) {
        val accessToken = supabase.auth.currentAccessTokenOrNull() ?: return
        val uid = currentUserId() ?: return
        val cleanBody = bodyPreview.trim().ifEmpty { "New message" }

        pushScope.launch {
            runCatching {
                val cached = cachedSenderLabel
                val senderTitle = if (cached != null && cached.first == uid) {
                    cached.second
                } else {
                    val profile = runCatching {
                        supabase.from("profiles")
                            .select {
                                filter { eq("id", uid) }
                                limit(1)
                            }
                            .decodeList<Profile>()
                            .firstOrNull()
                    }.getOrNull()
                    val resolved = profile?.displayName?.ifBlank { profile.username } ?: "Zapp"
                    cachedSenderLabel = uid to resolved
                    resolved
                }

                val payloadJson = buildJsonObject {
                    put("conversationId", conversationId)
                    put("title", senderTitle)
                    put("body", cleanBody)
                    put("url", "/chat/$conversationId")
                    put("tag", "wa-msg-$conversationId")
                    put("kind", "message")
                }.toString()

                val req = Request.Builder()
                    .url(PUSH_SEND_URL)
                    .header("Authorization", "Bearer $accessToken")
                    .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
                    .build()

                pushHttpClient.newCall(req).execute().close()
            }
        }
    }

    companion object {
        private const val MAX_PINNED_CHATS = 3
        private const val PUSH_SEND_URL = "https://zapp.scrollloop.com/api/push/send"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
