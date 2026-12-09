package org.dbacenso.field.ui.registration

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.dbacenso.field.BuildConfig
import org.dbacenso.field.domain.model.ServerUrlValidator
import org.dbacenso.field.domain.repository.AuthRepository
import org.dbacenso.field.domain.repository.AuthResult

data class RegistrationUiState(
    val serverUrl: String = "",
    val invitationToken: String = "",
    val brigadistaName: String = "",
    val isTokenLockedFromDeepLink: Boolean = false,
    val isSubmitting: Boolean = false,
    val errorMessage: String? = null,
    val registeredSuccess: Boolean = false,
)

class RegistrationViewModel(
    private val authRepository: AuthRepository,
    initialDeepLinkToken: String?,
) : ViewModel() {

    private val cleanDeepLinkToken = initialDeepLinkToken
        ?.trim()
        ?.uppercase()
        ?.takeIf { it.length == 6 && it.all { ch -> ch.isLetterOrDigit() } }

    private val _uiState = MutableStateFlow(
        RegistrationUiState(
            serverUrl = authRepository.getBaseUrl(),
            invitationToken = cleanDeepLinkToken.orEmpty(),
            isTokenLockedFromDeepLink = cleanDeepLinkToken != null,
        ),
    )
    val uiState: StateFlow<RegistrationUiState> = _uiState.asStateFlow()

    fun applyDeepLinkToken(token: String?) {
        val cleaned = token?.trim()?.uppercase()?.takeIf { it.length == 6 && it.all { ch -> ch.isLetterOrDigit() } }
        if (cleaned != null) {
            _uiState.update {
                it.copy(
                    invitationToken = cleaned,
                    isTokenLockedFromDeepLink = true,
                    errorMessage = null,
                )
            }
        }
    }

    fun onServerUrlChanged(value: String) {
        _uiState.update { it.copy(serverUrl = value, errorMessage = null) }
    }

    fun onTokenChanged(value: String) {
        val filtered = value.uppercase().filter { it.isLetterOrDigit() }.take(6)
        _uiState.update { it.copy(invitationToken = filtered, errorMessage = null) }
    }

    fun onBrigadistaNameChanged(value: String) {
        _uiState.update { it.copy(brigadistaName = value, errorMessage = null) }
    }

    fun submit() {
        val current = _uiState.value
        val urlError = ServerUrlValidator.validate(current.serverUrl, BuildConfig.DEBUG)
        if (urlError != null) {
            _uiState.update { it.copy(errorMessage = urlError) }
            return
        }
        if (current.invitationToken.length != 6) {
            _uiState.update { it.copy(errorMessage = "El token debe tener exactamente 6 caracteres") }
            return
        }
        if (current.brigadistaName.trim().length < 2) {
            _uiState.update { it.copy(errorMessage = "Ingresa tu nombre completo") }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isSubmitting = true, errorMessage = null) }
            when (val res = authRepository.registerDevice(current.serverUrl, current.invitationToken, current.brigadistaName)) {
                is AuthResult.Success -> {
                    _uiState.update { it.copy(isSubmitting = false, registeredSuccess = true) }
                }
                is AuthResult.Error -> {
                    _uiState.update { it.copy(isSubmitting = false, errorMessage = "${res.code}: ${res.message}") }
                }
            }
        }
    }

    class Factory(
        private val authRepository: AuthRepository,
        private val initialToken: String?,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            RegistrationViewModel(authRepository, initialToken) as T
    }
}
