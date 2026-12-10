package org.dbacenso.field.ui.packages

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import org.dbacenso.field.domain.geo.DetectedSectorMatch
import org.dbacenso.field.domain.model.SurveyPackage
import org.dbacenso.field.domain.model.SurveySession
import org.dbacenso.field.domain.model.SyncState
import org.dbacenso.field.domain.model.TravelMode
import org.dbacenso.field.ui.theme.FieldAmber
import org.dbacenso.field.ui.theme.FieldEmerald
import org.dbacenso.field.ui.theme.InstitutionalTopBarAccent
import org.dbacenso.field.ui.theme.LocalFieldThemeController
import org.dbacenso.field.ui.theme.institutionalTopBarColors
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PackagesScreen(
    viewModel: PackagesViewModel,
    onOpenSession: (String) -> Unit,
    onOpenQrScanner: () -> Unit,
    onDeviceRevoked: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var selectedTab by remember { mutableIntStateOf(0) }
    val themeController = LocalFieldThemeController.current
    val context = LocalContext.current
    val fusedClient = remember(context) { LocationServices.getFusedLocationProviderClient(context) }
    var activeCancellation by remember { mutableStateOf<CancellationTokenSource?>(null) }
    var hasAutoLocated by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            activeCancellation?.cancel()
            activeCancellation = null
        }
    }

    @SuppressLint("MissingPermission")
    fun requestCurrentGps() {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            viewModel.setLocatingState(false, "Permiso de ubicación necesario para detectar tu colonia.")
            return
        }
        viewModel.setLocatingState(true, null)
        activeCancellation?.cancel()
        val cts = CancellationTokenSource()
        activeCancellation = cts
        fusedClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token)
            .addOnSuccessListener { loc ->
                if (loc != null) {
                    viewModel.updateCurrentLocation(loc.latitude, loc.longitude, loc.accuracy)
                } else {
                    fusedClient.lastLocation
                        .addOnSuccessListener { lastLoc ->
                            if (lastLoc != null) {
                                viewModel.updateCurrentLocation(lastLoc.latitude, lastLoc.longitude, lastLoc.accuracy)
                            } else {
                                viewModel.setLocatingState(false, "Enciende el GPS y vuelve a intentar detectar tu colonia.")
                            }
                        }
                        .addOnFailureListener {
                            viewModel.setLocatingState(false, "No se pudo leer la ubicación GPS.")
                        }
                }
            }
            .addOnFailureListener {
                fusedClient.lastLocation
                    .addOnSuccessListener { lastLoc ->
                        if (lastLoc != null) {
                            viewModel.updateCurrentLocation(lastLoc.latitude, lastLoc.longitude, lastLoc.accuracy)
                        } else {
                            viewModel.setLocatingState(false, "Error al consultar GPS. Verifica señal y permisos.")
                        }
                    }
                    .addOnFailureListener {
                        viewModel.setLocatingState(false, "Error al consultar GPS. Verifica señal y permisos.")
                    }
            }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            requestCurrentGps()
        } else {
            viewModel.setLocatingState(false, "Permiso de ubicación denegado.")
        }
    }

    fun detectLocationWithPermission() {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (fine || coarse) {
            requestCurrentGps()
        } else {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
            )
        }
    }

    LaunchedEffect(state.availablePackages.size) {
        if (state.availablePackages.isNotEmpty() && !hasAutoLocated) {
            val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (fine || coarse) {
                hasAutoLocated = true
                requestCurrentGps()
            }
        }
    }

    LaunchedEffect(state.deviceRevoked) {
        if (state.deviceRevoked) {
            onDeviceRevoked()
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    colors = institutionalTopBarColors(),
                    title = {
                        Column {
                            Text(
                                text = "Sectores DBA · Altamira",
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (state.campaignName.isNotBlank()) {
                                Text(
                                    text = "${state.campaignName} · ${state.groupName}",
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
                        }
                    },
                    actions = {
                        IconButton(onClick = onOpenQrScanner) {
                            Icon(
                                imageVector = Icons.Default.QrCodeScanner,
                                contentDescription = "Escanear QR / Cambiar token",
                            )
                        }
                        IconButton(onClick = themeController.toggle) {
                            Icon(
                                imageVector = if (themeController.isNightOled) Icons.Default.LightMode else Icons.Default.DarkMode,
                                contentDescription = if (themeController.isNightOled) "Modo Día Solar" else "Modo Nocturno OLED",
                            )
                        }
                        IconButton(
                            onClick = viewModel::refreshCatalog,
                            enabled = !state.isRefreshing,
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Actualizar sectores")
                        }
                        IconButton(
                            onClick = viewModel::syncPendingSessions,
                            enabled = !state.isSyncing,
                        ) {
                            Icon(Icons.Default.CloudSync, contentDescription = "Sincronizar pendientes")
                        }
                    },
                )
                InstitutionalTopBarAccent()
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (state.isRefreshing || state.isSyncing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (state.statusBanner != null) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (state.statusIsError) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = state.statusBanner.orEmpty(),
                        color = if (state.statusIsError) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            val tabs = listOf(
                "Sectores" to state.availablePackages.size,
                "Activos" to state.activeSessions.size,
                "Listos" to state.completedSessions.size,
            )
            TabRow(selectedTabIndex = selectedTab) {
                tabs.forEachIndexed { index, (label, count) ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "($count)",
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                )
                            }
                        },
                    )
                }
            }

            when (selectedTab) {
                0 -> PackageList(
                    packages = state.availablePackages,
                    detectedSector = state.detectedSector,
                    isLocating = state.isLocatingSector,
                    locationHint = state.locationHint,
                    onDetectLocation = ::detectLocationWithPermission,
                    onStart = { pkg ->
                        viewModel.startNewSession(pkg, TravelMode.WALKING, onOpenSession)
                    },
                )
                1 -> SessionList(
                    sessions = state.activeSessions,
                    isActiveTab = true,
                    onOpenSession = onOpenSession,
                )
                else -> SessionList(
                    sessions = state.completedSessions,
                    isActiveTab = false,
                    onOpenSession = onOpenSession,
                )
            }
        }
    }
}

@Composable
private fun AutoDetectLocationCard(
    detectedSector: DetectedSectorMatch?,
    isLocating: Boolean,
    locationHint: String?,
    onDetectLocation: () -> Unit,
    onStartDetected: (SurveyPackage) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = when {
                detectedSector?.isInside == true -> FieldEmerald.copy(alpha = 0.14f)
                detectedSector != null -> FieldAmber.copy(alpha = 0.14f)
                else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    color = when {
                        detectedSector?.isInside == true -> FieldEmerald
                        detectedSector != null -> FieldAmber
                        else -> MaterialTheme.colorScheme.primary
                    },
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        text = when {
                            detectedSector?.isInside == true -> "ESTÁS EN ESTA COLONIA"
                            detectedSector != null -> "MÁS CERCANA (${detectedSector.distanceMeters.roundToInt()} m)"
                            else -> "UBICACIÓN ACTUAL"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = androidx.compose.ui.graphics.Color.White,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }

                IconButton(
                    onClick = onDetectLocation,
                    enabled = !isLocating,
                    modifier = Modifier.size(34.dp),
                ) {
                    if (isLocating) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            imageVector = Icons.Default.MyLocation,
                            contentDescription = "Detectar mi colonia por GPS",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            if (detectedSector != null) {
                val pkg = detectedSector.surveyPackage
                Text(
                    text = pkg.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                if (!pkg.sector.locality.isNullOrBlank()) {
                    Text(
                        text = "${pkg.sector.locality} · Adaptación automática activa al caminar",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Button(
                    onClick = { onStartDetected(pkg) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (detectedSector.isInside) FieldEmerald else MaterialTheme.colorScheme.primary,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Text(" Iniciar Recorrido Aquí", fontWeight = FontWeight.Bold)
                }
            } else {
                Text(
                    text = locationHint ?: "Detecta automáticamente en qué colonia de Altamira te encuentras sin buscar en la lista.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = onDetectLocation,
                    enabled = !isLocating,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.MyLocation, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isLocating) "Ubicando colonia..." else "Detectar mi colonia por GPS",
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
private fun PackageList(
    packages: List<SurveyPackage>,
    detectedSector: DetectedSectorMatch?,
    isLocating: Boolean,
    locationHint: String?,
    onDetectLocation: () -> Unit,
    onStart: (SurveyPackage) -> Unit,
) {
    if (packages.isEmpty()) {
        EmptyState("No hay sectores asignados. Toca el ícono de actualizar.")
        return
    }
    var searchQuery by remember { mutableStateOf("") }
    val filtered = remember(packages, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) {
            packages
        } else {
            packages.filter { pkg ->
                pkg.name.lowercase().contains(q) ||
                    pkg.sector.code.lowercase().contains(q) ||
                    (pkg.sector.locality?.lowercase()?.contains(q) == true)
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        AutoDetectLocationCard(
            detectedSector = detectedSector,
            isLocating = isLocating,
            locationHint = locationHint,
            onDetectLocation = onDetectLocation,
            onStartDetected = onStart,
        )

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Buscar colonia, ejido o AGEB...") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(Icons.Default.Close, contentDescription = "Limpiar búsqueda")
                    }
                }
            },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        )

        if (filtered.isEmpty()) {
            EmptyState("No se encontraron colonias para \"$searchQuery\".")
            return
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(filtered, key = { it.id }) { pkg ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = pkg.name,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            AssistChip(
                                onClick = {},
                                label = { Text(pkg.sector.zoneType.displayLabel) },
                            )
                        }
                        if (!pkg.sector.locality.isNullOrBlank()) {
                            Text(
                                text = "Localidad: ${pkg.sector.locality}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = "GPS: cada ${pkg.sector.gpsMinIntervalSec}s / ${pkg.sector.gpsMinDistanceMeters.toInt()}m · Buffer ${pkg.sector.routeBufferMeters.toInt()}m",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = { onStart(pkg) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Text(" Iniciar Recorrido")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionList(
    sessions: List<SurveySession>,
    isActiveTab: Boolean,
    onOpenSession: (String) -> Unit,
) {
    if (sessions.isEmpty()) {
        EmptyState(if (isActiveTab) "No tienes recorridos en curso." else "No hay recorridos finalizados.")
        return
    }
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(sessions, key = { it.sessionId }) { sess ->
            Card(
                onClick = { if (isActiveTab) onOpenSession(sess.sessionId) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = sess.sectorName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = when (sess.syncState) {
                                SyncState.IN_PROGRESS -> "En curso"
                                SyncState.PENDING_SYNC -> "Pendiente"
                                SyncState.SYNCED -> "Enviada"
                                SyncState.REJECTED -> "Rechazada"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (sess.syncState == SyncState.REJECTED) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            maxLines = 1,
                        )
                    }
                    Text(
                        text = "${sess.zoneType.displayLabel} · Inicio: ${sess.startedAtIso}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!sess.lastError.isNullOrBlank()) {
                        Text(
                            text = sess.lastError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyState(message: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.DirectionsWalk,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
