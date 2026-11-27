package com.scrollloop.zapp.feature.chat

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.scrollloop.zapp.core.model.Message
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit
import javax.inject.Inject

data class ConversationUiState(
    val conversationId: String = "",
    val conversation: ConversationItem? = null,
    val messages: List<ChatMessageItem> = emptyList(),
    val composerText: String = "",
    val replyingTo: ChatMessageItem? = null,
    val isBlockedByMe: Boolean = false,
    val isBlockedByPeer: Boolean = false,
    val isLoading: Boolean = true,
    val isSending: Boolean = false,
    val errorMessage: String? = null
) {
    val canSendMessages: Boolean
        get() = !isBlockedByMe && !isBlockedByPeer
}

@HiltViewModel
class ConversationViewModel @Inject constructor(
    private val chatRepository: ChatRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(ConversationUiState())
    val uiState: StateFlow<ConversationUiState> = _uiState.asStateFlow()

    private var realtimeJob: Job? = null
    private var cacheJob: Job? = null

    fun loadConversation(conversationId: String) {
        if (conversationId.isBlank()) return
        if (_uiState.value.conversationId == conversationId && !_uiState.value.isLoading) {
            return
        }

        _uiState.update {
            ConversationUiState(
                conversationId = conversationId,
                isLoading = true
            )
        }

        observeCachedMessages(conversationId)
        refreshConversation(conversationId)
        subscribeRealtime(conversationId)
    }

    private fun observeCachedMessages(conversationId: String) {
        cacheJob?.cancel()
        cacheJob = viewModelScope.launch {
            val uid = chatRepository.currentUserId().orEmpty()
            chatRepository.observeCachedMessages(conversationId).collect { cached ->
                if (_uiState.value.messages.isEmpty() && cached.isNotEmpty()) {
                    _uiState.update { state ->
                        state.copy(
                            messages = cached.map { entity ->
                                ChatMessageItem(
                                    message = Message(
                                        id = entity.id,
                                        conversationId = entity.conversationId,
                                        senderId = entity.senderId,
                                        kind = entity.kind,
                                        content = entity.content,
                                        mediaUrl = entity.mediaUrl,
                                        fileName = entity.fileName,
                                        status = entity.status,
                                        isDeletedEveryone = entity.isDeletedEveryone,
                                        createdAt = entity.createdAt
                                    ),
                                    isMine = entity.senderId == uid
                                )
                            },
                            isLoading = false
                        )
                    }
                }
            }
        }
    }

    fun refreshConversation(conversationId: String = _uiState.value.conversationId) {
        if (conversationId.isBlank()) return
        viewModelScope.launch {
            try {
                val conv = chatRepository.fetchConversationDetails(conversationId)
                val messages = chatRepository.fetchMessages(conversationId)
                val peerId = if (conv?.type == "direct") conv.otherUser?.id else null
                val (blockedByMe, blockedByPeer) = if (peerId != null) {
                    chatRepository.getBlockStatus(peerId)
                } else {
                    false to false
                }

                _uiState.update { state ->
                    state.copy(
                        conversation = conv ?: state.conversation,
                        messages = messages,
                        isBlockedByMe = blockedByMe,
                        isBlockedByPeer = blockedByPeer,
                        isLoading = false
                    )
                }

                chatRepository.markConversationRead(conversationId)
            } catch (e: Throwable) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = e.message ?: "Unable to load messages."
                    )
                }
            }
        }
    }

    private fun subscribeRealtime(conversationId: String) {
        realtimeJob?.cancel()
        realtimeJob = chatRepository.subscribeToConversationRealtime(
            conversationId = conversationId,
            scope = viewModelScope
        ) {
            refreshConversation(conversationId)
        }
    }

    fun onComposerTextChange(text: String) {
        _uiState.update { it.copy(composerText = text) }
    }

    fun setReplyingTo(message: ChatMessageItem?) {
        _uiState.update { it.copy(replyingTo = message) }
    }

    fun sendTextMessage() {
        val state = _uiState.value
        val text = state.composerText.trim()
        if (text.isEmpty() || !state.canSendMessages || state.isSending) return

        val replyId = state.replyingTo?.id
        _uiState.update { it.copy(composerText = "", replyingTo = null, isSending = true) }

        viewModelScope.launch {
            try {
                chatRepository.sendTextMessage(
                    conversationId = state.conversationId,
                    content = text,
                    replyToId = replyId
                )
                refreshConversation(state.conversationId)
            } catch (e: Throwable) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Failed to send message.") }
            } finally {
                _uiState.update { it.copy(isSending = false) }
            }
        }
    }

    fun sendMedia(kind: String, uri: Uri, caption: String? = null) {
        val state = _uiState.value
        if (!state.canSendMessages || state.isSending) return

        val replyId = state.replyingTo?.id
        _uiState.update { it.copy(replyingTo = null, isSending = true) }

        viewModelScope.launch {
            try {
                chatRepository.sendMediaMessage(
                    conversationId = state.conversationId,
                    kind = kind,
                    uri = uri,
                    caption = caption,
                    replyToId = replyId
                )
                refreshConversation(state.conversationId)
            } catch (e: Throwable) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Failed to send attachment.") }
            } finally {
                _uiState.update { it.copy(isSending = false) }
            }
        }
    }

    fun sendVoiceNote(audioFile: File) {
        val state = _uiState.value
        if (!state.canSendMessages || state.isSending) return

        val replyId = state.replyingTo?.id
        _uiState.update { it.copy(replyingTo = null, isSending = true) }

        viewModelScope.launch {
            try {
                chatRepository.sendVoiceNote(
                    conversationId = state.conversationId,
                    audioFile = audioFile,
                    replyToId = replyId
                )
                refreshConversation(state.conversationId)
            } catch (e: Throwable) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Failed to send voice note.") }
            } finally {
                _uiState.update { it.copy(isSending = false) }
            }
        }
    }

    fun toggleReaction(item: ChatMessageItem, emoji: String) {
        viewModelScope.launch {
            try {
                chatRepository.toggleReaction(item.id, emoji, item.reactions)
                refreshConversation()
            } catch (e: Throwable) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Could not update reaction.") }
            }
        }
    }

    fun toggleStar(item: ChatMessageItem) {
        viewModelScope.launch {
            try {
                chatRepository.toggleStar(item.id, item.isStarredByMe)
                refreshConversation()
            } catch (e: Throwable) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Could not update star.") }
            }
        }
    }

    fun deleteForMe(item: ChatMessageItem) {
        viewModelScope.launch {
            try {
                chatRepository.deleteForMe(item.id)
                refreshConversation()
            } catch (e: Throwable) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Could not delete message.") }
            }
        }
    }

    fun deleteForEveryone(item: ChatMessageItem) {
        viewModelScope.launch {
            try {
                chatRepository.deleteForEveryone(item.id)
                refreshConversation()
            } catch (e: Throwable) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Could not delete message.") }
            }
        }
    }

    fun blockOtherUser() {
        val otherId = _uiState.value.conversation?.otherUser?.id ?: return
        viewModelScope.launch {
            try {
                chatRepository.blockUser(otherId)
                _uiState.update { it.copy(isBlockedByMe = true) }
            } catch (e: Throwable) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Could not block contact.") }
            }
        }
    }

    fun unblockOtherUser() {
        val otherId = _uiState.value.conversation?.otherUser?.id ?: return
        viewModelScope.launch {
            try {
                chatRepository.unblockUser(otherId)
                _uiState.update { it.copy(isBlockedByMe = false) }
            } catch (e: Throwable) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Could not unblock contact.") }
            }
        }
    }

    fun toggleMute() {
        val conv = _uiState.value.conversation ?: return
        viewModelScope.launch {
            try {
                val until = if (conv.isMuted) null else Instant.now().plus(8, ChronoUnit.HOURS).toString()
                chatRepository.muteChat(conv.id, until)
                refreshConversation()
            } catch (e: Throwable) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Could not update mute setting.") }
            }
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }
}
