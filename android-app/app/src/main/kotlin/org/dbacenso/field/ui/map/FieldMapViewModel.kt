package org.dbacenso.field.ui.map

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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.dbacenso.field.data.map.MbTilesHttpServer
import org.dbacenso.field.data.map.OfflineMapStyleBuilder
import org.dbacenso.field.domain.geo.GeoBounds
import org.dbacenso.field.domain.geo.GeoDistance
import org.dbacenso.field.domain.geo.LatLon
import org.dbacenso.field.domain.geo.RouteValidator
import org.dbacenso.field.domain.geo.SectorAutoDetector
import org.dbacenso.field.domain.model.AnswerValue
import org.dbacenso.field.domain.model.LiveTrackingStatus
import org.dbacenso.field.domain.model.Observation
import org.dbacenso.field.domain.model.PackageAvailability
import org.dbacenso.field.domain.model.SurveyPackage
import org.dbacenso.field.domain.model.SurveySession
import org.dbacenso.field.domain.model.SurveyTemplate
import org.dbacenso.field.domain.model.TrackPoint
import org.dbacenso.field.domain.model.TravelMode
import org.dbacenso.field.domain.repository.PackageRepository
import org.dbacenso.field.domain.repository.SurveyRepository
import org.dbacenso.field.service.LocationTrackingService
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

data class TrackSegment(
    val onRoute: Boolean,
    val points: List<TrackPoint>,
)

data class FieldMapUiState(
    val session: SurveySession? = null,
    val surveyPackage: SurveyPackage? = null,
    val template: SurveyTemplate? = null,
    val styleJson: String = OfflineMapStyleBuilder.blankOfflineStyleJson(),
    val sectorBounds: GeoBounds? = null,
    val sectorCenter: LatLon? = null,
    val trackSegments: List<TrackSegment> = emptyList(),
    val distanceMeters: Double = 0.0,
    val observations: List<Observation> = emptyList(),
    val dogsCount: Int = 0,
    val catsCount: Int = 0,
    val pendingSyncCount: Int = 0,
    val liveStatus: LiveTrackingStatus = LiveTrackingStatus(),
    val autoAdaptEnabled: Boolean = true,
    val nearbyDetectedPackage: SurveyPackage? = null,
    val adaptedToSessionId: String? = null,
    val adaptedToSectorName: String? = null,
)

class FieldMapViewModel(
    private val sessionId: String,
    private val packageRepository: PackageRepository,
    private val surveyRepository: SurveyRepository,
) : ViewModel() {

    private var mbTilesServer: MbTilesHttpServer? = null
    private val metadataFlow = MutableStateFlow(MetadataBundle())
    private val detectorFlow = MutableStateFlow<SectorAutoDetector?>(null)
    private val adaptationStateFlow = MutableStateFlow(AdaptationState())
    private val adaptingGuard = AtomicBoolean(false)

    private var candidatePackageId: String? = null
    private var candidateStreak: Int = 0
    private var lastEvaluatedPointCount: Int = -1

    private val sessionDataFlow = combine(
        surveyRepository.observeSession(sessionId),
        surveyRepository.observeTrackPoints(sessionId),
        surveyRepository.observeObservations(sessionId),
    ) { session, points, observations ->
        Triple(session, points, observations)
    }

    val uiState: StateFlow<FieldMapUiState> = combine(
        sessionDataFlow,
        LocationTrackingService.liveStatus,
        surveyRepository.observePendingSyncCount(),
        metadataFlow,
        adaptationStateFlow,
    ) { (session, points, observations), liveStatus, pendingSyncCount, meta, adapt ->
        var dogs = 0
        var cats = 0
        for (obs in observations) {
            when ((obs.answers["species"] as? AnswerValue.TextVal)?.value?.lowercase()) {
                "dog" -> dogs += obs.animalCount
                "cat" -> cats += obs.animalCount
            }
        }
        val minTrackDistance = meta.surveyPackage?.sector?.gpsMinDistanceMeters ?: 4f
        val filteredPoints = GeoDistance.filterTrackPoints(points, minTrackDistance)
        FieldMapUiState(
            session = session,
            surveyPackage = meta.surveyPackage,
            template = meta.template,
            styleJson = meta.styleJson,
            sectorBounds = meta.bounds,
            sectorCenter = meta.center,
            trackSegments = groupTrackSegments(filteredPoints),
            distanceMeters = GeoDistance.computeTrackDistanceMeters(points, minTrackDistance),
            observations = observations,
            dogsCount = dogs,
            catsCount = cats,
            pendingSyncCount = pendingSyncCount,
            liveStatus = liveStatus,
            autoAdaptEnabled = adapt.autoAdaptEnabled,
            nearbyDetectedPackage = adapt.nearbyDetectedPackage,
            adaptedToSessionId = adapt.adaptedToSessionId,
            adaptedToSectorName = adapt.adaptedToSectorName,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = FieldMapUiState(),
    )

    init {
        loadPackageAndMap()
        observeRouteAutoAdaptation()
    }

    private fun loadPackageAndMap() {
        viewModelScope.launch {
            val session = surveyRepository.getSession(sessionId) ?: return@launch
            val pkg = packageRepository.getPackage(session.packageId) ?: return@launch
            val tpl = packageRepository.getTemplate(pkg.templateId)
            val bundle = pkg.mapBundleId?.let { packageRepository.getMapBundle(it) }

            val localFile = bundle?.localFilePath?.let(::File)?.takeIf { it.exists() }
            if (bundle?.format.equals("mbtiles", ignoreCase = true) && localFile != null) {
                mbTilesServer?.close()
                mbTilesServer = runCatching { MbTilesHttpServer(localFile) }.getOrNull()
            }

            val styleJson = OfflineMapStyleBuilder.buildStyleJson(
                bundleFormat = bundle?.format,
                localFilePath = bundle?.localFilePath,
                mbTilesServer = mbTilesServer,
                minZoom = bundle?.minZoom ?: 10,
                maxZoom = bundle?.maxZoom ?: 18,
            )

            val validator = runCatching {
                RouteValidator(pkg.sector.geoJsonGeometry, pkg.sector.routeBufferMeters)
            }.getOrNull()

            metadataFlow.value = MetadataBundle(
                surveyPackage = pkg,
                template = tpl,
                styleJson = styleJson,
                bounds = validator?.boundsLatLon(),
                center = validator?.centroidLatLon(),
            )
        }
    }

    private fun observeRouteAutoAdaptation() {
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
            LocationTrackingService.liveStatus.collect { status ->
                val currentPkg = metadataFlow.value.surveyPackage ?: return@collect
                val detector = detectorFlow.value ?: return@collect
                if (status.sessionId != sessionId) return@collect
                if (adaptingGuard.get()) return@collect

                if (status.onRoute == true) {
                    candidatePackageId = null
                    candidateStreak = 0
                    lastEvaluatedPointCount = status.pointCount
                    if (adaptationStateFlow.value.nearbyDetectedPackage != null) {
                        adaptationStateFlow.value = adaptationStateFlow.value.copy(nearbyDetectedPackage = null)
                    }
                    return@collect
                }

                val lat = status.lastLat ?: return@collect
                val lon = status.lastLon ?: return@collect
                if (status.onRoute != false) return@collect

                val match = withContext(Dispatchers.Default) {
                    detector.detectStrictContaining(lat, lon, excludePackageId = currentPkg.id)
                }
                val targetPkg = match?.surveyPackage

                if (adaptationStateFlow.value.nearbyDetectedPackage?.id != targetPkg?.id) {
                    adaptationStateFlow.value = adaptationStateFlow.value.copy(nearbyDetectedPackage = targetPkg)
                }

                if (status.pointCount != lastEvaluatedPointCount) {
                    lastEvaluatedPointCount = status.pointCount
                    if (targetPkg != null && targetPkg.id == candidatePackageId) {
                        candidateStreak += 1
                    } else {
                        candidatePackageId = targetPkg?.id
                        candidateStreak = if (targetPkg != null) 1 else 0
                    }

                    if (adaptationStateFlow.value.autoAdaptEnabled && targetPkg != null && candidateStreak >= 2) {
                        adaptRouteToPackage(targetPkg)
                    }
                }
            }
        }
    }

    fun toggleAutoAdapt() {
        val current = adaptationStateFlow.value
        adaptationStateFlow.value = current.copy(autoAdaptEnabled = !current.autoAdaptEnabled)
    }

    fun adaptRouteToPackage(targetPkg: SurveyPackage) {
        if (!adaptingGuard.compareAndSet(false, true)) return
        viewModelScope.launch {
            var switched = false
            try {
                val currentSession = surveyRepository.getSession(sessionId)
                surveyRepository.completeSession(
                    sessionId,
                    "Adaptación automática al entrar a ${targetPkg.sector.name}",
                )
                val newSession = surveyRepository.startSession(
                    surveyPackage = targetPkg,
                    travelMode = currentSession?.travelMode ?: TravelMode.WALKING,
                    weatherCode = null,
                )
                switched = true
                adaptationStateFlow.value = adaptationStateFlow.value.copy(
                    nearbyDetectedPackage = null,
                    adaptedToSessionId = newSession.sessionId,
                    adaptedToSectorName = targetPkg.sector.name,
                )
            } finally {
                if (!switched) {
                    adaptingGuard.set(false)
                }
            }
        }
    }

    fun consumeAdaptationEvent() {
        adaptationStateFlow.value = adaptationStateFlow.value.copy(
            adaptedToSessionId = null,
            adaptedToSectorName = null,
        )
    }

    fun saveObservation(
        lat: Double,
        lon: Double,
        observerLat: Double?,
        observerLon: Double?,
        accuracyMeters: Float?,
        answers: Map<String, AnswerValue>,
        animalCount: Int,
        notes: String?,
        onSaved: (Observation) -> Unit,
    ) {
        viewModelScope.launch {
            val saved = surveyRepository.recordObservation(
                sessionId = sessionId,
                lat = lat,
                lon = lon,
                observerLat = observerLat,
                observerLon = observerLon,
                accuracyMeters = accuracyMeters,
                answers = answers,
                animalCount = animalCount,
                notes = notes,
            )
            onSaved(saved)
        }
    }

    fun updateObservation(
        obsId: String,
        answers: Map<String, AnswerValue>,
        animalCount: Int,
        notes: String?,
        onUpdated: () -> Unit,
    ) {
        viewModelScope.launch {
            surveyRepository.updateObservation(
                obsId = obsId,
                answers = answers,
                animalCount = animalCount,
                notes = notes,
            )
            onUpdated()
        }
    }

    fun softDeleteObservation(obsId: String) {
        viewModelScope.launch {
            surveyRepository.softDeleteObservation(obsId)
        }
    }

    fun restoreObservation(obsId: String) {
        viewModelScope.launch {
            surveyRepository.restoreObservation(obsId)
        }
    }

    fun completeSession(notes: String?, onCompleted: (String) -> Unit) {
        viewModelScope.launch {
            surveyRepository.completeSession(sessionId, notes)
            onCompleted(sessionId)
        }
    }

    override fun onCleared() {
        mbTilesServer?.close()
        mbTilesServer = null
        super.onCleared()
    }

    private fun groupTrackSegments(points: List<TrackPoint>): List<TrackSegment> {
        if (points.isEmpty()) return emptyList()
        val segments = mutableListOf<TrackSegment>()
        var currentList = mutableListOf(points.first())
        var currentOnRoute = points.first().onRoute

        for (i in 1 until points.size) {
            val pt = points[i]
            if (pt.isNewSegment) {
                if (currentList.size >= 2) {
                    segments += TrackSegment(currentOnRoute, currentList)
                }
                currentList = mutableListOf(pt)
                currentOnRoute = pt.onRoute
            } else if (pt.onRoute != currentOnRoute) {
                // Conecta con el último punto previo para que la transición verde <-> rojo sea continua
                currentList += pt
                if (currentList.size >= 2) {
                    segments += TrackSegment(currentOnRoute, currentList)
                }
                currentList = mutableListOf(pt)
                currentOnRoute = pt.onRoute
            } else {
                currentList += pt
            }
        }
        if (currentList.size >= 2) {
            segments += TrackSegment(currentOnRoute, currentList)
        }
        return segments
    }

    private data class MetadataBundle(
        val surveyPackage: SurveyPackage? = null,
        val template: SurveyTemplate? = null,
        val styleJson: String = OfflineMapStyleBuilder.blankOfflineStyleJson(),
        val bounds: GeoBounds? = null,
        val center: LatLon? = null,
    )

    private data class AdaptationState(
        val autoAdaptEnabled: Boolean = true,
        val nearbyDetectedPackage: SurveyPackage? = null,
        val adaptedToSessionId: String? = null,
        val adaptedToSectorName: String? = null,
    )

    class Factory(
        private val sessionId: String,
        private val packageRepository: PackageRepository,
        private val surveyRepository: SurveyRepository,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            FieldMapViewModel(sessionId, packageRepository, surveyRepository) as T
    }
}
