package org.dbacenso.field.data.repository

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.dbacenso.field.BuildConfig
import org.dbacenso.field.data.local.dao.ObservationDao
import org.dbacenso.field.data.local.dao.PackageDao
import org.dbacenso.field.data.local.dao.SessionDao
import org.dbacenso.field.data.local.dao.TrackPointDao
import org.dbacenso.field.data.local.db.LocalJson
import org.dbacenso.field.data.local.entity.MapBundleEntity
import org.dbacenso.field.data.local.entity.ObservationEntity
import org.dbacenso.field.data.local.entity.SurveyPackageEntity
import org.dbacenso.field.data.local.entity.SurveySessionEntity
import org.dbacenso.field.data.local.entity.SurveyTemplateEntity
import org.dbacenso.field.data.local.entity.TrackPointEntity
import org.dbacenso.field.data.prefs.DeviceCredentialsStore
import org.dbacenso.field.data.remote.api.ApiHttpException
import org.dbacenso.field.data.remote.api.DbaCensoApiClient
import org.dbacenso.field.data.remote.dto.BulkSurveySyncRequestDto
import org.dbacenso.field.data.remote.dto.DeviceRegisterRequestDto
import org.dbacenso.field.data.remote.dto.ObservationSyncDto
import org.dbacenso.field.data.remote.dto.SurveySessionSyncDto
import org.dbacenso.field.data.remote.dto.TrackPointSyncDto
import org.dbacenso.field.data.sync.SyncScheduler
import org.dbacenso.field.domain.model.AnswerValue
import org.dbacenso.field.domain.model.MapBundleInfo
import org.dbacenso.field.domain.model.Observation
import org.dbacenso.field.domain.model.PackageAvailability
import org.dbacenso.field.domain.model.QuestionOption
import org.dbacenso.field.domain.model.QuestionType
import org.dbacenso.field.domain.model.SectorConfig
import org.dbacenso.field.domain.model.SurveyPackage
import org.dbacenso.field.domain.model.SurveyQuestion
import org.dbacenso.field.domain.model.SurveySession
import org.dbacenso.field.domain.model.SurveyTemplate
import org.dbacenso.field.domain.model.SyncState
import org.dbacenso.field.domain.model.TrackPoint
import org.dbacenso.field.domain.model.TravelMode
import org.dbacenso.field.domain.model.ZoneType
import org.dbacenso.field.domain.repository.AuthRepository
import org.dbacenso.field.domain.repository.AuthResult
import org.dbacenso.field.domain.repository.PackageRepository
import org.dbacenso.field.domain.repository.SurveyRepository
import org.dbacenso.field.domain.repository.SyncSummary
import java.io.File
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.util.UUID

private fun friendlyNetworkErrorMessage(error: Exception, baseUrl: String): String {
    val cleanUrl = baseUrl.ifBlank { "servidor" }
    val isLocalLoopback = cleanUrl.contains("127.0.0.1") || cleanUrl.contains("localhost")
    return when {
        error is ConnectException && isLocalLoopback ->
            "Sin enlace USB con el servidor local ($cleanUrl). Tus datos están guardados en el teléfono; reconecta el cable o reactiva el puente ADB y se enviarán solos."
        error is ConnectException || error is UnknownHostException ->
            "Sin conexión con el servidor ($cleanUrl). Tus capturas siguen seguras offline y se enviarán automáticamente al recuperar señal."
        error is SocketTimeoutException ->
            "El servidor tardó demasiado en responder ($cleanUrl). Tus datos siguen guardados offline para reintentar."
        else -> error.message?.takeIf { it.isNotBlank() } ?: "Error temporal de red. Tus datos siguen guardados en el teléfono."
    }
}

class OfflineAuthRepository(
    private val credentialsStore: DeviceCredentialsStore,
    private val apiClient: DbaCensoApiClient,
) : AuthRepository {
    override fun isRegistered(): Boolean = credentialsStore.isRegistered()
    override fun getBaseUrl(): String = credentialsStore.getBaseUrl()
    override fun setBaseUrl(url: String) = credentialsStore.setBaseUrl(url)
    override fun getBrigadistaName(): String? = credentialsStore.getBrigadistaName()
    override fun getCampaignName(): String? = credentialsStore.getCampaignName()
    override fun getGroupName(): String? = credentialsStore.getGroupName()

    override suspend fun registerDevice(
        baseUrl: String,
        invitationToken: String,
        brigadistaName: String,
    ): AuthResult {
        val cleanUrl = baseUrl.trim().trimEnd('/')
        val cleanToken = invitationToken.trim().uppercase()
        val cleanName = brigadistaName.trim()
        return try {
            val req = DeviceRegisterRequestDto(
                invitationToken = cleanToken,
                brigadistaName = cleanName,
                deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                osName = "Android",
                osVersion = Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT.toString(),
                appVersion = BuildConfig.VERSION_NAME,
            )
            val resp = apiClient.registerDevice(cleanUrl, req)
            credentialsStore.setBaseUrl(cleanUrl)
            credentialsStore.saveCredentials(
                deviceId = resp.deviceId,
                deviceToken = resp.deviceToken,
                brigadistaName = resp.brigadistaName,
                campaignName = resp.campaign.name,
                groupName = resp.groupName,
            )
            AuthResult.Success
        } catch (e: ApiHttpException) {
            AuthResult.Error(e.code, e.message)
        } catch (e: Exception) {
            AuthResult.Error("NETWORK_ERROR", friendlyNetworkErrorMessage(e, cleanUrl))
        }
    }

    override suspend fun clearSession() {
        credentialsStore.clearCredentials()
    }
}

class OfflinePackageRepository(
    private val appContext: Context,
    private val packageDao: PackageDao,
    private val apiClient: DbaCensoApiClient,
    private val credentialsStore: DeviceCredentialsStore,
) : PackageRepository {

    override fun observePackages(): Flow<List<SurveyPackage>> =
        packageDao.observeAllPackages().map { list -> list.map { it.toDomain() } }

    override suspend fun getPackage(packageId: String): SurveyPackage? =
        packageDao.getPackageById(packageId)?.toDomain()

    override suspend fun getTemplate(templateId: String): SurveyTemplate? =
        packageDao.getTemplateById(templateId)?.toDomain()

    override suspend fun getMapBundle(bundleId: String): MapBundleInfo? =
        packageDao.getMapBundleById(bundleId)?.toDomain()

    override suspend fun refreshPackages(): SyncSummary {
        return try {
            val knownIds = packageDao.getAllPackageIds()
            // Evita HTTP 414 URI Too Long en proxies/CDNs cuando hay cientos de sectores
            val queryKnownIds = if (knownIds.size <= 80) knownIds else emptyList()
            val resp = apiClient.downloadPackages(queryKnownIds)

            val templates = resp.templates.map { tpl ->
                val domainQuestions = tpl.questions.map { q ->
                    SurveyQuestion(
                        id = q.id,
                        order = q.order,
                        title = q.title,
                        type = QuestionType.fromApi(q.type),
                        autoAdvance = q.autoAdvance,
                        visibleIf = q.visibleIf,
                        requiredIf = q.requiredIf,
                        minValue = q.minValue,
                        maxValue = q.maxValue,
                        options = q.options.map { opt ->
                            QuestionOption(
                                value = opt.value,
                                label = opt.label,
                                iconKey = opt.iconKey,
                                colorHex = opt.colorHex,
                                visibleIf = opt.visibleIf,
                            )
                        },
                    )
                }
                SurveyTemplateEntity(
                    id = tpl.id,
                    slug = tpl.slug,
                    version = tpl.version,
                    title = tpl.title,
                    schemaSha256 = tpl.schemaSha256,
                    questionsJson = LocalJson.encodeQuestions(domainQuestions),
                )
            }

            val mapDir = File(appContext.filesDir, "offline_maps")
            val baseUrl = credentialsStore.getBaseUrl().trimEnd('/')
            val bundles = resp.mapBundles.map { mb ->
                val existing = packageDao.getMapBundleById(mb.id)
                val targetFile = File(mapDir, "${mb.id}_v${mb.version}.${mb.format}")
                val resolvedUrl = if (mb.fileUrl.startsWith("/")) "$baseUrl${mb.fileUrl}" else mb.fileUrl
                val downloadedPath = runCatching {
                    apiClient.downloadMapBundleIfNeeded(resolvedUrl, mb.sha256, targetFile).absolutePath
                }.getOrElse { existing?.localFilePath }

                MapBundleEntity(
                    id = mb.id,
                    name = mb.name,
                    format = mb.format,
                    fileUrl = mb.fileUrl,
                    fileSizeBytes = mb.fileSizeBytes,
                    sha256 = mb.sha256,
                    minZoom = mb.minZoom,
                    maxZoom = mb.maxZoom,
                    version = mb.version,
                    boundsGeoJson = mb.bounds.toString(),
                    localFilePath = downloadedPath,
                )
            }

            val packages = resp.packages.map { pkg ->
                SurveyPackageEntity(
                    id = pkg.id,
                    name = pkg.name,
                    packageVersion = pkg.packageVersion,
                    canRepeat = pkg.canRepeat,
                    availableFromIso = pkg.availableFrom,
                    availableUntilIso = pkg.availableUntil,
                    templateId = pkg.templateId,
                    mapBundleId = pkg.mapBundleId,
                    sectorId = pkg.sector.id,
                    sectorCode = pkg.sector.code,
                    sectorName = pkg.sector.name,
                    zoneType = pkg.sector.zoneType,
                    locality = pkg.sector.locality,
                    sectorGeoJson = pkg.sector.geom.toString(),
                    routeBufferMeters = pkg.sector.routeBufferM,
                    gpsMinIntervalSec = pkg.sector.gpsMinIntervalS,
                    gpsMinDistanceMeters = pkg.sector.gpsMinDistanceM,
                    requireManualPin = pkg.sector.requireManualPin,
                    maxSightingDistanceMeters = pkg.sector.maxSightingDistanceM,
                    availability = PackageAvailability.AVAILABLE.name,
                )
            }

            val activeReturnedIds = packages.map { it.id }.toSet()
            val locallyMissingIds = knownIds.filter { it !in activeReturnedIds }
            val allRevokedIds = (resp.revokedPackageIds + locallyMissingIds).distinct()

            packageDao.reconcileCatalog(
                templates = templates,
                bundles = bundles,
                packages = packages,
                revokedPackageIds = allRevokedIds,
            )
            SyncSummary.Success(accepted = packages.size, duplicate = 0, rejected = 0)
        } catch (e: ApiHttpException) {
            if (e.statusCode == 410) {
                credentialsStore.clearCredentials()
                SyncSummary.Error(e.code, e.message, deviceRevoked = true)
            } else if (e.statusCode == 401) {
                SyncSummary.Error(
                    e.code,
                    "Token no reconocido por el servidor (${credentialsStore.getBaseUrl()}). Toca el ícono QR arriba para activar uno nuevo sin perder tus registros.",
                )
            } else {
                SyncSummary.Error(e.code, e.message)
            }
        } catch (e: Exception) {
            SyncSummary.Error("NETWORK_ERROR", friendlyNetworkErrorMessage(e, credentialsStore.getBaseUrl()))
        }
    }
}

class OfflineSurveyRepository(
    private val sessionDao: SessionDao,
    private val observationDao: ObservationDao,
    private val trackPointDao: TrackPointDao,
    private val apiClient: DbaCensoApiClient,
    private val credentialsStore: DeviceCredentialsStore,
    private val syncScheduler: SyncScheduler,
) : SurveyRepository {
    private val syncMutex = Mutex()

    override fun observeSessions(): Flow<List<SurveySession>> =
        sessionDao.observeAllSessions().map { list -> list.map { it.toDomain() } }

    override fun observeSession(sessionId: String): Flow<SurveySession?> =
        sessionDao.observeSessionById(sessionId).map { it?.toDomain() }

    override fun observeTrackPoints(sessionId: String): Flow<List<TrackPoint>> =
        trackPointDao.observeForSession(sessionId).map { list -> list.map { it.toDomain() } }

    override fun observeObservations(sessionId: String): Flow<List<Observation>> =
        observationDao.observeActiveForSession(sessionId).map { list -> list.map { it.toDomain() } }

    override fun observePendingSyncCount(): Flow<Int> =
        sessionDao.observePendingSyncCount()

    override suspend fun getSession(sessionId: String): SurveySession? =
        sessionDao.getById(sessionId)?.toDomain()

    override suspend fun startSession(
        surveyPackage: SurveyPackage,
        travelMode: TravelMode,
        weatherCode: String?,
    ): SurveySession {
        val nowIso = Instant.now().toString()
        val entity = SurveySessionEntity(
            sessionId = UUID.randomUUID().toString(),
            packageId = surveyPackage.id,
            templateId = surveyPackage.templateId,
            sectorId = surveyPackage.sector.id,
            sectorName = surveyPackage.sector.name,
            zoneType = surveyPackage.sector.zoneType.apiValue,
            travelMode = travelMode.apiValue,
            weatherCode = weatherCode,
            startedAtIso = nowIso,
            endedAtIso = null,
            notes = null,
            syncState = SyncState.IN_PROGRESS.name,
            clientAppVersion = BuildConfig.VERSION_NAME,
        )
        sessionDao.upsert(entity)
        return entity.toDomain()
    }

    override suspend fun recordObservation(
        sessionId: String,
        lat: Double,
        lon: Double,
        observerLat: Double?,
        observerLon: Double?,
        accuracyMeters: Float?,
        answers: Map<String, AnswerValue>,
        animalCount: Int,
        notes: String?,
    ): Observation {
        val entity = ObservationEntity(
            obsId = UUID.randomUUID().toString(),
            sessionId = sessionId,
            lat = lat,
            lon = lon,
            observerLat = observerLat,
            observerLon = observerLon,
            accuracyMeters = accuracyMeters,
            answersJson = LocalJson.encodeAnswers(answers),
            animalCount = animalCount,
            notes = notes?.takeIf { it.isNotBlank() },
            isDeleted = false,
            recordedAtIso = Instant.now().toString(),
        )
        observationDao.insert(entity)
        return entity.toDomain()
    }

    override suspend fun softDeleteObservation(obsId: String) {
        observationDao.setDeleted(obsId = obsId, isDeleted = true)
    }

    override suspend fun restoreObservation(obsId: String) {
        observationDao.setDeleted(obsId = obsId, isDeleted = false)
    }

    override suspend fun updateObservation(
        obsId: String,
        answers: Map<String, AnswerValue>,
        animalCount: Int,
        notes: String?,
    ) {
        observationDao.updateObservation(
            obsId = obsId,
            answersJson = LocalJson.encodeAnswers(answers),
            animalCount = animalCount,
            notes = notes?.takeIf { it.isNotBlank() },
        )
    }

    override suspend fun completeSession(sessionId: String, notes: String?): SurveySession? {
        val endedAtIso = Instant.now().toString()
        sessionDao.markCompleted(
            sessionId = sessionId,
            endedAtIso = endedAtIso,
            notes = notes?.takeIf { it.isNotBlank() },
            syncState = SyncState.PENDING_SYNC.name,
        )
        syncScheduler.triggerImmediateSync()
        return sessionDao.getById(sessionId)?.toDomain()
    }

    override suspend fun syncPendingNow(
        onBatchProgress: ((completedBatches: Int, totalBatches: Int) -> Unit)?,
    ): SyncSummary = syncMutex.withLock {
        var totalAccepted = 0
        var totalDuplicate = 0
        var totalRejected = 0

        return try {
            val totalPending = sessionDao.getPendingSyncCount()
            val estimatedBatches = ((totalPending + 49) / 50).coerceAtLeast(1)

            // Drena toda la cola pendiente en lotes de 50 (hasta 20 lotes por corrida)
            for (batchIndex in 0 until 20) {
                val pending = sessionDao.getBySyncState(SyncState.PENDING_SYNC.name, limit = 50)
                if (pending.isEmpty()) break

                val nowIso = Instant.now().toString()
                val sessionsDto = pending.map { session ->
                    val trackPoints = trackPointDao.getAllForSession(session.sessionId).map { pt ->
                        TrackPointSyncDto(
                            seqNum = pt.seqNum,
                            lat = pt.lat,
                            lon = pt.lon,
                            altitudeM = pt.altitudeMeters,
                            accuracyM = pt.accuracyMeters,
                            speedMps = pt.speedMps,
                            onRoute = pt.onRoute,
                            isNewSegment = pt.isNewSegment,
                            recordedAt = pt.recordedAtIso,
                        )
                    }
                    val observations = observationDao.getAllForSession(session.sessionId).map { obs ->
                        val decoded = LocalJson.decodeAnswers(obs.answersJson)
                        ObservationSyncDto(
                            obsId = obs.obsId,
                            lat = obs.lat,
                            lon = obs.lon,
                            observerLat = obs.observerLat,
                            observerLon = obs.observerLon,
                            accuracyM = obs.accuracyMeters,
                            answers = decoded.mapValues { (_, v) -> v.toJsonElement() },
                            animalCount = obs.animalCount,
                            notes = obs.notes,
                            isDeleted = obs.isDeleted,
                            recordedAt = obs.recordedAtIso,
                        )
                    }
                    SurveySessionSyncDto(
                        sessionId = session.sessionId,
                        packageId = session.packageId,
                        templateId = session.templateId,
                        sectorId = session.sectorId,
                        travelMode = session.travelMode,
                        weatherCode = session.weatherCode,
                        startedAt = session.startedAtIso,
                        endedAt = session.endedAtIso ?: nowIso,
                        notes = session.notes,
                        clientAppVersion = session.clientAppVersion,
                        trackPoints = trackPoints,
                        observations = observations,
                    )
                }

                val resp = apiClient.syncSurveys(
                    BulkSurveySyncRequestDto(
                        batchId = UUID.randomUUID().toString(),
                        sentAt = nowIso,
                        sessions = sessionsDto,
                    ),
                )

                var batchProcessed = 0
                for (item in resp.results) {
                    when (item.status) {
                        "accepted" -> {
                            totalAccepted++
                            batchProcessed++
                            sessionDao.updateSyncState(item.sessionId, SyncState.SYNCED.name, null)
                        }
                        "duplicate" -> {
                            totalDuplicate++
                            batchProcessed++
                            sessionDao.updateSyncState(item.sessionId, SyncState.SYNCED.name, null)
                        }
                        else -> {
                            totalRejected++
                            batchProcessed++
                            sessionDao.updateSyncState(
                                item.sessionId,
                                SyncState.REJECTED.name,
                                item.errorMessage ?: item.errorCode ?: "REJECTED",
                            )
                        }
                    }
                }
                if (batchProcessed == 0) break
                onBatchProgress?.invoke(batchIndex + 1, estimatedBatches)
            }
            SyncSummary.Success(
                accepted = totalAccepted,
                duplicate = totalDuplicate,
                rejected = totalRejected,
            )
        } catch (e: ApiHttpException) {
            if (e.statusCode == 410) {
                credentialsStore.clearCredentials()
                SyncSummary.Error(e.code, e.message, deviceRevoked = true)
            } else if (e.statusCode == 401) {
                SyncSummary.Error(
                    e.code,
                    "Token no reconocido por el servidor (${credentialsStore.getBaseUrl()}). Toca el ícono QR arriba para activar uno nuevo sin perder tus registros.",
                )
            } else {
                SyncSummary.Error(e.code, e.message)
            }
        } catch (e: Exception) {
            SyncSummary.Error("NETWORK_ERROR", friendlyNetworkErrorMessage(e, credentialsStore.getBaseUrl()))
        }
    }
}

private fun AnswerValue.toJsonElement(): JsonElement = when (this) {
    is AnswerValue.TextVal -> JsonPrimitive(value)
    is AnswerValue.IntVal -> JsonPrimitive(value)
    is AnswerValue.BoolVal -> JsonPrimitive(value)
    is AnswerValue.MultiVal -> JsonArray(values.map { JsonPrimitive(it) })
}

private fun SurveyPackageEntity.toDomain(): SurveyPackage = SurveyPackage(
    id = id,
    name = name,
    packageVersion = packageVersion,
    canRepeat = canRepeat,
    availableFromIso = availableFromIso,
    availableUntilIso = availableUntilIso,
    templateId = templateId,
    mapBundleId = mapBundleId,
    sector = SectorConfig(
        id = sectorId,
        code = sectorCode,
        name = sectorName,
        zoneType = ZoneType.fromApi(zoneType),
        locality = locality,
        geoJsonGeometry = sectorGeoJson,
        routeBufferMeters = routeBufferMeters,
        gpsMinIntervalSec = gpsMinIntervalSec,
        gpsMinDistanceMeters = gpsMinDistanceMeters,
        requireManualPin = requireManualPin,
        maxSightingDistanceMeters = maxSightingDistanceMeters,
    ),
    availability = runCatching { PackageAvailability.valueOf(availability) }
        .getOrDefault(PackageAvailability.AVAILABLE),
)

private fun SurveyTemplateEntity.toDomain(): SurveyTemplate = SurveyTemplate(
    id = id,
    slug = slug,
    version = version,
    title = title,
    schemaSha256 = schemaSha256,
    questions = LocalJson.decodeQuestions(questionsJson),
)

private fun MapBundleEntity.toDomain(): MapBundleInfo = MapBundleInfo(
    id = id,
    name = name,
    format = format,
    fileUrl = fileUrl,
    fileSizeBytes = fileSizeBytes,
    sha256 = sha256,
    minZoom = minZoom,
    maxZoom = maxZoom,
    version = version,
    boundsGeoJson = boundsGeoJson,
    localFilePath = localFilePath,
)

private fun SurveySessionEntity.toDomain(): SurveySession = SurveySession(
    sessionId = sessionId,
    packageId = packageId,
    templateId = templateId,
    sectorId = sectorId,
    sectorName = sectorName,
    zoneType = ZoneType.fromApi(zoneType),
    travelMode = TravelMode.fromApi(travelMode),
    weatherCode = weatherCode,
    startedAtIso = startedAtIso,
    endedAtIso = endedAtIso,
    notes = notes,
    syncState = runCatching { SyncState.valueOf(syncState) }.getOrDefault(SyncState.IN_PROGRESS),
    lastError = lastError,
)

private fun ObservationEntity.toDomain(): Observation = Observation(
    obsId = obsId,
    sessionId = sessionId,
    lat = lat,
    lon = lon,
    observerLat = observerLat,
    observerLon = observerLon,
    accuracyMeters = accuracyMeters,
    answers = LocalJson.decodeAnswers(answersJson),
    animalCount = animalCount,
    notes = notes,
    isDeleted = isDeleted,
    recordedAtIso = recordedAtIso,
)

private fun TrackPointEntity.toDomain(): TrackPoint = TrackPoint(
    id = id,
    sessionId = sessionId,
    seqNum = seqNum,
    lat = lat,
    lon = lon,
    altitudeMeters = altitudeMeters,
    accuracyMeters = accuracyMeters,
    speedMps = speedMps,
    onRoute = onRoute,
    isNewSegment = isNewSegment,
    recordedAtIso = recordedAtIso,
)
