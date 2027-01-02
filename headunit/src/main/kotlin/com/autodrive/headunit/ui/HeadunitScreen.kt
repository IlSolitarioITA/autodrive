package com.autodrive.headunit.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autodrive.headunit.BuildConfig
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
import com.autodrive.headunit.ota.HeadunitOtaState
import com.autodrive.headunit.ota.HeadunitOtaStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

private enum class SettingsCategory(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
) {
    CONNECTION("Connessione", "Wi-Fi & Telefono", CoolwalkIcons.Home),
    MAP_GPS("Mappa & GPS", "Tema & Navigazione", CoolwalkIcons.Navigation),
    AUDIO_VOICE("Audio & Voce", "Volume, Mic & MCU", CoolwalkIcons.MusicNote),
    SYSTEM("Sistema", "Permessi & Stato", CoolwalkIcons.Settings),
}

private val SettingsBg = Color(0xFF0B0F17)
private val SettingsSidebarBg = Color(0xFF101622)
private val SettingsCardBg = Color(0xFF151C2B)
private val SettingsCardBorder = Color(0x18FFFFFF)
private val SettingsAccent = Color(0xFF29B6F6)
private val SettingsSuccess = Color(0xFF34D399)
private val SettingsWarn = Color(0xFFF59E0B)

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
    otaState: HeadunitOtaState = HeadunitOtaState(),
    onAcceptOta: () -> Unit = {},
) {
    val wifiState by wifiStateFlow.collectAsState()
    val serverState by serverStateFlow.collectAsState()
    val btState by btAudioStateFlow.collectAsState()
    val proxyState by proxyStateFlow.collectAsState()

    var selectedCategory by remember { mutableStateOf(SettingsCategory.CONNECTION) }
    var showAppPicker by remember { mutableStateOf(false) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = SettingsBg,
    ) {
        Row(modifier = Modifier.fillMaxSize()) {
            // Left compact navigation sidebar (4 automotive categories)
            Column(
                modifier = Modifier
                    .width(228.dp)
                    .fillMaxHeight()
                    .background(SettingsSidebarBg)
                    .padding(horizontal = 14.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) {
                    Text(
                        text = "Impostazioni",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Text(
                        text = if (serverState.status == ServerStatus.CONNECTED) {
                            "Connesso a ${serverState.peerName ?: "Telefono"}"
                        } else {
                            "In attesa del telefono"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (serverState.status == ServerStatus.CONNECTED) SettingsSuccess else CoolwalkPalette.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

                SettingsCategory.entries.forEach { category ->
                    val isSelected = selectedCategory == category
                    val badgeColor = when (category) {
                        SettingsCategory.CONNECTION -> if (serverState.status == ServerStatus.CONNECTED) SettingsSuccess else SettingsWarn
                        SettingsCategory.MAP_GPS -> if (proxyState.internetViaPhoneActive) SettingsSuccess else null
                        SettingsCategory.AUDIO_VOICE -> if (btState.a2dpConnected || serverState.peerCarBluetoothConnected) SettingsSuccess else null
                        SettingsCategory.SYSTEM -> if (!overlayPermissionGranted) SettingsWarn else SettingsSuccess
                    }

                    Surface(
                        onClick = { selectedCategory = category },
                        shape = RoundedCornerShape(16.dp),
                        color = if (isSelected) SettingsAccent.copy(alpha = 0.18f) else Color.Transparent,
                        border = if (isSelected) BorderStroke(1.dp, SettingsAccent.copy(alpha = 0.55f)) else null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = category.icon,
                                contentDescription = category.title,
                                tint = if (isSelected) SettingsAccent else CoolwalkPalette.TextSecondary,
                                modifier = Modifier.size(22.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = category.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSelected) Color.White else CoolwalkPalette.TextPrimary.copy(alpha = 0.85f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = category.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CoolwalkPalette.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (badgeColor != null) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(badgeColor),
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                if (!overlayPermissionGranted) {
                    Surface(
                        onClick = onRequestOverlayPermission,
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFF3A1E1E),
                        border = BorderStroke(1.dp, Color(0x55FCA5A5)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Abilita 'Sopra altre app'",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFFCA5A5),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
            }

            // Right spacious detail pane
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = selectedCategory.title,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )

                when (selectedCategory) {
                    SettingsCategory.CONNECTION -> ConnectionSettingsPane(
                        wifiState = wifiState,
                        serverState = serverState,
                        proxyState = proxyState,
                        nowMs = nowMs,
                        onStartWifiHost = onStartWifiHost,
                        onStopWifiHost = onStopWifiHost,
                        onStartServer = onStartServer,
                        onStopServer = onStopServer,
                        onApplyProxy = onApplyProxy,
                        onClearProxy = onClearProxy,
                        onOpenWifiSettings = onOpenWifiSettings,
                        onTestInternet = onTestInternet,
                    )

                    SettingsCategory.MAP_GPS -> MapGpsSettingsPane(
                        mapThemeMode = mapThemeMode,
                        proxyState = proxyState,
                        onSelectMapThemeMode = onSelectMapThemeMode,
                        onTestInternet = onTestInternet,
                    )

                    SettingsCategory.AUDIO_VOICE -> AudioVoiceSettingsPane(
                        volumeControlTarget = volumeControlTarget,
                        voiceMicSource = voiceMicSource,
                        btState = btState,
                        onSelectVolumeControlTarget = onSelectVolumeControlTarget,
                        onSelectVoiceMicSource = onSelectVoiceMicSource,
                        onSelectMcuUnlockMode = onSelectMcuUnlockMode,
                        onOpenBtPicker = { showAppPicker = true },
                        onUnlockMcuAudio = onUnlockMcuAudio,
                    )

                    SettingsCategory.SYSTEM -> SystemSettingsPane(
                        overlayPermissionGranted = overlayPermissionGranted,
                        wifiState = wifiState,
                        serverState = serverState,
                        proxyState = proxyState,
                        btState = btState,
                        otaState = otaState,
                        nowMs = nowMs,
                        onRequestOverlayPermission = onRequestOverlayPermission,
                        onRequestPermissions = onRequestPermissions,
                        onAcceptOta = onAcceptOta,
                    )
                }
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
private fun SettingsSectionCard(
    title: String,
    subtitle: String? = null,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = SettingsCardBg,
        border = BorderStroke(1.dp, SettingsCardBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = CoolwalkPalette.TextSecondary,
                    )
                }
            }
            content()
        }
    }
}

@Composable
private fun <T> SettingsSegmentedRow(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        for ((value, label) in options) {
            val isSelected = value == selected
            Surface(
                onClick = { onSelect(value) },
                shape = RoundedCornerShape(14.dp),
                color = if (isSelected) SettingsAccent else Color.White.copy(alpha = 0.06f),
                border = if (isSelected) null else BorderStroke(1.dp, Color.White.copy(alpha = 0.10f)),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (isSelected) Color(0xFF09101A) else Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun CollapsibleDiagnosticsCard(
    title: String = "Diagnostica avanzata",
    content: @Composable () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFF101624),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = CoolwalkPalette.TextSecondary,
                )
                Text(
                    text = if (expanded) "Nascondi ▲" else "Mostra ▼",
                    style = MaterialTheme.typography.labelMedium,
                    color = SettingsAccent,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 18.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                    content()
                }
            }
        }
    }
}

@Composable
private fun ConnectionSettingsPane(
    wifiState: WifiHostState,
    serverState: ConnectionState,
    proxyState: TabletProxyState,
    nowMs: Long,
    onStartWifiHost: (WifiHostMode) -> Unit,
    onStopWifiHost: () -> Unit,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onApplyProxy: (String) -> Unit,
    onClearProxy: () -> Unit,
    onOpenWifiSettings: () -> Unit,
    onTestInternet: (String) -> Unit,
) {
    var proxyHostInput by remember(proxyState.proxyHost) { mutableStateOf(proxyState.proxyHost) }

    val qrBitmap = remember(wifiState.ssid, wifiState.passphrase, wifiState.hostAddress) {
        val ssid = wifiState.ssid
        val pass = wifiState.passphrase
        if (!ssid.isNullOrBlank() && !pass.isNullOrBlank()) {
            val payload = QrCodeGenerator.encodeWifiPairingJson(
                ssid = ssid,
                passphrase = pass,
                ip = wifiState.hostAddress,
            )
            QrCodeGenerator.generateBitmap(payload, sizePx = 280)
        } else {
            null
        }
    }

    val heartbeatAgeText = serverState.lastHeartbeatReceivedMs?.let { last ->
        val sec = ((nowMs - last).coerceAtLeast(0L)) / 1000L
        "${sec}s fa"
    } ?: "—"

    SettingsSectionCard(
        title = "Collegamento Smartphone",
        subtitle = if (serverState.status == ServerStatus.CONNECTED) {
            "Connesso a ${serverState.peerName ?: "Telefono"} • Internet proxy ${if (proxyState.internetViaPhoneActive) "attivo" else "in attesa"}"
        } else {
            "Scansiona il QR dal telefono oppure lascia l'avvio automatico via Bluetooth"
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (qrBitmap != null) {
                Image(
                    bitmap = qrBitmap.asImageBitmap(),
                    contentDescription = "QR abbinamento Wi-Fi",
                    modifier = Modifier
                        .size(144.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White)
                        .padding(6.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Modalità Rete Locale (${if (wifiState.mode == WifiHostMode.LOCAL_ONLY_HOTSPOT) "Hotspot 2.4GHz" else "Wi-Fi Direct"})",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { onStartWifiHost(WifiHostMode.WIFI_DIRECT) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (wifiState.mode == WifiHostMode.WIFI_DIRECT && wifiState.status == WifiHostStatus.ACTIVE) {
                                SettingsAccent
                            } else {
                                Color(0xFF233044)
                            },
                            contentColor = if (wifiState.mode == WifiHostMode.WIFI_DIRECT && wifiState.status == WifiHostStatus.ACTIVE) {
                                Color(0xFF09101A)
                            } else {
                                Color.White
                            },
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                    ) {
                        Text("Wi-Fi Direct", fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = { onStartWifiHost(WifiHostMode.LOCAL_ONLY_HOTSPOT) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (wifiState.mode == WifiHostMode.LOCAL_ONLY_HOTSPOT && wifiState.status == WifiHostStatus.ACTIVE) {
                                SettingsAccent
                            } else {
                                Color(0xFF233044)
                            },
                            contentColor = if (wifiState.mode == WifiHostMode.LOCAL_ONLY_HOTSPOT && wifiState.status == WifiHostStatus.ACTIVE) {
                                Color(0xFF09101A)
                            } else {
                                Color.White
                            },
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                    ) {
                        Text("Hotspot", fontWeight = FontWeight.Bold)
                    }
                }
                wifiState.statusMessage?.let { msg ->
                    Text(text = msg, color = SettingsAccent, style = MaterialTheme.typography.bodySmall)
                }
                wifiState.errorMessage?.let { err ->
                    Text(text = err, color = Color(0xFFF87171), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    CollapsibleDiagnosticsCard(title = "Diagnostica avanzata (Rete, WebSocket & Proxy)") {
        DiagnosticKeyValue("Stato Host Wi-Fi", wifiState.status.name)
        DiagnosticKeyValue("SSID", wifiState.ssid ?: "—")
        DiagnosticKeyValue("Password", wifiState.passphrase ?: "—")
        DiagnosticKeyValue("IP Tablet", wifiState.hostAddress)
        HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
        DiagnosticKeyValue("WebSocket Server", "${serverState.status.name} (porta ${serverState.port})")
        DiagnosticKeyValue("Peer", "${serverState.peerName ?: "—"} (${serverState.peerAppVersion ?: "—"})")
        DiagnosticKeyValue("Heartbeat / Ping RTT", "$heartbeatAgeText • ${serverState.lastPingRttMs?.let { "${it} ms" } ?: "—"}")
        serverState.lastError?.let { err ->
            Text(text = err, color = Color(0xFFF87171), style = MaterialTheme.typography.bodySmall)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onStartServer,
                enabled = serverState.status == ServerStatus.STOPPED,
                modifier = Modifier.weight(1f),
            ) { Text("Avvia WS") }
            OutlinedButton(
                onClick = onStopServer,
                enabled = serverState.status != ServerStatus.STOPPED,
                modifier = Modifier.weight(1f),
            ) { Text("Ferma WS") }
            if (wifiState.status == WifiHostStatus.ACTIVE || wifiState.status == WifiHostStatus.STARTING) {
                OutlinedButton(
                    onClick = onStopWifiHost,
                    modifier = Modifier.weight(1f),
                ) { Text("Stop Host") }
            }
        }

        HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
        DiagnosticKeyValue("Internet via Telefono", if (proxyState.internetViaPhoneActive) "Attivo" else "Inattivo")
        DiagnosticKeyValue("Proxy sistema", proxyState.currentGlobalProxy.ifBlank { "Non impostato" })
        OutlinedTextField(
            value = proxyHostInput,
            onValueChange = { proxyHostInput = it },
            label = { Text("IP Proxy (porta :${proxyState.proxyPort})") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = proxyState.statusMessage,
            style = MaterialTheme.typography.bodySmall,
            color = CoolwalkPalette.TextSecondary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onApplyProxy(proxyHostInput) },
                modifier = Modifier.weight(1f),
            ) {
                Text(if (proxyState.hasWriteSecureSettings) "Applica Proxy" else "Imposta Proxy")
            }
            OutlinedButton(
                onClick = { onTestInternet(proxyHostInput) },
                enabled = !proxyState.checkingReachability,
                modifier = Modifier.weight(1f),
            ) {
                Text(if (proxyState.checkingReachability) "Test..." else "Test Internet")
            }
            OutlinedButton(
                onClick = if (proxyState.hasWriteSecureSettings) onClearProxy else onOpenWifiSettings,
                modifier = Modifier.weight(1f),
            ) {
                Text(if (proxyState.hasWriteSecureSettings) "Rimuovi" else "Wi-Fi")
            }
        }
    }
}

@Composable
private fun MapGpsSettingsPane(
    mapThemeMode: MapThemePreference,
    proxyState: TabletProxyState,
    onSelectMapThemeMode: (MapThemePreference) -> Unit,
    onTestInternet: (String) -> Unit,
) {
    SettingsSectionCard(
        title = "Tema Mappa Giorno / Notte",
        subtitle = "In modalità Auto la mappa segue automaticamente alba e tramonto astronomici GPS.",
    ) {
        SettingsSegmentedRow(
            options = listOf(
                MapThemePreference.AUTO to "Auto (Alba/Tramonto)",
                MapThemePreference.DAY to "Giorno",
                MapThemePreference.NIGHT to "Notte",
            ),
            selected = mapThemeMode,
            onSelect = onSelectMapThemeMode,
        )
    }

    SettingsSectionCard(
        title = "Sorgente GPS & Mappe Online",
        subtitle = "Quando lo smartphone è connesso, AutoDrive usa il GPS ad alta frequenza del telefono (fallback automatico sul tablet dopo 3s).",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (proxyState.internetViaPhoneActive) "Tasselli Mappa Online Attivi" else "Proxy Internet in attesa",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (proxyState.internetViaPhoneActive) SettingsSuccess else SettingsWarn,
                )
                Text(
                    text = "Ricerca luoghi, traffico live e percorsi transitano in 4G/5G dallo smartphone.",
                    style = MaterialTheme.typography.bodySmall,
                    color = CoolwalkPalette.TextSecondary,
                )
            }
            OutlinedButton(
                onClick = { onTestInternet(proxyState.proxyHost) },
                enabled = !proxyState.checkingReachability && proxyState.proxyHost.isNotBlank(),
                modifier = Modifier.height(46.dp),
            ) {
                Text(if (proxyState.checkingReachability) "Test..." else "Verifica Rete")
            }
        }
    }
}

@Composable
private fun AudioVoiceSettingsPane(
    volumeControlTarget: VolumeControlTarget,
    voiceMicSource: VoiceMicSource,
    btState: BluetoothAudioState,
    onSelectVolumeControlTarget: (VolumeControlTarget) -> Unit,
    onSelectVoiceMicSource: (VoiceMicSource) -> Unit,
    onSelectMcuUnlockMode: (McuAudioUnlockMode) -> Unit,
    onOpenBtPicker: () -> Unit,
    onUnlockMcuAudio: () -> Unit,
) {
    SettingsSectionCard(
        title = "Sblocco Audio Bluetooth Auto (MCU)",
        subtitle = "Alcune autoradio Android richiedono l'avvio iniziale dell'app Musica Bluetooth per aprire il canale A2DP.",
    ) {
        SettingsSegmentedRow(
            options = listOf(
                McuAudioUnlockMode.AUTO to "Auto",
                McuAudioUnlockMode.ALWAYS to "Sempre",
                McuAudioUnlockMode.DISABLED to "Disattivato",
            ),
            selected = btState.unlockMode,
            onSelect = onSelectMcuUnlockMode,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onOpenBtPicker,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Text("Scegli App BT Music", fontWeight = FontWeight.SemiBold)
            }
            Button(
                onClick = onUnlockMcuAudio,
                enabled = btState.effectivePackage.isNotBlank(),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Text("Sblocca Audio Ora", fontWeight = FontWeight.Bold)
            }
        }
    }

    CollapsibleDiagnosticsCard(title = "Diagnostica avanzata MCU Bluetooth") {
        DiagnosticKeyValue("Stato A2DP Locale", if (btState.a2dpConnected) "CONNESSO" else "DISCONNESSO")
        DiagnosticKeyValue("Stato HFP Locale", if (btState.hfpConnected) "CONNESSO" else "DISCONNESSO")
        DiagnosticKeyValue("App BT Music", btState.effectivePackage.ifBlank { "Non configurata" })
        DiagnosticKeyValue("Ultimo stato", btState.statusMessage)
    }
}

@Composable
private fun SystemSettingsPane(
    overlayPermissionGranted: Boolean,
    wifiState: WifiHostState,
    serverState: ConnectionState,
    proxyState: TabletProxyState,
    btState: BluetoothAudioState,
    otaState: HeadunitOtaState,
    nowMs: Long,
    onRequestOverlayPermission: () -> Unit,
    onRequestPermissions: () -> Unit,
    onAcceptOta: () -> Unit,
) {
    // Always-available OTA Updates section (persists even if the bottom popup banner is dismissed).
    SettingsSectionCard(
        title = "Aggiornamenti AutoDrive",
        subtitle = "Versione tablet installata: v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})",
    ) {
        if (otaState.hasAvailableUpdate) {
            val targetVer = otaState.availableVersionName
            val phoneVerSuffix = otaState.phoneVersionName.takeIf { it.isNotBlank() }?.let { " • Telefono: v$it" }.orEmpty()
            Text(
                text = "Nuova versione disponibile: v$targetVer$phoneVerSuffix",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (otaState.isPhoneUpToDate) SettingsSuccess else SettingsWarn,
            )
            if (!otaState.isPhoneUpToDate) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF3A2408),
                    border = BorderStroke(1.dp, SettingsWarn.copy(alpha = 0.65f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Aggiorna prima AutoDrive sullo smartphone (v${otaState.remoteVersionName.ifBlank { targetVer }}) per sbloccare l'aggiornamento sul tablet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFDE68A),
                        modifier = Modifier.padding(12.dp),
                    )
                }
            } else if (otaState.statusMessage.isNotBlank()) {
                Text(
                    text = otaState.statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = CoolwalkPalette.TextSecondary,
                )
            }
            if (otaState.status == HeadunitOtaStatus.RECEIVING || otaState.status == HeadunitOtaStatus.VERIFYING) {
                LinearProgressIndicator(
                    progress = { otaState.progress },
                    color = SettingsSuccess,
                    trackColor = Color.White.copy(alpha = 0.14f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                )
            }
            val busy = otaState.status == HeadunitOtaStatus.RECEIVING ||
                otaState.status == HeadunitOtaStatus.VERIFYING ||
                otaState.status == HeadunitOtaStatus.INSTALLING
            Button(
                onClick = onAcceptOta,
                enabled = otaState.isPhoneUpToDate && !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
            ) {
                Text(
                    text = when {
                        !otaState.isPhoneUpToDate -> "Scarica e installa aggiornamento (Bloccato)"
                        otaState.status == HeadunitOtaStatus.RECEIVING -> "Download in corso (${(otaState.progress * 100).toInt()}%)..."
                        otaState.status == HeadunitOtaStatus.VERIFYING -> "Verifica APK..."
                        otaState.status == HeadunitOtaStatus.READY_TO_INSTALL -> "Installa aggiornamento v$targetVer"
                        else -> "Scarica e installa aggiornamento"
                    },
                    fontWeight = FontWeight.Bold,
                )
            }
        } else {
            Text(
                text = "AutoDrive Tablet è aggiornato all'ultima versione disponibile.",
                style = MaterialTheme.typography.bodyMedium,
                color = CoolwalkPalette.TextSecondary,
            )
        }
    }

    SettingsSectionCard(
        title = "Permessi & Comportamento in Primo Piano",
        subtitle = "Necessari per microfono, posizione GPS e ritorno automatico ad AutoDrive dopo Musica Bluetooth.",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Button(
                onClick = onRequestPermissions,
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp),
            ) {
                Text("Verifica Permessi App", fontWeight = FontWeight.Bold)
            }
            if (!overlayPermissionGranted) {
                Button(
                    onClick = onRequestOverlayPermission,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFB91C1C),
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                ) {
                    Text("Abilita 'Sopra altre app'", fontWeight = FontWeight.Bold)
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SettingsSuccess.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, SettingsSuccess.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = "Overlay attivo ✓",
                            color = SettingsSuccess,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }

    val heartbeatAge = serverState.lastHeartbeatReceivedMs?.let { "${((nowMs - it).coerceAtLeast(0L)) / 1000L}s fa" } ?: "—"
    CollapsibleDiagnosticsCard(title = "Diagnostica avanzata di sistema") {
        DiagnosticKeyValue("Host Wi-Fi", "${wifiState.status.name} (${wifiState.hostAddress})")
        DiagnosticKeyValue("WebSocket", "${serverState.status.name} :${serverState.port} • RTT ${serverState.lastPingRttMs?.let { "${it} ms" } ?: "—"}")
        DiagnosticKeyValue("Ultimo Heartbeat", heartbeatAge)
        DiagnosticKeyValue("Proxy HTTP", "${proxyState.proxyHost.ifBlank { "—" }}:${proxyState.proxyPort}")
        DiagnosticKeyValue("Bluetooth Auto", if (btState.a2dpConnected || serverState.peerCarBluetoothConnected) "Connesso" else "Non connesso")
    }
}

@Composable
private fun DiagnosticKeyValue(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = CoolwalkPalette.TextSecondary,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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
