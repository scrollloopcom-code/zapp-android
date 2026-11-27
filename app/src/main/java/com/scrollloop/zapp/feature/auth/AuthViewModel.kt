package com.scrollloop.zapp.feature.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class AuthUiState(
    val gateState: AuthGateState = AuthGateState.Loading,
    val isRegisterMode: Boolean = false,
    val identifier: String = "",
    val email: String = "",
    val username: String = "",
    val displayName: String = "",
    val whatsappNumber: String = "",
    val password: String = "",
    val showPassword: Boolean = false,
    val isSubmitting: Boolean = false,
    val isCheckingGate: Boolean = false,
    val errorMessage: String? = null,
    val appealReason: String = "",
    val isSubmittingAppeal: Boolean = false,
    val appealSuccessMessage: String? = null,
    val appealErrorMessage: String? = null
) {
    val isAuthenticated: Boolean
        get() = gateState is AuthGateState.Authenticated
}

@HiltViewModel
class AuthViewModel @Inject constructor(
    private val authRepository: AuthRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(AuthUiState())
    val uiState: StateFlow<AuthUiState> = _uiState.asStateFlow()

    init {
        checkSessionAndGate()
    }

    fun checkSessionAndGate() {
        viewModelScope.launch {
            _uiState.update { it.copy(isCheckingGate = true, errorMessage = null) }
            val result = runCatching {
                authRepository.checkSystemAndBanStatus()
            }.getOrElse {
                AuthGateState.Unauthenticated(registrationEnabled = true)
            }
            _uiState.update {
                it.copy(
                    gateState = result,
                    isCheckingGate = false
                )
            }
        }
    }

    fun setRegisterMode(register: Boolean) {
        _uiState.update {
            it.copy(
                isRegisterMode = register,
                errorMessage = null
            )
        }
    }

    fun onIdentifierChange(value: String) {
        _uiState.update { it.copy(identifier = value, errorMessage = null) }
    }

    fun onEmailChange(value: String) {
        _uiState.update { it.copy(email = value, errorMessage = null) }
    }

    fun onUsernameChange(value: String) {
        val cleaned = value.lowercase().replace(Regex("[^a-z0-9_]"), "").take(30)
        _uiState.update { it.copy(username = cleaned, errorMessage = null) }
    }

    fun onDisplayNameChange(value: String) {
        _uiState.update { it.copy(displayName = value, errorMessage = null) }
    }

    fun onWhatsappNumberChange(value: String) {
        _uiState.update { it.copy(whatsappNumber = value, errorMessage = null) }
    }

    fun onPasswordChange(value: String) {
        _uiState.update { it.copy(password = value, errorMessage = null) }
    }

    fun togglePasswordVisibility() {
        _uiState.update { it.copy(showPassword = !it.showPassword) }
    }

    fun onAppealReasonChange(value: String) {
        _uiState.update {
            it.copy(
                appealReason = value,
                appealErrorMessage = null,
                appealSuccessMessage = null
            )
        }
    }

    fun submitLogin() {
        val state = _uiState.value
        if (state.isSubmitting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSubmitting = true, errorMessage = null) }
            try {
                authRepository.signIn(
                    identifier = state.identifier,
                    password = state.password
                )
                val gate = authRepository.checkSystemAndBanStatus()
                _uiState.update {
                    it.copy(
                        isSubmitting = false,
                        gateState = gate
                    )
                }
            } catch (e: Throwable) {
                _uiState.update {
                    it.copy(
                        isSubmitting = false,
                        errorMessage = friendlyAuthError(e)
                    )
                }
            }
        }
    }

    fun submitRegister() {
        val state = _uiState.value
        if (state.isSubmitting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSubmitting = true, errorMessage = null) }
            try {
                authRepository.signUp(
                    email = state.email,
                    password = state.password,
                    username = state.username,
                    displayName = state.displayName,
                    whatsappNumber = state.whatsappNumber
                )
                val gate = authRepository.checkSystemAndBanStatus()
                _uiState.update {
                    it.copy(
                        isSubmitting = false,
                        gateState = gate
                    )
                }
            } catch (e: Throwable) {
                _uiState.update {
                    it.copy(
                        isSubmitting = false,
                        errorMessage = friendlyAuthError(e)
                    )
                }
            }
        }
    }

    fun submitAppeal() {
        val state = _uiState.value
        if (state.isSubmittingAppeal) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSubmittingAppeal = true,
                    appealErrorMessage = null,
                    appealSuccessMessage = null
                )
            }
            try {
                authRepository.submitBanAppeal(state.appealReason)
                _uiState.update {
                    it.copy(
                        isSubmittingAppeal = false,
                        appealReason = "",
                        appealSuccessMessage = "Your appeal has been submitted for review."
                    )
                }
            } catch (e: Throwable) {
                _uiState.update {
                    it.copy(
                        isSubmittingAppeal = false,
                        appealErrorMessage = friendlyAuthError(e)
                    )
                }
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            authRepository.signOut()
            _uiState.update {
                AuthUiState(gateState = AuthGateState.Unauthenticated())
            }
        }
    }

    private fun friendlyAuthError(error: Throwable): String {
        val raw = error.message.orEmpty()
        return when {
            raw.contains("Invalid login credentials", ignoreCase = true) ->
                "Incorrect username, email, or password."
            raw.contains("User already registered", ignoreCase = true) ->
                "An account with those details already exists."
            raw.contains("Unable to resolve host", ignoreCase = true) ||
                raw.contains("Failed to connect", ignoreCase = true) ->
                "No internet connection. Please check your network and try again."
            raw.isNotBlank() -> raw
            else -> "Something went wrong. Please try again."
        }
    }
}
