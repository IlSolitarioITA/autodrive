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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autodrive.phone.data.BondedBtDevice
import com.autodrive.phone.data.CarBluetoothSettings
import com.autodrive.phone.data.ParkedCarLocation
import com.autodrive.phone.data.PhoneSettings
import com.autodrive.phone.network.PhoneConnectionState
import com.autodrive.phone.network.ProxyServerState
import com.autodrive.phone.network.WifiLinkStatus
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.phone.ota.PhoneOtaState
import com.autodrive.phone.ota.PhoneOtaStatus
import com.autodrive.phone.trip.TripRecord
import com.autodrive.protocol.PlaceCategory
import com.autodrive.protocol.SavedPlace
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private enum class PhoneTab(
    val label: String,
    val icon: ImageVector,
) {
    HOME("Home", PhoneIcons.Home),
    AUTO("Auto", PhoneIcons.Car),
    SETTINGS("Impostazioni", PhoneIcons.Settings),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhonePhase1Screen(
    settingsFlow: Flow<PhoneSettings>,
    carBluetoothFlow: StateFlow<CarBluetoothSettings>,
    bondedBtDevices: List<BondedBtDevice>,
    carBtConnected: Boolean,
    ignoringBatteryOptimizations: Boolean = true,
    hasMissingEssentialPermissions: Boolean = false,
    hasBackgroundLocationPermission: Boolean = true,
    canDrawOverlays: Boolean = true,
    onOpenAppPermissionsSettings: () -> Unit = {},
    onOpenOverlayPermissionSettings: () -> Unit = {},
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
    onSaveGeminiApiKey: (String) -> Unit = {},
    onCheckOtaUpdates: (String) -> Unit,
    onInstallPhoneUpdate: () -> Unit,
    onRequestPermissions: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onOpenNotificationAccess: () -> Unit,
    hasLastCrash: Boolean = false,
    onCopyLastCrash: () -> Unit = {},
    onClearLastCrash: () -> Unit = {},
    diagnosticLogLineCountFlow: StateFlow<Int>? = null,
    onCopyUnifiedLogs: () -> Unit = {},
    onShareUnifiedLogs: () -> Unit = {},
    onClearUnifiedLogs: () -> Unit = {},
    parkedLocationFlow: StateFlow<ParkedCarLocation?>? = null,
    onNavigateToParkedCar: (ParkedCarLocation) -> Unit = {},
    onClearParkedCar: () -> Unit = {},
    jarvisWakeWordStatusFlow: StateFlow<String>? = null,
    onToggleJarvisWakeWord: (Boolean) -> Unit = {},
    onSelectJarvisSensitivity: (Float) -> Unit = {},
    onToggleAutoPlayMusic: (Boolean) -> Unit = {},
    tripHistoryFlow: StateFlow<List<TripRecord>>? = null,
    activeTripFlow: StateFlow<TripRecord?>? = null,
    onDeleteTrip: (String) -> Unit = {},
    onClearTripHistory: () -> Unit = {},
    onExportBackup: (includeApiKeys: Boolean) -> Unit = {},
    onImportBackup: () -> Unit = {},
) {
    val savedSettings by settingsFlow.collectAsState(initial = PhoneSettings())
    val carBtSettings by carBluetoothFlow.collectAsState()
    val state by connectionStateFlow.collectAsState()
    val proxyState by proxyStateFlow.collectAsState()
    val mediaBridgeActive by mediaBridgeActiveFlow.collectAsState()
    val places by placesFlow.collectAsState()
    val otaState by otaStateFlow.collectAsState()
    val diagnosticLogLines = diagnosticLogLineCountFlow?.collectAsState()?.value ?: 0
    val parkedCar = parkedLocationFlow?.collectAsState()?.value
    val jarvisWakeWordStatus = jarvisWakeWordStatusFlow?.collectAsState()?.value ?: "Disattivata"
    val tripHistory = tripHistoryFlow?.collectAsState()?.value ?: emptyList()
    val activeTrip = activeTripFlow?.collectAsState()?.value

    var activeTab by remember { mutableStateOf(PhoneTab.HOME) }
    var showBtPickerSheet by remember { mutableStateOf(false) }
    var showTripHistorySheet by remember { mutableStateOf(false) }
    var showSystemHealthSheet by remember { mutableStateOf(false) }
    var showQrScanner by remember { mutableStateOf(false) }
    var backupIncludeApiKeys by remember { mutableStateOf(false) }

    var otaRepoInput by remember { mutableStateOf("") }
    var otaRepoInitialized by remember { mutableStateOf(false) }
    var tomtomKeyInput by remember { mutableStateOf("") }
    var tomtomKeyInitialized by remember { mutableStateOf(false) }
    var tomtomKeyVisible by remember { mutableStateOf(false) }
    var geminiKeyInput by remember { mutableStateOf("") }
    var geminiKeyInitialized by remember { mutableStateOf(false) }
    var geminiKeyVisible by remember { mutableStateOf(false) }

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

    LaunchedEffect(savedSettings.geminiApiKey) {
        if (!geminiKeyInitialized && savedSettings.geminiApiKey.isNotBlank()) {
            geminiKeyInput = savedSettings.geminiApiKey
            geminiKeyInitialized = true
        }
    }

    var ssid by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var hostOverride by remember { mutableStateOf("") }
    var useExistingWifi by remember { mutableStateOf(false) }
    var initializedFromStore by remember { mutableStateOf(false) }
    var wifiCardExpanded by remember { mutableStateOf(false) }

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
        focusedContainerColor = Color(0xFF0E131D),
        unfocusedContainerColor = Color(0xFF0E131D),
    )

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = PhoneAutomotivePalette.CarbonBackground,
        topBar = {
            Surface(
                color = PhoneAutomotivePalette.CarbonBackground,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 40.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AutoDriveBrandBadge(modifier = Modifier.size(34.dp))
                        Text(
                            text = "AutoDrive",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = PhoneAutomotivePalette.TextPrimary,
                            maxLines = 1,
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
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = PhoneAutomotivePalette.AccentCyan,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        },
        bottomBar = {
            NavigationBar(
                containerColor = Color(0xFF0F141D),
                tonalElevation = 0.dp,
            ) {
                PhoneTab.entries.forEach { tab ->
                    val selected = activeTab == tab
                    NavigationBarItem(
                        selected = selected,
                        onClick = { activeTab = tab },
                        icon = {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                                modifier = Modifier.size(22.dp),
                            )
                        },
                        label = {
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = PhoneAutomotivePalette.AccentCyan,
                            selectedTextColor = PhoneAutomotivePalette.AccentCyan,
                            unselectedIconColor = PhoneAutomotivePalette.TextMuted,
                            unselectedTextColor = PhoneAutomotivePalette.TextMuted,
                            indicatorColor = PhoneAutomotivePalette.AccentCyan.copy(alpha = 0.14f),
                        ),
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Compact OTA Update banner: shown ONLY on Home and Auto tabs (hidden in Settings where the OTA card lives)
            val phoneUpdate = otaState.phoneUpdateAvailable
            if (phoneUpdate != null && activeTab != PhoneTab.SETTINGS) {
                Surface(
                    onClick = { activeTab = PhoneTab.SETTINGS },
                    modifier = Modifier.fillMaxWidth(),
                    shape = PhoneAutomotivePalette.CardShape,
                    color = Color(0xFF132A45),
                    border = BorderStroke(1.dp, PhoneAutomotivePalette.AccentCyan.copy(alpha = 0.55f)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "Aggiornamento disponibile: v${phoneUpdate.versionName}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (otaState.phoneUpdateDownloading) {
                                    "Download Telefono: ${(otaState.phoneUpdateProgress * 100).toInt()}%"
                                } else {
                                    "Tocca per aprire Impostazioni OTA"
                                },
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = PhoneAutomotivePalette.AccentCyan,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        StatusPill(
                            label = if (otaState.phoneUpdateDownloading) "In corso" else "Aggiorna",
                            color = PhoneAutomotivePalette.AccentCyan,
                        )
                    }
                }
            }

            when (activeTab) {
                PhoneTab.HOME -> {
                    // Single collapsible "Salute Sistema" pill (disappears completely when all checks pass)
                    val healthItems = remember(
                        hasMissingEssentialPermissions,
                        hasBackgroundLocationPermission,
                        canDrawOverlays,
                        mediaBridgeActive,
                        ignoringBatteryOptimizations,
                        savedSettings.tomtomApiKey,
                    ) {
                        buildList {
                            if (hasMissingEssentialPermissions) {
                                add(
                                    SystemHealthIssue(
                                        id = "perms",
                                        title = "Permessi essenziali mancanti",
                                        subtitle = "Posizione, Microfono, Bluetooth, Chiamate e Rubrica",
                                        actionLabel = "Concedi",
                                    ),
                                )
                            }
                            if (!hasBackgroundLocationPermission) {
                                add(
                                    SystemHealthIssue(
                                        id = "bg_location",
                                        title = "Posizione sempre attiva (per avvio a schermo spento)",
                                        subtitle = "Imposta 'Consenti sempre' per GPS e mappa immediata a telefono bloccato",
                                        actionLabel = "Impostazioni",
                                    ),
                                )
                            }
                            if (!canDrawOverlays) {
                                add(
                                    SystemHealthIssue(
                                        id = "overlay",
                                        title = "Avvio vocale a schermo bloccato (Appare in alto)",
                                        subtitle = "Consenti 'Appare in alto' per avviare Jarvis subito anche a telefono bloccato",
                                        actionLabel = "Abilita",
                                    ),
                                )
                            }
                            if (!mediaBridgeActive) {
                                add(
                                    SystemHealthIssue(
                                        id = "notif",
                                        title = "Accesso notifiche disattivato",
                                        subtitle = "Necessario per musica, WhatsApp/Telegram e auto-connect BT",
                                        actionLabel = "Abilita",
                                    ),
                                )
                            }
                            if (!ignoringBatteryOptimizations) {
                                add(
                                    SystemHealthIssue(
                                        id = "battery",
                                        title = "Ottimizzazione batteria attiva",
                                        subtitle = "Può bloccare la riconnessione automatica in background",
                                        actionLabel = "Disattiva",
                                    ),
                                )
                            }
                            if (savedSettings.tomtomApiKey.isBlank()) {
                                add(
                                    SystemHealthIssue(
                                        id = "apikeys",
                                        title = "Chiave API TomTom da configurare",
                                        subtitle = "Opzionale per traffico live, lavori stradali e chiusure",
                                        actionLabel = "Configura",
                                    ),
                                )
                            }
                        }
                    }

                    if (healthItems.isNotEmpty()) {
                        Surface(
                            onClick = { showSystemHealthSheet = true },
                            shape = PhoneAutomotivePalette.PillShape,
                            color = Color(0xFF231D10),
                            border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.6f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (healthItems.size == 1) {
                                        "⚠ 1 configurazione da completare"
                                    } else {
                                        "⚠ ${healthItems.size} configurazioni da completare"
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFFFBBF24),
                                )
                                Text(
                                    text = "Risolvi ›",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                )
                            }
                        }
                    }

                    // Tab 1 — Home: Hero Connection Card + Parked Car + Send Destination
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

                    if (parkedCar != null && !carBtConnected && state.wsStatus != WsClientStatus.CONNECTED) {
                        ParkedCarCard(
                            parkedCar = parkedCar,
                            onNavigate = { onNavigateToParkedCar(parkedCar) },
                            onClear = onClearParkedCar,
                        )
                    }
                }

                PhoneTab.AUTO -> {
                    // Tab 2 — Auto: Clean Bluetooth Auto Card (ModalBottomSheet picker) + Media & Notifiche
                    DarkAutomotiveCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                text = "Bluetooth Auto",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = PhoneAutomotivePalette.TextPrimary,
                            )

                            // Selected device single row with "Cambia" button
                            Surface(
                                shape = PhoneAutomotivePalette.ButtonShape,
                                color = Color(0xFF0E131D),
                                border = PhoneAutomotivePalette.GlassBorder,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Dispositivo selezionato",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = PhoneAutomotivePalette.TextMuted,
                                        )
                                        Text(
                                            text = carBtSettings.selectedDevices.firstOrNull()?.name ?: "Nessuno (qualsiasi BT)",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            onRefreshBondedBtDevices()
                                            showBtPickerSheet = true
                                        },
                                        shape = PhoneAutomotivePalette.PillShape,
                                        border = BorderStroke(1.dp, PhoneAutomotivePalette.AccentCyan.copy(alpha = 0.55f)),
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                    ) {
                                        Text(
                                            text = "Cambia",
                                            color = PhoneAutomotivePalette.AccentCyan,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Avvio automatico con Bluetooth",
                                    style = MaterialTheme.typography.bodyMedium,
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

                            val btStatusLine = when {
                                !carBtSettings.autoTriggerEnabled ->
                                    "Avvio automatico disattivato"
                                carBtConnected && state.wsStatus == WsClientStatus.CONNECTED ->
                                    "Connesso → Collegato al tablet"
                                carBtConnected && state.serviceRunning ->
                                    "Connesso → Ricerca attiva"
                                carBtConnected ->
                                    "Connesso → Avvio ricerca..."
                                state.serviceRunning ->
                                    "Ricerca manuale attiva"
                                else ->
                                    "In attesa di ${carBtSettings.targetDisplayLabel}"
                            }
                            Text(
                                text = btStatusLine,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (carBtConnected || state.serviceRunning) {
                                    PhoneAutomotivePalette.AccentCyan
                                } else {
                                    PhoneAutomotivePalette.TextSecondary
                                },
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
                                    )
                                }
                            }
                        }
                    }

                    // Media & Notifiche Card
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
                                        "Bridge attivo per musica e messaggi"
                                    } else {
                                        "Abilita l'accesso notifiche"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = PhoneAutomotivePalette.TextSecondary,
                                )
                            }
                            StatusPill(
                                label = if (mediaBridgeActive) "Attivo" else "Disattivo",
                                color = if (mediaBridgeActive) PhoneAutomotivePalette.StatusOnline else PhoneAutomotivePalette.StatusOffline,
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 10.dp),
                            ) {
                                Text(
                                    text = "Avvia musica automaticamente in auto",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = PhoneAutomotivePalette.TextPrimary,
                                )
                                Text(
                                    text = "Avvia la riproduzione dopo la connessione a Bluetooth e tablet",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = PhoneAutomotivePalette.TextMuted,
                                )
                            }
                            Switch(
                                checked = savedSettings.autoPlayMusicInCar,
                                onCheckedChange = onToggleAutoPlayMusic,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = PhoneAutomotivePalette.CarbonBackground,
                                    checkedTrackColor = PhoneAutomotivePalette.AccentCyan,
                                ),
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedButton(
                            onClick = onOpenNotificationAccess,
                            shape = PhoneAutomotivePalette.ButtonShape,
                            border = PhoneAutomotivePalette.GlassBorder,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Apri Accesso Notifiche",
                                color = PhoneAutomotivePalette.TextPrimary,
                            )
                        }
                    }

                    // Trip Computer (OBD-free) Card in Tab 2 — Auto
                    DarkAutomotiveCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Storico viaggi (Trip Computer)",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = PhoneAutomotivePalette.TextPrimary,
                                )
                                StatusPill(
                                    label = if (activeTrip != null) "In corso" else "${tripHistory.size}",
                                    color = if (activeTrip != null) PhoneAutomotivePalette.StatusOnline else PhoneAutomotivePalette.AccentCyan,
                                )
                            }
                            val featuredTrip = activeTrip ?: tripHistory.firstOrNull()
                            if (featuredTrip != null) {
                                val labelPrefix = if (activeTrip != null) "Viaggio in corso" else "Ultimo viaggio • ${formatTripDate(featuredTrip.startedAtMs)}"
                                Text(
                                    text = labelPrefix,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = PhoneAutomotivePalette.TextMuted,
                                )
                                Text(
                                    text = "${String.format(Locale.ITALIAN, "%.1f", featuredTrip.distanceKm)} km • ${formatTripDuration(featuredTrip.durationSec)} • media ${featuredTrip.avgSpeedKmh} km/h (max ${featuredTrip.maxSpeedKmh})",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                )
                            } else {
                                Text(
                                    text = "Nessun viaggio registrato (>= 0.5 km). Si avvia automaticamente alla connessione in auto.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = PhoneAutomotivePalette.TextSecondary,
                                )
                            }
                            OutlinedButton(
                                onClick = { showTripHistorySheet = true },
                                enabled = tripHistory.isNotEmpty(),
                                shape = PhoneAutomotivePalette.ButtonShape,
                                border = BorderStroke(1.dp, PhoneAutomotivePalette.AccentCyan.copy(alpha = 0.45f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "Apri storico viaggi (${tripHistory.size})",
                                    color = PhoneAutomotivePalette.AccentCyan,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }

                PhoneTab.SETTINGS -> {
                    // Tab 3 — Impostazioni: Wi-Fi, TomTom (masked), OTA, Crash Diagnostics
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
                                    text = if (wifiCardExpanded) "Chiudi" else "Modifica",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = PhoneAutomotivePalette.AccentCyan,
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
                                    label = { Text("IP Tablet (opzionale)") },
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
                                Button(
                                    onClick = {
                                        onSaveConfig(ssid, passphrase, hostOverride, useExistingWifi)
                                        wifiCardExpanded = false
                                    },
                                    shape = PhoneAutomotivePalette.ButtonShape,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Salva Credenziali", fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }

                    // TomTom API Key Card (masked by default with eye toggle)
                    DarkAutomotiveCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = "Navigazione & Traffico (TomTom)",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = PhoneAutomotivePalette.TextPrimary,
                            )
                            OutlinedTextField(
                                value = tomtomKeyInput,
                                onValueChange = { tomtomKeyInput = it },
                                label = { Text("TomTom API Key") },
                                singleLine = true,
                                visualTransformation = if (tomtomKeyVisible) {
                                    VisualTransformation.None
                                } else {
                                    PasswordVisualTransformation()
                                },
                                trailingIcon = {
                                    IconButton(onClick = { tomtomKeyVisible = !tomtomKeyVisible }) {
                                        Icon(
                                            imageVector = if (tomtomKeyVisible) PhoneIcons.EyeOff else PhoneIcons.Eye,
                                            contentDescription = if (tomtomKeyVisible) "Nascondi chiave" else "Mostra chiave",
                                            tint = PhoneAutomotivePalette.TextSecondary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                },
                                colors = textFieldColors,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                onClick = { onSaveTomTomApiKey(tomtomKeyInput) },
                                shape = PhoneAutomotivePalette.ButtonShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PhoneAutomotivePalette.AccentBlue,
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Salva API Key", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    // Voice Assistant — Jarvis (openWakeWord ONNX, 100% offline & keyless) Card
                    DarkAutomotiveCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Assistente Vocale — Jarvis",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = PhoneAutomotivePalette.TextPrimary,
                                )
                                StatusPill(
                                    label = if (savedSettings.geminiApiKey.isNotBlank()) "AI Attiva" else "Offline",
                                    color = if (savedSettings.geminiApiKey.isNotBlank()) {
                                        PhoneAutomotivePalette.StatusOnline
                                    } else {
                                        PhoneAutomotivePalette.AccentCyan
                                    },
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 8.dp),
                                ) {
                                    Text(
                                        text = "Attiva parola chiave \"Hey Jarvis\" in auto",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = PhoneAutomotivePalette.TextPrimary,
                                    )
                                    Text(
                                        text = "Riconoscimento locale openWakeWord (nessuna chiave API)",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = PhoneAutomotivePalette.TextMuted,
                                    )
                                }
                                Switch(
                                    checked = savedSettings.jarvisWakeWordEnabled,
                                    onCheckedChange = onToggleJarvisWakeWord,
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = PhoneAutomotivePalette.CarbonBackground,
                                        checkedTrackColor = PhoneAutomotivePalette.AccentCyan,
                                    ),
                                )
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "Sensibilità",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = PhoneAutomotivePalette.TextSecondary,
                                )
                                val sensitivityOptions = listOf(
                                    "Bassa" to 0.62f,
                                    "Media" to 0.48f,
                                    "Alta" to 0.35f,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    sensitivityOptions.forEach { (label, threshold) ->
                                        val isSelected = kotlin.math.abs(savedSettings.jarvisWakeWordThreshold - threshold) < 0.05f
                                        Surface(
                                            onClick = { onSelectJarvisSensitivity(threshold) },
                                            shape = PhoneAutomotivePalette.ButtonShape,
                                            color = if (isSelected) {
                                                PhoneAutomotivePalette.AccentCyan.copy(alpha = 0.20f)
                                            } else {
                                                Color(0xFF0E131D)
                                            },
                                            border = BorderStroke(
                                                width = 1.dp,
                                                color = if (isSelected) {
                                                    PhoneAutomotivePalette.AccentCyan
                                                } else {
                                                    PhoneAutomotivePalette.GlassBorderColor
                                                },
                                            ),
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 10.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = label,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (isSelected) {
                                                        PhoneAutomotivePalette.AccentCyan
                                                    } else {
                                                        PhoneAutomotivePalette.TextSecondary
                                                    },
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            Text(
                                text = "Stato: $jarvisWakeWordStatus",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (jarvisWakeWordStatus.contains("Attiva", ignoreCase = true)) {
                                    PhoneAutomotivePalette.StatusOnline
                                } else if (jarvisWakeWordStatus.contains("Errore", ignoreCase = true)) {
                                    PhoneAutomotivePalette.ErrorRed
                                } else {
                                    PhoneAutomotivePalette.TextSecondary
                                },
                            )
                            HorizontalDivider(color = PhoneAutomotivePalette.GlassBorderColor)
                            OutlinedTextField(
                                value = geminiKeyInput,
                                onValueChange = { geminiKeyInput = it },
                                label = { Text("Gemini AI Key (opzionale, gratuita per linguaggio naturale)") },
                                singleLine = true,
                                visualTransformation = if (geminiKeyVisible) {
                                    VisualTransformation.None
                                } else {
                                    PasswordVisualTransformation()
                                },
                                trailingIcon = {
                                    IconButton(onClick = { geminiKeyVisible = !geminiKeyVisible }) {
                                        Icon(
                                            imageVector = if (geminiKeyVisible) PhoneIcons.EyeOff else PhoneIcons.Eye,
                                            contentDescription = if (geminiKeyVisible) "Nascondi chiave" else "Mostra chiave",
                                            tint = PhoneAutomotivePalette.TextSecondary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                },
                                colors = textFieldColors,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                onClick = { onSaveGeminiApiKey(geminiKeyInput) },
                                shape = PhoneAutomotivePalette.ButtonShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PhoneAutomotivePalette.AccentBlue,
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Salva Gemini AI Key", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    // GitHub OTA Updates Card
                    DarkAutomotiveCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                            OutlinedTextField(
                                value = otaRepoInput,
                                onValueChange = { otaRepoInput = it },
                                label = { Text("Repository GitHub") },
                                singleLine = true,
                                colors = textFieldColors,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = "Locale: v${otaState.phoneLocalVersionName} (${otaState.phoneLocalVersionCode}) • Remoto: ${otaState.remoteVersionName ?: "—"}",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = PhoneAutomotivePalette.TextMuted,
                            )
                            // Single clean progress bar for whichever download/transfer is actively running
                            val activeProgress: Triple<String, Float, Color>? = when {
                                otaState.phoneUpdateDownloading -> Triple(
                                    "Download Telefono: ${(otaState.phoneUpdateProgress * 100).toInt().coerceIn(0, 100)}%",
                                    otaState.phoneUpdateProgress,
                                    PhoneAutomotivePalette.AccentCyan,
                                )
                                otaState.status == PhoneOtaStatus.DOWNLOADING -> Triple(
                                    "Download Tablet: ${(otaState.downloadProgress * 100).toInt().coerceIn(0, 100)}%",
                                    otaState.downloadProgress,
                                    PhoneAutomotivePalette.AccentCyan,
                                )
                                otaState.status == PhoneOtaStatus.TRANSFERRING -> Triple(
                                    "Invio al Tablet: ${(otaState.transferProgress * 100).toInt().coerceIn(0, 100)}%",
                                    otaState.transferProgress,
                                    PhoneAutomotivePalette.StatusOnline,
                                )
                                else -> null
                            }
                            if (activeProgress != null) {
                                val (progressLabel, progressValue, progressColor) = activeProgress
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = progressLabel,
                                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                        fontWeight = FontWeight.SemiBold,
                                        color = progressColor,
                                    )
                                    LinearProgressIndicator(
                                        progress = { progressValue },
                                        color = progressColor,
                                        trackColor = Color.White.copy(alpha = 0.12f),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(5.dp)
                                            .clip(PhoneAutomotivePalette.PillShape),
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedButton(
                                    onClick = { onSaveOtaRepo(otaRepoInput) },
                                    shape = PhoneAutomotivePalette.ButtonShape,
                                    border = PhoneAutomotivePalette.GlassBorder,
                                    modifier = Modifier.weight(0.75f),
                                ) {
                                    Text("Salva Repo", maxLines = 1)
                                }
                                Button(
                                    onClick = {
                                        onSaveOtaRepo(otaRepoInput)
                                        onCheckOtaUpdates(otaRepoInput)
                                    },
                                    enabled = otaRepoInput.isNotBlank() &&
                                        !otaState.phoneUpdateDownloading &&
                                        otaState.status != PhoneOtaStatus.CHECKING &&
                                        otaState.status != PhoneOtaStatus.DOWNLOADING &&
                                        otaState.status != PhoneOtaStatus.TRANSFERRING,
                                    shape = PhoneAutomotivePalette.ButtonShape,
                                    modifier = Modifier.weight(1.25f),
                                ) {
                                    Text(
                                        text = if (otaState.phoneUpdateDownloading) {
                                            "Download..."
                                        } else {
                                            "Controlla aggiornamento"
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (otaState.statusMessage.isNotBlank()) {
                                Text(
                                    text = otaState.statusMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = PhoneAutomotivePalette.TextSecondary,
                                )
                            }
                        }
                    }

                    // Backup & Restore JSON Card (Storage Access Framework)
                    DarkAutomotiveCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = "Backup & Ripristino",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = PhoneAutomotivePalette.TextPrimary,
                            )
                            Text(
                                text = "Esporta o importa in JSON Bluetooth, Wi-Fi, preferiti, impostazioni assistente e OTA.",
                                style = MaterialTheme.typography.bodySmall,
                                color = PhoneAutomotivePalette.TextSecondary,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Includi chiave API (TomTom)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = PhoneAutomotivePalette.TextPrimary,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 8.dp),
                                )
                                Switch(
                                    checked = backupIncludeApiKeys,
                                    onCheckedChange = { backupIncludeApiKeys = it },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = PhoneAutomotivePalette.CarbonBackground,
                                        checkedTrackColor = PhoneAutomotivePalette.AccentCyan,
                                    ),
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Button(
                                    onClick = { onExportBackup(backupIncludeApiKeys) },
                                    shape = PhoneAutomotivePalette.ButtonShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = PhoneAutomotivePalette.AccentBlue,
                                        contentColor = Color.White,
                                    ),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Esporta JSON", fontWeight = FontWeight.SemiBold, maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = onImportBackup,
                                    shape = PhoneAutomotivePalette.ButtonShape,
                                    border = BorderStroke(1.dp, PhoneAutomotivePalette.AccentCyan.copy(alpha = 0.55f)),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        text = "Importa JSON",
                                        color = PhoneAutomotivePalette.AccentCyan,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }

                    // Unified Diagnostic Logs Card (Phone + Headunit)
                    DarkAutomotiveCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Diagnostica",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = PhoneAutomotivePalette.TextPrimary,
                                )
                                StatusPill(
                                    label = "$diagnosticLogLines righe",
                                    color = if (diagnosticLogLines > 0) PhoneAutomotivePalette.AccentCyan else PhoneAutomotivePalette.StatusOffline,
                                )
                            }
                            Text(
                                text = "Log unificati di smartphone e autoradio (max 200KB).",
                                style = MaterialTheme.typography.bodySmall,
                                color = PhoneAutomotivePalette.TextSecondary,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = onCopyUnifiedLogs,
                                    shape = PhoneAutomotivePalette.ButtonShape,
                                    border = PhoneAutomotivePalette.GlassBorder,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        text = "Copia log",
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                    )
                                }
                                Button(
                                    onClick = onShareUnifiedLogs,
                                    shape = PhoneAutomotivePalette.ButtonShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = PhoneAutomotivePalette.AccentBlue,
                                        contentColor = Color.White,
                                    ),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        text = "Condividi .txt",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                }
                                OutlinedButton(
                                    onClick = onClearUnifiedLogs,
                                    shape = PhoneAutomotivePalette.ButtonShape,
                                    border = BorderStroke(1.dp, PhoneAutomotivePalette.ErrorRed.copy(alpha = 0.5f)),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        text = "Pulisci log",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = PhoneAutomotivePalette.ErrorRed,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }

                    // Discreet red Crash Diagnostics Card (visible ONLY when last_crash.txt exists)
                    if (hasLastCrash) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = PhoneAutomotivePalette.CardShape,
                            color = Color(0xFF23131A),
                            border = BorderStroke(1.dp, PhoneAutomotivePalette.ErrorRed.copy(alpha = 0.45f)),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "Diagnostica Crash",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = PhoneAutomotivePalette.ErrorRed,
                                )
                                Text(
                                    text = "È stato registrato un arresto anomalo recente.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = PhoneAutomotivePalette.TextSecondary,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = onCopyLastCrash,
                                        shape = PhoneAutomotivePalette.ButtonShape,
                                        border = BorderStroke(1.dp, PhoneAutomotivePalette.ErrorRed.copy(alpha = 0.65f)),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(
                                            text = "Copia ultimo crash",
                                            color = PhoneAutomotivePalette.ErrorRed,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Button(
                                        onClick = onClearLastCrash,
                                        shape = PhoneAutomotivePalette.ButtonShape,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = Color(0xFF3A1A25),
                                            contentColor = Color(0xFFFF8BA0),
                                        ),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(
                                            text = "Pulisci log",
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Interactive System Health checklist ModalBottomSheet
    if (showSystemHealthSheet) {
        val healthSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val sheetItems = buildList {
            if (hasMissingEssentialPermissions) {
                add(SystemHealthIssue("perms", "Permessi essenziali mancanti", "Posizione, Microfono, Bluetooth, Chiamate e Rubrica", "Concedi"))
            }
            if (!hasBackgroundLocationPermission) {
                add(
                    SystemHealthIssue(
                        "bg_location",
                        "Posizione sempre attiva (per avvio a schermo spento)",
                        "Imposta 'Consenti sempre' per GPS e mappa immediata a telefono bloccato",
                        "Impostazioni",
                    ),
                )
            }
            if (!canDrawOverlays) {
                add(
                    SystemHealthIssue(
                        "overlay",
                        "Avvio vocale a schermo bloccato (Appare in alto)",
                        "Consenti 'Appare in alto' per avviare Jarvis subito anche a telefono bloccato",
                        "Abilita",
                    ),
                )
            }
            if (!mediaBridgeActive) {
                add(SystemHealthIssue("notif", "Accesso notifiche disattivato", "Necessario per musica, messaggi e auto-connect BT", "Abilita"))
            }
            if (!ignoringBatteryOptimizations) {
                add(SystemHealthIssue("battery", "Ottimizzazione batteria attiva", "Può interrompere la connessione automatica in background", "Disattiva"))
            }
            if (savedSettings.tomtomApiKey.isBlank()) {
                add(SystemHealthIssue("apikeys", "Chiave API TomTom da configurare", "Opzionale per traffico live, lavori stradali e chiusure", "Configura"))
            }
        }
        ModalBottomSheet(
            onDismissRequest = { showSystemHealthSheet = false },
            sheetState = healthSheetState,
            containerColor = PhoneAutomotivePalette.CardSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Salute Sistema",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                HorizontalDivider(color = PhoneAutomotivePalette.GlassBorderColor)
                if (sheetItems.isEmpty()) {
                    Text(
                        text = "Tutti i requisiti sono configurati correttamente!",
                        style = MaterialTheme.typography.bodyMedium,
                        color = PhoneAutomotivePalette.StatusOnline,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    for (issue in sheetItems) {
                        Surface(
                            shape = PhoneAutomotivePalette.ButtonShape,
                            color = Color(0xFF0E131D),
                            border = PhoneAutomotivePalette.GlassBorder,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 10.dp),
                                ) {
                                    Text(
                                        text = issue.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                    )
                                    Text(
                                        text = issue.subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = PhoneAutomotivePalette.TextSecondary,
                                    )
                                }
                                Button(
                                    onClick = {
                                        showSystemHealthSheet = false
                                        when (issue.id) {
                                            "perms" -> onRequestPermissions()
                                            "bg_location" -> onOpenAppPermissionsSettings()
                                            "overlay" -> onOpenOverlayPermissionSettings()
                                            "notif" -> onOpenNotificationAccess()
                                            "battery" -> onRequestIgnoreBatteryOptimizations()
                                            "apikeys" -> activeTab = PhoneTab.SETTINGS
                                        }
                                    },
                                    shape = PhoneAutomotivePalette.PillShape,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(issue.actionLabel, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
            }
        }
    }

    // Scrollable ModalBottomSheet for Trip Computer history
    if (showTripHistorySheet) {
        val tripSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showTripHistorySheet = false },
            sheetState = tripSheetState,
            containerColor = PhoneAutomotivePalette.CardSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Storico viaggi (${tripHistory.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = PhoneAutomotivePalette.TextPrimary,
                    )
                    if (tripHistory.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                onClearTripHistory()
                                showTripHistorySheet = false
                            },
                        ) {
                            Text("Svuota storico", color = PhoneAutomotivePalette.ErrorRed)
                        }
                    }
                }
                HorizontalDivider(color = PhoneAutomotivePalette.GlassBorderColor)
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(tripHistory, key = { it.id }) { trip ->
                        Surface(
                            shape = PhoneAutomotivePalette.ButtonShape,
                            color = Color(0xFF0E131D),
                            border = PhoneAutomotivePalette.GlassBorder,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${formatTripDate(trip.startedAtMs)} • ${formatTripDuration(trip.durationSec)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = PhoneAutomotivePalette.AccentCyan,
                                    )
                                    Text(
                                        text = "${String.format(Locale.ITALIAN, "%.1f", trip.distanceKm)} km • media ${trip.avgSpeedKmh} km/h • max ${trip.maxSpeedKmh} km/h",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                    )
                                }
                                IconButton(onClick = { onDeleteTrip(trip.id) }) {
                                    Icon(
                                        imageVector = PhoneIcons.Trash,
                                        contentDescription = "Elimina viaggio",
                                        tint = PhoneAutomotivePalette.TextMuted,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
            }
        }
    }

    // Scrollable ModalBottomSheet for selecting paired car Bluetooth device
    if (showBtPickerSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showBtPickerSheet = false },
            sheetState = sheetState,
            containerColor = PhoneAutomotivePalette.CardSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Scegli Bluetooth Auto",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    TextButton(onClick = onRefreshBondedBtDevices) {
                        Text("Aggiorna", color = PhoneAutomotivePalette.AccentCyan)
                    }
                }

                if (bondedBtDevices.isEmpty()) {
                    Text(
                        text = "Nessun dispositivo Bluetooth abbinato disponibile.",
                        style = MaterialTheme.typography.bodySmall,
                        color = PhoneAutomotivePalette.TextMuted,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                } else {
                    val selectedAddrs = carBtSettings.selectedDevices.map { it.address.uppercase() }.toSet()
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(bondedBtDevices, key = { it.address }) { dev ->
                            val isSelected = dev.address.uppercase() in selectedAddrs
                            Surface(
                                onClick = {
                                    onToggleTargetCarBtDevice(dev)
                                    showBtPickerSheet = false
                                },
                                shape = PhoneAutomotivePalette.ButtonShape,
                                color = if (isSelected) {
                                    PhoneAutomotivePalette.AccentBlue.copy(alpha = 0.24f)
                                } else {
                                    Color(0xFF0E131D)
                                },
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) PhoneAutomotivePalette.AccentCyan else PhoneAutomotivePalette.GlassBorderColor,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = dev.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = Color.White,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = dev.address,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = PhoneAutomotivePalette.TextMuted,
                                        )
                                    }
                                    if (isSelected) {
                                        Text(
                                            text = "Attivo",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = PhoneAutomotivePalette.AccentCyan,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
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
        isSearching -> "In attesa..."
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
                PhoneAutomotivePalette.GlassBorderColor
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
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(statusColor.copy(alpha = haloAlpha)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(statusColor),
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = PhoneAutomotivePalette.TextPrimary,
                        )
                        Text(
                            text = if (isConnected) {
                                "${state.peerName ?: "AutoDrive Tablet"} • $heartbeatAge"
                            } else if (isSearching) {
                                "Connessione a ${state.wifiGatewayIp}..."
                            } else {
                                "Pronto al collegamento"
                            },
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = PhoneAutomotivePalette.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Compact telemetry pills: 4G/5G, Proxy, Ping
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
                        title = "Proxy",
                        value = if (proxyState.running) "Attivo" else "Spento",
                        accent = if (proxyState.running) PhoneAutomotivePalette.AccentCyan else PhoneAutomotivePalette.TextMuted,
                        modifier = Modifier.weight(1f),
                    )
                    MetricBadge(
                        title = "Ping",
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
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                HorizontalDivider(color = PhoneAutomotivePalette.GlassBorderColor)

                // Primary action: Collega / Disconnetti; Secondary: Scansiona QR
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (state.serviceRunning) {
                        Button(
                            onClick = onDisconnect,
                            shape = PhoneAutomotivePalette.ButtonShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF3A1A25),
                                contentColor = PhoneAutomotivePalette.ErrorRed,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                        ) {
                            Text("Disconnetti", fontWeight = FontWeight.Bold, maxLines = 1)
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
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                        ) {
                            Text("Collega", fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                    }

                    OutlinedButton(
                        onClick = onScanQr,
                        shape = PhoneAutomotivePalette.ButtonShape,
                        border = BorderStroke(1.dp, PhoneAutomotivePalette.AccentCyan.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                    ) {
                        Text(
                            text = "Scansiona QR",
                            color = PhoneAutomotivePalette.AccentCyan,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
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
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF0E131D),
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
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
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

private object PhoneIcons {
    val Home: ImageVector by lazy {
        ImageVector.Builder(
            name = "PhoneHome",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.White),
            ) {
                moveTo(12f, 3f)
                lineTo(4f, 9f)
                verticalLineTo(20f)
                horizontalLineTo(9.5f)
                verticalLineTo(14f)
                horizontalLineTo(14.5f)
                verticalLineTo(20f)
                horizontalLineTo(20f)
                verticalLineTo(9f)
                close()
            }
        }.build()
    }

    val Car: ImageVector by lazy {
        ImageVector.Builder(
            name = "PhoneCar",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5f, 11f)
                lineTo(6.8f, 6.2f)
                curveTo(7.1f, 5.5f, 7.8f, 5f, 8.6f, 5f)
                horizontalLineTo(15.4f)
                curveTo(16.2f, 5f, 16.9f, 5.5f, 17.2f, 6.2f)
                lineTo(19f, 11f)
                verticalLineTo(17f)
                horizontalLineTo(5f)
                close()
                moveTo(4f, 17f)
                verticalLineTo(19f)
                horizontalLineTo(7f)
                verticalLineTo(17f)
                moveTo(17f, 17f)
                verticalLineTo(19f)
                horizontalLineTo(20f)
                verticalLineTo(17f)
            }
        }.build()
    }

    val Settings: ImageVector by lazy {
        ImageVector.Builder(
            name = "PhoneSettings",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 15.5f)
                arcTo(3.5f, 3.5f, 0f, true, false, 12f, 8.5f)
                arcTo(3.5f, 3.5f, 0f, true, false, 12f, 15.5f)
                moveTo(12f, 3f)
                verticalLineTo(5.5f)
                moveTo(12f, 18.5f)
                verticalLineTo(21f)
                moveTo(3f, 12f)
                horizontalLineTo(5.5f)
                moveTo(18.5f, 12f)
                horizontalLineTo(21f)
                moveTo(5.6f, 5.6f)
                lineTo(7.4f, 7.4f)
                moveTo(16.6f, 16.6f)
                lineTo(18.4f, 18.4f)
                moveTo(18.4f, 5.6f)
                lineTo(16.6f, 7.4f)
                moveTo(7.4f, 16.6f)
                lineTo(5.6f, 18.4f)
            }
        }.build()
    }

    val Eye: ImageVector by lazy {
        ImageVector.Builder(
            name = "PhoneEye",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(2f, 12f)
                curveTo(4.5f, 7f, 8f, 5f, 12f, 5f)
                curveTo(16f, 5f, 19.5f, 7f, 22f, 12f)
                curveTo(19.5f, 17f, 16f, 19f, 12f, 19f)
                curveTo(8f, 19f, 4.5f, 17f, 2f, 12f)
                close()
                moveTo(12f, 15f)
                arcTo(3f, 3f, 0f, true, false, 12f, 9f)
                arcTo(3f, 3f, 0f, true, false, 12f, 15f)
            }
        }.build()
    }

    val EyeOff: ImageVector by lazy {
        ImageVector.Builder(
            name = "PhoneEyeOff",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(2f, 12f)
                curveTo(4.5f, 7f, 8f, 5f, 12f, 5f)
                curveTo(16f, 5f, 19.5f, 7f, 22f, 12f)
                curveTo(19.5f, 17f, 16f, 19f, 12f, 19f)
                curveTo(8f, 19f, 4.5f, 17f, 2f, 12f)
                close()
                moveTo(4f, 4f)
                lineTo(20f, 20f)
            }
        }.build()
    }

    val LocationPin: ImageVector by lazy {
        ImageVector.Builder(
            name = "PhoneLocationPin",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 21f)
                curveTo(12f, 21f, 5f, 14.5f, 5f, 9.5f)
                arcTo(7f, 7f, 0f, true, true, 19f, 9.5f)
                curveTo(19f, 14.5f, 12f, 21f, 12f, 21f)
                close()
                moveTo(12f, 12f)
                arcTo(2.5f, 2.5f, 0f, true, false, 12f, 7f)
                arcTo(2.5f, 2.5f, 0f, true, false, 12f, 12f)
            }
        }.build()
    }

    val Trash: ImageVector by lazy {
        ImageVector.Builder(
            name = "PhoneTrash",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3f, 6f)
                horizontalLineTo(21f)
                moveTo(8f, 6f)
                verticalLineTo(4f)
                horizontalLineTo(16f)
                verticalLineTo(6f)
                moveTo(6f, 6f)
                lineTo(7f, 20f)
                horizontalLineTo(17f)
                lineTo(18f, 6f)
                moveTo(10f, 10f)
                verticalLineTo(16f)
                moveTo(14f, 10f)
                verticalLineTo(16f)
            }
        }.build()
    }
}

@Composable
private fun ParkedCarCard(
    parkedCar: ParkedCarLocation,
    onNavigate: () -> Unit,
    onClear: () -> Unit,
) {
    val timeLabel = remember(parkedCar.timestampMs) {
        formatParkedTimestamp(parkedCar.timestampMs)
    }
    val subtitle = parkedCar.address?.takeIf { it.isNotBlank() }
        ?: String.format(Locale.US, "%.5f, %.5f", parkedCar.lat, parkedCar.lon)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = PhoneAutomotivePalette.CardShape,
        color = PhoneAutomotivePalette.CardSurface,
        border = BorderStroke(1.dp, PhoneAutomotivePalette.AccentCyan.copy(alpha = 0.35f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(PhoneAutomotivePalette.AccentCyan.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = PhoneIcons.LocationPin,
                            contentDescription = "Auto parcheggiata",
                            tint = PhoneAutomotivePalette.AccentCyan,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Auto parcheggiata",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = PhoneAutomotivePalette.TextPrimary,
                        )
                        Text(
                            text = "$timeLabel • $subtitle",
                            style = MaterialTheme.typography.bodySmall,
                            color = PhoneAutomotivePalette.TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(onClick = onClear) {
                    Icon(
                        imageVector = PhoneIcons.Trash,
                        contentDescription = "Rimuovi pin parcheggio",
                        tint = PhoneAutomotivePalette.TextMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Button(
                onClick = onNavigate,
                shape = PhoneAutomotivePalette.ButtonShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PhoneAutomotivePalette.AccentBlue,
                    contentColor = Color.White,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) {
                Text(
                    text = "Portami all'auto",
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

private fun formatParkedTimestamp(timestampMs: Long): String {
    val nowCal = Calendar.getInstance()
    val thenCal = Calendar.getInstance().apply { timeInMillis = timestampMs }
    val sameDay = nowCal.get(Calendar.YEAR) == thenCal.get(Calendar.YEAR) &&
        nowCal.get(Calendar.DAY_OF_YEAR) == thenCal.get(Calendar.DAY_OF_YEAR)
    val timeFmt = SimpleDateFormat("HH:mm", Locale.ITALIAN)
    return if (sameDay) {
        "Oggi, ${timeFmt.format(Date(timestampMs))}"
    } else {
        val dateFmt = SimpleDateFormat("dd/MM HH:mm", Locale.ITALIAN)
        dateFmt.format(Date(timestampMs))
    }
}

private data class SystemHealthIssue(
    val id: String,
    val title: String,
    val subtitle: String,
    val actionLabel: String,
)

private fun formatTripDate(timestampMs: Long): String {
    return SimpleDateFormat("dd/MM HH:mm", Locale.ITALIAN).format(Date(timestampMs))
}

private fun formatTripDuration(durationSec: Long): String {
    val totalMin = (durationSec / 60L).coerceAtLeast(1L)
    val hours = totalMin / 60L
    val mins = totalMin % 60L
    return if (hours > 0L) "${hours}h ${mins}m" else "${mins} min"
}
