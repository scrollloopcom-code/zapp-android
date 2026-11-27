package com.scrollloop.zapp.feature.contacts

import com.scrollloop.zapp.core.model.CallLog
import com.scrollloop.zapp.core.model.Conversation
import com.scrollloop.zapp.core.model.Profile
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.rpc
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

data class ContactListItem(
    val profile: Profile,
    val nickname: String? = null,
    val isSavedContact: Boolean = false
) {
    val displayTitle: String
        get() = nickname?.takeIf { it.isNotBlank() }
            ?: profile.displayName.ifBlank { profile.username }
}

@Serializable
private data class SavedContactRow(
    @SerialName("contact_user_id") val contactUserId: String,
    val nickname: String? = null
)

@Serializable
private data class ParticipantConvRef(
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("user_id") val userId: String = ""
)

@Serializable
private data class ConversationInsert(
    val type: String,
    val name: String? = null,
    val description: String? = null,
    @SerialName("created_by") val createdBy: String
)

@Serializable
private data class ParticipantInsert(
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("user_id") val userId: String,
    val role: String = "member"
)

@Singleton
class ContactsRepository @Inject constructor(
    private val supabase: SupabaseClient
) {
    fun currentUserId(): String? = supabase.auth.currentUserOrNull()?.id

    suspend fun loadKnownContacts(): List<ContactListItem> {
        val uid = currentUserId() ?: return emptyList()

        val savedRows = runCatching {
            supabase.from("contacts")
                .select {
                    filter { eq("owner_id", uid) }
                    order("created_at", Order.DESCENDING)
                }
                .decodeList<SavedContactRow>()
        }.getOrDefault(emptyList())

        val myParticipantRows = runCatching {
            supabase.from("conversation_participants")
                .select {
                    filter { eq("user_id", uid) }
                }
                .decodeList<ParticipantConvRef>()
        }.getOrDefault(emptyList())

        val convIds = myParticipantRows.map { it.conversationId }.distinct()
        val peerIds = mutableSetOf<String>()

        if (convIds.isNotEmpty()) {
            val directConvs = runCatching {
                supabase.from("conversations")
                    .select {
                        filter {
                            isIn("id", convIds)
                            eq("type", "direct")
                        }
                    }
                    .decodeList<Conversation>()
            }.getOrDefault(emptyList())

            val directConvIds = directConvs.map { it.id }
            if (directConvIds.isNotEmpty()) {
                val otherParticipants = runCatching {
                    supabase.from("conversation_participants")
                        .select {
                            filter {
                                isIn("conversation_id", directConvIds)
                                neq("user_id", uid)
                            }
                        }
                        .decodeList<ParticipantConvRef>()
                }.getOrDefault(emptyList())
                otherParticipants.forEach { if (it.userId.isNotBlank()) peerIds.add(it.userId) }
            }
        }

        val callLogs = runCatching {
            supabase.from("call_logs")
                .select {
                    filter {
                        or {
                            eq("caller_id", uid)
                            eq("callee_id", uid)
                        }
                    }
                    order("started_at", Order.DESCENDING)
                    limit(40)
                }
                .decodeList<CallLog>()
        }.getOrDefault(emptyList())

        callLogs.forEach { log ->
            val other = if (log.callerId == uid) log.calleeId else log.callerId
            if (other.isNotBlank() && other != uid) peerIds.add(other)
        }

        val savedMap = savedRows.associateBy { it.contactUserId }
        val allIds = (savedMap.keys + peerIds).filter { it != uid }.distinct()
        if (allIds.isEmpty()) return emptyList()

        val profiles = runCatching {
            supabase.from("profiles")
                .select {
                    filter { isIn("id", allIds) }
                }
                .decodeList<Profile>()
        }.getOrDefault(emptyList())

        return profiles.map { profile ->
            val saved = savedMap[profile.id]
            ContactListItem(
                profile = profile,
                nickname = saved?.nickname,
                isSavedContact = saved != null
            )
        }.sortedWith(
            compareByDescending<ContactListItem> { it.isSavedContact }
                .thenBy { it.displayTitle.lowercase() }
        )
    }

    suspend fun lookupByExactUsername(query: String): Profile? {
        val clean = query.trim()
            .removePrefix("@")
            .lowercase()
            .replace(Regex("[^a-z0-9_]"), "")
        if (clean.length < 3) return null

        val uid = currentUserId()
        val rows = runCatching {
            supabase.postgrest.rpc(
                function = "lookup_profile_by_exact_username",
                parameters = buildJsonObject { put("p_username", clean) }
            ).decodeList<Profile>()
        }.getOrDefault(emptyList())

        return rows.firstOrNull { it.id != uid }
    }

    suspend fun getOrCreateDirectConversation(targetUserId: String): String {
        val uid = currentUserId() ?: error("Please sign in first.")
        require(targetUserId != uid) { "Cannot start a chat with yourself." }

        val myParticipants = supabase.from("conversation_participants")
            .select {
                filter { eq("user_id", uid) }
            }
            .decodeList<ParticipantConvRef>()

        val myConvIds = myParticipants.map { it.conversationId }.distinct()
        if (myConvIds.isNotEmpty()) {
            val directConvs = supabase.from("conversations")
                .select {
                    filter {
                        isIn("id", myConvIds)
                        eq("type", "direct")
                    }
                }
                .decodeList<Conversation>()

            val directIds = directConvs.map { it.id }
            if (directIds.isNotEmpty()) {
                val targetMatch = supabase.from("conversation_participants")
                    .select {
                        filter {
                            isIn("conversation_id", directIds)
                            eq("user_id", targetUserId)
                        }
                    }
                    .decodeList<ParticipantConvRef>()
                    .firstOrNull()
                if (targetMatch != null) {
                    return targetMatch.conversationId
                }
            }
        }

        val created = supabase.from("conversations")
            .insert(ConversationInsert(type = "direct", createdBy = uid)) {
                select()
            }
            .decodeSingle<Conversation>()

        val participantRows = listOf(uid, targetUserId).distinct().map { userId ->
            ParticipantInsert(
                conversationId = created.id,
                userId = userId,
                role = "member"
            )
        }
        supabase.from("conversation_participants").insert(participantRows)
        return created.id
    }

    suspend fun createGroupConversation(name: String, memberIds: List<String>): String {
        val uid = currentUserId() ?: error("Please sign in first.")
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Group name is required." }

        val created = supabase.from("conversations")
            .insert(
                ConversationInsert(
                    type = "group",
                    name = cleanName,
                    createdBy = uid
                )
            ) {
                select()
            }
            .decodeSingle<Conversation>()

        val uniqueMembers = memberIds.distinct().filter { it.isNotBlank() && it != uid }
        val rows = buildList {
            add(ParticipantInsert(conversationId = created.id, userId = uid, role = "owner"))
            uniqueMembers.forEach { memberId ->
                add(ParticipantInsert(conversationId = created.id, userId = memberId, role = "member"))
            }
        }
        supabase.from("conversation_participants").insert(rows)
        return created.id
    }

    suspend fun createChannelConversation(name: String, description: String): String {
        val uid = currentUserId() ?: error("Please sign in first.")
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Channel name is required." }

        val created = supabase.from("conversations")
            .insert(
                ConversationInsert(
                    type = "channel",
                    name = cleanName,
                    description = description.trim().ifEmpty { null },
                    createdBy = uid
                )
            ) {
                select()
            }
            .decodeSingle<Conversation>()

        supabase.from("conversation_participants").insert(
            ParticipantInsert(
                conversationId = created.id,
                userId = uid,
                role = "owner"
            )
        )
        return created.id
    }
}
