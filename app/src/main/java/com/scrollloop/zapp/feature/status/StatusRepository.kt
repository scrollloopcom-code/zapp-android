package com.scrollloop.zapp.feature.status

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import com.scrollloop.zapp.core.model.Conversation
import com.scrollloop.zapp.core.model.ConversationParticipant
import com.scrollloop.zapp.core.model.Profile
import com.scrollloop.zapp.core.model.StatusRow
import com.scrollloop.zapp.core.model.StatusViewRow
import com.scrollloop.zapp.core.model.SystemConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.realtime.PostgresAction
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.postgresChangeFlow
import io.github.jan.supabase.realtime.realtime
import io.github.jan.supabase.storage.storage
import io.ktor.http.ContentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class StatusItem(
    val row: StatusRow,
    val author: Profile?,
    val hasViewed: Boolean
)

data class StatusBucket(
    val author: Profile,
    val statuses: List<StatusItem>,
    val latestAt: String,
    val hasUnviewed: Boolean,
    val isContactOrPeer: Boolean,
    val isPublicCreator: Boolean
)

data class StatusFeedResult(
    val currentProfile: Profile?,
    val myStatuses: List<StatusItem>,
    val recentUpdates: List<StatusBucket>,
    val viewedUpdates: List<StatusBucket>,
    val visibilityMode: String,
    val expiryHours: Int,
    val maxVideoSeconds: Int
)

data class StatusViewerItem(
    val view: StatusViewRow,
    val viewer: Profile?
)

@Serializable
private data class ContactRowDto(
    @SerialName("contact_user_id") val contactUserId: String
)

@Serializable
private data class StatusInsertDto(
    @SerialName("user_id") val userId: String,
    val kind: String,
    val content: String? = null,
    @SerialName("media_url") val mediaUrl: String? = null,
    @SerialName("media_storage_path") val mediaStoragePath: String? = null,
    @SerialName("background_color") val backgroundColor: String? = null,
    @SerialName("font_style") val fontStyle: String? = null,
    @SerialName("visibility_scope") val visibilityScope: String = "default",
    @SerialName("expires_at") val expiresAt: String
)

@Serializable
private data class StatusViewUpsertDto(
    @SerialName("status_id") val statusId: String,
    @SerialName("viewer_id") val viewerId: String
)

@Serializable
private data class DirectConversationCreateDto(
    val type: String = "direct",
    @SerialName("created_by") val createdBy: String
)

@Serializable
private data class ParticipantInsertDto(
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("user_id") val userId: String,
    val role: String = "member"
)

@Serializable
private data class StatusReplyMessageDto(
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("sender_id") val senderId: String,
    val kind: String = "text",
    val content: String,
    val status: String = "sent"
)

@Singleton
class StatusRepository @Inject constructor(
    private val supabase: SupabaseClient,
    @ApplicationContext private val context: Context
) {
    fun currentUserId(): String? = supabase.auth.currentUserOrNull()?.id

    suspend fun fetchStatusFeed(): StatusFeedResult = withContext(Dispatchers.IO) {
        val userId = currentUserId() ?: return@withContext StatusFeedResult(
            currentProfile = null,
            myStatuses = emptyList(),
            recentUpdates = emptyList(),
            viewedUpdates = emptyList(),
            visibilityMode = "verified_public",
            expiryHours = 24,
            maxVideoSeconds = 30
        )

        val nowIso = Instant.now().toString()

        coroutineScope {
            val statusesDeferred = async {
                supabase.from("statuses")
                    .select {
                        filter { gt("expires_at", nowIso) }
                        order("created_at", Order.ASCENDING)
                    }
                    .decodeList<StatusRow>()
            }

            val viewsDeferred = async {
                runCatching {
                    supabase.from("status_views")
                        .select { filter { eq("viewer_id", userId) } }
                        .decodeList<StatusViewRow>()
                        .map { it.statusId }
                        .toSet()
                }.getOrDefault(emptySet())
            }

            val contactsDeferred = async {
                runCatching {
                    supabase.from("contacts")
                        .select { filter { eq("owner_id", userId) } }
                        .decodeList<ContactRowDto>()
                        .map { it.contactUserId }
                        .toSet()
                }.getOrDefault(emptySet())
            }

            val myPartsDeferred = async {
                runCatching {
                    supabase.from("conversation_participants")
                        .select { filter { eq("user_id", userId) } }
                        .decodeList<ConversationParticipant>()
                        .map { it.conversationId }
                }.getOrDefault(emptyList())
            }

            val configDeferred = async {
                runCatching {
                    supabase.from("system_config")
                        .select {
                            filter {
                                isIn(
                                    "key",
                                    listOf(
                                        "status_visibility_mode",
                                        "status_expiry_hours",
                                        "status_max_video_seconds"
                                    )
                                )
                            }
                        }
                        .decodeList<SystemConfig>()
                        .associate { it.key to it.value }
                }.getOrDefault(emptyMap())
            }

            val statuses = statusesDeferred.await()
            val viewedIds = viewsDeferred.await()
            val peerIds = contactsDeferred.await().toMutableSet()
            val convIds = myPartsDeferred.await()
            val configMap = configDeferred.await()

            if (convIds.isNotEmpty()) {
                runCatching {
                    supabase.from("conversation_participants")
                        .select {
                            filter {
                                isIn("conversation_id", convIds)
                                neq("user_id", userId)
                            }
                        }
                        .decodeList<ConversationParticipant>()
                        .forEach { peerIds.add(it.userId) }
                }
            }

            val visibilityMode = configMap["status_visibility_mode"]?.trim()?.ifBlank { "verified_public" }
                ?: "verified_public"
            val expiryHours = configMap["status_expiry_hours"]?.toIntOrNull()?.takeIf { it > 0 } ?: 24
            val maxVideoSec = configMap["status_max_video_seconds"]?.toIntOrNull()?.takeIf { it > 0 } ?: 30

            val profileIds = (statuses.map { it.userId } + userId).distinct()
            val profilesById = if (profileIds.isNotEmpty()) {
                runCatching {
                    supabase.from("profiles")
                        .select { filter { isIn("id", profileIds) } }
                        .decodeList<Profile>()
                        .associateBy { it.id }
                }.getOrDefault(emptyMap())
            } else {
                emptyMap()
            }

            val currentProfile = profilesById[userId]
            val myStatuses = mutableListOf<StatusItem>()
            val bucketsByAuthor = linkedMapOf<String, MutableList<StatusItem>>()

            for (row in statuses) {
                val author = profilesById[row.userId]
                val hasViewed = if (row.userId == userId) true else viewedIds.contains(row.id)
                val item = StatusItem(row = row, author = author, hasViewed = hasViewed)

                if (row.userId == userId) {
                    myStatuses.add(item)
                    continue
                }
                if (author == null || author.isBanned) continue

                val isPeer = peerIds.contains(author.id)
                val isPublicCreator = author.isVerified || author.canPostPublicStatus
                val allowedByMode = when {
                    isPeer -> true
                    row.visibilityScope == "contacts" -> false
                    visibilityMode == "contacts_only" -> false
                    visibilityMode == "verified_public" -> isPublicCreator
                    visibilityMode == "everyone_public" -> true
                    else -> isPublicCreator
                }
                if (!allowedByMode) continue

                bucketsByAuthor.getOrPut(author.id) { mutableListOf() }.add(item)
            }

            val allBuckets = bucketsByAuthor.mapNotNull { (authorId, items) ->
                val author = profilesById[authorId] ?: return@mapNotNull null
                val latestAt = items.maxOfOrNull { it.row.createdAt }.orEmpty()
                val hasUnviewed = items.any { !it.hasViewed }
                StatusBucket(
                    author = author,
                    statuses = items,
                    latestAt = latestAt,
                    hasUnviewed = hasUnviewed,
                    isContactOrPeer = peerIds.contains(authorId),
                    isPublicCreator = author.isVerified || author.canPostPublicStatus
                )
            }

            val recentUpdates = allBuckets
                .filter { it.hasUnviewed }
                .sortedByDescending { it.latestAt }
            val viewedUpdates = allBuckets
                .filter { !it.hasUnviewed }
                .sortedByDescending { it.latestAt }

            StatusFeedResult(
                currentProfile = currentProfile,
                myStatuses = myStatuses,
                recentUpdates = recentUpdates,
                viewedUpdates = viewedUpdates,
                visibilityMode = visibilityMode,
                expiryHours = expiryHours,
                maxVideoSeconds = maxVideoSec
            )
        }
    }

    suspend fun createTextStatus(
        content: String,
        backgroundColor: String,
        fontStyle: String = "sans",
        visibilityScope: String = "default",
        expiryHours: Int = 24
    ): StatusRow = withContext(Dispatchers.IO) {
        val userId = currentUserId() ?: throw IllegalStateException("Not signed in")
        val clean = content.trim()
        require(clean.isNotEmpty()) { "Status text cannot be empty" }
        val expiresAt = Instant.now().plusSeconds(expiryHours.coerceAtLeast(1) * 3600L).toString()

        supabase.from("statuses")
            .insert(
                StatusInsertDto(
                    userId = userId,
                    kind = "text",
                    content = clean,
                    backgroundColor = backgroundColor,
                    fontStyle = fontStyle,
                    visibilityScope = visibilityScope,
                    expiresAt = expiresAt
                )
            ) {
                select()
            }
            .decodeSingle<StatusRow>()
    }

    suspend fun uploadAndCreateMediaStatus(
        uri: Uri,
        isVideo: Boolean,
        caption: String?,
        visibilityScope: String = "default",
        expiryHours: Int = 24
    ): StatusRow = withContext(Dispatchers.IO) {
        val userId = currentUserId() ?: throw IllegalStateException("Not signed in")
        val resolver = context.contentResolver
        val mimeType = resolver.getType(uri)
            ?: if (isVideo) "video/mp4" else "image/jpeg"
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
            ?: if (isVideo) "mp4" else "jpg"

        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Could not read selected media")

        val maxBytes = 25 * 1024 * 1024
        if (bytes.size > maxBytes) {
            throw IllegalArgumentException("Media exceeds 25 MB upload limit")
        }

        val storagePath = "statuses/$userId/${UUID.randomUUID()}.$ext"
        val bucket = supabase.storage.from("chat-media")
        bucket.upload(storagePath, bytes) {
            contentType = runCatching { ContentType.parse(mimeType) }
                .getOrDefault(if (isVideo) ContentType.Video.MP4 else ContentType.Image.JPEG)
            upsert = false
        }
        val publicUrl = bucket.publicUrl(storagePath)
        val expiresAt = Instant.now().plusSeconds(expiryHours.coerceAtLeast(1) * 3600L).toString()

        supabase.from("statuses")
            .insert(
                StatusInsertDto(
                    userId = userId,
                    kind = if (isVideo) "video" else "image",
                    content = caption?.trim()?.takeIf { it.isNotEmpty() },
                    mediaUrl = publicUrl,
                    mediaStoragePath = storagePath,
                    visibilityScope = visibilityScope,
                    expiresAt = expiresAt
                )
            ) {
                select()
            }
            .decodeSingle<StatusRow>()
    }

    suspend fun recordStatusView(statusId: String) = withContext(Dispatchers.IO) {
        val userId = currentUserId() ?: return@withContext
        runCatching {
            supabase.from("status_views").upsert(
                StatusViewUpsertDto(statusId = statusId, viewerId = userId)
            ) {
                onConflict = "status_id,viewer_id"
                ignoreDuplicates = true
            }
        }
    }

    suspend fun fetchStatusViewers(statusId: String): List<StatusViewerItem> = withContext(Dispatchers.IO) {
        val rows = supabase.from("status_views")
            .select {
                filter { eq("status_id", statusId) }
                order("viewed_at", Order.DESCENDING)
            }
            .decodeList<StatusViewRow>()

        if (rows.isEmpty()) return@withContext emptyList()
        val viewerIds = rows.map { it.viewerId }.distinct()
        val profilesById = runCatching {
            supabase.from("profiles")
                .select { filter { isIn("id", viewerIds) } }
                .decodeList<Profile>()
                .associateBy { it.id }
        }.getOrDefault(emptyMap())

        rows.map { view ->
            StatusViewerItem(view = view, viewer = profilesById[view.viewerId])
        }
    }

    suspend fun deleteStatus(status: StatusRow) = withContext(Dispatchers.IO) {
        status.mediaStoragePath?.takeIf { it.isNotBlank() }?.let { path ->
            runCatching { supabase.storage.from("chat-media").delete(path) }
        }
        supabase.from("statuses").delete {
            filter { eq("id", status.id) }
        }
    }

    suspend fun sendStatusReply(
        authorId: String,
        status: StatusRow,
        replyText: String
    ): String = withContext(Dispatchers.IO) {
        val userId = currentUserId() ?: throw IllegalStateException("Not signed in")
        val clean = replyText.trim()
        require(clean.isNotEmpty()) { "Reply cannot be empty" }

        val conversationId = getOrCreateDirectConversation(userId, authorId)
        val preview = when (status.kind) {
            "text" -> status.content.orEmpty().take(80)
            "video" -> "Video status"
            else -> "Photo status"
        }
        val composed = "Replied to status (\"$preview\"): $clean"

        supabase.from("messages").insert(
            StatusReplyMessageDto(
                conversationId = conversationId,
                senderId = userId,
                kind = "text",
                content = composed,
                status = "sent"
            )
        )
        conversationId
    }

    private suspend fun getOrCreateDirectConversation(currentUserId: String, peerUserId: String): String {
        val myParts = supabase.from("conversation_participants")
            .select { filter { eq("user_id", currentUserId) } }
            .decodeList<ConversationParticipant>()
            .map { it.conversationId }

        if (myParts.isNotEmpty()) {
            val sharedParts = supabase.from("conversation_participants")
                .select {
                    filter {
                        isIn("conversation_id", myParts)
                        eq("user_id", peerUserId)
                    }
                }
                .decodeList<ConversationParticipant>()
                .map { it.conversationId }

            if (sharedParts.isNotEmpty()) {
                val direct = supabase.from("conversations")
                    .select {
                        filter {
                            isIn("id", sharedParts)
                            eq("type", "direct")
                        }
                        limit(1)
                    }
                    .decodeList<Conversation>()
                    .firstOrNull()
                if (direct != null) return direct.id
            }
        }

        val created = supabase.from("conversations")
            .insert(DirectConversationCreateDto(type = "direct", createdBy = currentUserId)) {
                select()
            }
            .decodeSingle<Conversation>()

        supabase.from("conversation_participants").insert(
            listOf(
                ParticipantInsertDto(conversationId = created.id, userId = currentUserId, role = "member"),
                ParticipantInsertDto(conversationId = created.id, userId = peerUserId, role = "member")
            )
        )

        return created.id
    }

    fun observeStatusesChanges(): Flow<Unit> = callbackFlow {
        val userId = currentUserId() ?: run {
            close()
            return@callbackFlow
        }
        val channel = supabase.channel("statuses-feed:$userId")
        val job = launch {
            channel.postgresChangeFlow<PostgresAction>(schema = "public") {
                table = "statuses"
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
}
