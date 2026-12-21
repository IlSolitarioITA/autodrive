package com.autodrive.phone.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autodrive.phone.data.BondedBtDevice
import com.autodrive.phone.data.CarBluetoothSettings
import com.autodrive.phone.data.PhoneSettings
import com.autodrive.phone.network.PhoneConnectionState
import com.autodrive.phone.network.ProxyServerState
import com.autodrive.phone.network.WifiLinkStatus
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.phone.ota.PhoneOtaState
import com.autodrive.phone.ota.PhoneOtaStatus
import com.autodrive.protocol.PlaceCategory
import com.autodrive.protocol.SavedPlace
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhonePhase1Screen(
    settingsFlow: Flow<PhoneSettings>,
    carBluetoothFlow: StateFlow<CarBluetoothSettings>,
    bondedBtDevices: List<BondedBtDevice>,
    carBtConnected: Boolean,
    ignoringBatteryOptimizations: Boolean = true,
    connectionStateFlow: StateFlow<PhoneConnectionState>,
    proxyStateFlow: StateFlow<ProxyServerState>,
    mediaBridgeActiveFlow: StateFlow<Boolean>,
    placesFlow: StateFlow<List<SavedPlace>>,
    otaStateFlow: StateFlow<PhoneOtaState>,
    onToggleAutoCarBt: (Boolean) -> Unit,
    onToggleTargetCarBtDevice: (BondedBtDevice) -> Unit,
    onRefreshBondedBtDevices: () -> Unit,
    onRequestIgnoreBatteryOptimizations: () -> Unit = {},
    onSaveConfig: (ssid: String, passphrase: String, hostOverride: String, useExistingWifi: Boolean) -> Unit,
    onStartService: (ssid: String, passphrase: String, hostOverride: String, useExistingWifi: Boolean) -> Unit,
    onStopService: () -> Unit,
    onSendDestination: (String) -> Unit,
    onSendPlace: (SavedPlace) -> Unit,
    onSaveHome: (String) -> Unit,
    onSaveWork: (String) -> Unit,
    onSaveOtaRepo: (String) -> Unit,
    onSaveTomTomApiKey: (String) -> Unit = {},
    onCheckOtaUpdates: (String) -> Unit,
    onInstallPhoneUpdate: () -> Unit,
    onRequestPermissions: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onOpenNotificationAccess: () -> Unit,
    hasLastCrash: Boolean = false,
    onCopyLastCrash: () -> Unit = {},
) {
    val savedSettings by settingsFlow.collectAsState(initial = PhoneSettings())
    val carBtSettings by carBluetoothFlow.collectAsState()
    val state by connectionStateFlow.collectAsState()
    val proxyState by proxyStateFlow.collectAsState()
    val mediaBridgeActive by mediaBridgeActiveFlow.collectAsState()
    val places by placesFlow.collectAsState()
    val otaState by otaStateFlow.collectAsState()

    var destinationInput by remember { mutableStateOf("") }
    var otaRepoInput by remember { mutableStateOf("") }
    var otaRepoInitialized by remember { mutableStateOf(false) }
    var tomtomKeyInput by remember { mutableStateOf("") }
    var tomtomKeyInitialized by remember { mutableStateOf(false) }

    LaunchedEffect(savedSettings.otaRepoUrl) {
        if (!otaRepoInitialized && savedSettings.otaRepoUrl.isNotBlank()) {
            otaRepoInput = savedSettings.otaRepoUrl
            otaRepoInitialized = true
        }
    }

    LaunchedEffect(savedSettings.tomtomApiKey) {
        if (!tomtomKeyInitialized && savedSettings.tomtomApiKey.isNotBlank()) {
            tomtomKeyInput = savedSettings.tomtomApiKey
            tomtomKeyInitialized = true
        }
    }

    var ssid by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var hostOverride by remember { mutableStateOf("") }
    var useExistingWifi by remember { mutableStateOf(false) }
    var showQrScanner by remember { mutableStateOf(false) }
    var initializedFromStore by remember { mutableStateOf(false) }
    var wifiCardExpanded by remember { mutableStateOf(true) }

    LaunchedEffect(savedSettings) {
        if (!initializedFromStore &&
            (savedSettings.wifiSsid.isNotBlank() ||
                savedSettings.wifiPassphrase.isNotBlank() ||
                savedSettings.useExistingWifi)
        ) {
            ssid = savedSettings.wifiSsid
            passphrase = savedSettings.wifiPassphrase
            hostOverride = savedSettings.hostIpOverride
            useExistingWifi = savedSettings.useExistingWifi
            wifiCardExpanded = savedSettings.wifiSsid.isBlank()
            initializedFromStore = true
        }
    }

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val heartbeatAge = state.lastHeartbeatReceivedMs?.let { last ->
        "${((nowMs - last).coerceAtLeast(0L)) / 1000L}s fa"
    } ?: "—"

    val textFieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = PhoneAutomotivePalette.AccentCyan,
        unfocusedBorderColor = PhoneAutomotivePalette.GlassBorderColor,
        focusedLabelColor = PhoneAutomotivePalette.AccentCyan,
        unfocusedLabelColor = PhoneAutomotivePalette.TextMuted,
        focusedTextColor = PhoneAutomotivePalette.TextPrimary,
        unfocusedTextColor = PhoneAutomotivePalette.TextPrimary,
        cursorColor = PhoneAutomotivePalette.AccentCyan,
        focusedContainerColor = Color(0xFF0F131B),
        unfocusedContainerColor = Color(0xFF0F131B),
    )

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = PhoneAutomotivePalette.CarbonBackground,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. Modern Header (single-line title + logo + Permessi badge)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    AutoDriveBrandBadge(modifier = Modifier.size(36.dp))
                    Text(
                        text = "AutoDrive",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = PhoneAutomotivePalette.TextPrimary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }

                Surface(
                    onClick = onRequestPermissions,
                    shape = PhoneAutomotivePalette.PillShape,
                    color = PhoneAutomotivePalette.CardSurface,
                    border = PhoneAutomotivePalette.GlassBorder,
                ) {
                    Text(
                        text = "Permessi",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = PhoneAutomotivePalette.AccentCyan,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }

            // Top OTA update banner for Phone app when a newer GitHub Release is available
            val phoneUpdate = otaState.phoneUpdateAvailable
            if (phoneUpdate != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = PhoneAutomotivePalette.CardShape,
                    color = Color(0xFF132A45),
                    border = BorderStroke(1.dp, PhoneAutomotivePalette.AccentCyan.copy(alpha = 0.65f)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Nuovo aggiornamento disponibile: v${phoneUpdate.versionName}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        otaState.phoneUpdateMessage?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = PhoneAutomotivePalette.TextSecondary,
                            )
                        }
                        if (otaState.phoneUpdateDownloading) {
                            LinearProgressIndicator(
                                progress = { otaState.phoneUpdateProgress },
                                color = PhoneAutomotivePalette.AccentCyan,
                                trackColor = Color.White.copy(alpha = 0.16f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp),
                            )
                        }
                        Button(
                            onClick = onInstallPhoneUpdate,
                            enabled = !otaState.phoneUpdateDownloading,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = PhoneAutomotivePalette.AccentBlue,
                                contentColor = Color.White,
                            ),
                        ) {
                            Text(
                                text = if (otaState.phoneUpdateDownloading) {
                                    "Download in corso..."
                                } else {
                                    "Aggiorna AutoDrive Telefono"
                                },
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }

            // 2. Hero Card: Live Connection Status + QR Scan + Connect/Disconnect
            ConnectionHeroCard(
                state = state,
                proxyState = proxyState,
                heartbeatAge = heartbeatAge,
                canConnect = useExistingWifi || ssid.isNotBlank(),
                onScanQr = { showQrScanner = true },
                onConnect = {
                    onSaveConfig(ssid, passphrase, hostOverride, useExistingWifi)
                    onStartService(ssid, passphrase, hostOverride, useExistingWifi)
                },
                onDisconnect = onStopService,
            )

            // 2b. Compact Target Car Bluetooth Auto-Start/Stop Section
            DarkAutomotiveCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Bluetooth Auto per avvio automatico",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = PhoneAutomotivePalette.TextPrimary,
                            )
                            val btStatusLine = when {
                                !carBtSettings.autoTriggerEnabled ->
                                    "Stato BT Auto: Avvio automatico disattivato (usa Collega ora)"
                                carBtConnected && state.wsStatus == WsClientStatus.CONNECTED ->
                                    "Stato BT Auto: Connesso → Collegato al tablet"
                                carBtConnected && state.serviceRunning ->
                                    "Stato BT Auto: Connesso → Ricerca avviata"
                                carBtConnected ->
                                    "Stato BT Auto: Connesso → Avvio ricerca..."
                                state.serviceRunning ->
                                    "Stato BT Auto: Ricerca manuale attiva"
                                else ->
                                    "Stato BT Auto: In attesa di ${carBtSettings.targetDisplayLabel}"
                            }
                            Text(
                                text = btStatusLine,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (carBtConnected || state.serviceRunning) {
                                    PhoneAutomotivePalette.AccentCyan
                                } else {
                                    PhoneAutomotivePalette.TextSecondary
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val diagLine = listOf(
                                carBtSettings.lastBtEventSummary,
                                carBtSettings.lastAttemptStatus,
                            ).filter { it.isNotBlank() }.joinToString(" → ")
                            if (diagLine.isNotBlank()) {
                                Text(
                                    text = diagLine,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = PhoneAutomotivePalette.TextMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Surface(
                            onClick = onRefreshBondedBtDevices,
                            shape = PhoneAutomotivePalette.PillShape,
                            color = Color.White.copy(alpha = 0.06f),
                        ) {
                            Text(
                                text = "Aggiorna",
                                style = MaterialTheme.typography.labelSmall,
                                color = PhoneAutomotivePalette.AccentCyan,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Avvia e ferma ricerca automaticamente col Bluetooth auto",
                            style = MaterialTheme.typography.bodySmall,
                            color = PhoneAutomotivePalette.TextPrimary,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                        )
                        Switch(
                            checked = carBtSettings.autoTriggerEnabled,
                            onCheckedChange = onToggleAutoCarBt,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = PhoneAutomotivePalette.AccentBlue,
                            ),
                        )
                    }

                    if (bondedBtDevices.isEmpty()) {
                        Text(
                            text = "Nessun dispositivo Bluetooth abbinato visibile. Concedi il permesso Bluetooth o abbina l'auto dalle Impostazioni.",
                            style = MaterialTheme.typography.bodySmall,
                            color = PhoneAutomotivePalette.TextMuted,
                        )
                    } else {
                        val selectedAddrs = carBtSettings.selectedDevices.map { it.address.uppercase() }.toSet()
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (dev in bondedBtDevices) {
                                val isSelected = dev.address.uppercase() in selectedAddrs
                                Surface(
                                    onClick = { onToggleTargetCarBtDevice(dev) },
                                    shape = PhoneAutomotivePalette.PillShape,
                                    color = if (isSelected) {
                                        PhoneAutomotivePalette.AccentBlue
                                    } else {
                                        Color.White.copy(alpha = 0.06f)
                                    },
                                    border = BorderStroke(
                                        1.dp,
                                        if (isSelected) {
                                            PhoneAutomotivePalette.AccentCyan
                                        } else {
                                            PhoneAutomotivePalette.GlassBorderColor
                                        },
                                    ),
                                ) {
                                    Text(
                                        text = if (isSelected) "✓ ${dev.name}" else dev.name,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    )
                                }
                            }
                        }
                    }

                    if (!ignoringBatteryOptimizations) {
                        OutlinedButton(
                            onClick = onRequestIgnoreBatteryOptimizations,
                            shape = PhoneAutomotivePalette.ButtonShape,
                            border = BorderStroke(1.dp, PhoneAutomotivePalette.AccentCyan.copy(alpha = 0.65f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Disattiva ottimizzazione batteria",
                                color = PhoneAutomotivePalette.AccentCyan,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }

            // 3. Collapsible Wi-Fi Credentials Card
            DarkAutomotiveCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { wifiCardExpanded = !wifiCardExpanded },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Credenziali Wi-Fi Tablet",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = PhoneAutomotivePalette.TextPrimary,
                        )
                        val summary = when {
                            useExistingWifi && ssid.isBlank() -> "Usa Wi-Fi già connesso"
                            ssid.isNotBlank() -> "$ssid${if (hostOverride.isNotBlank()) " • $hostOverride" else ""}"
                            else -> "Nessuna rete configurata"
                        }
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = PhoneAutomotivePalette.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Surface(
                        shape = PhoneAutomotivePalette.PillShape,
                        color = Color.White.copy(alpha = 0.06f),
                    ) {
                        Text(
                            text = if (wifiCardExpanded) "Nascondi" else "Modifica",
                            style = MaterialTheme.typography.labelMedium,
                            color = PhoneAutomotivePalette.AccentCyan,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }

                AnimatedVisibility(visible = wifiCardExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedTextField(
                            value = ssid,
                            onValueChange = { ssid = it },
                            label = { Text("SSID Wi-Fi Tablet") },
                            singleLine = true,
                            colors = textFieldColors,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = passphrase,
                            onValueChange = { passphrase = it },
                            label = { Text("Passphrase") },
                            singleLine = true,
                            colors = textFieldColors,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = hostOverride,
                            onValueChange = { hostOverride = it },
                            label = { Text("IP Tablet (opzionale, default auto / 192.168.49.1)") },
                            singleLine = true,
                            colors = textFieldColors,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Usa Wi-Fi già connesso",
                                style = MaterialTheme.typography.bodyMedium,
                                color = PhoneAutomotivePalette.TextPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = useExistingWifi,
                                onCheckedChange = { checked ->
                                    useExistingWifi = checked
                                    onSaveConfig(ssid, passphrase, hostOverride, checked)
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = PhoneAutomotivePalette.CarbonBackground,
                                    checkedTrackColor = PhoneAutomotivePalette.AccentCyan,
                                ),
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                onSaveConfig(ssid, passphrase, hostOverride, useExistingWifi)
                                if (ssid.isNotBlank()) wifiCardExpanded = false
                            },
                            shape = PhoneAutomotivePalette.ButtonShape,
                            border = BorderStroke(1.dp, PhoneAutomotivePalette.AccentCyan.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Salva Credenziali", color = PhoneAutomotivePalette.AccentCyan)
                        }
                    }
                }
            }

            // 4. Media & Notifications Bridge Card
            DarkAutomotiveCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Media & Notifiche",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = PhoneAutomotivePalette.TextPrimary,
                        )
                        Text(
                            text = if (mediaBridgeActive) {
                                "Bridge attivo: controlli musica e risposte rapide pronti"
                            } else {
                                "Accesso notifiche richiesto per musica e messaggi"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = PhoneAutomotivePalette.TextSecondary,
                        )
                    }
                    StatusPill(
                        label = if (mediaBridgeActive) "Attivo" else "Richiesto",
                        color = if (mediaBridgeActive) PhoneAutomotivePalette.StatusOnline else PhoneAutomotivePalette.ErrorRed,
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onOpenNotificationAccess,
                    shape = PhoneAutomotivePalette.ButtonShape,
                    border = PhoneAutomotivePalette.GlassBorder,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Impostazioni Accesso Notifiche & Media",
                        color = PhoneAutomotivePalette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // 5. Send Destination to Car Card (full-width primary button + Casa/Lavoro below)
            DarkAutomotiveCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Invia destinazione all'auto",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = PhoneAutomotivePalette.TextPrimary,
                )
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = destinationInput,
                    onValueChange = { destinationInput = it },
                    label = { Text("Indirizzo, luogo o link Google Maps") },
                    singleLine = true,
                    colors = textFieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = {
                        if (destinationInput.isNotBlank()) {
                            onSendDestination(destinationInput)
                            destinationInput = ""
                        }
                    },
                    enabled = destinationInput.isNotBlank(),
                    shape = PhoneAutomotivePalette.ButtonShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PhoneAutomotivePalette.AccentBlue,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text("Invia all'auto", fontWeight = FontWeight.SemiBold)
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            if (destinationInput.isNotBlank()) {
                                onSaveHome(destinationInput)
                                destinationInput = ""
                            }
                        },
                        enabled = destinationInput.isNotBlank(),
                        shape = PhoneAutomotivePalette.ButtonShape,
                        border = PhoneAutomotivePalette.GlassBorder,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Salva Casa", maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = {
                            if (destinationInput.isNotBlank()) {
                                onSaveWork(destinationInput)
                                destinationInput = ""
                            }
                        },
                        enabled = destinationInput.isNotBlank(),
                        shape = PhoneAutomotivePalette.ButtonShape,
                        border = PhoneAutomotivePalette.GlassBorder,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Salva Lavoro", maxLines = 1, softWrap = false)
                    }
                }

                val home = places.firstOrNull { it.category == PlaceCategory.HOME }
                val work = places.firstOrNull { it.category == PlaceCategory.WORK }
                if (home != null || work != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (home != null) {
                            OutlinedButton(
                                onClick = { onSendPlace(home) },
                                shape = PhoneAutomotivePalette.ButtonShape,
                                border = BorderStroke(1.dp, PhoneAutomotivePalette.AccentCyan.copy(alpha = 0.4f)),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    text = "Vai a Casa",
                                    color = PhoneAutomotivePalette.AccentCyan,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                        if (work != null) {
                            OutlinedButton(
                                onClick = { onSendPlace(work) },
                                shape = PhoneAutomotivePalette.ButtonShape,
                                border = BorderStroke(1.dp, PhoneAutomotivePalette.AccentCyan.copy(alpha = 0.4f)),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    text = "Vai al Lavoro",
                                    color = PhoneAutomotivePalette.AccentCyan,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Preferiti sincronizzati: ${places.size} • Puoi anche condividere un luogo da Google Maps.",
                    style = MaterialTheme.typography.bodySmall,
                    color = PhoneAutomotivePalette.TextMuted,
                )
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = tomtomKeyInput,
                        onValueChange = { tomtomKeyInput = it },
                        label = { Text("TomTom API Key (gratuita per traffico/lavori)") },
                        singleLine = true,
                        colors = textFieldColors,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = { onSaveTomTomApiKey(tomtomKeyInput) },
                        shape = PhoneAutomotivePalette.ButtonShape,
                        border = PhoneAutomotivePalette.GlassBorder,
                    ) {
                        Text("Salva", maxLines = 1, softWrap = false)
                    }
                }
            }

            // 6. GitHub OTA Updates Card
            DarkAutomotiveCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Aggiornamenti OTA GitHub",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = PhoneAutomotivePalette.TextPrimary,
                    )
                    StatusPill(
                        label = otaState.status.name,
                        color = when (otaState.status) {
                            PhoneOtaStatus.COMPLETED, PhoneOtaStatus.UP_TO_DATE -> PhoneAutomotivePalette.StatusOnline
                            PhoneOtaStatus.ERROR -> PhoneAutomotivePalette.ErrorRed
                            else -> PhoneAutomotivePalette.AccentCyan
                        },
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = otaRepoInput,
                    onValueChange = { otaRepoInput = it },
                    label = { Text("Repository GitHub (es. utente/autodrive)") },
                    singleLine = true,
                    colors = textFieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { onSaveOtaRepo(otaRepoInput) },
                        shape = PhoneAutomotivePalette.ButtonShape,
                        border = PhoneAutomotivePalette.GlassBorder,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Salva Repo", maxLines = 1, softWrap = false)
                    }
                    Button(
                        onClick = {
                            onSaveOtaRepo(otaRepoInput)
                            onCheckOtaUpdates(otaRepoInput)
                        },
                        enabled = otaRepoInput.isNotBlank() &&
                            otaState.status != PhoneOtaStatus.CHECKING &&
                            otaState.status != PhoneOtaStatus.DOWNLOADING &&
                            otaState.status != PhoneOtaStatus.TRANSFERRING,
                        shape = PhoneAutomotivePalette.ButtonShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PhoneAutomotivePalette.AccentBlue,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Controlla OTA", maxLines = 1, softWrap = false)
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = otaState.statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = PhoneAutomotivePalette.TextSecondary,
                )
                if (otaState.tabletVersionRaw != null) {
                    Text(
                        text = "Tablet: ${otaState.tabletVersionRaw} • Remoto: ${otaState.remoteVersionName ?: "—"}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = PhoneAutomotivePalette.TextMuted,
                    )
                }
                Text(
                    text = "Telefono locale: v${otaState.phoneLocalVersionName} (${otaState.phoneLocalVersionCode})",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = PhoneAutomotivePalette.TextMuted,
                )
                if (otaState.status == PhoneOtaStatus.DOWNLOADING) {
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { otaState.downloadProgress },
                        color = PhoneAutomotivePalette.AccentCyan,
                        trackColor = Color.White.copy(alpha = 0.12f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(PhoneAutomotivePalette.PillShape),
                    )
                }
                if (otaState.status == PhoneOtaStatus.TRANSFERRING) {
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { otaState.transferProgress },
                        color = PhoneAutomotivePalette.StatusOnline,
                        trackColor = Color.White.copy(alpha = 0.12f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(PhoneAutomotivePalette.PillShape),
                    )
                }

                val phoneUpdate = otaState.phoneUpdateAvailable
                if (phoneUpdate != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = onInstallPhoneUpdate,
                        enabled = !otaState.phoneUpdateDownloading,
                        shape = PhoneAutomotivePalette.ButtonShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PhoneAutomotivePalette.AccentCyan,
                            contentColor = PhoneAutomotivePalette.CarbonBackground,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Text(
                            text = if (otaState.phoneUpdateDownloading) {
                                "Download App Telefono..."
                            } else {
                                "Aggiorna App Telefono (v${phoneUpdate.versionName})"
                            },
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                if (otaState.phoneUpdateDownloading) {
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { otaState.phoneUpdateProgress },
                        color = PhoneAutomotivePalette.AccentCyan,
                        trackColor = Color.White.copy(alpha = 0.12f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(PhoneAutomotivePalette.PillShape),
                    )
                }
                otaState.phoneUpdateMessage?.let { msg ->
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = PhoneAutomotivePalette.AccentCyan,
                    )
                }
            }

            // 7. Crash Diagnostics Card (visible only if last_crash.txt exists)
            if (hasLastCrash) {
                DarkAutomotiveCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Diagnostica Crash",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = PhoneAutomotivePalette.ErrorRed,
                            )
                            Text(
                                text = "È stato salvato lo stacktrace dell'ultimo arresto anomalo.",
                                style = MaterialTheme.typography.bodySmall,
                                color = PhoneAutomotivePalette.TextSecondary,
                            )
                        }
                        OutlinedButton(
                            onClick = onCopyLastCrash,
                            shape = PhoneAutomotivePalette.ButtonShape,
                            border = BorderStroke(1.dp, PhoneAutomotivePalette.ErrorRed.copy(alpha = 0.65f)),
                        ) {
                            Text(
                                text = "Copia ultimo crash",
                                color = PhoneAutomotivePalette.ErrorRed,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showQrScanner) {
        QrScannerDialog(
            onQrScanned = { scanned ->
                ssid = scanned.ssid
                passphrase = scanned.pass
                hostOverride = scanned.ip
                onSaveConfig(scanned.ssid, scanned.pass, scanned.ip, useExistingWifi)
                wifiCardExpanded = false
                showQrScanner = false
            },
            onRequestCameraPermission = onRequestCameraPermission,
            onDismiss = { showQrScanner = false },
        )
    }
}

@Composable
private fun ConnectionHeroCard(
    state: PhoneConnectionState,
    proxyState: ProxyServerState,
    heartbeatAge: String,
    canConnect: Boolean,
    onScanQr: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val isConnected = state.wsStatus == WsClientStatus.CONNECTED
    val isSearching = state.wsStatus == WsClientStatus.CONNECTING ||
        state.wsStatus == WsClientStatus.RECONNECTING ||
        state.wifiStatus == WifiLinkStatus.CONNECTING

    val statusLabel = when {
        isConnected -> "Connesso"
        isSearching -> "In ricerca..."
        else -> "Disconnesso"
    }
    val statusColor = when {
        isConnected -> PhoneAutomotivePalette.StatusOnline
        isSearching -> PhoneAutomotivePalette.StatusSearching
        else -> PhoneAutomotivePalette.StatusOffline
    }

    val pulse = rememberInfiniteTransition(label = "heroStatusPulse")
    val haloAlpha by pulse.animateFloat(
        initialValue = if (isConnected || isSearching) 0.18f else 0.08f,
        targetValue = if (isConnected || isSearching) 0.55f else 0.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_300, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "haloAlpha",
    )

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = PhoneAutomotivePalette.CardShape,
        color = PhoneAutomotivePalette.CardSurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (isConnected) {
                PhoneAutomotivePalette.StatusOnline.copy(alpha = 0.35f)
            } else {
                PhoneAutomotivePalette.AccentCyan.copy(alpha = 0.22f)
            },
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            Color(0xFF172133),
                            PhoneAutomotivePalette.CardSurface,
                        ),
                    ),
                )
                .padding(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(statusColor.copy(alpha = haloAlpha)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(16.dp)
                                .clip(CircleShape)
                                .background(statusColor),
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = PhoneAutomotivePalette.TextPrimary,
                        )
                        Text(
                            text = if (isConnected) {
                                "${state.peerName ?: "AutoDrive Tablet"} • Ping $heartbeatAge"
                            } else if (isSearching) {
                                "Connessione a ${state.wifiGatewayIp}..."
                            } else {
                                "Inquadra il QR sul tablet o premi Collega"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = PhoneAutomotivePalette.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Live telemetry metrics row: 4G/5G, Proxy, Ping RTT
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MetricBadge(
                        title = "4G/5G",
                        value = if (state.cellularActive) "Attivo" else "Offline",
                        accent = if (state.cellularActive) PhoneAutomotivePalette.StatusOnline else PhoneAutomotivePalette.TextMuted,
                        modifier = Modifier.weight(1f),
                    )
                    MetricBadge(
                        title = "Proxy :8766",
                        value = if (proxyState.running) "Attivo (${proxyState.activeConnections})" else "Spento",
                        accent = if (proxyState.running) PhoneAutomotivePalette.AccentCyan else PhoneAutomotivePalette.TextMuted,
                        modifier = Modifier.weight(1f),
                    )
                    MetricBadge(
                        title = "Ping RTT",
                        value = state.lastPingRttMs?.let { "${it} ms" } ?: "—",
                        accent = PhoneAutomotivePalette.TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                }

                state.errorMessage?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = PhoneAutomotivePalette.ErrorRed,
                    )
                }

                HorizontalDivider(color = PhoneAutomotivePalette.GlassBorderColor)

                // Primary Hero Actions: Scansiona QR Tablet + Collega / Disconnetti
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onScanQr,
                        shape = PhoneAutomotivePalette.ButtonShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PhoneAutomotivePalette.AccentCyan,
                            contentColor = PhoneAutomotivePalette.CarbonBackground,
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = "Scansiona QR Tablet",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }

                    if (state.serviceRunning) {
                        OutlinedButton(
                            onClick = onDisconnect,
                            shape = PhoneAutomotivePalette.ButtonShape,
                            border = BorderStroke(1.dp, PhoneAutomotivePalette.ErrorRed.copy(alpha = 0.6f)),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                            modifier = Modifier.weight(0.85f),
                        ) {
                            Text(
                                text = "Disconnetti",
                                color = PhoneAutomotivePalette.ErrorRed,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    } else {
                        Button(
                            onClick = onConnect,
                            enabled = canConnect,
                            shape = PhoneAutomotivePalette.ButtonShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = PhoneAutomotivePalette.AccentBlue,
                                contentColor = Color.White,
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                            modifier = Modifier.weight(0.85f),
                        ) {
                            Text(
                                text = "Collega",
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricBadge(
    title: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = PhoneAutomotivePalette.ButtonShape,
        color = Color(0xFF0E121B),
        border = PhoneAutomotivePalette.GlassBorder,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = PhoneAutomotivePalette.TextMuted,
                maxLines = 1,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StatusPill(
    label: String,
    color: Color,
) {
    Surface(
        shape = PhoneAutomotivePalette.PillShape,
        color = color.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = color,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun DarkAutomotiveCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = PhoneAutomotivePalette.CardShape,
        color = PhoneAutomotivePalette.CardSurface,
        border = PhoneAutomotivePalette.GlassBorder,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun AutoDriveBrandBadge(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = PhoneAutomotivePalette.CardSurface,
        border = BorderStroke(1.dp, PhoneAutomotivePalette.AccentCyan.copy(alpha = 0.4f)),
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(6.dp)) {
            val gradient = Brush.linearGradient(
                colors = listOf(PhoneAutomotivePalette.AccentCyan, PhoneAutomotivePalette.AccentBlue),
                start = Offset(0f, 0f),
                end = Offset(size.width, size.height),
            )
            drawArc(
                brush = gradient,
                startAngle = 155f,
                sweepAngle = 230f,
                useCenter = false,
                topLeft = Offset(size.width * 0.08f, size.height * 0.08f),
                size = Size(size.width * 0.84f, size.height * 0.84f),
                style = Stroke(width = size.minDimension * 0.11f, cap = StrokeCap.Round),
            )
            val arrowPath = Path().apply {
                moveTo(size.width * 0.50f, size.height * 0.14f)
                lineTo(size.width * 0.78f, size.height * 0.84f)
                lineTo(size.width * 0.50f, size.height * 0.66f)
                lineTo(size.width * 0.22f, size.height * 0.84f)
                close()
            }
            drawPath(path = arrowPath, brush = gradient)
        }
    }
}
