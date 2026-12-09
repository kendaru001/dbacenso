package org.dbacenso.field.ui.capture

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.dbacenso.field.domain.engine.SurveyFormState
import org.dbacenso.field.domain.engine.SurveyStateMachine
import org.dbacenso.field.domain.geo.GeoDistance
import org.dbacenso.field.domain.repository.PackageRepository
import org.dbacenso.field.domain.repository.SurveyRepository
import kotlin.math.abs
import kotlin.math.roundToInt

data class QuickCaptureUiState(
    val isLoading: Boolean = true,
    val formState: SurveyFormState? = null,
    val animalCount: Int = 1,
    val notes: String = "",
    val manualPinDistanceMeters: Int? = null,
    val isSaving: Boolean = false,
    val savedDone: Boolean = false,
    val errorMessage: String? = null,
)

class QuickCaptureViewModel(
    private val sessionId: String,
    private val templateId: String,
    private val lat: Double,
    private val lon: Double,
    private val observerLat: Double?,
    private val observerLon: Double?,
    private val accuracyMeters: Float?,
    private val packageRepository: PackageRepository,
    private val surveyRepository: SurveyRepository,
    private val stateMachine: SurveyStateMachine,
) : ViewModel() {

    private val computedPinDistanceMeters: Int? = if (
        observerLat != null &&
        observerLon != null &&
        (abs(lat - observerLat) > 1e-6 || abs(lon - observerLon) > 1e-6)
    ) {
        GeoDistance.haversineMeters(observerLat, observerLon, lat, lon).roundToInt()
    } else {
        null
    }

    private val _uiState = MutableStateFlow(
        QuickCaptureUiState(manualPinDistanceMeters = computedPinDistanceMeters),
    )
    val uiState: StateFlow<QuickCaptureUiState> = _uiState.asStateFlow()

    init {
        loadTemplate()
    }

    private fun loadTemplate() {
        viewModelScope.launch {
            val tpl = packageRepository.getTemplate(templateId)
            if (tpl == null) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "Plantilla de encuesta no encontrada localmente.",
                    )
                }
                return@launch
            }
            _uiState.update {
                it.copy(
                    isLoading = false,
                    formState = stateMachine.initialize(tpl),
                )
            }
        }
    }

    fun selectSingleChoice(value: String) {
        val current = _uiState.value.formState ?: return
        _uiState.update { it.copy(formState = stateMachine.selectSingleChoice(current, value)) }
    }

    fun toggleMultiChoice(value: String) {
        val current = _uiState.value.formState ?: return
        _uiState.update { it.copy(formState = stateMachine.toggleMultiChoice(current, value)) }
    }

    fun setCounterValue(value: Int) {
        val current = _uiState.value.formState ?: return
        _uiState.update { it.copy(formState = stateMachine.setCounterValue(current, value)) }
    }

    fun setTextValue(value: String) {
        val current = _uiState.value.formState ?: return
        _uiState.update { it.copy(formState = stateMachine.setTextValue(current, value)) }
    }

    fun advanceNext() {
        val current = _uiState.value.formState ?: return
        _uiState.update { it.copy(formState = stateMachine.advanceNext(current)) }
    }

    fun jumpToQuestion(questionId: String) {
        val current = _uiState.value.formState ?: return
        _uiState.update { it.copy(formState = stateMachine.jumpToQuestion(current, questionId)) }
    }

    fun onAnimalCountChanged(delta: Int) {
        _uiState.update { it.copy(animalCount = (it.animalCount + delta).coerceIn(1, 500)) }
    }

    fun onNotesChanged(value: String) {
        _uiState.update { it.copy(notes = value) }
    }

    fun saveObservation() {
        val current = _uiState.value
        val form = current.formState ?: return
        if (!form.canSave()) {
            _uiState.update { it.copy(errorMessage = "Faltan respuestas obligatorias.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true, errorMessage = null) }
            surveyRepository.recordObservation(
                sessionId = sessionId,
                lat = lat,
                lon = lon,
                observerLat = observerLat,
                observerLon = observerLon,
                accuracyMeters = accuracyMeters,
                answers = form.answers,
                animalCount = current.animalCount,
                notes = current.notes,
            )
            _uiState.update { it.copy(isSaving = false, savedDone = true) }
        }
    }

    class Factory(
        private val sessionId: String,
        private val templateId: String,
        private val lat: Double,
        private val lon: Double,
        private val observerLat: Double?,
        private val observerLon: Double?,
        private val accuracyMeters: Float?,
        private val packageRepository: PackageRepository,
        private val surveyRepository: SurveyRepository,
        private val stateMachine: SurveyStateMachine,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = QuickCaptureViewModel(
            sessionId = sessionId,
            templateId = templateId,
            lat = lat,
            lon = lon,
            observerLat = observerLat,
            observerLon = observerLon,
            accuracyMeters = accuracyMeters,
            packageRepository = packageRepository,
            surveyRepository = surveyRepository,
            stateMachine = stateMachine,
        ) as T
    }
}
