package com.scrollloop.zapp.feature.qr

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.scrollloop.zapp.core.model.Conversation
import com.scrollloop.zapp.core.model.Profile
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject

@Serializable
data class GroupInvitePreview(
    val id: String,
    val type: String = "group",
    val name: String? = null,
    val description: String? = null,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("member_count") val memberCount: Int = 0
)

@Serializable
private data class DirectConvLookupRow(
    @SerialName("conversation_id") val conversationId: String,
    val conversation: ConvTypeRef? = null
)

@Serializable
private data class ConvTypeRef(
    val id: String,
    val type: String
)

@Serializable
private data class ParticipantIdRow(
    @SerialName("conversation_id") val conversationId: String
)

@Serializable
private data class NewConversationInsert(
    val type: String,
    @SerialName("created_by") val createdBy: String
)

@Serializable
private data class NewParticipantInsert(
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("user_id") val userId: String,
    val role: String = "member"
)

@Serializable
private data class ContactUpsertRow(
    @SerialName("owner_id") val ownerId: String,
    @SerialName("contact_user_id") val contactUserId: String,
    val nickname: String?
)

enum class InviteLoadStatus {
    LOADING,
    UNAUTHENTICATED,
    READY,
    JOINING,
    ERROR
}

data class InviteUiState(
    val status: InviteLoadStatus = InviteLoadStatus.LOADING,
    val rawCode: String = "",
    val isGroupInvite: Boolean = false,
    val currentUserId: String? = null,
    val profileTarget: Profile? = null,
    val groupPreview: GroupInvitePreview? = null,
    val joinedConversationId: String? = null,
    val contactSaved: Boolean = false,
    val errorMessage: String? = null
)

@HiltViewModel
class InviteViewModel @Inject constructor(
    private val supabase: SupabaseClient
) : ViewModel() {

    private val _uiState = MutableStateFlow(InviteUiState())
    val uiState: StateFlow<InviteUiState> = _uiState.asStateFlow()

    fun loadInvite(rawCode: String) {
        val decoded = Uri.decode(rawCode).trim()
        val isGroup = decoded.startsWith("group-")
        val targetId = if (isGroup) decoded.removePrefix("group-") else decoded

        if (targetId.isBlank()) {
            _uiState.update {
                it.copy(
                    status = InviteLoadStatus.ERROR,
                    rawCode = decoded,
                    errorMessage = "Invalid invite link."
                )
            }
            return
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    status = InviteLoadStatus.LOADING,
                    rawCode = decoded,
                    isGroupInvite = isGroup,
                    profileTarget = null,
                    groupPreview = null,
                    joinedConversationId = null,
                    errorMessage = null
                )
            }

            val user = supabase.auth.currentUserOrNull()
            if (user == null) {
                _uiState.update {
                    it.copy(status = InviteLoadStatus.UNAUTHENTICATED)
                }
                return@launch
            }

            if (isGroup) {
                runCatching {
                    withContext(Dispatchers.IO) {
                        supabase.postgrest.rpc(
                            function = "get_invite_preview",
                            parameters = buildJsonObject { put("conv_id", targetId) }
                        ).decodeList<GroupInvitePreview>().firstOrNull()
                    }
                }.onSuccess { preview ->
                    if (preview == null) {
                        _uiState.update {
                            it.copy(
                                status = InviteLoadStatus.ERROR,
                                currentUserId = user.id,
                                errorMessage = "Group or channel invite not found."
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                status = InviteLoadStatus.READY,
                                currentUserId = user.id,
                                groupPreview = preview
                            )
                        }
                    }
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(
                            status = InviteLoadStatus.ERROR,
                            currentUserId = user.id,
                            errorMessage = err.message ?: "Failed to load invite."
                        )
                    }
                }
            } else {
                val cleanUsername = targetId.lowercase().removePrefix("@")
                runCatching {
                    withContext(Dispatchers.IO) {
                        supabase.postgrest.rpc(
                            function = "lookup_profile_by_exact_username",
                            parameters = buildJsonObject { put("p_username", cleanUsername) }
                        ).decodeList<Profile>().firstOrNull()
                    }
                }.onSuccess { profile ->
                    if (profile == null) {
                        _uiState.update {
                            it.copy(
                                status = InviteLoadStatus.ERROR,
                                currentUserId = user.id,
                                errorMessage = "User @$cleanUsername was not found."
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                status = InviteLoadStatus.READY,
                                currentUserId = user.id,
                                profileTarget = profile
                            )
                        }
                    }
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(
                            status = InviteLoadStatus.ERROR,
                            currentUserId = user.id,
                            errorMessage = err.message ?: "Failed to look up user."
                        )
                    }
                }
            }
        }
    }

    fun joinOrStartConversation() {
        val state = _uiState.value
        val currentUserId = state.currentUserId ?: return
        if (state.status == InviteLoadStatus.JOINING) return

        viewModelScope.launch {
            _uiState.update { it.copy(status = InviteLoadStatus.JOINING, errorMessage = null) }
            runCatching {
                withContext(Dispatchers.IO) {
                    if (state.isGroupInvite && state.groupPreview != null) {
                        val result = supabase.postgrest.rpc(
                            function = "join_conversation_by_invite",
                            parameters = buildJsonObject { put("conv_id", state.groupPreview.id) }
                        )
                        val returnedId = result.data.trim().trim('"').takeIf {
                            it.isNotBlank() && it != "null"
                        }
                        returnedId ?: state.groupPreview.id
                    } else if (state.profileTarget != null) {
                        getOrCreateDirectConversation(currentUserId, state.profileTarget.id)
                    } else {
                        error("Invite target missing")
                    }
                }
            }.onSuccess { conversationId ->
                _uiState.update {
                    it.copy(joinedConversationId = conversationId)
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        status = InviteLoadStatus.ERROR,
                        errorMessage = err.message ?: "Could not open conversation"
                    )
                }
            }
        }
    }

    fun saveContact() {
        val state = _uiState.value
        val ownerId = state.currentUserId ?: return
        val target = state.profileTarget ?: return
        if (ownerId == target.id || state.contactSaved) return

        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    supabase.from("contacts").upsert(
                        ContactUpsertRow(
                            ownerId = ownerId,
                            contactUserId = target.id,
                            nickname = target.displayName.trim().ifBlank { null }
                        )
                    ) {
                        onConflict = "owner_id,contact_user_id"
                    }
                }
            }.onSuccess {
                _uiState.update { it.copy(contactSaved = true) }
            }
        }
    }

    private suspend fun getOrCreateDirectConversation(
        currentUserId: String,
        targetUserId: String
    ): String {
        val myDirectConvs = supabase.from("conversation_participants")
            .select(io.github.jan.supabase.postgrest.query.Columns.raw("conversation_id, conversation:conversations!inner(id, type)")) {
                filter {
                    eq("user_id", currentUserId)
                    eq("conversation.type", "direct")
                }
            }
            .decodeList<DirectConvLookupRow>()

        val candidateIds = myDirectConvs.map { it.conversationId }.distinct()
        if (candidateIds.isNotEmpty()) {
            val shared = supabase.from("conversation_participants")
                .select(io.github.jan.supabase.postgrest.query.Columns.list("conversation_id")) {
                    filter {
                        isIn("conversation_id", candidateIds)
                        eq("user_id", targetUserId)
                    }
                }
                .decodeList<ParticipantIdRow>()

            val existing = shared.firstOrNull()?.conversationId
            if (existing != null) return existing
        }

        val created = supabase.from("conversations")
            .insert(NewConversationInsert(type = "direct", createdBy = currentUserId)) {
                select()
            }
            .decodeSingle<Conversation>()

        val participantIds = listOf(currentUserId, targetUserId).distinct()
        val rows = participantIds.map { uid ->
            NewParticipantInsert(conversationId = created.id, userId = uid)
        }
        supabase.from("conversation_participants").insert(rows)

        return created.id
    }
}
