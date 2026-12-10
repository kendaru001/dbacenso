package org.dbacenso.field.ui.registration

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Pets
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import org.dbacenso.field.ui.theme.BrandBurgundy
import org.dbacenso.field.ui.theme.BrandGold
import org.dbacenso.field.ui.theme.FieldEmerald
import org.dbacenso.field.ui.theme.InstitutionalTopBarAccent
import org.dbacenso.field.ui.theme.LocalFieldThemeController
import org.dbacenso.field.ui.theme.institutionalTopBarColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RegistrationScreen(
    viewModel: RegistrationViewModel,
    onRegistered: () -> Unit,
    onCancel: (() -> Unit)? = null,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val themeController = LocalFieldThemeController.current
    val nameFocusRequester = remember { FocusRequester() }
    var qrError by remember { mutableStateOf<String?>(null) }
    var showManualSection by remember { mutableStateOf(false) }

    LaunchedEffect(state.registeredSuccess) {
        if (state.registeredSuccess) {
            onRegistered()
        }
    }

    LaunchedEffect(state.qrDetectedNotice) {
        if (state.qrDetectedNotice != null) {
            showManualSection = true
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    colors = institutionalTopBarColors(),
                    navigationIcon = {
                        if (onCancel != null) {
                            IconButton(onClick = onCancel) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Volver a sectores",
                                )
                            }
                        }
                    },
                    title = {
                        Text(
                            text = "Vinculación de Brigadista",
                            fontWeight = FontWeight.ExtraBold,
                        )
                    },
                    actions = {
                        IconButton(onClick = themeController.toggle) {
                            Icon(
                                imageVector = if (themeController.isNightOled) Icons.Default.LightMode else Icons.Default.DarkMode,
                                contentDescription = if (themeController.isNightOled) "Modo Día Solar" else "Modo Nocturno OLED",
                            )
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
                .padding(padding)
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (themeController.isNightOled) MaterialTheme.colorScheme.surface else BrandBurgundy,
                ),
                border = BorderStroke(2.dp, BrandGold),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Default.Pets,
                        contentDescription = null,
                        tint = BrandGold,
                        modifier = Modifier.size(52.dp),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "DBA Censo · Altamira",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = androidx.compose.ui.graphics.Color.White,
                    )
                    Text(
                        text = "Escribe tu nombre y escanea el QR de Railway/Vercel para activar automáticamente",
                        style = MaterialTheme.typography.bodySmall,
                        color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.9f),
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            OutlinedTextField(
                value = state.brigadistaName,
                onValueChange = viewModel::onBrigadistaNameChanged,
                label = { Text("Nombre del brigadista (para activar al escanear)") },
                leadingIcon = { Icon(Icons.Default.Badge, contentDescription = null) },
                singleLine = true,
                enabled = !state.isSubmitting,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(nameFocusRequester),
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Botón protagonista QR-First de 72.dp: si ya hay nombre, activa automáticamente al escanear
            Button(
                onClick = {
                    qrError = null
                    val scanner = GmsBarcodeScanning.getClient(context)
                    scanner.startScan()
                        .addOnSuccessListener { barcode ->
                            val raw = barcode.rawValue.orEmpty()
                            when (viewModel.handleScannedQr(raw)) {
                                is QrScanOutcome.AutoSubmitting -> {
                                    showManualSection = true
                                }
                                is QrScanOutcome.NeedsName -> {
                                    showManualSection = true
                                    runCatching { nameFocusRequester.requestFocus() }
                                }
                                QrScanOutcome.Invalid -> {
                                    qrError = "El código QR no contiene un token válido de DBA Censo."
                                }
                            }
                        }
                        .addOnFailureListener { exc ->
                            qrError = exc.localizedMessage ?: "No fue posible abrir el escáner QR."
                        }
                },
                enabled = !state.isSubmitting,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(72.dp),
            ) {
                if (state.isSubmitting) {
                    CircularProgressIndicator(
                        strokeWidth = 2.5.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(26.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "Activando dispositivo...",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                    )
                } else {
                    Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(28.dp))
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "Escanear QR de Brigadista",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                    )
                }
            }

            if (state.qrDetectedNotice != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = FieldEmerald.copy(alpha = 0.14f)),
                    border = BorderStroke(1.5.dp, FieldEmerald),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = FieldEmerald)
                        Text(
                            text = state.qrDetectedNotice.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            if (qrError != null || state.errorMessage != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = qrError ?: state.errorMessage.orEmpty(),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Sección colapsable para código manual de 6 caracteres y servidor
            TextButton(
                onClick = { showManualSection = !showManualSection },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.Keyboard, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (state.invitationToken.isNotBlank()) {
                        "Token ${state.invitationToken} · Editar o activar"
                    } else {
                        "Ingresar código manual y URL"
                    },
                    fontWeight = FontWeight.Bold,
                )
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = if (showManualSection) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                )
            }

            AnimatedVisibility(visible = showManualSection) {
                Card(
                    border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        OutlinedTextField(
                            value = state.invitationToken,
                            onValueChange = viewModel::onTokenChanged,
                            label = { Text("Código de brigadista (6 caracteres)") },
                            leadingIcon = { Icon(Icons.Default.VpnKey, contentDescription = null) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        OutlinedTextField(
                            value = state.serverUrl,
                            onValueChange = viewModel::onServerUrlChanged,
                            label = { Text("URL del Servidor API") },
                            leadingIcon = { Icon(Icons.Default.Link, contentDescription = null) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        OutlinedButton(
                            onClick = viewModel::submit,
                            enabled = !state.isSubmitting,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp),
                        ) {
                            if (state.isSubmitting) {
                                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                            } else {
                                Text("Activar Dispositivo", style = MaterialTheme.typography.titleMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}
