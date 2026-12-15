package com.autodrive.headunit.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.autodrive.headunit.audio.BluetoothAudioState
import com.autodrive.headunit.audio.InstalledApp
import com.autodrive.headunit.data.WifiHostMode
import com.autodrive.headunit.network.ConnectionState
import com.autodrive.headunit.network.ServerStatus
import com.autodrive.headunit.network.TabletProxyState
import com.autodrive.headunit.network.WifiHostState
import com.autodrive.headunit.network.WifiHostStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

@Composable
fun HeadunitPhase1Screen(
    wifiStateFlow: StateFlow<WifiHostState>,
    serverStateFlow: StateFlow<ConnectionState>,
    btAudioStateFlow: StateFlow<BluetoothAudioState>,
    proxyStateFlow: StateFlow<TabletProxyState>,
    installedApps: List<InstalledApp>,
    onStartWifiHost: (WifiHostMode) -> Unit,
    onStopWifiHost: () -> Unit,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onSelectBtPackage: (String) -> Unit,
    onUnlockMcuAudio: () -> Unit,
    onApplyProxy: (String) -> Unit,
    onClearProxy: () -> Unit,
    onOpenWifiSettings: () -> Unit,
    onTestInternet: (String) -> Unit,
    onRequestPermissions: () -> Unit,
) {
    val wifiState by wifiStateFlow.collectAsState()
    val serverState by serverStateFlow.collectAsState()
    val btState by btAudioStateFlow.collectAsState()
    val proxyState by proxyStateFlow.collectAsState()

    var showAppPicker by remember { mutableStateOf(false) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "AutoDrive Headunit — Rete, Proxy & Audio MCU",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                OutlinedButton(onClick = onRequestPermissions) {
                    Text("Permissions")
                }
            }

            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                WifiHostCard(
                    state = wifiState,
                    onStart = onStartWifiHost,
                    onStop = onStopWifiHost,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
                WebSocketServerCard(
                    state = serverState,
                    nowMs = nowMs,
                    onStart = onStartServer,
                    onStop = onStopServer,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
                TabletProxyCard(
                    state = proxyState,
                    onApplyProxy = onApplyProxy,
                    onClearProxy = onClearProxy,
                    onOpenWifiSettings = onOpenWifiSettings,
                    onTestInternet = onTestInternet,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
                McuBluetoothCard(
                    state = btState,
                    onOpenPicker = { showAppPicker = true },
                    onUnlockNow = onUnlockMcuAudio,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
            }
        }
    }

    if (showAppPicker) {
        BtAppPickerDialog(
            apps = installedApps,
            selectedPackage = btState.configuredPackage,
            onSelect = { pkg ->
                onSelectBtPackage(pkg)
                showAppPicker = false
            },
            onDismiss = { showAppPicker = false },
        )
    }
}

@Composable
private fun WifiHostCard(
    state: WifiHostState,
    onStart: (WifiHostMode) -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Local Wi-Fi Host", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("Status: ${state.status.name}")
            Text("Mode: ${state.mode.name}")
            Text("Host IP: ${state.hostAddress}")
            HorizontalDivider()
            Text("SSID: ${state.ssid ?: "—"}", fontWeight = FontWeight.Medium)
            Text("Passphrase: ${state.passphrase ?: "—"}", fontWeight = FontWeight.Medium)
            state.errorMessage?.let { err ->
                Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(modifier = Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onStart(WifiHostMode.WIFI_DIRECT) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Wi-Fi Direct")
                }
                OutlinedButton(
                    onClick = { onStart(WifiHostMode.LOCAL_ONLY_HOTSPOT) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Hotspot")
                }
            }
            if (state.status == WifiHostStatus.ACTIVE || state.status == WifiHostStatus.STARTING) {
                OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
                    Text("Stop Host")
                }
            }
        }
    }
}

@Composable
private fun WebSocketServerCard(
    state: ConnectionState,
    nowMs: Long,
    onStart: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val heartbeatAgeText = state.lastHeartbeatReceivedMs?.let { last ->
        val sec = ((nowMs - last).coerceAtLeast(0L)) / 1000L
        "${sec}s ago"
    } ?: "—"

    Card(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("WebSocket Server", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("Status: ${state.status.name}")
            Text("Port: ${state.port}")
            HorizontalDivider()
            Text("Peer: ${state.peerName ?: "Waiting for phone..."}")
            Text("Peer App: ${state.peerAppVersion ?: "—"}")
            Text("Last Heartbeat: $heartbeatAgeText")
            Text("Ping RTT: ${state.lastPingRttMs?.let { "${it} ms" } ?: "—"}")
            state.lastError?.let { err ->
                Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(modifier = Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onStart,
                    enabled = state.status == ServerStatus.STOPPED,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Start")
                }
                OutlinedButton(
                    onClick = onStop,
                    enabled = state.status != ServerStatus.STOPPED,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Stop")
                }
            }
        }
    }
}

@Composable
private fun McuBluetoothCard(
    state: BluetoothAudioState,
    onOpenPicker: () -> Unit,
    onUnlockNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("MCU Bluetooth Audio", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("A2DP: ${if (state.a2dpConnected) "CONNECTED" else "DISCONNECTED"}")
            Text("HFP: ${if (state.hfpConnected) "CONNECTED" else "DISCONNECTED"}")
            HorizontalDivider()
            Text(
                text = "BT Music App: ${state.configuredPackage.ifBlank { "Not configured" }}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = state.statusMessage,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(modifier = Modifier.weight(1f))
            OutlinedButton(onClick = onOpenPicker, modifier = Modifier.fillMaxWidth()) {
                Text("Select BT Music App")
            }
            Button(
                onClick = onUnlockNow,
                enabled = state.configuredPackage.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Unlock MCU Audio (600ms)")
            }
        }
    }
}

@Composable
private fun BtAppPickerDialog(
    apps: List<InstalledApp>,
    selectedPackage: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(apps, query) {
        if (query.isBlank()) apps
        else apps.filter {
            it.label.contains(query, ignoreCase = true) ||
                it.packageName.contains(query, ignoreCase = true)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select Native BT Music App") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Filter apps") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                LazyColumn(modifier = Modifier.height(260.dp)) {
                    items(filtered, key = { it.packageName }) { app ->
                        val isSelected = app.packageName == selectedPackage
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(app.packageName) }
                                .padding(vertical = 8.dp),
                        ) {
                            Text(
                                text = if (isSelected) "${app.label} (Selected)" else app.label,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            )
                            Text(
                                text = app.packageName,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        },
    )
}

@Composable
private fun TabletProxyCard(
    state: TabletProxyState,
    onApplyProxy: (String) -> Unit,
    onClearProxy: () -> Unit,
    onOpenWifiSettings: () -> Unit,
    onTestInternet: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var proxyHostInput by remember(state.proxyHost) { mutableStateOf(state.proxyHost) }

    Card(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Proxy Rete Tablet",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Internet via Telefono: ${if (state.internetViaPhoneActive) "Attivo" else "Inattivo"}",
                fontWeight = FontWeight.Bold,
                color = if (state.internetViaPhoneActive) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
            Text(
                text = "Proxy sistema: ${state.currentGlobalProxy.ifBlank { "Non impostato" }}",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                value = proxyHostInput,
                onValueChange = { proxyHostInput = it },
                label = { Text("IP Proxy (porta :${state.proxyPort})") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = if (state.hasWriteSecureSettings) {
                    "WRITE_SECURE_SETTINGS attivo: applicazione automatica pronta."
                } else {
                    "Guida: Impostazioni Wi-Fi → Modifica rete → Proxy manuale → $proxyHostInput:${state.proxyPort}"
                },
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = state.statusMessage,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(modifier = Modifier.weight(1f))
            Button(
                onClick = { onApplyProxy(proxyHostInput) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (state.hasWriteSecureSettings) "Applica Proxy Auto" else "Imposta Proxy Wi-Fi")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onTestInternet(proxyHostInput) },
                    enabled = !state.checkingReachability,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (state.checkingReachability) "Test..." else "Test Google")
                }
                OutlinedButton(
                    onClick = if (state.hasWriteSecureSettings) onClearProxy else onOpenWifiSettings,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (state.hasWriteSecureSettings) "Rimuovi" else "Wi-Fi")
                }
            }
        }
    }
}
