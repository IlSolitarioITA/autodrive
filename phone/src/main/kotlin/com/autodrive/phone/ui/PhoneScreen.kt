package com.autodrive.phone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.autodrive.phone.data.PhoneSettings
import com.autodrive.phone.network.PhoneConnectionState
import com.autodrive.phone.network.ProxyServerState
import com.autodrive.phone.ota.PhoneOtaState
import com.autodrive.phone.ota.PhoneOtaStatus
import com.autodrive.protocol.NetworkConfig
import com.autodrive.protocol.PlaceCategory
import com.autodrive.protocol.SavedPlace
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

@Composable
fun PhonePhase1Screen(
    settingsFlow: Flow<PhoneSettings>,
    connectionStateFlow: StateFlow<PhoneConnectionState>,
    proxyStateFlow: StateFlow<ProxyServerState>,
    mediaBridgeActiveFlow: StateFlow<Boolean>,
    placesFlow: StateFlow<List<SavedPlace>>,
    otaStateFlow: StateFlow<PhoneOtaState>,
    onSaveConfig: (ssid: String, passphrase: String, hostOverride: String) -> Unit,
    onStartService: (ssid: String, passphrase: String, hostOverride: String) -> Unit,
    onStopService: () -> Unit,
    onSendDestination: (String) -> Unit,
    onSendPlace: (SavedPlace) -> Unit,
    onSaveHome: (String) -> Unit,
    onSaveWork: (String) -> Unit,
    onSaveOtaRepo: (String) -> Unit,
    onCheckOtaUpdates: (String) -> Unit,
    onRequestPermissions: () -> Unit,
    onOpenNotificationAccess: () -> Unit,
) {
    val savedSettings by settingsFlow.collectAsState(initial = PhoneSettings())
    val state by connectionStateFlow.collectAsState()
    val proxyState by proxyStateFlow.collectAsState()
    val mediaBridgeActive by mediaBridgeActiveFlow.collectAsState()
    val places by placesFlow.collectAsState()
    val otaState by otaStateFlow.collectAsState()

    var destinationInput by remember { mutableStateOf("") }
    var otaRepoInput by remember { mutableStateOf("") }
    var otaRepoInitialized by remember { mutableStateOf(false) }

    LaunchedEffect(savedSettings.otaRepoUrl) {
        if (!otaRepoInitialized && savedSettings.otaRepoUrl.isNotBlank()) {
            otaRepoInput = savedSettings.otaRepoUrl
            otaRepoInitialized = true
        }
    }

    var ssid by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var hostOverride by remember { mutableStateOf("") }
    var initializedFromStore by remember { mutableStateOf(false) }

    LaunchedEffect(savedSettings) {
        if (!initializedFromStore &&
            (savedSettings.wifiSsid.isNotBlank() || savedSettings.wifiPassphrase.isNotBlank())
        ) {
            ssid = savedSettings.wifiSsid
            passphrase = savedSettings.wifiPassphrase
            hostOverride = savedSettings.hostIpOverride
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
        "${((nowMs - last).coerceAtLeast(0L)) / 1000L}s ago"
    } ?: "—"

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "AutoDrive Companion",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                OutlinedButton(onClick = onRequestPermissions) {
                    Text("Permissions")
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Tablet Local Wi-Fi Credentials",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    OutlinedTextField(
                        value = ssid,
                        onValueChange = { ssid = it },
                        label = { Text("Tablet Wi-Fi SSID (e.g. DIRECT-xx-...)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { passphrase = it },
                        label = { Text("Passphrase") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = hostOverride,
                        onValueChange = { hostOverride = it },
                        label = { Text("Host IP override (optional, default auto / 192.168.49.1)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { onSaveConfig(ssid, passphrase, hostOverride) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Save")
                        }
                        Button(
                            onClick = {
                                onSaveConfig(ssid, passphrase, hostOverride)
                                onStartService(ssid, passphrase, hostOverride)
                            },
                            enabled = ssid.isNotBlank(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Connect")
                        }
                    }
                    if (state.serviceRunning) {
                        OutlinedButton(
                            onClick = onStopService,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Disconnect & Stop Service")
                        }
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Live Dual-Network & WebSocket Status",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text("Foreground Service: ${if (state.serviceRunning) "RUNNING" else "STOPPED"}")
                    Text("Local Wi-Fi Link: ${state.wifiStatus.name}")
                    Text("Cellular 4G/5G Active: ${if (state.cellularActive) "YES (Preserved)" else "NO"}")
                    Text("Target Endpoint: ws://${state.wifiGatewayIp}:${NetworkConfig.WS_PORT}/ws")
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text("WebSocket: ${state.wsStatus.name}")
                    Text("Headunit Peer: ${state.peerName ?: "—"} (${state.peerAppVersion ?: "—"})")
                    Text("Last Heartbeat: $heartbeatAge")
                    Text("Ping RTT: ${state.lastPingRttMs?.let { "${it} ms" } ?: "—"}")
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text(
                        text = "HTTP/HTTPS Proxy (:8766): ${if (proxyState.running) "ACTIVE (${proxyState.bindAddress}:${proxyState.port})" else "STOPPED"}",
                    )
                    Text("Proxy Active / Total Conns: ${proxyState.activeConnections} / ${proxyState.totalConnections}")
                    proxyState.lastError?.let { proxyErr ->
                        Text(
                            text = proxyErr,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text("Media & Notifications Bridge: ${if (mediaBridgeActive) "ACTIVE" else "GRANT NOTIFICATION ACCESS"}")
                    OutlinedButton(
                        onClick = onOpenNotificationAccess,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Open Notification / Media Access Settings")
                    }
                    if (state.reconnectAttempt > 0) {
                        Text("Reconnect attempt: #${state.reconnectAttempt}")
                    }
                    state.errorMessage?.let { err ->
                        Text(
                            text = err,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Invia destinazione all'auto",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    OutlinedTextField(
                        value = destinationInput,
                        onValueChange = { destinationInput = it },
                        label = { Text("Indirizzo, luogo o link Google Maps") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                if (destinationInput.isNotBlank()) {
                                    onSendDestination(destinationInput)
                                    destinationInput = ""
                                }
                            },
                            enabled = destinationInput.isNotBlank(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Invia all'auto")
                        }
                        OutlinedButton(
                            onClick = {
                                if (destinationInput.isNotBlank()) {
                                    onSaveHome(destinationInput)
                                    destinationInput = ""
                                }
                            },
                            enabled = destinationInput.isNotBlank(),
                        ) {
                            Text("Salva Casa")
                        }
                        OutlinedButton(
                            onClick = {
                                if (destinationInput.isNotBlank()) {
                                    onSaveWork(destinationInput)
                                    destinationInput = ""
                                }
                            },
                            enabled = destinationInput.isNotBlank(),
                        ) {
                            Text("Salva Lavoro")
                        }
                    }

                    val home = places.firstOrNull { it.category == PlaceCategory.HOME }
                    val work = places.firstOrNull { it.category == PlaceCategory.WORK }
                    if (home != null || work != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (home != null) {
                                OutlinedButton(
                                    onClick = { onSendPlace(home) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Naviga verso Casa")
                                }
                            }
                            if (work != null) {
                                OutlinedButton(
                                    onClick = { onSendPlace(work) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Naviga verso Lavoro")
                                }
                            }
                        }
                    }

                    Text(
                        text = "Preferiti/Recenti sincronizzati: ${places.size} • Puoi anche condividere un luogo direttamente da Google Maps.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Aggiornamenti OTA Headunit (GitHub Releases)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    OutlinedTextField(
                        value = otaRepoInput,
                        onValueChange = { otaRepoInput = it },
                        label = { Text("Repository GitHub (es. utente/autodrive)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { onSaveOtaRepo(otaRepoInput) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Salva Repo")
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
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Controlla OTA")
                        }
                    }

                    Text("Stato OTA: ${otaState.status.name}")
                    Text(otaState.statusMessage, style = MaterialTheme.typography.bodySmall)
                    if (otaState.tabletVersionRaw != null) {
                        Text(
                            text = "Tablet: ${otaState.tabletVersionRaw} • Remoto: ${otaState.remoteVersionName ?: "—"}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (otaState.status == PhoneOtaStatus.DOWNLOADING) {
                        LinearProgressIndicator(
                            progress = { otaState.downloadProgress },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (otaState.status == PhoneOtaStatus.TRANSFERRING) {
                        LinearProgressIndicator(
                            progress = { otaState.transferProgress },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}
