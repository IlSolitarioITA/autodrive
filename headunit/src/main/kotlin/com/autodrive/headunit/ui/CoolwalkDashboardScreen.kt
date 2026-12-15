package com.autodrive.headunit.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.autodrive.headunit.audio.BluetoothAudioState
import com.autodrive.headunit.audio.InstalledApp
import com.autodrive.headunit.data.WifiHostMode
import com.autodrive.headunit.media.HeadunitMediaUiState
import com.autodrive.headunit.navigation.NavigationUiState
import com.autodrive.headunit.network.ConnectionState
import com.autodrive.headunit.network.ServerStatus
import com.autodrive.headunit.network.TabletProxyState
import com.autodrive.headunit.network.WifiHostState
import com.autodrive.headunit.network.WifiHostStatus
import com.autodrive.headunit.notifications.HeadunitNotificationUiState
import com.autodrive.headunit.ota.HeadunitOtaState
import com.autodrive.headunit.voice.LocalVoiceAssistant
import com.autodrive.headunit.voice.VoiceAssistantState
import com.autodrive.protocol.SavedPlace
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class CoolwalkDestination {
    HOME_SPLIT,
    MUSIC_FULL,
    MAPS_FULL,
    VOICE_FULL,
    SETTINGS_FULL,
}

@Composable
fun CoolwalkDashboardScreen(
    wifiStateFlow: StateFlow<WifiHostState>,
    serverStateFlow: StateFlow<ConnectionState>,
    btAudioStateFlow: StateFlow<BluetoothAudioState>,
    mediaStateFlow: StateFlow<HeadunitMediaUiState>,
    notificationStateFlow: StateFlow<HeadunitNotificationUiState>,
    proxyStateFlow: StateFlow<TabletProxyState>,
    navStateFlow: StateFlow<NavigationUiState>,
    placesFlow: StateFlow<List<SavedPlace>>,
    otaStateFlow: StateFlow<HeadunitOtaState>,
    voiceStateFlow: StateFlow<VoiceAssistantState>,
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
    onDismissNotification: (String) -> Unit,
    onQuickReplyNotification: (String, String) -> Unit,
    onAcceptOta: () -> Unit,
    onDeclineOta: () -> Unit,
    onDismissOta: () -> Unit,
    onStartVoiceListening: () -> Unit,
    onStopVoiceListening: () -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
    onRequestPermissions: () -> Unit,
    onLaunchGoogleMaps: () -> Unit,
    onNavigateQuery: (String) -> Unit,
    onSearchPoi: (String) -> Unit,
    onNavigatePlace: (SavedPlace) -> Unit,
    onSaveHome: (String) -> Unit,
    onSaveWork: (String) -> Unit,
    onSaveFavorite: (String, String) -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onSeek: (Long) -> Unit,
    onVolumeUp: () -> Unit,
    onVolumeDown: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    val wifiState by wifiStateFlow.collectAsState()
    val serverState by serverStateFlow.collectAsState()
    val btState by btAudioStateFlow.collectAsState()
    val mediaState by mediaStateFlow.collectAsState()
    val notificationState by notificationStateFlow.collectAsState()
    val navState by navStateFlow.collectAsState()
    val places by placesFlow.collectAsState()
    val otaState by otaStateFlow.collectAsState()
    val voiceState by voiceStateFlow.collectAsState()

    var destination by remember { mutableStateOf(CoolwalkDestination.HOME_SPLIT) }
    var lastQuickApp by remember { mutableStateOf(CoolwalkDestination.MAPS_FULL) }
    var splitEmphasizeMedia by remember { mutableStateOf(false) }

    val primaryWeight by animateFloatAsState(
        targetValue = if (splitEmphasizeMedia) 0.42f else 0.56f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "splitWeight",
    )

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(0xFF070A0F),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
            CoolwalkLeftDock(
                activeDestination = destination,
                lastQuickApp = lastQuickApp,
                wifiConnected = wifiState.status == WifiHostStatus.ACTIVE,
                wsConnected = serverState.status == ServerStatus.CONNECTED,
                btConnected = btState.a2dpConnected,
                onSelectDestination = { target ->
                    if (target == CoolwalkDestination.MAPS_FULL || target == CoolwalkDestination.MUSIC_FULL) {
                        lastQuickApp = target
                    }
                    if (target == CoolwalkDestination.VOICE_FULL) {
                        onStartVoiceListening()
                    }
                    destination = target
                },
                onToggleSplitExpand = {
                    destination = if (destination == CoolwalkDestination.HOME_SPLIT) {
                        CoolwalkDestination.MUSIC_FULL
                    } else {
                        CoolwalkDestination.HOME_SPLIT
                    }
                },
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                AnimatedContent(
                    targetState = destination,
                    transitionSpec = {
                        (fadeIn(tween(260)) + scaleIn(initialScale = 0.97f, animationSpec = tween(260)))
                            .togetherWith(fadeOut(tween(180)))
                    },
                    label = "coolwalkMainContent",
                ) { current ->
                    when (current) {
                        CoolwalkDestination.HOME_SPLIT -> {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CoolwalkNavigationCard(
                                    navState = navState,
                                    places = places,
                                    expanded = false,
                                    onNavigateQuery = onNavigateQuery,
                                    onSearchPoi = onSearchPoi,
                                    onNavigatePlace = onNavigatePlace,
                                    onSaveHome = onSaveHome,
                                    onSaveWork = onSaveWork,
                                    onSaveFavorite = onSaveFavorite,
                                    onOpenMapsHome = onLaunchGoogleMaps,
                                    onRequestOverlayPermission = onRequestOverlayPermission,
                                    onExpandToggle = {
                                        lastQuickApp = CoolwalkDestination.MAPS_FULL
                                        destination = CoolwalkDestination.MAPS_FULL
                                    },
                                    onSwapSplitFocus = { splitEmphasizeMedia = !splitEmphasizeMedia },
                                    modifier = Modifier
                                        .weight(primaryWeight)
                                        .fillMaxHeight(),
                                )
                                CoolwalkMediaPlayerCard(
                                    mediaState = mediaState,
                                    isExpanded = false,
                                    onToggleExpand = {
                                        lastQuickApp = CoolwalkDestination.MUSIC_FULL
                                        destination = CoolwalkDestination.MUSIC_FULL
                                    },
                                    onPlayPause = onPlayPause,
                                    onNext = onNext,
                                    onPrev = onPrev,
                                    onSeek = onSeek,
                                    onVolumeUp = onVolumeUp,
                                    onVolumeDown = onVolumeDown,
                                    onToggleFavorite = onToggleFavorite,
                                    modifier = Modifier
                                        .weight(1f - primaryWeight)
                                        .fillMaxHeight(),
                                )
                            }
                        }

                        CoolwalkDestination.MUSIC_FULL -> {
                            CoolwalkMediaPlayerCard(
                                mediaState = mediaState,
                                isExpanded = true,
                                onToggleExpand = { destination = CoolwalkDestination.HOME_SPLIT },
                                onPlayPause = onPlayPause,
                                onNext = onNext,
                                onPrev = onPrev,
                                onSeek = onSeek,
                                onVolumeUp = onVolumeUp,
                                onVolumeDown = onVolumeDown,
                                onToggleFavorite = onToggleFavorite,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        CoolwalkDestination.MAPS_FULL -> {
                            CoolwalkNavigationCard(
                                navState = navState,
                                places = places,
                                expanded = true,
                                onNavigateQuery = onNavigateQuery,
                                onSearchPoi = onSearchPoi,
                                onNavigatePlace = onNavigatePlace,
                                onSaveHome = onSaveHome,
                                onSaveWork = onSaveWork,
                                onSaveFavorite = onSaveFavorite,
                                onOpenMapsHome = onLaunchGoogleMaps,
                                onRequestOverlayPermission = onRequestOverlayPermission,
                                onExpandToggle = { destination = CoolwalkDestination.HOME_SPLIT },
                                onSwapSplitFocus = { destination = CoolwalkDestination.HOME_SPLIT },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        CoolwalkDestination.VOICE_FULL -> {
                            CoolwalkVoiceReadyCard(
                                voiceState = voiceState,
                                onStartListening = onStartVoiceListening,
                                onToggleWakeWord = onToggleWakeWord,
                                onBackToSplit = { destination = CoolwalkDestination.HOME_SPLIT },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        CoolwalkDestination.SETTINGS_FULL -> {
                            Surface(
                                modifier = Modifier.fillMaxSize(),
                                shape = RoundedCornerShape(28.dp),
                                color = Color(0xFF121620),
                            ) {
                                HeadunitPhase1Screen(
                                    wifiStateFlow = wifiStateFlow,
                                    serverStateFlow = serverStateFlow,
                                    btAudioStateFlow = btAudioStateFlow,
                                    proxyStateFlow = proxyStateFlow,
                                    installedApps = installedApps,
                                    onStartWifiHost = onStartWifiHost,
                                    onStopWifiHost = onStopWifiHost,
                                    onStartServer = onStartServer,
                                    onStopServer = onStopServer,
                                    onSelectBtPackage = onSelectBtPackage,
                                    onUnlockMcuAudio = onUnlockMcuAudio,
                                    onApplyProxy = onApplyProxy,
                                    onClearProxy = onClearProxy,
                                    onOpenWifiSettings = onOpenWifiSettings,
                                    onTestInternet = onTestInternet,
                                    onRequestPermissions = onRequestPermissions,
                                )
                            }
                        }
                    }
                }
            }
            }

            CoolwalkNotificationBannerOverlay(
                banner = notificationState.activeBanner,
                onDismiss = onDismissNotification,
                onQuickReply = onQuickReplyNotification,
                onVoiceReply = {
                    destination = CoolwalkDestination.VOICE_FULL
                    onStartVoiceListening()
                },
                modifier = Modifier.align(Alignment.TopCenter),
            )

            CoolwalkOtaBannerOverlay(
                otaState = otaState,
                onAcceptInstall = onAcceptOta,
                onDecline = onDeclineOta,
                onDismiss = onDismissOta,
                modifier = Modifier.align(Alignment.BottomCenter),
            )

            CoolwalkVoiceOverlay(
                voiceState = voiceState,
                onStopListening = onStopVoiceListening,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun CoolwalkLeftDock(
    activeDestination: CoolwalkDestination,
    lastQuickApp: CoolwalkDestination,
    wifiConnected: Boolean,
    wsConnected: Boolean,
    btConnected: Boolean,
    onSelectDestination: (CoolwalkDestination) -> Unit,
    onToggleSplitExpand: () -> Unit,
) {
    var clockText by remember { mutableStateOf(formatClockNow()) }
    LaunchedEffect(Unit) {
        while (true) {
            clockText = formatClockNow()
            delay(15_000L)
        }
    }

    Surface(
        modifier = Modifier
            .width(84.dp)
            .fillMaxHeight(),
        shape = RoundedCornerShape(28.dp),
        color = Color(0xFF141923),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(vertical = 14.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Top status cluster: clock + Wi-Fi/WS + BT indicators.
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = clockText,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(
                        label = "W",
                        active = wsConnected,
                        partial = wifiConnected,
                    )
                    StatusDot(
                        label = "BT",
                        active = btConnected,
                        partial = false,
                    )
                }
            }

            // Center quick shortcuts.
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DockButton(
                    icon = CoolwalkIcons.Home,
                    contentDescription = "Home Split",
                    selected = activeDestination == CoolwalkDestination.HOME_SPLIT,
                    onClick = { onSelectDestination(CoolwalkDestination.HOME_SPLIT) },
                )
                DockButton(
                    icon = CoolwalkIcons.MusicNote,
                    contentDescription = "Music",
                    selected = activeDestination == CoolwalkDestination.MUSIC_FULL,
                    onClick = { onSelectDestination(CoolwalkDestination.MUSIC_FULL) },
                )
                DockButton(
                    icon = CoolwalkIcons.Navigation,
                    contentDescription = "Google Maps",
                    selected = activeDestination == CoolwalkDestination.MAPS_FULL,
                    onClick = { onSelectDestination(CoolwalkDestination.MAPS_FULL) },
                )
                DockButton(
                    icon = CoolwalkIcons.Mic,
                    contentDescription = "Voice Assistant",
                    selected = activeDestination == CoolwalkDestination.VOICE_FULL,
                    onClick = { onSelectDestination(CoolwalkDestination.VOICE_FULL) },
                )
                DockButton(
                    icon = CoolwalkIcons.Settings,
                    contentDescription = "Settings",
                    selected = activeDestination == CoolwalkDestination.SETTINGS_FULL,
                    onClick = { onSelectDestination(CoolwalkDestination.SETTINGS_FULL) },
                )
            }

            // Bottom: last active app badge + split/fullscreen toggle.
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val recentIcon = if (lastQuickApp == CoolwalkDestination.MUSIC_FULL) {
                    CoolwalkIcons.MusicNote
                } else {
                    CoolwalkIcons.Navigation
                }
                Surface(
                    onClick = { onSelectDestination(lastQuickApp) },
                    shape = CircleShape,
                    color = Color(0xFF233044),
                    modifier = Modifier.size(42.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = recentIcon,
                            contentDescription = "Recent App",
                            tint = Color(0xFF8AB4F8),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Surface(
                    onClick = onToggleSplitExpand,
                    shape = RoundedCornerShape(14.dp),
                    color = Color.White.copy(alpha = 0.08f),
                    modifier = Modifier.size(width = 52.dp, height = 34.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (activeDestination == CoolwalkDestination.HOME_SPLIT) {
                                CoolwalkIcons.Fullscreen
                            } else {
                                CoolwalkIcons.SplitScreen
                            },
                            contentDescription = "Toggle Split / Expanded",
                            tint = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusDot(
    label: String,
    active: Boolean,
    partial: Boolean,
) {
    val dotColor = when {
        active -> Color(0xFF34D399)
        partial -> Color(0xFFFBBF24)
        else -> Color(0xFF6B7280)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.7f),
        )
    }
}

@Composable
private fun DockButton(
    icon: ImageVector,
    contentDescription: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val bgColor = if (selected) Color(0xFF2C5EFF) else Color.White.copy(alpha = 0.06f)
    val tint = if (selected) Color.White else Color.White.copy(alpha = 0.78f)

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = bgColor,
        modifier = Modifier.size(54.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(26.dp),
            )
        }
    }
}

@Composable
private fun CoolwalkMapsHeroCard(
    wifiState: WifiHostState,
    serverState: ConnectionState,
    btState: BluetoothAudioState,
    onLaunchGoogleMaps: () -> Unit,
    onExpandMaps: () -> Unit,
    onSwapSplitFocus: () -> Unit,
    expanded: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.clip(RoundedCornerShape(28.dp)),
        shape = RoundedCornerShape(28.dp),
        color = Color(0xFF101926),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color(0xFF14283D), Color(0xFF0C141F)),
                    ),
                )
                .padding(24.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = Color(0xFF34A853).copy(alpha = 0.22f),
                            modifier = Modifier.size(44.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = CoolwalkIcons.Navigation,
                                    contentDescription = null,
                                    tint = Color(0xFF4ADE80),
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                        Column {
                            Text(
                                text = "Google Maps Navigation",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                            Text(
                                text = "Native tablet Maps • Split-screen ready",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.68f),
                            )
                        }
                    }

                    OutlinedButton(onClick = onExpandMaps) {
                        Text(if (expanded) "Split View" else "Expand")
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (serverState.status == ServerStatus.CONNECTED) {
                            "Phone Connected: ${serverState.peerName ?: "Companion"}"
                        } else {
                            "Waiting for Phone Companion (${wifiState.ssid ?: "Start Host in Settings"})"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                    )
                    Text(
                        text = "A2DP Audio: ${if (btState.a2dpConnected) "Ready" else "Standby"} • Ping: ${serverState.lastPingRttMs?.let { "${it} ms" } ?: "—"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.72f),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = onLaunchGoogleMaps,
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp),
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        Text("Open Google Maps", fontWeight = FontWeight.SemiBold)
                    }
                    if (!expanded) {
                        OutlinedButton(
                            onClick = onSwapSplitFocus,
                            modifier = Modifier.height(54.dp),
                            shape = RoundedCornerShape(18.dp),
                        ) {
                            Text("Resize Split")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CoolwalkVoiceReadyCard(
    voiceState: VoiceAssistantState,
    onStartListening: () -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
    onBackToSplit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.clip(RoundedCornerShape(28.dp)),
        shape = RoundedCornerShape(28.dp),
        color = Color(0xFF141824),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(28.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                onClick = onStartListening,
                shape = CircleShape,
                color = Color(0xFF2C5EFF).copy(alpha = 0.25f),
                modifier = Modifier.size(88.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = CoolwalkIcons.Mic,
                        contentDescription = "Parla ora",
                        tint = Color(0xFF8AB4F8),
                        modifier = Modifier.size(42.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Assistente Vocale Offline (Vosk IT)",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (voiceState.modelReady) {
                    "Modello ${LocalVoiceAssistant.MODEL_DIR_NAME} pronto • Stato: ${voiceState.status.name}"
                } else {
                    "Inserisci il modello '${LocalVoiceAssistant.MODEL_DIR_NAME}' in assets/ o nella cartella files dell'app."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.76f),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Esempi: \"Avanti\", \"Pausa\", \"Alza volume\", \"Portami a casa\", \"Naviga verso Milano\", \"Annulla navigazione\"",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.62f),
            )
            Spacer(modifier = Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = onStartListening) {
                    Text("Ascolta Comando")
                }
                OutlinedButton(onClick = { onToggleWakeWord(!voiceState.wakeWordEnabled) }) {
                    Text(
                        if (voiceState.wakeWordEnabled) {
                            "Wake-word \"Ehi Auto\": ATTIVA"
                        } else {
                            "Wake-word \"Ehi Auto\": DISATTIVA"
                        },
                    )
                }
                OutlinedButton(onClick = onBackToSplit) {
                    Text("Torna a Split")
                }
            }
        }
    }
}

private fun formatClockNow(): String {
    return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
}
