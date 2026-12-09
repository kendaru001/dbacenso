package org.dbacenso.field.ui.packages

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.dbacenso.field.domain.geo.DetectedSectorMatch
import org.dbacenso.field.domain.geo.SectorAutoDetector
import org.dbacenso.field.domain.model.PackageAvailability
import org.dbacenso.field.domain.model.SurveyPackage
import org.dbacenso.field.domain.model.SurveySession
import org.dbacenso.field.domain.model.SyncState
import org.dbacenso.field.domain.model.TravelMode
import org.dbacenso.field.domain.repository.AuthRepository
import org.dbacenso.field.domain.repository.PackageRepository
import org.dbacenso.field.domain.repository.SurveyRepository
import org.dbacenso.field.domain.repository.SyncSummary

data class PackagesUiState(
    val brigadistaName: String = "",
    val campaignName: String = "",
    val groupName: String = "",
    val availablePackages: List<SurveyPackage> = emptyList(),
    val activeSessions: List<SurveySession> = emptyList(),
    val completedSessions: List<SurveySession> = emptyList(),
    val isRefreshing: Boolean = false,
    val isSyncing: Boolean = false,
    val statusBanner: String? = null,
    val statusIsError: Boolean = false,
    val deviceRevoked: Boolean = false,
    val detectedSector: DetectedSectorMatch? = null,
    val isLocatingSector: Boolean = false,
    val locationHint: String? = null,
)

class PackagesViewModel(
    private val authRepository: AuthRepository,
    private val packageRepository: PackageRepository,
    private val surveyRepository: SurveyRepository,
) : ViewModel() {

    private val localActionState = MutableStateFlow(LocalActionState())
    private val lastFixFlow = MutableStateFlow<GpsFix?>(null)
    private val detectorFlow = MutableStateFlow<SectorAutoDetector?>(null)
    private val detectedSectorFlow = MutableStateFlow<DetectedSectorMatch?>(null)
    private val locatingFlow = MutableStateFlow<Pair<Boolean, String?>>(false to null)

    val uiState: StateFlow<PackagesUiState> = combine(
        packageRepository.observePackages(),
        surveyRepository.observeSessions(),
        localActionState,
        detectedSectorFlow,
        locatingFlow,
    ) { packages, sessions, local, detected, (isLocating, locHint) ->
        val hasPendingSync = sessions.any { it.syncState == SyncState.PENDING_SYNC }
        val resolveSyncedBanner = local.isSyncError && local.fromSync && !hasPendingSync && sessions.isNotEmpty()
        PackagesUiState(
            brigadistaName = authRepository.getBrigadistaName().orEmpty(),
            campaignName = authRepository.getCampaignName().orEmpty(),
            groupName = authRepository.getGroupName().orEmpty(),
            availablePackages = packages.filter { it.availability == PackageAvailability.AVAILABLE },
            activeSessions = sessions.filter { it.syncState == SyncState.IN_PROGRESS },
            completedSessions = sessions.filter { it.syncState != SyncState.IN_PROGRESS },
            isRefreshing = local.isRefreshing,
            isSyncing = local.isSyncing,
            statusBanner = if (resolveSyncedBanner) {
                "Pendientes sincronizados automáticamente en segundo plano."
            } else {
                local.banner
            },
            statusIsError = if (resolveSyncedBanner) false else local.isBannerError,
            deviceRevoked = local.deviceRevoked,
            detectedSector = detected,
            isLocatingSector = isLocating,
            locationHint = locHint,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = PackagesUiState(
            brigadistaName = authRepository.getBrigadistaName().orEmpty(),
            campaignName = authRepository.getCampaignName().orEmpty(),
            groupName = authRepository.getGroupName().orEmpty(),
        ),
    )

    init {
        refreshCatalog()
        observeAutoDetection()
    }

    private fun observeAutoDetection() {
        viewModelScope.launch {
            packageRepository.observePackages()
                .map { pkgs -> pkgs.filter { it.availability == PackageAvailability.AVAILABLE } }
                .collect { available ->
                    val built = withContext(Dispatchers.Default) {
                        SectorAutoDetector(available)
                    }
                    detectorFlow.value = built
                }
        }
        viewModelScope.launch {
            combine(detectorFlow, lastFixFlow) { detector, fix -> detector to fix }
                .collect { (detector, fix) ->
                    if (detector == null || fix == null) return@collect
                    val match = withContext(Dispatchers.Default) {
                        detector.detectBest(fix.lat, fix.lon, fix.acc)
                    }
                    detectedSectorFlow.value = match
                    val hint = if (match == null) {
                        "No se encontró un sector asignado cerca de tu ubicación GPS actual."
                    } else {
                        null
                    }
                    locatingFlow.value = false to hint
                }
        }
    }

    fun updateCurrentLocation(lat: Double, lon: Double, accuracyMeters: Float) {
        lastFixFlow.value = GpsFix(lat, lon, accuracyMeters)
    }

    fun setLocatingState(locating: Boolean, hint: String? = null) {
        locatingFlow.value = locating to hint
    }

    fun refreshCatalog() {
        if (localActionState.value.isRefreshing) return
        viewModelScope.launch {
            localActionState.update {
                it.copy(isRefreshing = true, banner = null, isBannerError = false, isSyncError = false, fromSync = false)
            }
            when (val res = packageRepository.refreshPackages()) {
                is SyncSummary.Success -> {
                    localActionState.update {
                        it.copy(
                            isRefreshing = false,
                            banner = "Catálogo actualizado (${res.accepted} sectores disponibles)",
                            isBannerError = false,
                            isSyncError = false,
                            fromSync = false,
                        )
                    }
                }
                is SyncSummary.Error -> {
                    localActionState.update {
                        it.copy(
                            isRefreshing = false,
                            deviceRevoked = res.deviceRevoked,
                            banner = res.message,
                            isBannerError = true,
                            isSyncError = false,
                            fromSync = false,
                        )
                    }
                }
            }
        }
    }

    fun syncPendingSessions() {
        if (localActionState.value.isSyncing) return
        viewModelScope.launch {
            localActionState.update {
                it.copy(isSyncing = true, banner = null, isBannerError = false, isSyncError = false, fromSync = true)
            }
            when (val res = surveyRepository.syncPendingNow()) {
                is SyncSummary.Success -> {
                    localActionState.update {
                        it.copy(
                            isSyncing = false,
                            banner = "Sincronización: ${res.accepted} enviadas, ${res.duplicate} duplicadas, ${res.rejected} rechazadas",
                            isBannerError = res.rejected > 0,
                            isSyncError = res.rejected > 0,
                            fromSync = true,
                        )
                    }
                }
                is SyncSummary.Error -> {
                    localActionState.update {
                        it.copy(
                            isSyncing = false,
                            deviceRevoked = res.deviceRevoked,
                            banner = res.message,
                            isBannerError = true,
                            isSyncError = true,
                            fromSync = true,
                        )
                    }
                }
            }
        }
    }

    fun startNewSession(
        surveyPackage: SurveyPackage,
        travelMode: TravelMode,
        onStarted: (String) -> Unit,
    ) {
        viewModelScope.launch {
            val session = surveyRepository.startSession(surveyPackage, travelMode, weatherCode = null)
            onStarted(session.sessionId)
        }
    }

    private data class GpsFix(val lat: Double, val lon: Double, val acc: Float)

    private data class LocalActionState(
        val isRefreshing: Boolean = false,
        val isSyncing: Boolean = false,
        val banner: String? = null,
        val isBannerError: Boolean = false,
        val isSyncError: Boolean = false,
        val fromSync: Boolean = false,
        val deviceRevoked: Boolean = false,
    )

    class Factory(
        private val authRepository: AuthRepository,
        private val packageRepository: PackageRepository,
        private val surveyRepository: SurveyRepository,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            PackagesViewModel(authRepository, packageRepository, surveyRepository) as T
    }
}
