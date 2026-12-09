package org.dbacenso.field.ui.session

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.dbacenso.field.domain.geo.GeoDistance
import org.dbacenso.field.domain.model.AnswerValue
import org.dbacenso.field.domain.model.SurveySession
import org.dbacenso.field.domain.repository.SurveyRepository
import org.dbacenso.field.domain.repository.SyncSummary
import java.time.Duration
import java.time.Instant

data class SessionSummaryUiState(
    val isLoading: Boolean = true,
    val session: SurveySession? = null,
    val durationLabel: String = "0 min",
    val distanceLabel: String = "0 m",
    val dogsCount: Int = 0,
    val catsCount: Int = 0,
    val totalAnimals: Int = 0,
    val isSyncing: Boolean = false,
    val batchCompleted: Int = 0,
    val batchTotal: Int = 0,
    val syncStatusMessage: String? = null,
    val syncIsError: Boolean = false,
)

class SessionSummaryViewModel(
    private val sessionId: String,
    private val surveyRepository: SurveyRepository,
) : ViewModel() {

    private val syncProgressState = MutableStateFlow(SyncProgressSnapshot())
    private val _uiState = MutableStateFlow(SessionSummaryUiState())
    val uiState: StateFlow<SessionSummaryUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                surveyRepository.observeSession(sessionId),
                surveyRepository.observeTrackPoints(sessionId),
                surveyRepository.observeObservations(sessionId),
                syncProgressState,
            ) { session, points, observations, syncProg ->
                var dogs = 0
                var cats = 0
                var total = 0
                for (obs in observations) {
                    total += obs.animalCount
                    when ((obs.answers["species"] as? AnswerValue.TextVal)?.value?.lowercase()) {
                        "dog" -> dogs += obs.animalCount
                        "cat" -> cats += obs.animalCount
                    }
                }
                val distanceMeters = GeoDistance.computeTrackDistanceMeters(points)
                val durationLabel = computeDurationLabel(session?.startedAtIso, session?.endedAtIso)
                val clearedByBackgroundSync = session?.syncState == org.dbacenso.field.domain.model.SyncState.SYNCED && syncProg.isError

                SessionSummaryUiState(
                    isLoading = false,
                    session = session,
                    durationLabel = durationLabel,
                    distanceLabel = GeoDistance.formatDistance(distanceMeters),
                    dogsCount = dogs,
                    catsCount = cats,
                    totalAnimals = total,
                    isSyncing = syncProg.isSyncing,
                    batchCompleted = syncProg.batchCompleted,
                    batchTotal = syncProg.batchTotal,
                    syncStatusMessage = if (clearedByBackgroundSync) {
                        "Recorrido sincronizado correctamente con el servidor."
                    } else {
                        syncProg.message
                    },
                    syncIsError = if (clearedByBackgroundSync) false else syncProg.isError,
                )
            }.collect { updated ->
                _uiState.value = updated
            }
        }
    }

    fun syncNow() {
        if (syncProgressState.value.isSyncing) return
        viewModelScope.launch {
            syncProgressState.update {
                SyncProgressSnapshot(
                    isSyncing = true,
                    batchCompleted = 0,
                    batchTotal = 1,
                    message = "Iniciando sincronización...",
                    isError = false,
                )
            }

            when (
                val summary = surveyRepository.syncPendingNow { done, total ->
                    syncProgressState.update {
                        it.copy(
                            isSyncing = true,
                            batchCompleted = done,
                            batchTotal = total,
                            message = "Sincronizando lote $done de $total...",
                        )
                    }
                }
            ) {
                is SyncSummary.Success -> {
                    syncProgressState.value = SyncProgressSnapshot(
                        isSyncing = false,
                        batchCompleted = 1,
                        batchTotal = 1,
                        message = "Sincronizado: ${summary.accepted} nuevas, ${summary.duplicate} ya enviadas, ${summary.rejected} rechazadas.",
                        isError = summary.rejected > 0,
                    )
                }
                is SyncSummary.Error -> {
                    syncProgressState.value = SyncProgressSnapshot(
                        isSyncing = false,
                        batchCompleted = 0,
                        batchTotal = 0,
                        message = "${summary.code}: ${summary.message}",
                        isError = true,
                    )
                }
            }
        }
    }

    private fun computeDurationLabel(startIso: String?, endIso: String?): String {
        if (startIso.isNullOrBlank() || endIso.isNullOrBlank()) return "0 min"
        return runCatching {
            val mins = Duration.between(Instant.parse(startIso), Instant.parse(endIso))
                .toMinutes()
                .coerceAtLeast(1)
            if (mins >= 60) {
                "${mins / 60} h ${mins % 60} min"
            } else {
                "$mins min"
            }
        }.getOrDefault("0 min")
    }

    private data class SyncProgressSnapshot(
        val isSyncing: Boolean = false,
        val batchCompleted: Int = 0,
        val batchTotal: Int = 0,
        val message: String? = null,
        val isError: Boolean = false,
    )

    class Factory(
        private val sessionId: String,
        private val surveyRepository: SurveyRepository,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            SessionSummaryViewModel(sessionId, surveyRepository) as T
    }
}
