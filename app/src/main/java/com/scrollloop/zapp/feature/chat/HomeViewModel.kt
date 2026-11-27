package com.scrollloop.zapp.feature.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.scrollloop.zapp.core.database.CachedConversationEntity
import com.scrollloop.zapp.core.model.Announcement
import com.scrollloop.zapp.core.model.Conversation
import com.scrollloop.zapp.core.model.ConversationParticipant
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.temporal.ChronoUnit
import javax.inject.Inject

data class HomeUiState(
    val selectedNavTab: HomeNavTab = HomeNavTab.CHATS,
    val selectedFilter: ChatFilterTab = ChatFilterTab.ALL,
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val showArchivedSection: Boolean = false,
    val isArchivedExpanded: Boolean = false,
    val conversations: List<ConversationItem> = emptyList(),
    val activeAnnouncement: Announcement? = null,
    val isAnnouncementDismissed: Boolean = false,
    val isLoading: Boolean = true,
    val errorMessage: String? = null
) {
    val archivedConversations: List<ConversationItem>
        get() = conversations.filter { it.isArchived }

    val activeConversations: List<ConversationItem>
        get() {
            val base = conversations.filterNot { it.isArchived }
            val byFilter = when (selectedFilter) {
                ChatFilterTab.ALL -> base
                ChatFilterTab.UNREAD -> base.filter { it.unreadCount > 0 }
                ChatFilterTab.GROUPS -> base.filter { it.type == "group" }
                ChatFilterTab.CHANNELS -> base.filter { it.type == "channel" }
            }
            val q = searchQuery.trim().lowercase()
            if (q.isEmpty()) return byFilter
            return byFilter.filter { item ->
                item.title.lowercase().contains(q) ||
                    (item.lastMessagePreview?.lowercase()?.contains(q) == true)
            }
        }

    val filteredArchivedConversations: List<ConversationItem>
        get() {
            val q = searchQuery.trim().lowercase()
            if (q.isEmpty()) return archivedConversations
            return archivedConversations.filter { item ->
                item.title.lowercase().contains(q) ||
                    (item.lastMessagePreview?.lowercase()?.contains(q) == true)
            }
        }

    val totalUnreadChatsCount: Int
        get() = conversations.count { !it.isArchived && it.unreadCount > 0 }
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val chatRepository: ChatRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    private var realtimeJob: Job? = null

    init {
        observeCache()
        refresh()
        startRealtime()
    }

    private fun observeCache() {
        viewModelScope.launch {
            chatRepository.observeCachedConversations().collect { cached ->
                if (_uiState.value.conversations.isEmpty() && cached.isNotEmpty()) {
                    _uiState.update { state ->
                        state.copy(
                            conversations = cached.map { it.toConversationItem(chatRepository.currentUserId().orEmpty()) },
                            isLoading = false
                        )
                    }
                }
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            _uiState.update { it.copy(errorMessage = null) }
            try {
                val items = chatRepository.fetchConversations()
                val announcement = chatRepository.fetchActiveAnnouncement()
                _uiState.update { state ->
                    state.copy(
                        conversations = items,
                        activeAnnouncement = announcement,
                        isLoading = false
                    )
                }
            } catch (e: Throwable) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = e.message ?: "Unable to refresh chats right now."
                    )
                }
            }
        }
    }

    private fun startRealtime() {
        realtimeJob?.cancel()
        realtimeJob = chatRepository.subscribeToHomeRealtime(viewModelScope) {
            refresh()
        }
    }

    fun selectNavTab(tab: HomeNavTab) {
        _uiState.update { it.copy(selectedNavTab = tab) }
    }

    fun selectFilter(filter: ChatFilterTab) {
        _uiState.update { it.copy(selectedFilter = filter) }
    }

    fun setSearchActive(active: Boolean) {
        _uiState.update {
            it.copy(
                isSearchActive = active,
                searchQuery = if (active) it.searchQuery else ""
            )
        }
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun setShowArchivedView(show: Boolean) {
        _uiState.update { it.copy(showArchivedSection = show) }
    }

    fun toggleArchivedExpanded() {
        _uiState.update { it.copy(isArchivedExpanded = !it.isArchivedExpanded) }
    }

    fun dismissAnnouncement() {
        _uiState.update { it.copy(isAnnouncementDismissed = true) }
    }

    fun togglePin(conversationId: String, currentlyPinned: Boolean) {
        viewModelScope.launch {
            try {
                chatRepository.togglePin(conversationId, !currentlyPinned)
                refresh()
            } catch (e: Throwable) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Could not update pin state.") }
            }
        }
    }

    fun toggleArchive(conversationId: String, currentlyArchived: Boolean) {
        viewModelScope.launch {
            try {
                chatRepository.toggleArchive(conversationId, !currentlyArchived)
                refresh()
            } catch (e: Throwable) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Could not update archive state.") }
            }
        }
    }

    fun toggleMute(conversationId: String, currentlyMuted: Boolean) {
        viewModelScope.launch {
            try {
                val until = if (currentlyMuted) {
                    null
                } else {
                    Instant.now().plus(8, ChronoUnit.HOURS).toString()
                }
                chatRepository.muteChat(conversationId, until)
                refresh()
            } catch (e: Throwable) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Could not update mute state.") }
            }
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    private fun CachedConversationEntity.toConversationItem(uid: String): ConversationItem {
        return ConversationItem(
            conversation = Conversation(
                id = id,
                type = type,
                name = title,
                avatarUrl = avatarUrl,
                updatedAt = updatedAt
            ),
            currentParticipant = ConversationParticipant(
                conversationId = id,
                userId = uid,
                isPinned = isPinned,
                isArchived = isArchived,
                unreadCount = unreadCount
            ),
            title = title,
            avatarUrl = avatarUrl,
            lastMessagePreview = lastMessagePreview,
            lastMessageAt = lastMessageAt,
            unreadCount = unreadCount,
            isPinned = isPinned,
            isArchived = isArchived,
            isMuted = false
        )
    }
}
