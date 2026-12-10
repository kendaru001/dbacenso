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
import org.dbacenso.field.domain.model.QrActivationPayload
import org.dbacenso.field.domain.model.QrTokenPayloadParser
import org.dbacenso.field.domain.model.ServerUrlValidator
import org.dbacenso.field.domain.repository.AuthRepository
import org.dbacenso.field.domain.repository.AuthResult

sealed interface QrScanOutcome {
    data class AutoSubmitting(val token: String, val apiUrl: String?) : QrScanOutcome
    data class NeedsName(val token: String, val apiUrl: String?) : QrScanOutcome
    data object Invalid : QrScanOutcome
}

data class RegistrationUiState(
    val serverUrl: String = "",
    val invitationToken: String = "",
    val brigadistaName: String = "",
    val isTokenLockedFromDeepLink: Boolean = false,
    val qrDetectedNotice: String? = null,
    val isSubmitting: Boolean = false,
    val errorMessage: String? = null,
    val registeredSuccess: Boolean = false,
)

class RegistrationViewModel(
    private val authRepository: AuthRepository,
    initialDeepLinkPayload: QrActivationPayload?,
) : ViewModel() {

    private val cleanInitialToken = initialDeepLinkPayload?.token
        ?.trim()
        ?.uppercase()
        ?.takeIf { it.length == 6 && it.all { ch -> ch.isLetterOrDigit() } }

    private val initialServerUrl = initialDeepLinkPayload?.apiUrl
        ?.takeIf { ServerUrlValidator.validate(it, BuildConfig.DEBUG) == null }
        ?: authRepository.getBaseUrl()

    private val _uiState = MutableStateFlow(
        RegistrationUiState(
            serverUrl = initialServerUrl,
            invitationToken = cleanInitialToken.orEmpty(),
            brigadistaName = authRepository.getBrigadistaName().orEmpty(),
            isTokenLockedFromDeepLink = cleanInitialToken != null,
            qrDetectedNotice = cleanInitialToken?.let {
                val hostLabel = initialDeepLinkPayload?.apiUrl?.removePrefix("https://")?.removePrefix("http://")
                if (hostLabel != null) {
                    "QR de $hostLabel detectado · Token $it"
                } else {
                    "Token $it detectado desde enlace"
                }
            },
        ),
    )
    val uiState: StateFlow<RegistrationUiState> = _uiState.asStateFlow()

    fun applyDeepLinkPayload(payload: QrActivationPayload?) {
        if (payload == null) return
        val cleaned = payload.token.trim().uppercase()
        if (cleaned.length != 6 || !cleaned.all { it.isLetterOrDigit() }) return
        val nextUrl = payload.apiUrl
            ?.takeIf { ServerUrlValidator.validate(it, BuildConfig.DEBUG) == null }
        _uiState.update { current ->
            val resolvedUrl = nextUrl ?: current.serverUrl
            val notice = if (nextUrl != null) {
                "QR de ${nextUrl.removePrefix("https://").removePrefix("http://")} · Token $cleaned"
            } else {
                "Token $cleaned detectado"
            }
            current.copy(
                invitationToken = cleaned,
                serverUrl = resolvedUrl,
                isTokenLockedFromDeepLink = false,
                qrDetectedNotice = notice,
                errorMessage = null,
            )
        }
        if (_uiState.value.brigadistaName.trim().length >= 2 && !_uiState.value.isSubmitting) {
            submit()
        }
    }

    fun handleScannedQr(rawQr: String): QrScanOutcome {
        val payload = QrTokenPayloadParser.parse(rawQr) ?: return QrScanOutcome.Invalid
        val nextUrl = payload.apiUrl
            ?.takeIf { ServerUrlValidator.validate(it, BuildConfig.DEBUG) == null }
        var autoSubmitting = false
        var resolvedUrl: String? = null
        _uiState.update { current ->
            val targetUrl = nextUrl ?: current.serverUrl
            resolvedUrl = targetUrl
            val hasName = current.brigadistaName.trim().length >= 2
            autoSubmitting = hasName
            val notice = if (nextUrl != null) {
                "QR de Railway listo (${nextUrl.removePrefix("https://")}) · Token ${payload.token}"
            } else {
                "QR válido · Token ${payload.token} listo"
            }
            current.copy(
                invitationToken = payload.token,
                serverUrl = targetUrl,
                isTokenLockedFromDeepLink = false,
                qrDetectedNotice = notice,
                errorMessage = null,
            )
        }
        if (autoSubmitting) {
            submit()
            return QrScanOutcome.AutoSubmitting(payload.token, resolvedUrl)
        }
        return QrScanOutcome.NeedsName(payload.token, resolvedUrl)
    }

    fun onServerUrlChanged(value: String) {
        _uiState.update { it.copy(serverUrl = value, errorMessage = null) }
    }

    fun onTokenChanged(value: String) {
        val filtered = value.uppercase().filter { it.isLetterOrDigit() }.take(6)
        _uiState.update {
            it.copy(
                invitationToken = filtered,
                isTokenLockedFromDeepLink = false,
                errorMessage = null,
            )
        }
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
        private val initialPayload: QrActivationPayload?,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            RegistrationViewModel(authRepository, initialPayload) as T
    }
}
