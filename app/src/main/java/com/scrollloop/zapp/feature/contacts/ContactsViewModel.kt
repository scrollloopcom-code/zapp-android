package com.scrollloop.zapp.feature.contacts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.scrollloop.zapp.core.model.Profile
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ContactsUiState(
    val contacts: List<ContactListItem> = emptyList(),
    val filteredContacts: List<ContactListItem> = emptyList(),
    val exactMatchProfile: Profile? = null,
    val searchQuery: String = "",
    val isLoading: Boolean = true,
    val isSearchingExact: Boolean = false,
    val isCreating: Boolean = false,
    val errorMessage: String? = null
)

@HiltViewModel
class ContactsViewModel @Inject constructor(
    private val contactsRepository: ContactsRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(ContactsUiState())
    val uiState: StateFlow<ContactsUiState> = _uiState.asStateFlow()

    private var exactLookupJob: Job? = null

    init {
        loadContacts()
    }

    fun loadContacts() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val items = contactsRepository.loadKnownContacts()
                _uiState.update { state ->
                    state.copy(
                        contacts = items,
                        filteredContacts = filterItems(items, state.searchQuery),
                        isLoading = false
                    )
                }
            } catch (e: Throwable) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = e.message ?: "Could not load contacts."
                    )
                }
            }
        }
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { state ->
            state.copy(
                searchQuery = query,
                filteredContacts = filterItems(state.contacts, query),
                exactMatchProfile = null,
                errorMessage = null
            )
        }

        exactLookupJob?.cancel()
        val clean = query.trim().removePrefix("@").lowercase()
        if (clean.length >= 3) {
            exactLookupJob = viewModelScope.launch {
                delay(300)
                _uiState.update { it.copy(isSearchingExact = true) }
                val match = runCatching {
                    contactsRepository.lookupByExactUsername(clean)
                }.getOrNull()
                _uiState.update { state ->
                    val alreadyInContacts = match != null &&
                        state.contacts.any { it.profile.id == match.id }
                    state.copy(
                        isSearchingExact = false,
                        exactMatchProfile = if (alreadyInContacts) null else match
                    )
                }
            }
        } else {
            _uiState.update { it.copy(isSearchingExact = false, exactMatchProfile = null) }
        }
    }

    fun openDirectChat(targetUserId: String, onSuccess: (String) -> Unit) {
        if (_uiState.value.isCreating) return
        viewModelScope.launch {
            _uiState.update { it.copy(isCreating = true, errorMessage = null) }
            try {
                val conversationId = contactsRepository.getOrCreateDirectConversation(targetUserId)
                _uiState.update { it.copy(isCreating = false) }
                onSuccess(conversationId)
            } catch (e: Throwable) {
                _uiState.update {
                    it.copy(
                        isCreating = false,
                        errorMessage = e.message ?: "Could not start conversation."
                    )
                }
            }
        }
    }

    fun createGroup(name: String, memberIds: List<String>, onSuccess: (String) -> Unit) {
        if (_uiState.value.isCreating) return
        viewModelScope.launch {
            _uiState.update { it.copy(isCreating = true, errorMessage = null) }
            try {
                val conversationId = contactsRepository.createGroupConversation(name, memberIds)
                _uiState.update { it.copy(isCreating = false) }
                onSuccess(conversationId)
            } catch (e: Throwable) {
                _uiState.update {
                    it.copy(
                        isCreating = false,
                        errorMessage = e.message ?: "Could not create group."
                    )
                }
            }
        }
    }

    fun createChannel(name: String, description: String, onSuccess: (String) -> Unit) {
        if (_uiState.value.isCreating) return
        viewModelScope.launch {
            _uiState.update { it.copy(isCreating = true, errorMessage = null) }
            try {
                val conversationId = contactsRepository.createChannelConversation(name, description)
                _uiState.update { it.copy(isCreating = false) }
                onSuccess(conversationId)
            } catch (e: Throwable) {
                _uiState.update {
                    it.copy(
                        isCreating = false,
                        errorMessage = e.message ?: "Could not create channel."
                    )
                }
            }
        }
    }

    private fun filterItems(items: List<ContactListItem>, query: String): List<ContactListItem> {
        val clean = query.trim().removePrefix("@").lowercase()
        if (clean.isEmpty()) return items
        return items.filter { item ->
            item.displayTitle.lowercase().contains(clean) ||
                item.profile.username.lowercase().contains(clean) ||
                item.profile.displayName.lowercase().contains(clean)
        }
    }
}
