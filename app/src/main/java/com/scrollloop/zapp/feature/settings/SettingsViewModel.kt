package com.scrollloop.zapp.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.scrollloop.zapp.core.model.Profile
import com.scrollloop.zapp.feature.push.PushTokenManager
import com.scrollloop.zapp.feature.update.DownloadState
import com.scrollloop.zapp.feature.update.UpdateManager
import com.scrollloop.zapp.feature.update.UpdateStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import javax.inject.Inject

@Serializable
private data class ProfileSettingsUpdate(
    @SerialName("display_name") val displayName: String,
    val about: String,
    @SerialName("whatsapp_number") val whatsappNumber: String?
)

data class SettingsUiState(
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    val userId: String? = null,
    val username: String = "",
    val displayName: String = "",
    val about: String = "",
    val whatsappNumber: String = "",
    val avatarUrl: String? = null,
    val isVerified: Boolean = false,
    val themeMode: String = PreferencesManager.THEME_SYSTEM,
    val biometricLockEnabled: Boolean = false,
    val isCheckingUpdate: Boolean = false,
    val updateStatus: UpdateStatus? = null,
    val downloadState: DownloadState = DownloadState.Idle,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val signedOut: Boolean = false
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val supabase: SupabaseClient,
    private val preferencesManager: PreferencesManager,
    private val updateManager: UpdateManager,
    private val pushTokenManager: PushTokenManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        observePreferences()
        loadProfile()
    }

    private fun observePreferences() {
        viewModelScope.launch {
            preferencesManager.themeMode.collect { mode ->
                _uiState.update { it.copy(themeMode = mode) }
            }
        }
        viewModelScope.launch {
            preferencesManager.biometricLockEnabled.collect { enabled ->
                _uiState.update { it.copy(biometricLockEnabled = enabled) }
            }
        }
    }

    fun loadProfile() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            val userId = supabase.auth.currentUserOrNull()?.id
            if (userId == null) {
                _uiState.update {
                    it.copy(isLoading = false, errorMessage = "Not signed in")
                }
                return@launch
            }

            runCatching {
                withContext(Dispatchers.IO) {
                    supabase.from("profiles")
                        .select {
                            filter {
                                eq("id", userId)
                            }
                        }
                        .decodeSingleOrNull<Profile>()
                }
            }.onSuccess { profile ->
                _uiState.update { state ->
                    if (profile != null) {
                        state.copy(
                            isLoading = false,
                            userId = profile.id,
                            username = profile.username,
                            displayName = profile.displayName,
                            about = profile.about,
                            whatsappNumber = profile.whatsappNumber.orEmpty(),
                            avatarUrl = profile.avatarUrl,
                            isVerified = profile.isVerified
                        )
                    } else {
                        state.copy(isLoading = false, userId = userId)
                    }
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        userId = userId,
                        errorMessage = err.message ?: "Failed to load profile"
                    )
                }
            }
        }
    }

    fun onDisplayNameChange(value: String) {
        _uiState.update { it.copy(displayName = value) }
    }

    fun onAboutChange(value: String) {
        _uiState.update { it.copy(about = value) }
    }

    fun onWhatsappNumberChange(value: String) {
        _uiState.update { it.copy(whatsappNumber = value) }
    }

    fun saveProfile() {
        val state = _uiState.value
        val userId = state.userId ?: supabase.auth.currentUserOrNull()?.id ?: return
        val cleanName = state.displayName.trim()
        if (cleanName.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Display name cannot be empty") }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true, errorMessage = null, statusMessage = null) }
            val cleanPhone = state.whatsappNumber.trim().ifBlank { null }
            runCatching {
                withContext(Dispatchers.IO) {
                    supabase.from("profiles").update(
                        ProfileSettingsUpdate(
                            displayName = cleanName,
                            about = state.about.trim(),
                            whatsappNumber = cleanPhone
                        )
                    ) {
                        filter {
                            eq("id", userId)
                        }
                    }
                }
            }.onSuccess {
                _uiState.update {
                    it.copy(
                        isSaving = false,
                        displayName = cleanName,
                        statusMessage = "Profile updated"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isSaving = false,
                        errorMessage = err.message ?: "Failed to save profile"
                    )
                }
            }
        }
    }

    fun setThemeMode(mode: String) {
        viewModelScope.launch {
            preferencesManager.setThemeMode(mode)
        }
    }

    fun setBiometricLockEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferencesManager.setBiometricLockEnabled(enabled)
        }
    }

    fun checkForUpdates() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isCheckingUpdate = true,
                    errorMessage = null,
                    statusMessage = null,
                    downloadState = DownloadState.Idle
                )
            }
            updateManager.checkForUpdate()
                .onSuccess { status ->
                    when (status) {
                        is UpdateStatus.UpToDate -> {
                            _uiState.update {
                                it.copy(
                                    isCheckingUpdate = false,
                                    updateStatus = null,
                                    statusMessage = "You're on the latest version (build ${status.currentVersionCode})"
                                )
                            }
                        }

                        is UpdateStatus.OptionalUpdate,
                        is UpdateStatus.ForceUpdate -> {
                            _uiState.update {
                                it.copy(
                                    isCheckingUpdate = false,
                                    updateStatus = status
                                )
                            }
                        }
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isCheckingUpdate = false,
                            errorMessage = err.message ?: "Unable to check for updates"
                        )
                    }
                }
        }
    }

    fun startUpdateDownload(downloadUrl: String) {
        viewModelScope.launch {
            updateManager.downloadApk(downloadUrl).collect { state ->
                _uiState.update { it.copy(downloadState = state) }
            }
        }
    }

    fun installDownloadedApk(apkFile: java.io.File) {
        updateManager.installApkOrRequestPermission(apkFile)
    }

    fun openInstallPermissionSettings() {
        updateManager.openUnknownAppSourcesSettings()
    }

    fun canRequestPackageInstalls(): Boolean = updateManager.canRequestPackageInstalls()

    fun dismissUpdateDialog() {
        val current = _uiState.value.updateStatus
        if (current is UpdateStatus.ForceUpdate) return
        _uiState.update { it.copy(updateStatus = null, downloadState = DownloadState.Idle) }
    }

    fun signOut() {
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true, errorMessage = null) }
            runCatching {
                pushTokenManager.clearTokenFromProfile()
                supabase.auth.signOut()
            }.onSuccess {
                _uiState.update { it.copy(isSaving = false, signedOut = true) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isSaving = false,
                        errorMessage = err.message ?: "Sign out failed"
                    )
                }
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }
}
