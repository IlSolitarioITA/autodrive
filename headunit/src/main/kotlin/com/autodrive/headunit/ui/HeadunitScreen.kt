package com.autodrive.headunit.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autodrive.headunit.audio.BluetoothAudioState
import com.autodrive.headunit.audio.InstalledApp
import com.autodrive.headunit.data.MapThemePreference
import com.autodrive.headunit.data.McuAudioUnlockMode
import com.autodrive.headunit.data.VoiceMicSource
import com.autodrive.headunit.data.VolumeControlTarget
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
    mapThemeMode: MapThemePreference = MapThemePreference.AUTO,
    volumeControlTarget: VolumeControlTarget = VolumeControlTarget.PHONE_BLUETOOTH,
    voiceMicSource: VoiceMicSource = VoiceMicSource.SMARTPHONE,
    installedApps: List<InstalledApp>,
    onSelectMapThemeMode: (MapThemePreference) -> Unit = {},
    onSelectVolumeControlTarget: (VolumeControlTarget) -> Unit = {},
    onSelectVoiceMicSource: (VoiceMicSource) -> Unit = {},
    onStartWifiHost: (WifiHostMode) -> Unit,
    onStopWifiHost: () -> Unit,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onSelectBtPackage: (packageName: String, activityName: String) -> Unit,
    onTestLaunchBtPackage: (packageName: String, activityName: String) -> Unit,
    onSelectMcuUnlockMode: (McuAudioUnlockMode) -> Unit,
    onUnlockMcuAudio: () -> Unit,
    onApplyProxy: (String) -> Unit,
    onClearProxy: () -> Unit,
    onOpenWifiSettings: () -> Unit,
    onTestInternet: (String) -> Unit,
    overlayPermissionGranted: Boolean = true,
    onRequestOverlayPermission: () -> Unit = {},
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

            if (!overlayPermissionGranted) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF3A1E1E),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Permesso 'Mostra sopra altre app' mancante: necessario per tornare automaticamente ad AutoDrive dopo Musica Bluetooth.",
                            color = Color(0xFFFCA5A5),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                        )
                        Button(onClick = onRequestOverlayPermission) {
                            Text("Abilita ora")
                        }
                    }
                }
            }

            // Compact Preferences Bar: Map Theme + Volume Slider Control Target + Assistant Microphone
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Tema Mappa:",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val mapModes = listOf(
                                MapThemePreference.AUTO to "Auto",
                                MapThemePreference.DAY to "Giorno",
                                MapThemePreference.NIGHT to "Notte",
                            )
                            for ((mode, label) in mapModes) {
                                if (mapThemeMode == mode) {
                                    Button(
                                        onClick = { onSelectMapThemeMode(mode) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = { onSelectMapThemeMode(mode) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.weight(1.35f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Controllo Slider Volume:",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val volModes = listOf(
                                VolumeControlTarget.PHONE_BLUETOOTH to "Bluetooth Telefono (Consigliato)",
                                VolumeControlTarget.LOCAL_TABLET to "Locale Tablet",
                            )
                            for ((target, label) in volModes) {
                                if (volumeControlTarget == target) {
                                    Button(
                                        onClick = { onSelectVolumeControlTarget(target) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = { onSelectVolumeControlTarget(target) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Microfono Assistente:",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        val micModes = listOf(
                            VoiceMicSource.SMARTPHONE to "Smartphone (Consigliato con musica)",
                            VoiceMicSource.TABLET to "Tablet Auto",
                        )
                        for ((source, label) in micModes) {
                            if (voiceMicSource == source) {
                                Button(
                                    onClick = { onSelectVoiceMicSource(source) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { onSelectVoiceMicSource(source) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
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
                    onSelectUnlockMode = onSelectMcuUnlockMode,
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
            selectedComponentKey = btState.configuredComponentKey,
            selectedPackage = btState.configuredPackage,
            onSelect = { pkg, act ->
                onSelectBtPackage(pkg, act)
                showAppPicker = false
            },
            onTestLaunch = onTestLaunchBtPackage,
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
    val qrBitmap = remember(state.ssid, state.passphrase, state.hostAddress) {
        val ssid = state.ssid
        val pass = state.passphrase
        if (!ssid.isNullOrBlank() && !pass.isNullOrBlank()) {
            val payload = QrCodeGenerator.encodeWifiPairingJson(
                ssid = ssid,
                passphrase = pass,
                ip = state.hostAddress,
            )
            QrCodeGenerator.generateBitmap(payload, sizePx = 280)
        } else {
            null
        }
    }

    Card(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Local Wi-Fi Host",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Stato: ${state.status.name} • ${if (state.mode == WifiHostMode.LOCAL_ONLY_HOTSPOT) "Hotspot 2.4GHz" else "Wi-Fi Direct"}",
                style = MaterialTheme.typography.bodySmall,
            )
            HorizontalDivider()
            Text(
                text = "SSID: ${state.ssid ?: "—"}",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "PASS: ${state.passphrase ?: "—"}",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "IP:   ${state.hostAddress}",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.bodySmall,
            )

            if (qrBitmap != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "QR abbinamento Wi-Fi",
                        modifier = Modifier
                            .size(132.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White)
                            .padding(4.dp),
                    )
                }
            }

            state.statusMessage?.let { msg ->
                Text(
                    text = msg,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            state.errorMessage?.let { err ->
                Text(
                    text = err,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = { onStart(WifiHostMode.WIFI_DIRECT) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Wi-Fi Direct", maxLines = 1)
                }
                OutlinedButton(
                    onClick = { onStart(WifiHostMode.LOCAL_ONLY_HOTSPOT) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Hotspot", maxLines = 1)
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
    onSelectUnlockMode: (McuAudioUnlockMode) -> Unit,
    onUnlockNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("MCU Bluetooth Audio", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("A2DP: ${if (state.a2dpConnected) "CONNECTED" else "DISCONNECTED"}", style = MaterialTheme.typography.bodySmall)
            Text("HFP: ${if (state.hfpConnected) "CONNECTED" else "DISCONNECTED"}", style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text(
                text = "Modalità Sblocco MCU:",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val modes = listOf(
                    McuAudioUnlockMode.AUTO to "Auto",
                    McuAudioUnlockMode.ALWAYS to "Sempre",
                    McuAudioUnlockMode.DISABLED to "Disattivato",
                )
                for ((mode, label) in modes) {
                    val selected = state.unlockMode == mode
                    if (selected) {
                        Button(
                            onClick = { onSelectUnlockMode(mode) },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = { onSelectUnlockMode(mode) },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }
            Text(
                text = "BT Music: ${state.effectivePackage.ifBlank { "Non configurata" }}",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = state.statusMessage,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.weight(1f))
            OutlinedButton(onClick = onOpenPicker, modifier = Modifier.fillMaxWidth()) {
                Text("Select BT Music App")
            }
            Button(
                onClick = onUnlockNow,
                enabled = state.effectivePackage.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Unlock MCU Audio (800ms)")
            }
        }
    }
}

@Composable
private fun BtAppPickerDialog(
    apps: List<InstalledApp>,
    selectedComponentKey: String,
    selectedPackage: String,
    onSelect: (packageName: String, activityName: String) -> Unit,
    onTestLaunch: (packageName: String, activityName: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var manualPackage by remember(selectedPackage) { mutableStateOf(selectedPackage) }

    val filtered = remember(apps, query) {
        if (query.isBlank()) apps
        else apps.filter {
            it.label.contains(query, ignoreCase = true) ||
                it.packageName.contains(query, ignoreCase = true) ||
                it.activityName.contains(query, ignoreCase = true)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Seleziona App Musica Bluetooth (${filtered.size})") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Cerca per nome app, package o activity") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = manualPackage,
                        onValueChange = { manualPackage = it },
                        label = { Text("Package name manuale (opzionale)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = { onTestLaunch(manualPackage.trim(), "") },
                        enabled = manualPackage.isNotBlank(),
                    ) {
                        Text("Testa avvio")
                    }
                    Button(
                        onClick = { onSelect(manualPackage.trim(), "") },
                        enabled = manualPackage.isNotBlank(),
                    ) {
                        Text("Salva")
                    }
                }
                LazyColumn(modifier = Modifier.height(230.dp)) {
                    items(filtered, key = { it.componentKey }) { app ->
                        val isSelected = app.componentKey == selectedComponentKey
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    manualPackage = app.packageName
                                    onSelect(app.packageName, app.activityName)
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            val bmp = app.iconBitmap
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = app.label,
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(8.dp)),
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF28354B)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = app.label.take(1).uppercase(),
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (isSelected) "${app.label} (Selezionata)" else app.label,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = app.componentKey,
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            TextButton(onClick = { onTestLaunch(app.packageName, app.activityName) }) {
                                Text("Testa")
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Chiudi")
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
