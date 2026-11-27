package com.scrollloop.zapp.feature.status

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.scrollloop.zapp.core.model.Profile
import com.scrollloop.zapp.core.model.StatusRow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class StatusUiState(
    val isLoading: Boolean = true,
    val isPosting: Boolean = false,
    val currentUserId: String = "",
    val currentProfile: Profile? = null,
    val myStatuses: List<StatusItem> = emptyList(),
    val recentUpdates: List<StatusBucket> = emptyList(),
    val viewedUpdates: List<StatusBucket> = emptyList(),
    val visibilityMode: String = "verified_public",
    val expiryHours: Int = 24,
    val maxVideoSeconds: Int = 30,
    val viewerStatuses: List<StatusItem> = emptyList(),
    val viewerInitialIndex: Int = 0,
    val viewers: List<StatusViewerItem> = emptyList(),
    val isLoadingViewers: Boolean = false,
    val errorMessage: String? = null,
    val toastMessage: String? = null
)

@HiltViewModel
class StatusViewModel @Inject constructor(
    private val repository: StatusRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        StatusUiState(currentUserId = repository.currentUserId().orEmpty())
    )
    val uiState: StateFlow<StatusUiState> = _uiState.asStateFlow()

    private var realtimeJob: Job? = null

    init {
        loadStatuses()
        observeRealtime()
    }

    private fun observeRealtime() {
        if (realtimeJob?.isActive == true) return
        realtimeJob = viewModelScope.launch {
            repository.observeStatusesChanges().collect {
                loadStatuses(silent = true)
            }
        }
    }

    fun loadStatuses(silent: Boolean = false) {
        viewModelScope.launch {
            if (!silent) {
                _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            }
            runCatching {
                repository.fetchStatusFeed()
            }.onSuccess { feed ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        currentUserId = repository.currentUserId().orEmpty(),
                        currentProfile = feed.currentProfile,
                        myStatuses = feed.myStatuses,
                        recentUpdates = feed.recentUpdates,
                        viewedUpdates = feed.viewedUpdates,
                        visibilityMode = feed.visibilityMode,
                        expiryHours = feed.expiryHours,
                        maxVideoSeconds = feed.maxVideoSeconds,
                        errorMessage = null
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.message ?: "Failed to load statuses"
                    )
                }
            }
        }
    }

    fun createTextStatus(
        content: String,
        backgroundColor: String,
        fontStyle: String = "sans",
        visibilityScope: String = "default",
        onSuccess: () -> Unit = {}
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isPosting = true, errorMessage = null) }
            runCatching {
                repository.createTextStatus(
                    content = content,
                    backgroundColor = backgroundColor,
                    fontStyle = fontStyle,
                    visibilityScope = visibilityScope,
                    expiryHours = _uiState.value.expiryHours
                )
            }.onSuccess {
                _uiState.update { it.copy(isPosting = false, toastMessage = "Status posted") }
                loadStatuses(silent = true)
                onSuccess()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isPosting = false,
                        errorMessage = err.message ?: "Failed to post status"
                    )
                }
            }
        }
    }

    fun createMediaStatus(
        uri: Uri,
        isVideo: Boolean,
        caption: String?,
        visibilityScope: String = "default",
        onSuccess: () -> Unit = {}
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isPosting = true, errorMessage = null) }
            runCatching {
                repository.uploadAndCreateMediaStatus(
                    uri = uri,
                    isVideo = isVideo,
                    caption = caption,
                    visibilityScope = visibilityScope,
                    expiryHours = _uiState.value.expiryHours
                )
            }.onSuccess {
                _uiState.update { it.copy(isPosting = false, toastMessage = "Status posted") }
                loadStatuses(silent = true)
                onSuccess()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isPosting = false,
                        errorMessage = err.message ?: "Failed to upload status"
                    )
                }
            }
        }
    }

    fun openViewer(statuses: List<StatusItem>, initialIndex: Int = 0) {
        if (statuses.isEmpty()) return
        _uiState.update {
            it.copy(
                viewerStatuses = statuses,
                viewerInitialIndex = initialIndex.coerceIn(0, statuses.lastIndex),
                viewers = emptyList()
            )
        }
    }

    fun closeViewer() {
        _uiState.update {
            it.copy(
                viewerStatuses = emptyList(),
                viewerInitialIndex = 0,
                viewers = emptyList()
            )
        }
        loadStatuses(silent = true)
    }

    fun recordView(statusId: String) {
        viewModelScope.launch {
            repository.recordStatusView(statusId)
            loadStatuses(silent = true)
        }
    }

    fun loadViewers(statusId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingViewers = true) }
            runCatching {
                repository.fetchStatusViewers(statusId)
            }.onSuccess { list ->
                _uiState.update { it.copy(viewers = list, isLoadingViewers = false) }
            }.onFailure {
                _uiState.update { it.copy(viewers = emptyList(), isLoadingViewers = false) }
            }
        }
    }

    fun deleteStatus(status: StatusRow) {
        viewModelScope.launch {
            runCatching {
                repository.deleteStatus(status)
            }.onSuccess {
                _uiState.update { state ->
                    val remaining = state.viewerStatuses.filterNot { it.row.id == status.id }
                    state.copy(
                        viewerStatuses = remaining,
                        viewerInitialIndex = 0,
                        toastMessage = "Status deleted"
                    )
                }
                loadStatuses(silent = true)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(errorMessage = err.message ?: "Failed to delete status")
                }
            }
        }
    }

    fun sendReply(
        statusItem: StatusItem,
        replyText: String,
        onConversationOpened: (String) -> Unit
    ) {
        val authorId = statusItem.author?.id ?: statusItem.row.userId
        viewModelScope.launch {
            runCatching {
                repository.sendStatusReply(
                    authorId = authorId,
                    status = statusItem.row,
                    replyText = replyText
                )
            }.onSuccess { conversationId ->
                closeViewer()
                onConversationOpened(conversationId)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(errorMessage = err.message ?: "Failed to send reply")
                }
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, toastMessage = null) }
    }
}
