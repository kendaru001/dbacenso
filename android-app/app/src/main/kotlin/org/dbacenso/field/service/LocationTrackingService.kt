package org.dbacenso.field.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.dbacenso.field.DbaCensoApp
import org.dbacenso.field.R
import org.dbacenso.field.data.local.entity.TrackPointEntity
import org.dbacenso.field.domain.geo.GeoDistance
import org.dbacenso.field.domain.geo.GpsFixFilter
import org.dbacenso.field.domain.geo.RouteValidator
import org.dbacenso.field.domain.model.LiveTrackingStatus
import org.dbacenso.field.domain.model.SyncState
import org.dbacenso.field.domain.model.TrackPoint
import org.dbacenso.field.ui.MainActivity
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class LocationTrackingService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var fusedClient: FusedLocationProviderClient
    private var locationCallback: LocationCallback? = null
    private var routeValidator: RouteValidator? = null
    private var activeSessionId: String? = null
    private var activeSectorName: String = ""
    @Volatile
    private var activeMinDistanceMeters: Float = 4f
    private var accumulatedDistanceMeters: Double = 0.0
    private var lastPointLat: Double? = null
    private var lastPointLon: Double? = null
    private var lastValidAnchorLat: Double? = null
    private var lastValidAnchorLon: Double? = null
    private var lastValidAnchorAccuracy: Float? = null
    private var currentObservationCount: Int = 0
    private var currentOnRoute: Boolean? = null
    private var lastAcceptedFix: GpsFixFilter.AcceptedFix? = null
    private var observationCollectorJob: Job? = null
    private var trackingInitJob: Job? = null
    private val stateLock = Any()
    private val seqCounter = AtomicInteger(0)
    private val firstPointInSegment = AtomicBoolean(true)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        fusedClient = LocationServices.getFusedLocationProviderClient(this)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTracking()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val sessionId = intent.getStringExtra(EXTRA_SESSION_ID) ?: return START_NOT_STICKY
                val intervalSec = intent.getIntExtra(EXTRA_INTERVAL_SEC, 3).coerceAtLeast(1)
                val minDistMeters = intent.getFloatExtra(EXTRA_MIN_DIST_M, 4f).coerceAtLeast(0f)
                val geoJson = intent.getStringExtra(EXTRA_SECTOR_GEOJSON) ?: return START_NOT_STICKY
                val bufferMeters = intent.getFloatExtra(EXTRA_ROUTE_BUFFER_M, 25f)
                val sectorName = intent.getStringExtra(EXTRA_SECTOR_NAME).orEmpty()

                synchronized(stateLock) {
                    activeSectorName = sectorName
                    activeMinDistanceMeters = minDistMeters
                    accumulatedDistanceMeters = 0.0
                    lastPointLat = null
                    lastPointLon = null
                    lastValidAnchorLat = null
                    lastValidAnchorLon = null
                    lastValidAnchorAccuracy = null
                    lastAcceptedFix = null
                    currentObservationCount = 0
                    currentOnRoute = null
                }

                startForegroundWithNotification()
                startTracking(
                    sessionId = sessionId,
                    intervalMs = intervalSec * 1000L,
                    minDistMeters = minDistMeters,
                    sectorGeoJson = geoJson,
                    bufferMeters = bufferMeters,
                )
            }
            null -> {
                // Recuperación START_STICKY tras muerte del proceso: cumple contrato Foreground y reanuda sesión activa
                startForegroundWithNotification()
                restoreActiveSessionOrStop()
            }
        }
        return START_STICKY
    }

    private fun restoreActiveSessionOrStop() {
        val container = (applicationContext as DbaCensoApp).container
        serviceScope.launch {
            val activeSession = container.database.sessionDao()
                .getBySyncState(SyncState.IN_PROGRESS.name, limit = 1)
                .firstOrNull()
            val pkg = activeSession?.let {
                container.database.packageDao().getPackageById(it.packageId)
            }
            if (activeSession == null || pkg == null) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@launch
            }

            synchronized(stateLock) {
                activeSectorName = pkg.sectorName
                activeMinDistanceMeters = pkg.gpsMinDistanceMeters.coerceAtLeast(0f)
                accumulatedDistanceMeters = 0.0
                lastPointLat = null
                lastPointLon = null
                lastValidAnchorLat = null
                lastValidAnchorLon = null
                lastValidAnchorAccuracy = null
                lastAcceptedFix = null
                currentObservationCount = 0
                currentOnRoute = null
            }

            startTracking(
                sessionId = activeSession.sessionId,
                intervalMs = pkg.gpsMinIntervalSec.coerceAtLeast(1) * 1000L,
                minDistMeters = pkg.gpsMinDistanceMeters.coerceAtLeast(0f),
                sectorGeoJson = pkg.sectorGeoJson,
                bufferMeters = pkg.routeBufferMeters,
            )
        }
    }

    private fun startTracking(
        sessionId: String,
        intervalMs: Long,
        minDistMeters: Float,
        sectorGeoJson: String,
        bufferMeters: Float,
    ) {
        val hasFine = ActivityCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ActivityCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) {
            _liveStatus.value = LiveTrackingStatus(
                isRunning = false,
                sessionId = sessionId,
                errorMessage = "Permiso de ubicación no concedido.",
            )
            stopSelf()
            return
        }

        locationCallback?.let { fusedClient.removeLocationUpdates(it) }
        observationCollectorJob?.cancel()
        trackingInitJob?.cancel()

        activeSessionId = sessionId
        activeMinDistanceMeters = minDistMeters
        firstPointInSegment.set(true)
        routeValidator = runCatching { RouteValidator(sectorGeoJson, bufferMeters) }.getOrNull()

        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs)
            .setMinUpdateIntervalMillis((intervalMs / 2).coerceAtLeast(1000L))
            .setMinUpdateDistanceMeters(minDistMeters)
            .build()

        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                for (location in result.locations) {
                    persistLocationFix(location)
                }
            }
        }
        locationCallback = callback

        val container = (applicationContext as DbaCensoApp).container
        trackingInitJob = serviceScope.launch {
            val existing = container.database.trackPointDao().getAllForSession(sessionId)
            val maxSeq = existing.maxOfOrNull { it.seqNum } ?: -1
            seqCounter.set(maxSeq + 1)

            val domainExisting = existing.map { pt ->
                TrackPoint(
                    id = pt.id,
                    sessionId = pt.sessionId,
                    seqNum = pt.seqNum,
                    lat = pt.lat,
                    lon = pt.lon,
                    altitudeMeters = pt.altitudeMeters,
                    accuracyMeters = pt.accuracyMeters,
                    speedMps = pt.speedMps,
                    onRoute = pt.onRoute,
                    isNewSegment = pt.isNewSegment,
                    recordedAtIso = pt.recordedAtIso,
                )
            }
            val filteredExisting = GeoDistance.filterTrackPoints(domainExisting, minDistMeters)
            val initialDistance = GeoDistance.computeTrackDistanceMeters(domainExisting, minDistMeters)
            val lastTrackVertex = filteredExisting.lastOrNull() ?: domainExisting.lastOrNull()

            val totalDistance: Double
            val obsCount: Int
            val anchorLat: Double?
            val anchorLon: Double?
            val anchorAcc: Float?
            synchronized(stateLock) {
                accumulatedDistanceMeters += initialDistance
                lastPointLat = lastTrackVertex?.lat
                lastPointLon = lastTrackVertex?.lon
                lastValidAnchorLat = lastTrackVertex?.lat
                lastValidAnchorLon = lastTrackVertex?.lon
                lastValidAnchorAccuracy = lastTrackVertex?.accuracyMeters
                lastAcceptedFix = lastTrackVertex?.let { lastPt ->
                    GpsFixFilter.AcceptedFix(lastPt.lat, lastPt.lon, System.currentTimeMillis())
                }
                totalDistance = accumulatedDistanceMeters
                obsCount = currentObservationCount
                anchorLat = lastValidAnchorLat
                anchorLon = lastValidAnchorLon
                anchorAcc = lastValidAnchorAccuracy
            }

            _liveStatus.value = LiveTrackingStatus(
                isRunning = true,
                sessionId = sessionId,
                lastLat = anchorLat,
                lastLon = anchorLon,
                accuracyMeters = anchorAcc,
                pointCount = existing.size,
                distanceMeters = totalDistance,
                observationCount = obsCount,
            )
            updateNotification()

            withContext(Dispatchers.Main) {
                if (activeSessionId == sessionId && locationCallback === callback) {
                    fusedClient.requestLocationUpdates(request, callback, Looper.getMainLooper())
                }
            }
        }

        observationCollectorJob = serviceScope.launch {
            container.database.observationDao().observeActiveCountForSession(sessionId).collect { count ->
                synchronized(stateLock) {
                    currentObservationCount = count
                }
                _liveStatus.value = _liveStatus.value.copy(observationCount = count)
                updateNotification()
            }
        }
    }

    /**
     * Evalúa con filtro cinemático anti-deriva si [newLocation] debe anexarse como vértice al track:
     * - Descarta `accuracy > 25f` o Null Island `(0.0, 0.0)` para la línea de ruta.
     * - Si el brigadista está detenido (`speed < 0.4 m/s`), exige `max(minDistanceMeters * 2.5, accuracy * 1.2)`.
     * - En movimiento normal exige `max(minDistanceMeters, accuracy * 0.85)`.
     */
    internal fun shouldRecordTrackPoint(
        newLocation: Location,
        minDistanceMeters: Float,
    ): Boolean {
        val accuracy = if (newLocation.hasAccuracy()) newLocation.accuracy else 0f
        val speed = if (newLocation.hasSpeed()) newLocation.speed else 0f
        val timestampMs = newLocation.time.takeIf { it > 0L } ?: System.currentTimeMillis()
        return synchronized(stateLock) {
            GpsFixFilter.shouldRecordTrackPoint(
                lat = newLocation.latitude,
                lon = newLocation.longitude,
                accuracyMeters = accuracy,
                hasSpeed = newLocation.hasSpeed(),
                speedMps = speed,
                minDistanceMeters = minDistanceMeters,
                lastRecordedLat = lastPointLat,
                lastRecordedLon = lastPointLon,
                timestampMs = timestampMs,
                lastRecordedTimestampMs = lastAcceptedFix?.timestampMs,
            )
        }
    }

    private fun isMockLocationFix(location: Location): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            location.isMock
        } else {
            @Suppress("DEPRECATION")
            location.isFromMockProvider
        }

    private fun persistLocationFix(location: Location) {
        val sessionId = activeSessionId ?: return
        if (isMockLocationFix(location)) {
            _liveStatus.value = _liveStatus.value.copy(
                mockLocationDetected = true,
                errorMessage = "Ubicación simulada detectada (Mock GPS bloqueado).",
            )
            return
        }
        val timestampMs = location.time.takeIf { it > 0L } ?: System.currentTimeMillis()
        val accuracy = if (location.hasAccuracy()) location.accuracy else 0f
        val validator = routeValidator
        val baseDecision: GpsFixFilter.FixDecision
        val recordTrackPoint: Boolean
        val onRoute = validator?.isOnRoute(location.latitude, location.longitude, accuracy) ?: true
        val totalDistance: Double
        val obsCount: Int
        val isNewSeg: Boolean
        val anchorLat: Double?
        val anchorLon: Double?
        val anchorAcc: Float?
        val currentPointCount: Int

        synchronized(stateLock) {
            baseDecision = GpsFixFilter.evaluate(
                lat = location.latitude,
                lon = location.longitude,
                accuracyMeters = accuracy,
                timestampMs = timestampMs,
                previous = lastAcceptedFix,
            )
            if (!baseDecision.accepted) {
                return
            }

            recordTrackPoint = GpsFixFilter.shouldRecordTrackPoint(
                lat = location.latitude,
                lon = location.longitude,
                accuracyMeters = accuracy,
                hasSpeed = location.hasSpeed(),
                speedMps = if (location.hasSpeed()) location.speed else 0f,
                minDistanceMeters = activeMinDistanceMeters,
                lastRecordedLat = lastPointLat,
                lastRecordedLon = lastPointLon,
                timestampMs = timestampMs,
                lastRecordedTimestampMs = lastAcceptedFix?.timestampMs,
            )

            if (accuracy <= GpsFixFilter.MAX_TRACK_ACCURACY_M) {
                if (recordTrackPoint) {
                    lastValidAnchorLat = location.latitude
                    lastValidAnchorLon = location.longitude
                    lastValidAnchorAccuracy = accuracy
                    lastAcceptedFix = GpsFixFilter.AcceptedFix(location.latitude, location.longitude, timestampMs)
                } else {
                    if (lastValidAnchorLat == null || lastValidAnchorLon == null) {
                        lastValidAnchorLat = location.latitude
                        lastValidAnchorLon = location.longitude
                        lastValidAnchorAccuracy = accuracy
                    }
                    // Mantiene viva la marca temporal de GPS mientras el brigadista permanece detenido
                    // para que reanudar la marcha >60s después no corte falsamente la polilínea.
                    lastAcceptedFix = GpsFixFilter.AcceptedFix(
                        lastValidAnchorLat ?: location.latitude,
                        lastValidAnchorLon ?: location.longitude,
                        timestampMs,
                    )
                }
            } else if (lastValidAnchorLat == null || lastValidAnchorLon == null) {
                // Con precisión > 25 m se descarta para el trazo, pero se conserva una posición
                // inicial de respaldo para anclar avistamientos hasta obtener un fix preciso.
                lastValidAnchorLat = location.latitude
                lastValidAnchorLon = location.longitude
                lastValidAnchorAccuracy = accuracy
            }

            if (recordTrackPoint) {
                isNewSeg = firstPointInSegment.getAndSet(false) || baseDecision.forceNewSegment
                if (!isNewSeg && lastPointLat != null && lastPointLon != null) {
                    accumulatedDistanceMeters += GeoDistance.haversineMeters(
                        lastPointLat!!,
                        lastPointLon!!,
                        location.latitude,
                        location.longitude,
                    )
                }
                lastPointLat = location.latitude
                lastPointLon = location.longitude
                currentOnRoute = onRoute
            } else {
                isNewSeg = false
                if (currentOnRoute == null) {
                    currentOnRoute = onRoute
                }
            }

            totalDistance = accumulatedDistanceMeters
            obsCount = currentObservationCount
            anchorLat = lastValidAnchorLat
            anchorLon = lastValidAnchorLon
            anchorAcc = lastValidAnchorAccuracy
            currentPointCount = seqCounter.get()
        }

        if (!recordTrackPoint) {
            _liveStatus.value = _liveStatus.value.copy(
                isRunning = true,
                sessionId = sessionId,
                lastLat = anchorLat,
                lastLon = anchorLon,
                accuracyMeters = anchorAcc ?: accuracy,
                onRoute = currentOnRoute ?: onRoute,
                pointCount = currentPointCount,
                distanceMeters = totalDistance,
                observationCount = obsCount,
                mockLocationDetected = false,
                errorMessage = null,
            )
            return
        }

        val seq = seqCounter.getAndIncrement()
        val entity = TrackPointEntity(
            sessionId = sessionId,
            seqNum = seq,
            lat = location.latitude,
            lon = location.longitude,
            altitudeMeters = if (location.hasAltitude()) location.altitude else null,
            accuracyMeters = accuracy,
            speedMps = if (location.hasSpeed()) location.speed else null,
            onRoute = onRoute,
            isNewSegment = isNewSeg,
            recordedAtIso = Instant.ofEpochMilli(timestampMs).toString(),
        )

        val container = (applicationContext as DbaCensoApp).container
        serviceScope.launch {
            container.database.trackPointDao().insert(entity)
            _liveStatus.value = LiveTrackingStatus(
                isRunning = true,
                sessionId = sessionId,
                lastLat = anchorLat,
                lastLon = anchorLon,
                accuracyMeters = accuracy,
                onRoute = onRoute,
                pointCount = seq + 1,
                distanceMeters = totalDistance,
                observationCount = obsCount,
                mockLocationDetected = false,
                errorMessage = null,
            )
            updateNotification()
        }
    }

    private fun stopTracking() {
        trackingInitJob?.cancel()
        trackingInitJob = null
        locationCallback?.let { fusedClient.removeLocationUpdates(it) }
        locationCallback = null
        observationCollectorJob?.cancel()
        observationCollectorJob = null
        activeSessionId = null
        synchronized(stateLock) {
            activeSectorName = ""
            activeMinDistanceMeters = 4f
            accumulatedDistanceMeters = 0.0
            lastPointLat = null
            lastPointLon = null
            lastValidAnchorLat = null
            lastValidAnchorLon = null
            lastValidAnchorAccuracy = null
            lastAcceptedFix = null
            currentObservationCount = 0
            currentOnRoute = null
        }
        _liveStatus.value = LiveTrackingStatus(isRunning = false)
    }

    private fun startForegroundWithNotification() {
        val notification = buildNotification()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val sectorName: String
        val obsCount: Int
        val distanceMeters: Double
        val onRoute: Boolean?
        synchronized(stateLock) {
            sectorName = activeSectorName
            obsCount = currentObservationCount
            distanceMeters = accumulatedDistanceMeters
            onRoute = currentOnRoute
        }

        val title = if (sectorName.isNotBlank()) {
            "Recorrido · $sectorName"
        } else {
            getString(R.string.tracking_notification_title)
        }
        val routeLabel = when (onRoute) {
            true -> " · En ruta"
            false -> " · Fuera de ruta"
            null -> ""
        }
        val obsWord = if (obsCount == 1) "avistamiento" else "avistamientos"
        val contentText = "$obsCount $obsWord · ${GeoDistance.formatDistance(distanceMeters)}$routeLabel"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun updateNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.tracking_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            )
            manager.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        stopTracking()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "dbacenso_tracking"
        private const val NOTIFICATION_ID = 4102

        const val ACTION_START = "org.dbacenso.field.action.START_TRACKING"
        const val ACTION_STOP = "org.dbacenso.field.action.STOP_TRACKING"

        private const val EXTRA_SESSION_ID = "extra_session_id"
        private const val EXTRA_INTERVAL_SEC = "extra_interval_sec"
        private const val EXTRA_MIN_DIST_M = "extra_min_dist_m"
        private const val EXTRA_SECTOR_GEOJSON = "extra_sector_geojson"
        private const val EXTRA_ROUTE_BUFFER_M = "extra_route_buffer_m"
        private const val EXTRA_SECTOR_NAME = "extra_sector_name"

        private val _liveStatus = MutableStateFlow(LiveTrackingStatus())
        val liveStatus: StateFlow<LiveTrackingStatus> = _liveStatus.asStateFlow()

        fun startIntent(
            context: Context,
            sessionId: String,
            intervalSec: Int,
            minDistanceMeters: Float,
            sectorGeoJson: String,
            routeBufferMeters: Float,
            sectorName: String = "",
        ): Intent = Intent(context, LocationTrackingService::class.java).apply {
            action = ACTION_START
            putExtra(EXTRA_SESSION_ID, sessionId)
            putExtra(EXTRA_INTERVAL_SEC, intervalSec)
            putExtra(EXTRA_MIN_DIST_M, minDistanceMeters)
            putExtra(EXTRA_SECTOR_GEOJSON, sectorGeoJson)
            putExtra(EXTRA_ROUTE_BUFFER_M, routeBufferMeters)
            putExtra(EXTRA_SECTOR_NAME, sectorName)
        }

        fun stopIntent(context: Context): Intent =
            Intent(context, LocationTrackingService::class.java).apply {
                action = ACTION_STOP
            }
    }
}
