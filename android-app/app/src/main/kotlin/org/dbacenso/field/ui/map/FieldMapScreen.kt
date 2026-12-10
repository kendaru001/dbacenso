package org.dbacenso.field.ui.map

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Pets
import androidx.compose.material.icons.filled.PinDrop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.dbacenso.field.data.map.OfflineMapStyleBuilder
import org.dbacenso.field.domain.geo.AltamiraBounds
import org.dbacenso.field.domain.geo.GeoDistance
import org.dbacenso.field.domain.model.AnswerValue
import org.dbacenso.field.domain.model.LiveTrackingStatus
import org.dbacenso.field.domain.model.Observation
import org.dbacenso.field.service.LocationTrackingService
import org.dbacenso.field.ui.capture.QuickCaptureModalBottomSheet
import org.dbacenso.field.ui.theme.BrandGold
import org.dbacenso.field.ui.theme.FieldAmber
import org.dbacenso.field.ui.theme.FieldCobalt
import org.dbacenso.field.ui.theme.FieldCrimson
import org.dbacenso.field.ui.theme.FieldEmerald
import org.dbacenso.field.ui.theme.InstitutionalTopBarAccent
import org.dbacenso.field.ui.theme.LocalFieldThemeController
import org.dbacenso.field.ui.theme.institutionalTopBarColors
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import kotlin.math.abs
import kotlin.math.roundToInt

private data class CaptureSheetRequest(
    val lat: Double,
    val lon: Double,
    val observerLat: Double?,
    val observerLon: Double?,
    val accuracyMeters: Float?,
    val editingObservation: Observation? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FieldMapScreen(
    viewModel: FieldMapViewModel,
    initialNotice: String? = null,
    onBack: () -> Unit,
    onOpenQuickCapture: (sessionId: String, templateId: String, lat: Double, lon: Double, obsLat: Double?, obsLon: Double?, accuracy: Float?) -> Unit,
    onSessionCompleted: (String) -> Unit,
    onSwitchSession: (newSessionId: String, newSectorName: String) -> Unit = { _, _ -> },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val themeController = LocalFieldThemeController.current
    val snackbarHostState = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()

    var showFinishDialog by remember { mutableStateOf(false) }
    var finishNotes by remember { mutableStateOf("") }
    var mapLibreMap by remember { mutableStateOf<MapLibreMap?>(null) }
    var loadedStyle by remember { mutableStateOf<Style?>(null) }
    var hasCenteredOnSector by remember { mutableStateOf(false) }
    var isPlacingPin by remember { mutableStateOf(false) }
    var pinTargetLatLng by remember { mutableStateOf<LatLng?>(null) }
    var dismissedBgLocationHint by remember { mutableStateOf(false) }
    var captureRequest by remember { mutableStateOf<CaptureSheetRequest?>(null) }
    var showRecentSheet by remember { mutableStateOf(false) }
    var lastOnRouteState by remember { mutableStateOf<Boolean?>(null) }
    val currentIsPlacingPin by rememberUpdatedState(isPlacingPin)

    fun showTimedUndoSnackbar(message: String, onUndo: () -> Unit) {
        uiScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = withTimeoutOrNull(4_000L) {
                snackbarHostState.showSnackbar(
                    message = message,
                    actionLabel = "Deshacer",
                    duration = SnackbarDuration.Indefinite,
                )
            }
            if (result == SnackbarResult.ActionPerformed) {
                onUndo()
            } else {
                snackbarHostState.currentSnackbarData?.dismiss()
            }
        }
    }

    fun enterManualPinMode() {
        val centerFallback = state.sectorCenter?.let { LatLng(it.lat, it.lon) }
            ?: LatLng(AltamiraBounds.CENTER_LAT, AltamiraBounds.CENTER_LON)
        val gpsFallback = state.liveStatus.lastLat?.let { lat ->
            state.liveStatus.lastLon?.let { lon -> LatLng(lat, lon) }
        }
        pinTargetLatLng = mapLibreMap?.cameraPosition?.target ?: gpsFallback ?: centerFallback
        isPlacingPin = true
    }

    fun launchCaptureAt(
        lat: Double,
        lon: Double,
        observerLat: Double?,
        observerLon: Double?,
        accuracy: Float?,
        editing: Observation? = null,
    ) {
        if (state.template != null) {
            captureRequest = CaptureSheetRequest(
                lat = lat,
                lon = lon,
                observerLat = observerLat,
                observerLon = observerLon,
                accuracyMeters = accuracy,
                editingObservation = editing,
            )
        } else {
            val sess = state.session ?: return
            val pkg = state.surveyPackage ?: return
            onOpenQuickCapture(sess.sessionId, pkg.templateId, lat, lon, observerLat, observerLon, accuracy)
        }
    }

    // Vibración corta de advertencia al salir del polígono/ruta
    LaunchedEffect(state.liveStatus.onRoute) {
        val cur = state.liveStatus.onRoute
        if (lastOnRouteState == true && cur == false) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        lastOnRouteState = cur
    }

    LaunchedEffect(initialNotice) {
        if (!initialNotice.isNullOrBlank()) {
            snackbarHostState.showSnackbar(
                message = initialNotice,
                duration = SnackbarDuration.Short,
            )
        }
    }

    LaunchedEffect(state.adaptedToSessionId) {
        val nextSessionId = state.adaptedToSessionId ?: return@LaunchedEffect
        val nextSectorName = state.adaptedToSectorName.orEmpty()
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        viewModel.consumeAdaptationEvent()
        onSwitchSession(nextSessionId, nextSectorName)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val fine = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val pkg = state.surveyPackage
        val sess = state.session
        if ((fine || coarse) && pkg != null && sess != null) {
            ContextCompat.startForegroundService(
                context,
                LocationTrackingService.startIntent(
                    context = context,
                    sessionId = sess.sessionId,
                    intervalSec = pkg.sector.gpsMinIntervalSec,
                    minDistanceMeters = pkg.sector.gpsMinDistanceMeters,
                    sectorGeoJson = pkg.sector.geoJsonGeometry,
                    routeBufferMeters = pkg.sector.routeBufferMeters,
                    sectorName = pkg.sector.name,
                ),
            )
        }
    }

    LaunchedEffect(state.session?.sessionId, state.surveyPackage?.id) {
        val pkg = state.surveyPackage ?: return@LaunchedEffect
        val sess = state.session ?: return@LaunchedEffect
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val needsNotif = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

        if (fine || coarse) {
            ContextCompat.startForegroundService(
                context,
                LocationTrackingService.startIntent(
                    context = context,
                    sessionId = sess.sessionId,
                    intervalSec = pkg.sector.gpsMinIntervalSec,
                    minDistanceMeters = pkg.sector.gpsMinDistanceMeters,
                    sectorGeoJson = pkg.sector.geoJsonGeometry,
                    routeBufferMeters = pkg.sector.routeBufferMeters,
                    sectorName = pkg.sector.name,
                ),
            )
            if (needsNotif && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            }
        } else {
            val perms = buildList {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
                if (needsNotif && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            permissionLauncher.launch(perms.toTypedArray())
        }
    }

    DisposableEffect(mapLibreMap) {
        val map = mapLibreMap ?: return@DisposableEffect onDispose {}
        val cameraMoveListener = MapLibreMap.OnCameraMoveListener {
            if (currentIsPlacingPin) {
                pinTargetLatLng = map.cameraPosition.target
            }
        }
        val cameraIdleListener = MapLibreMap.OnCameraIdleListener {
            if (currentIsPlacingPin) {
                pinTargetLatLng = map.cameraPosition.target
            }
        }
        val mapClickListener = MapLibreMap.OnMapClickListener { point ->
            if (currentIsPlacingPin) {
                pinTargetLatLng = point
                map.animateCamera(CameraUpdateFactory.newLatLng(point))
                true
            } else {
                false
            }
        }
        map.addOnCameraMoveListener(cameraMoveListener)
        map.addOnCameraIdleListener(cameraIdleListener)
        map.addOnMapClickListener(mapClickListener)
        onDispose {
            map.removeOnCameraMoveListener(cameraMoveListener)
            map.removeOnCameraIdleListener(cameraIdleListener)
            map.removeOnMapClickListener(mapClickListener)
        }
    }

    LaunchedEffect(
        loadedStyle,
        state.surveyPackage?.sector?.id,
        state.surveyPackage?.sector?.name,
        state.surveyPackage?.sector?.geoJsonGeometry,
        state.trackSegments,
        state.observations,
        state.liveStatus,
        isPlacingPin,
        pinTargetLatLng,
    ) {
        val style = loadedStyle ?: return@LaunchedEffect
        updateMapSources(style, state, isPlacingPin, pinTargetLatLng)
    }

    LaunchedEffect(mapLibreMap, state.sectorBounds, hasCenteredOnSector) {
        val map = mapLibreMap ?: return@LaunchedEffect
        val b = state.sectorBounds ?: return@LaunchedEffect
        if (!hasCenteredOnSector) {
            val minPad = 0.002
            val south = if ((b.north - b.south) < minPad) b.south - minPad else b.south
            val north = if ((b.north - b.south) < minPad) b.north + minPad else b.north
            val west = if ((b.east - b.west) < minPad) b.west - minPad else b.west
            val east = if ((b.east - b.west) < minPad) b.east + minPad else b.east
            val bounds = LatLngBounds.Builder()
                .include(LatLng(south, west))
                .include(LatLng(north, east))
                .build()
            map.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, 80))
            hasCenteredOnSector = true
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            Column {
                TopAppBar(
                    colors = institutionalTopBarColors(),
                    title = {
                        Column {
                            Text(
                                text = state.surveyPackage?.sector?.name ?: "Cabina de Recorrido",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${GeoDistance.formatDistance(state.distanceMeters)} · ${state.liveStatus.pointCount} pts GPS",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (themeController.isNightOled) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    androidx.compose.ui.graphics.Color.White.copy(alpha = 0.85f)
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                        }
                    },
                    actions = {
                        IconButton(onClick = viewModel::toggleAutoAdapt) {
                            Icon(
                                imageVector = Icons.Default.MyLocation,
                                contentDescription = if (state.autoAdaptEnabled) {
                                    "Auto-adaptación de colonia activa"
                                } else {
                                    "Auto-adaptación pausada"
                                },
                                tint = if (state.autoAdaptEnabled) {
                                    FieldEmerald
                                } else if (themeController.isNightOled) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    androidx.compose.ui.graphics.Color.White.copy(alpha = 0.55f)
                                },
                            )
                        }
                        IconButton(onClick = themeController.toggle) {
                            Icon(
                                imageVector = if (themeController.isNightOled) Icons.Default.LightMode else Icons.Default.DarkMode,
                                contentDescription = if (themeController.isNightOled) "Modo Día Solar" else "Modo Nocturno OLED",
                            )
                        }
                        TextButton(onClick = { showFinishDialog = true }) {
                            Text(
                                text = "Finalizar",
                                fontWeight = FontWeight.ExtraBold,
                                color = if (themeController.isNightOled) MaterialTheme.colorScheme.tertiary else BrandGold,
                            )
                        }
                    },
                )
                InstitutionalTopBarAccent()
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            OfflineMapView(
                styleJson = state.styleJson,
                onMapReady = { map ->
                    val altamiraBounds = LatLngBounds.Builder()
                        .include(LatLng(AltamiraBounds.SOUTH, AltamiraBounds.WEST))
                        .include(LatLng(AltamiraBounds.NORTH, AltamiraBounds.EAST))
                        .build()
                    map.setLatLngBoundsForCameraTarget(altamiraBounds)
                    map.setMinZoomPreference(AltamiraBounds.MIN_ZOOM)
                    map.setMaxZoomPreference(AltamiraBounds.MAX_ZOOM)
                    val density = context.resources.displayMetrics.density
                    map.uiSettings.isAttributionEnabled = true
                    map.uiSettings.isLogoEnabled = true
                    map.uiSettings.setAttributionMargins(
                        (10 * density).toInt(),
                        0,
                        0,
                        (112 * density).toInt(),
                    )
                    map.uiSettings.setLogoMargins(
                        (44 * density).toInt(),
                        0,
                        0,
                        (112 * density).toInt(),
                    )
                    map.moveCamera(
                        CameraUpdateFactory.newLatLngZoom(
                            LatLng(AltamiraBounds.CENTER_LAT, AltamiraBounds.CENTER_LON),
                            13.5,
                        ),
                    )
                    mapLibreMap = map
                },
                onStyleLoaded = { style ->
                    initOverlayLayers(style)
                    loadedStyle = style
                },
            )

            // HUD Superior Compacto de Telemetría (o instrucciones de pin manual)
            if (isPlacingPin) {
                ManualPinInstructionsBanner(
                    observerLat = state.liveStatus.lastLat,
                    observerLon = state.liveStatus.lastLon,
                    pinTarget = pinTargetLatLng,
                    maxSuggestedMeters = state.surveyPackage?.sector?.maxSightingDistanceMeters ?: 100f,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(10.dp),
                )

                // Mira y pin fijo en el centro exacto del mapa
                Box(
                    modifier = Modifier.align(Alignment.Center),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(FieldAmber)
                            .border(2.dp, androidx.compose.ui.graphics.Color.White, CircleShape),
                    )
                    Icon(
                        imageVector = Icons.Default.LocationOn,
                        contentDescription = "Ubicación del avistamiento",
                        tint = FieldAmber,
                        modifier = Modifier
                            .size(46.dp)
                            .offset(y = (-23).dp),
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TelemetryHudStrip(
                        status = state.liveStatus,
                        dogsCount = state.dogsCount,
                        catsCount = state.catsCount,
                        pendingSyncCount = state.pendingSyncCount,
                        onOpenRecent = { showRecentSheet = true },
                    )
                    val nearbyPkg = state.nearbyDetectedPackage
                    if (nearbyPkg != null) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.96f),
                            ),
                            border = BorderStroke(1.5.dp, FieldEmerald),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Entraste a ${nearbyPkg.sector.name}",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = if (state.autoAdaptEnabled) {
                                            "Se adaptará al instante o toca para cambiar ya"
                                        } else {
                                            "Auto-cambio pausado · Toca para adaptar ruta"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Button(
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        viewModel.adaptRouteToPackage(nearbyPkg)
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = FieldEmerald),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text("Adaptar Aquí", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }

            // Botones auxiliares flotantes sobre la barra inferior (Mi ubicación + Recientes)
            if (!isPlacingPin) {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 12.dp, bottom = 92.dp),
                ) {
                    SmallFloatingActionButton(
                        onClick = {
                            val gpsLat = state.liveStatus.lastLat
                            val gpsLon = state.liveStatus.lastLon
                            val inAltamira = gpsLat != null && gpsLon != null && AltamiraBounds.contains(gpsLat, gpsLon)
                            val targetLat = if (inAltamira) gpsLat!! else (state.sectorCenter?.lat ?: AltamiraBounds.CENTER_LAT)
                            val targetLon = if (inAltamira) gpsLon!! else (state.sectorCenter?.lon ?: AltamiraBounds.CENTER_LON)
                            mapLibreMap?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(targetLat, targetLon), 16.0))
                        },
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.secondary,
                    ) {
                        Icon(Icons.Default.MyLocation, contentDescription = "Mi ubicación")
                    }
                    SmallFloatingActionButton(
                        onClick = { showRecentSheet = true },
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.primary,
                    ) {
                        Icon(Icons.Default.History, contentDescription = "Últimos registros")
                    }
                }
            }

            // Aviso compacto de permiso en segundo plano (Android 11+) encima de la barra inferior
            if (!isPlacingPin && !dismissedBgLocationHint) {
                val needsBackgroundLocation = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED
                if (needsBackgroundLocation) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.96f),
                        ),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 12.dp, end = 76.dp, bottom = 92.dp),
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = "Activa ubicación 'Todo el tiempo' para pantalla apagada.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(
                                    onClick = {
                                        val intent = Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.fromParts("package", context.packageName, null),
                                        )
                                        context.startActivity(intent)
                                    },
                                ) {
                                    Text("Ajustes")
                                }
                                TextButton(onClick = { dismissedBgLocationHint = true }) {
                                    Text("Ocultar")
                                }
                            }
                        }
                    }
                }
            }

            // Controles Inferiores Thumb-Zone (64.dp)
            val sess = state.session
            val pkg = state.surveyPackage
            if (sess != null && pkg != null) {
                if (isPlacingPin) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
                        shadowElevation = 8.dp,
                        shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = { isPlacingPin = false },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(58.dp),
                            ) {
                                Text("Cancelar", fontWeight = FontWeight.Bold)
                            }
                            Button(
                                onClick = {
                                    val center = state.sectorCenter
                                    val target = pinTargetLatLng
                                        ?: mapLibreMap?.cameraPosition?.target
                                        ?: center?.let { LatLng(it.lat, it.lon) }
                                        ?: LatLng(AltamiraBounds.CENTER_LAT, AltamiraBounds.CENTER_LON)
                                    isPlacingPin = false
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    launchCaptureAt(
                                        lat = target.latitude,
                                        lon = target.longitude,
                                        observerLat = state.liveStatus.lastLat,
                                        observerLon = state.liveStatus.lastLon,
                                        accuracy = state.liveStatus.accuracyMeters,
                                    )
                                },
                                modifier = Modifier
                                    .weight(1.4f)
                                    .height(58.dp),
                            ) {
                                Text("Confirmar punto", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                } else {
                    Surface(
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                        shadowElevation = 8.dp,
                        shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Button(
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        if (pkg.sector.requireManualPin) {
                                            enterManualPinMode()
                                        } else {
                                            val center = state.sectorCenter
                                            val lat = state.liveStatus.lastLat ?: center?.lat ?: AltamiraBounds.CENTER_LAT
                                            val lon = state.liveStatus.lastLon ?: center?.lon ?: AltamiraBounds.CENTER_LON
                                            launchCaptureAt(
                                                lat = lat,
                                                lon = lon,
                                                observerLat = state.liveStatus.lastLat,
                                                observerLon = state.liveStatus.lastLon,
                                                accuracy = state.liveStatus.accuracyMeters,
                                            )
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                    ),
                                    shape = RoundedCornerShape(14.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp),
                                    modifier = Modifier
                                        .weight(1.55f)
                                        .height(64.dp),
                                ) {
                                    Icon(Icons.Default.AddLocationAlt, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Registrar Avistamiento",
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.ExtraBold,
                                    )
                                }

                                FilledTonalButton(
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        enterManualPinMode()
                                    },
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    ),
                                    shape = RoundedCornerShape(14.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(64.dp),
                                ) {
                                    Icon(Icons.Default.PinDrop, contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Pin a distancia",
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                            Text(
                                text = "Cartografía base © OpenStreetMap contributors · MapLibre",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    // ModalBottomSheet de Captura Rápida en 3 segundos sobre el mapa
    val activeReq = captureRequest
    val tpl = state.template
    if (activeReq != null && tpl != null) {
        val pinDist = if (
            activeReq.observerLat != null &&
            activeReq.observerLon != null &&
            (abs(activeReq.lat - activeReq.observerLat) > 1e-6 || abs(activeReq.lon - activeReq.observerLon) > 1e-6)
        ) {
            GeoDistance.haversineMeters(
                activeReq.observerLat,
                activeReq.observerLon,
                activeReq.lat,
                activeReq.lon,
            ).roundToInt()
        } else {
            null
        }

        QuickCaptureModalBottomSheet(
            template = tpl,
            initialObservation = activeReq.editingObservation,
            manualPinDistanceMeters = pinDist,
            onDismiss = { captureRequest = null },
            onConfirmSave = { answers, count, notes ->
                val editing = activeReq.editingObservation
                captureRequest = null
                if (editing != null) {
                    viewModel.updateObservation(
                        obsId = editing.obsId,
                        answers = answers,
                        animalCount = count,
                        notes = notes,
                        onUpdated = {
                            showTimedUndoSnackbar(
                                message = "Avistamiento actualizado",
                                onUndo = {
                                    viewModel.updateObservation(
                                        obsId = editing.obsId,
                                        answers = editing.answers,
                                        animalCount = editing.animalCount,
                                        notes = editing.notes,
                                        onUpdated = {},
                                    )
                                },
                            )
                        },
                    )
                } else {
                    viewModel.saveObservation(
                        lat = activeReq.lat,
                        lon = activeReq.lon,
                        observerLat = activeReq.observerLat,
                        observerLon = activeReq.observerLon,
                        accuracyMeters = activeReq.accuracyMeters,
                        answers = answers,
                        animalCount = count,
                        notes = notes,
                        onSaved = { savedObs ->
                            showTimedUndoSnackbar(
                                message = "Registro guardado (${savedObs.animalCount})",
                                onUndo = {
                                    viewModel.softDeleteObservation(savedObs.obsId)
                                },
                            )
                        },
                    )
                }
            },
        )
    }

    // Hoja deslizable de registros recientes para editar o corregir errores
    if (showRecentSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showRecentSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 240.dp, max = 520.dp)
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 20.dp),
            ) {
                Text(
                    text = "Registros de esta sesión (${state.observations.size})",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold,
                )
                Spacer(modifier = Modifier.height(10.dp))
                if (state.observations.isEmpty()) {
                    Text(
                        text = "Aún no hay avistamientos registrados en este recorrido.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(state.observations.take(30), key = { it.obsId }) { obs ->
                            RecentObservationRow(
                                observation = obs,
                                onEdit = {
                                    showRecentSheet = false
                                    launchCaptureAt(
                                        lat = obs.lat,
                                        lon = obs.lon,
                                        observerLat = obs.observerLat,
                                        observerLon = obs.observerLon,
                                        accuracy = obs.accuracyMeters,
                                        editing = obs,
                                    )
                                },
                                onDelete = {
                                    viewModel.softDeleteObservation(obs.obsId)
                                    showTimedUndoSnackbar(
                                        message = "Avistamiento eliminado",
                                        onUndo = { viewModel.restoreObservation(obs.obsId) },
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showFinishDialog) {
        AlertDialog(
            onDismissRequest = { showFinishDialog = false },
            title = { Text("Finalizar recorrido") },
            text = {
                Column {
                    Text("Se detendrá el rastreo GPS y pasarás al resumen de sincronización.")
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = finishNotes,
                        onValueChange = { finishNotes = it },
                        label = { Text("Notas del recorrido (opcional)") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showFinishDialog = false
                        context.startService(LocationTrackingService.stopIntent(context))
                        viewModel.completeSession(finishNotes, onSessionCompleted)
                    },
                ) {
                    Text("Completar")
                }
            },
            dismissButton = {
                TextButton(onClick = { showFinishDialog = false }) {
                    Text("Cancelar")
                }
            },
        )
    }
}

@Composable
private fun TelemetryHudStrip(
    status: LiveTrackingStatus,
    dogsCount: Int,
    catsCount: Int,
    pendingSyncCount: Int,
    onOpenRecent: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val acc = status.accuracyMeters?.roundToInt()
    val gpsColor = when {
        acc == null -> FieldCrimson
        acc <= 10 -> FieldEmerald
        acc <= 25 -> FieldAmber
        else -> FieldCrimson
    }
    val gpsText = if (acc != null) "GPS ${acc}m" else "Sin GPS"

    val routeColor = when (status.onRoute) {
        true -> FieldEmerald
        false -> FieldCrimson
        null -> FieldAmber
    }
    val routeText = when (status.onRoute) {
        true -> "EN SECTOR"
        false -> "FUERA DE ZONA"
        null -> "UBICANDO"
    }

    val pendingColor = if (pendingSyncCount > 0) FieldAmber else FieldEmerald

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HudChip(
            text = gpsText,
            containerColor = gpsColor,
            contentColor = androidx.compose.ui.graphics.Color.White,
            icon = Icons.Default.GpsFixed,
        )
        HudChip(
            text = routeText,
            containerColor = routeColor,
            contentColor = androidx.compose.ui.graphics.Color.White,
            icon = if (status.onRoute == false) Icons.Default.Warning else Icons.Default.CheckCircle,
        )
        HudChip(
            text = "P:$dogsCount · G:$catsCount",
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
            contentColor = MaterialTheme.colorScheme.onSurface,
            borderColor = FieldCobalt,
            icon = Icons.Default.Pets,
            onClick = onOpenRecent,
        )
        HudChip(
            text = "Pend: $pendingSyncCount",
            containerColor = pendingColor,
            contentColor = if (pendingSyncCount > 0) androidx.compose.ui.graphics.Color(0xFF2B1600) else androidx.compose.ui.graphics.Color.White,
            icon = Icons.Default.CloudUpload,
        )
    }
}

@Composable
private fun HudChip(
    text: String,
    containerColor: androidx.compose.ui.graphics.Color,
    contentColor: androidx.compose.ui.graphics.Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    borderColor: androidx.compose.ui.graphics.Color? = null,
    onClick: (() -> Unit)? = null,
) {
    Surface(
        onClick = onClick ?: {},
        enabled = onClick != null,
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(10.dp),
        border = borderColor?.let { BorderStroke(1.5.dp, it) },
        shadowElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(15.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun RecentObservationRow(
    observation: Observation,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val species = (observation.answers["species"] as? AnswerValue.TextVal)?.value
    val speciesLabel = when (species) {
        "dog" -> "Perro"
        "cat" -> "Gato"
        else -> "Avistamiento"
    }
    val indicators = (observation.answers["indicators"] as? AnswerValue.MultiVal)?.values.orEmpty()
    val detailParts = buildList {
        add("${observation.animalCount} ind.")
        if ("collar" in indicators) add("Collar")
        if ("ear_tip" in indicators) add("TNR")
        if ("skin_lesion" in indicators) add("Lesión")
        if (!observation.notes.isNullOrBlank()) add(observation.notes)
    }

    Card(
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = speciesLabel,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = detailParts.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onEdit) {
                Icon(Icons.Default.Edit, contentDescription = "Editar")
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, contentDescription = "Eliminar", tint = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun ManualPinInstructionsBanner(
    observerLat: Double?,
    observerLon: Double?,
    pinTarget: LatLng?,
    maxSuggestedMeters: Float,
    modifier: Modifier = Modifier,
) {
    val distanceMeters = if (observerLat != null && observerLon != null && pinTarget != null) {
        GeoDistance.haversineMeters(observerLat, observerLon, pinTarget.latitude, pinTarget.longitude)
    } else {
        null
    }
    val exceedsRange = distanceMeters != null && distanceMeters > maxSuggestedMeters
    val containerColor = if (exceedsRange) {
        FieldAmber.copy(alpha = 0.96f)
    } else {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.96f)
    }
    val contentColor = if (exceedsRange) {
        androidx.compose.ui.graphics.Color(0xFF2B1600)
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = containerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = "Mueve el mapa o toca el punto del avistamiento",
                color = contentColor,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val subtitle = when {
                distanceMeters == null -> "Sin señal GPS · se guardará la coordenada del pin"
                exceedsRange -> "A ${GeoDistance.formatDistance(distanceMeters)} · Supera rango sugerido (${maxSuggestedMeters.toInt()} m)"
                else -> "A ${GeoDistance.formatDistance(distanceMeters)} desde tu ubicación actual"
            }
            Text(
                text = subtitle,
                color = if (exceedsRange) contentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun OfflineMapView(
    styleJson: String,
    onMapReady: (MapLibreMap) -> Unit,
    onStyleLoaded: (Style) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mapView = remember {
        MapView(context).apply { onCreate(null) }
    }
    var mapInstance by remember { mutableStateOf<MapLibreMap?>(null) }

    DisposableEffect(lifecycleOwner, mapView) {
        var destroyed = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> if (!destroyed) mapView.onStart()
                Lifecycle.Event.ON_RESUME -> if (!destroyed) mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> if (!destroyed) mapView.onPause()
                Lifecycle.Event.ON_STOP -> if (!destroyed) mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> if (!destroyed) {
                    destroyed = true
                    mapView.onDestroy()
                }
                else -> Unit
            }
        }
        val curState = lifecycleOwner.lifecycle.currentState
        if (curState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            mapView.onStart()
        }
        if (curState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            mapView.onResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (!destroyed) {
                destroyed = true
                if (lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    mapView.onPause()
                }
                if (lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                    mapView.onStop()
                }
                mapView.onDestroy()
            }
        }
    }

    LaunchedEffect(mapView) {
        mapView.getMapAsync { map ->
            mapInstance = map
            onMapReady(map)
        }
    }

    LaunchedEffect(mapInstance, styleJson) {
        val map = mapInstance ?: return@LaunchedEffect
        map.setStyle(Style.Builder().fromJson(styleJson)) { style ->
            onStyleLoaded(style)
        }
    }

    AndroidView(
        factory = { mapView },
        modifier = Modifier.fillMaxSize(),
    )
}

private const val SRC_TRACK_ON = "src_track_on"
private const val SRC_TRACK_OFF = "src_track_off"
private const val SRC_OBS = "src_observations"
private const val SRC_ME = "src_current_location"
private const val SRC_PIN_LINK = "src_pin_link"

private fun initOverlayLayers(style: Style) {
    OfflineMapStyleBuilder.addSectorPolygonLayers(style)

    if (style.getSource(SRC_TRACK_ON) == null) {
        style.addSource(GeoJsonSource(SRC_TRACK_ON))
        style.addLayer(
            LineLayer("layer_track_on", SRC_TRACK_ON).withProperties(
                PropertyFactory.lineColor(Color.rgb(0, 112, 74)),
                PropertyFactory.lineWidth(5.5f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
    }

    if (style.getSource(SRC_TRACK_OFF) == null) {
        style.addSource(GeoJsonSource(SRC_TRACK_OFF))
        style.addLayer(
            LineLayer("layer_track_off", SRC_TRACK_OFF).withProperties(
                PropertyFactory.lineColor(Color.rgb(217, 45, 32)),
                PropertyFactory.lineWidth(5.5f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
    }

    if (style.getSource(SRC_OBS) == null) {
        style.addSource(GeoJsonSource(SRC_OBS))
        style.addLayer(
            CircleLayer("layer_observations", SRC_OBS).withProperties(
                PropertyFactory.circleColor(Color.rgb(212, 160, 23)),
                PropertyFactory.circleRadius(7f),
                PropertyFactory.circleStrokeColor(Color.WHITE),
                PropertyFactory.circleStrokeWidth(2f),
            ),
        )
    }

    if (style.getSource(SRC_ME) == null) {
        style.addSource(GeoJsonSource(SRC_ME))
        style.addLayer(
            CircleLayer("layer_me", SRC_ME).withProperties(
                PropertyFactory.circleColor(Color.rgb(179, 40, 45)),
                PropertyFactory.circleRadius(8.5f),
                PropertyFactory.circleStrokeColor(Color.WHITE),
                PropertyFactory.circleStrokeWidth(2.5f),
            ),
        )
    }

    if (style.getSource(SRC_PIN_LINK) == null) {
        style.addSource(GeoJsonSource(SRC_PIN_LINK))
        style.addLayer(
            LineLayer("layer_pin_link", SRC_PIN_LINK).withProperties(
                PropertyFactory.lineColor(Color.rgb(212, 160, 23)),
                PropertyFactory.lineWidth(3f),
                PropertyFactory.lineDasharray(arrayOf(2f, 2f)),
            ),
        )
    }

    OfflineMapStyleBuilder.addSectorLabelLayer(style)
}

private fun updateMapSources(
    style: Style,
    state: FieldMapUiState,
    isPlacingPin: Boolean,
    pinTargetLatLng: LatLng?,
) {
    val sector = state.surveyPackage?.sector
    OfflineMapStyleBuilder.updateSectorSources(
        style = style,
        sectorId = sector?.id,
        sectorName = sector?.name,
        sectorGeoJson = sector?.geoJsonGeometry,
    )

    val onFeatures = state.trackSegments
        .filter { it.onRoute && it.points.size >= 2 }
        .map { seg ->
            val line = LineString.fromLngLats(seg.points.map { Point.fromLngLat(it.lon, it.lat) })
            Feature.fromGeometry(line)
        }
    style.getSourceAs<GeoJsonSource>(SRC_TRACK_ON)?.setGeoJson(FeatureCollection.fromFeatures(onFeatures))

    val offFeatures = state.trackSegments
        .filter { !it.onRoute && it.points.size >= 2 }
        .map { seg ->
            val line = LineString.fromLngLats(seg.points.map { Point.fromLngLat(it.lon, it.lat) })
            Feature.fromGeometry(line)
        }
    style.getSourceAs<GeoJsonSource>(SRC_TRACK_OFF)?.setGeoJson(FeatureCollection.fromFeatures(offFeatures))

    val obsFeatures = state.observations.map { obs: Observation ->
        Feature.fromGeometry(Point.fromLngLat(obs.lon, obs.lat))
    }
    style.getSourceAs<GeoJsonSource>(SRC_OBS)?.setGeoJson(FeatureCollection.fromFeatures(obsFeatures))

    val myLat = state.liveStatus.lastLat
    val myLon = state.liveStatus.lastLon
    if (myLat != null && myLon != null) {
        style.getSourceAs<GeoJsonSource>(SRC_ME)?.setGeoJson(Point.fromLngLat(myLon, myLat))
    }

    if (isPlacingPin && myLat != null && myLon != null && pinTargetLatLng != null) {
        val linkLine = LineString.fromLngLats(
            listOf(
                Point.fromLngLat(myLon, myLat),
                Point.fromLngLat(pinTargetLatLng.longitude, pinTargetLatLng.latitude),
            ),
        )
        style.getSourceAs<GeoJsonSource>(SRC_PIN_LINK)?.setGeoJson(FeatureCollection.fromFeature(Feature.fromGeometry(linkLine)))
    } else {
        style.getSourceAs<GeoJsonSource>(SRC_PIN_LINK)?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
    }
}
