package com.autodrive.headunit.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.autodrive.headunit.audio.BluetoothAudioState
import com.autodrive.headunit.audio.InstalledApp
import com.autodrive.headunit.data.MapThemePreference
import com.autodrive.headunit.data.McuAudioUnlockMode
import com.autodrive.headunit.data.VoiceMicSource
import com.autodrive.headunit.data.VolumeControlTarget
import com.autodrive.headunit.data.WifiHostMode
import com.autodrive.headunit.media.HeadunitMediaUiState
import com.autodrive.headunit.media.MediaLibraryUiState
import com.autodrive.headunit.navigation.NavigationUiState
import com.autodrive.headunit.navigation.SearchResultPlace
import com.autodrive.headunit.network.ConnectionState
import com.autodrive.headunit.network.ServerStatus
import com.autodrive.headunit.network.TabletProxyState
import com.autodrive.headunit.network.WifiHostState
import com.autodrive.headunit.network.WifiHostStatus
import com.autodrive.headunit.notifications.HeadunitNotificationUiState
import com.autodrive.headunit.ota.HeadunitOtaState
import com.autodrive.headunit.voice.VoiceAssistantState
import com.autodrive.protocol.AlongRoutePoi
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.SavedPlace
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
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
    mediaLibraryStateFlow: StateFlow<MediaLibraryUiState>,
    notificationStateFlow: StateFlow<HeadunitNotificationUiState>,
    proxyStateFlow: StateFlow<TabletProxyState>,
    navStateFlow: StateFlow<NavigationUiState>,
    placesFlow: StateFlow<List<SavedPlace>>,
    otaStateFlow: StateFlow<HeadunitOtaState>,
    voiceStateFlow: StateFlow<VoiceAssistantState>,
    weatherStateFlow: StateFlow<AutoMessage.WeatherUpdate?> = MutableStateFlow(null),
    tripStatsFlow: StateFlow<AutoMessage.TripStatsUpdate?> = MutableStateFlow(null),
    phoneDeviceStatusFlow: StateFlow<AutoMessage.PhoneDeviceStatus?> = MutableStateFlow(null),
    audioRouteStateFlow: StateFlow<AutoMessage.AudioRouteState> = MutableStateFlow(
        AutoMessage.AudioRouteState(isCarAudioActive = true),
    ),
    voiceKaraokeEventsFlow: SharedFlow<Boolean> = MutableSharedFlow(),
    mapThemeMode: MapThemePreference,
    volumeControlTarget: VolumeControlTarget,
    voiceMicSource: VoiceMicSource,
    installedApps: List<InstalledApp>,
    onSelectMapThemeMode: (MapThemePreference) -> Unit,
    onSelectVolumeControlTarget: (VolumeControlTarget) -> Unit,
    onSelectVoiceMicSource: (VoiceMicSource) -> Unit,
    onStartWifiHost: (WifiHostMode) -> Unit,
    onStopWifiHost: () -> Unit,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onSelectBtPackage: (String, String) -> Unit,
    onTestLaunchBtPackage: (String, String) -> Unit,
    onSelectMcuUnlockMode: (McuAudioUnlockMode) -> Unit,
    onUnlockMcuAudio: () -> Unit,
    onApplyProxy: (String) -> Unit,
    onClearProxy: () -> Unit,
    onOpenWifiSettings: () -> Unit,
    onTestInternet: (String) -> Unit,
    onDismissNotification: (String) -> Unit,
    onReadNotificationAloud: (appName: String, sender: String, text: String) -> Unit,
    onQuickReplyNotification: (String, String) -> Unit,
    onReadChatMessage: (String) -> Unit = {},
    onReplyChatMessageVoice: (String) -> Unit = {},
    onDismissChatMessage: (String) -> Unit = {},
    onAnswerIncomingCall: () -> Unit = {},
    onRejectIncomingCall: () -> Unit = {},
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
    onSelectSearchResult: (SearchResultPlace) -> Unit,
    onClearSearchResults: () -> Unit,
    onStopNavigation: () -> Unit,
    onToggleAvoidTolls: () -> Unit = {},
    onSelectPreviewRoute: (Int) -> Unit = {},
    onConfirmStartPreviewRoute: () -> Unit = {},
    onSearchPoiAlongRoute: (String) -> Unit = {},
    onAddPoiWaypoint: (AlongRoutePoi) -> Unit = {},
    onClearAlongRoutePois: () -> Unit = {},
    onToggleVoiceGuidanceMuted: () -> Unit = {},
    onUpdateGpsLocation: (Double, Double) -> Unit,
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
    onSetVolume: (Int) -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenMediaLibrary: () -> Unit,
    onBrowseLibraryFolder: (String, String) -> Unit,
    onNavigateLibraryBack: () -> Unit,
    onPlayLibraryItem: (String) -> Unit,
    onPlayQueueItem: (Long, String) -> Unit,
    onSearchAndPlayMusic: (String) -> Unit = {},
) {
    val wifiState by wifiStateFlow.collectAsState()
    val serverState by serverStateFlow.collectAsState()
    val btState by btAudioStateFlow.collectAsState()
    val mediaState by mediaStateFlow.collectAsState()
    val mediaLibraryState by mediaLibraryStateFlow.collectAsState()
    val notificationState by notificationStateFlow.collectAsState()
    val proxyState by proxyStateFlow.collectAsState()
    val navState by navStateFlow.collectAsState()
    val places by placesFlow.collectAsState()
    val otaState by otaStateFlow.collectAsState()
    val voiceState by voiceStateFlow.collectAsState()
    val weather by weatherStateFlow.collectAsState()
    val tripStats by tripStatsFlow.collectAsState()
    val phoneDeviceStatus by phoneDeviceStatusFlow.collectAsState()
    val audioRouteState by audioRouteStateFlow.collectAsState()

    var destination by remember { mutableStateOf(CoolwalkDestination.HOME_SPLIT) }
    var lastQuickApp by remember { mutableStateOf(CoolwalkDestination.MAPS_FULL) }
    var audioPillExpanded by remember { mutableStateOf(false) }
    var isMusicFullScreen by remember { mutableStateOf(false) }
    var musicShowLyrics by remember { mutableStateOf(false) }

    LaunchedEffect(voiceKaraokeEventsFlow) {
        voiceKaraokeEventsFlow.collect { enable ->
            if (enable) {
                audioPillExpanded = false
                destination = CoolwalkDestination.HOME_SPLIT
                musicShowLyrics = true
                isMusicFullScreen = true
            } else {
                isMusicFullScreen = false
                musicShowLyrics = false
                destination = CoolwalkDestination.HOME_SPLIT
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = CoolwalkPalette.CarbonBackground,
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
                    btConnected = btState.a2dpConnected || serverState.peerCarBluetoothConnected,
                    weather = weather,
                    phoneDeviceStatus = phoneDeviceStatus,
                    onSelectDestination = { target ->
                        if (target == CoolwalkDestination.MAPS_FULL || target == CoolwalkDestination.MUSIC_FULL) {
                            lastQuickApp = target
                        }
                        if (target == CoolwalkDestination.VOICE_FULL) {
                            // Keep map visible and show the bottom luminous Jarvis voice bar directly.
                            onStartVoiceListening()
                            return@CoolwalkLeftDock
                        }
                        if (target != CoolwalkDestination.MAPS_FULL) {
                            audioPillExpanded = false
                        }
                        if (target == CoolwalkDestination.MAPS_FULL) {
                            isMusicFullScreen = false
                        }
                        destination = target
                    },
                    onToggleSplitExpand = {
                        audioPillExpanded = false
                        isMusicFullScreen = false
                        destination = if (destination == CoolwalkDestination.HOME_SPLIT) {
                            CoolwalkDestination.MAPS_FULL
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
                    // Keep CoolwalkMapPanel permanently mounted so MapView is NEVER destroyed
                    // when switching between HOME_SPLIT (65%/35%) and MAPS_FULL (100%).
                    val isMapExpanded = destination == CoolwalkDestination.MAPS_FULL
                    val animatedMapWeight by animateFloatAsState(
                        targetValue = if (destination == CoolwalkDestination.HOME_SPLIT) 0.65f else 1.0f,
                        animationSpec = tween(durationMillis = 280),
                        label = "splitMapWeight",
                    )
                    val sideMusicWeight = (1f - animatedMapWeight).coerceAtLeast(0f)
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(if (sideMusicWeight > 0.02f) 12.dp else 0.dp),
                    ) {
                        CoolwalkMapPanel(
                            navState = navState,
                            places = places,
                            tripStats = tripStats,
                            expanded = isMapExpanded,
                            mapThemeMode = mapThemeMode,
                            onQuickToggleDayNight = { /* Session-only override handled inside CoolwalkMapPanel */ },
                            onToggleVoiceGuidanceMuted = onToggleVoiceGuidanceMuted,
                            proxyActive = proxyState.internetViaPhoneActive,
                            proxyHost = proxyState.proxyHost,
                            onNavigateQuery = onNavigateQuery,
                            onSearchPoi = onSearchPoi,
                            onNavigatePlace = onNavigatePlace,
                            onSelectSearchResult = onSelectSearchResult,
                            onClearSearchResults = onClearSearchResults,
                            onStopNavigation = onStopNavigation,
                            onToggleAvoidTolls = onToggleAvoidTolls,
                            onSelectPreviewRoute = onSelectPreviewRoute,
                            onConfirmStartPreviewRoute = onConfirmStartPreviewRoute,
                            onSearchPoiAlongRoute = onSearchPoiAlongRoute,
                            onAddPoiWaypoint = onAddPoiWaypoint,
                            onClearAlongRoutePois = onClearAlongRoutePois,
                            onUpdateGpsLocation = onUpdateGpsLocation,
                            onSaveHome = onSaveHome,
                            onSaveWork = onSaveWork,
                            onSaveFavorite = onSaveFavorite,
                            onOpenGoogleMaps = onLaunchGoogleMaps,
                            onExpandToggle = {
                                audioPillExpanded = false
                                isMusicFullScreen = false
                                if (destination == CoolwalkDestination.HOME_SPLIT) {
                                    lastQuickApp = CoolwalkDestination.MAPS_FULL
                                    destination = CoolwalkDestination.MAPS_FULL
                                } else {
                                    destination = CoolwalkDestination.HOME_SPLIT
                                }
                            },
                            onMapInteraction = {
                                if (audioPillExpanded) {
                                    audioPillExpanded = false
                                }
                            },
                            modifier = Modifier
                                .weight(animatedMapWeight.coerceAtLeast(0.01f))
                                .fillMaxHeight(),
                            bottomOverlay = {
                                if (isMapExpanded) {
                                    CoolwalkFloatingAudioPill(
                                        mediaState = mediaState,
                                        expanded = true,
                                        onExpandedChange = { audioPillExpanded = it },
                                        onOpenSidePanel = { destination = CoolwalkDestination.HOME_SPLIT },
                                        onPrev = onPrev,
                                        onPlayPause = onPlayPause,
                                        onNext = onNext,
                                    )
                                }
                            },
                        )

                        if (sideMusicWeight > 0.02f) {
                            CoolwalkMediaPlayerCard(
                                mediaState = mediaState,
                                libraryState = mediaLibraryState,
                                isExpanded = false,
                                isKaraokeFullScreen = false,
                                isCarAudioActive = audioRouteState.isCarAudioActive,
                                showLyrics = musicShowLyrics,
                                onShowLyricsChange = { musicShowLyrics = it },
                                onToggleExpand = {
                                    audioPillExpanded = false
                                    destination = CoolwalkDestination.HOME_SPLIT
                                    isMusicFullScreen = true
                                },
                                onOpenMediaLibrary = onOpenMediaLibrary,
                                onBrowseLibraryFolder = onBrowseLibraryFolder,
                                onNavigateLibraryBack = onNavigateLibraryBack,
                                onPlayLibraryItem = onPlayLibraryItem,
                                onPlayQueueItem = onPlayQueueItem,
                                onSearchAndPlayMusic = onSearchAndPlayMusic,
                                onPlayPause = onPlayPause,
                                onNext = onNext,
                                onPrev = onPrev,
                                onSeek = onSeek,
                                onVolumeUp = onVolumeUp,
                                onVolumeDown = onVolumeDown,
                                onSetVolume = onSetVolume,
                                onToggleFavorite = onToggleFavorite,
                                onUnlockMcuAudio = onUnlockMcuAudio,
                                modifier = Modifier
                                    .weight(sideMusicWeight)
                                    .fillMaxHeight(),
                            )
                        }
                    }

                    // Overlay full-screen tabs cleanly on top of the kept-alive MapView.
                    if (destination == CoolwalkDestination.MUSIC_FULL ||
                        destination == CoolwalkDestination.VOICE_FULL ||
                        destination == CoolwalkDestination.SETTINGS_FULL
                    ) {
                        AnimatedContent(
                            targetState = destination,
                            transitionSpec = {
                                (fadeIn(tween(220)) + scaleIn(initialScale = 0.98f, animationSpec = tween(220)))
                                    .togetherWith(fadeOut(tween(150)))
                            },
                            label = "coolwalkOverlayTab",
                            modifier = Modifier
                                .fillMaxSize()
                                .background(CoolwalkPalette.CarbonBackground),
                        ) { current ->
                            when (current) {
                                CoolwalkDestination.MUSIC_FULL -> {
                                    CoolwalkMediaPlayerCard(
                                        mediaState = mediaState,
                                        libraryState = mediaLibraryState,
                                        isExpanded = true,
                                        isKaraokeFullScreen = false,
                                        isCarAudioActive = audioRouteState.isCarAudioActive,
                                        showLyrics = musicShowLyrics,
                                        onShowLyricsChange = { musicShowLyrics = it },
                                        onToggleExpand = {
                                            destination = CoolwalkDestination.HOME_SPLIT
                                            isMusicFullScreen = true
                                        },
                                        onOpenMediaLibrary = onOpenMediaLibrary,
                                        onBrowseLibraryFolder = onBrowseLibraryFolder,
                                        onNavigateLibraryBack = onNavigateLibraryBack,
                                        onPlayLibraryItem = onPlayLibraryItem,
                                        onPlayQueueItem = onPlayQueueItem,
                                        onSearchAndPlayMusic = onSearchAndPlayMusic,
                                        onPlayPause = onPlayPause,
                                        onNext = onNext,
                                        onPrev = onPrev,
                                        onSeek = onSeek,
                                        onVolumeUp = onVolumeUp,
                                        onVolumeDown = onVolumeDown,
                                        onSetVolume = onSetVolume,
                                        onToggleFavorite = onToggleFavorite,
                                        onUnlockMcuAudio = onUnlockMcuAudio,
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
                                        shape = CoolwalkPalette.CardShape,
                                        color = CoolwalkPalette.ElevatedSurface,
                                        border = CoolwalkPalette.GlassBorder,
                                    ) {
                                        HeadunitPhase1Screen(
                                            wifiStateFlow = wifiStateFlow,
                                            serverStateFlow = serverStateFlow,
                                            btAudioStateFlow = btAudioStateFlow,
                                            proxyStateFlow = proxyStateFlow,
                                            mapThemeMode = mapThemeMode,
                                            volumeControlTarget = volumeControlTarget,
                                            voiceMicSource = voiceMicSource,
                                            installedApps = installedApps,
                                            onSelectMapThemeMode = onSelectMapThemeMode,
                                            onSelectVolumeControlTarget = onSelectVolumeControlTarget,
                                            onSelectVoiceMicSource = onSelectVoiceMicSource,
                                            onStartWifiHost = onStartWifiHost,
                                            onStopWifiHost = onStopWifiHost,
                                            onStartServer = onStartServer,
                                            onStopServer = onStopServer,
                                            onSelectBtPackage = onSelectBtPackage,
                                            onTestLaunchBtPackage = onTestLaunchBtPackage,
                                            onSelectMcuUnlockMode = onSelectMcuUnlockMode,
                                            onUnlockMcuAudio = onUnlockMcuAudio,
                                            onApplyProxy = onApplyProxy,
                                            onClearProxy = onClearProxy,
                                            onOpenWifiSettings = onOpenWifiSettings,
                                            onTestInternet = onTestInternet,
                                            overlayPermissionGranted = navState.overlayPermissionGranted,
                                            onRequestOverlayPermission = onRequestOverlayPermission,
                                            onRequestPermissions = onRequestPermissions,
                                            otaState = otaState,
                                            onAcceptOta = onAcceptOta,
                                        )
                                    }
                                }

                                else -> Unit
                            }
                        }
                    }
                }
            }

            // True Full-Screen Music / Karaoke overlay above the ENTIRE UI (map, sidebar & bars).
            // Never unmounts or recreates the underlying MapView (Keep-Alive).
            AnimatedVisibility(
                visible = isMusicFullScreen,
                enter = fadeIn(tween(220)) + scaleIn(initialScale = 0.96f, animationSpec = tween(220)),
                exit = fadeOut(tween(180)),
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(20f),
            ) {
                CoolwalkMediaPlayerCard(
                    mediaState = mediaState,
                    libraryState = mediaLibraryState,
                    isExpanded = true,
                    isKaraokeFullScreen = true,
                    isCarAudioActive = audioRouteState.isCarAudioActive,
                    showLyrics = musicShowLyrics,
                    onShowLyricsChange = { musicShowLyrics = it },
                    onToggleExpand = { isMusicFullScreen = false },
                    onOpenMediaLibrary = onOpenMediaLibrary,
                    onBrowseLibraryFolder = onBrowseLibraryFolder,
                    onNavigateLibraryBack = onNavigateLibraryBack,
                    onPlayLibraryItem = onPlayLibraryItem,
                    onPlayQueueItem = onPlayQueueItem,
                    onSearchAndPlayMusic = onSearchAndPlayMusic,
                    onPlayPause = onPlayPause,
                    onNext = onNext,
                    onPrev = onPrev,
                    onSeek = onSeek,
                    onVolumeUp = onVolumeUp,
                    onVolumeDown = onVolumeDown,
                    onSetVolume = onSetVolume,
                    onToggleFavorite = onToggleFavorite,
                    onUnlockMcuAudio = onUnlockMcuAudio,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            CoolwalkNotificationBannerOverlay(
                banner = notificationState.activeBanner,
                onDismiss = onDismissNotification,
                onReadAloud = onReadNotificationAloud,
                onQuickReply = onQuickReplyNotification,
                onVoiceReply = {
                    destination = CoolwalkDestination.VOICE_FULL
                    onStartVoiceListening()
                },
                modifier = Modifier.align(Alignment.TopCenter),
            )

            CoolwalkChatBannerOverlay(
                banner = notificationState.activeChatBanner,
                onRead = onReadChatMessage,
                onReplyVoice = onReplyChatMessageVoice,
                onDismiss = onDismissChatMessage,
                modifier = Modifier.align(Alignment.TopCenter),
            )

            CoolwalkIncomingCallOverlay(
                callState = notificationState.incomingCall,
                onAnswer = onAnswerIncomingCall,
                onReject = onRejectIncomingCall,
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
    weather: AutoMessage.WeatherUpdate?,
    phoneDeviceStatus: AutoMessage.PhoneDeviceStatus?,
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
            .width(74.dp)
            .fillMaxHeight(),
        shape = CoolwalkPalette.CardShape,
        color = CoolwalkPalette.ElevatedSurface,
        border = CoolwalkPalette.GlassBorder,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(vertical = 14.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Clock + compact status dots
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = clockText,
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold,
                    color = CoolwalkPalette.TextPrimary,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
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
                if (weather != null) {
                    CompactWeatherBadge(weather = weather)
                }
                if (phoneDeviceStatus != null) {
                    CompactPhoneTelemetryBadge(status = phoneDeviceStatus)
                }
            }

            // Primary high-contrast navigation icons
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DockButton(
                    icon = CoolwalkIcons.Home,
                    contentDescription = "Dashboard Split",
                    selected = activeDestination == CoolwalkDestination.HOME_SPLIT,
                    onClick = { onSelectDestination(CoolwalkDestination.HOME_SPLIT) },
                )
                DockButton(
                    icon = CoolwalkIcons.Navigation,
                    contentDescription = "Mappa",
                    selected = activeDestination == CoolwalkDestination.MAPS_FULL,
                    onClick = { onSelectDestination(CoolwalkDestination.MAPS_FULL) },
                )
                DockButton(
                    icon = CoolwalkIcons.MusicNote,
                    contentDescription = "Musica",
                    selected = activeDestination == CoolwalkDestination.MUSIC_FULL,
                    onClick = { onSelectDestination(CoolwalkDestination.MUSIC_FULL) },
                )
                DockButton(
                    icon = CoolwalkIcons.Mic,
                    contentDescription = "Assistente Vocale",
                    selected = activeDestination == CoolwalkDestination.VOICE_FULL,
                    onClick = { onSelectDestination(CoolwalkDestination.VOICE_FULL) },
                )
                DockButton(
                    icon = CoolwalkIcons.Settings,
                    contentDescription = "Impostazioni",
                    selected = activeDestination == CoolwalkDestination.SETTINGS_FULL,
                    onClick = { onSelectDestination(CoolwalkDestination.SETTINGS_FULL) },
                )
            }

            // Bottom quick toggle: recent app + split/expanded switch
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
                    color = Color.White.copy(alpha = 0.06f),
                    border = CoolwalkPalette.GlassBorder,
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = recentIcon,
                            contentDescription = "App recente",
                            tint = CoolwalkPalette.AccentCyan,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
                Surface(
                    onClick = onToggleSplitExpand,
                    shape = RoundedCornerShape(14.dp),
                    color = Color.White.copy(alpha = 0.06f),
                    border = CoolwalkPalette.GlassBorder,
                    modifier = Modifier.size(width = 48.dp, height = 32.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (activeDestination == CoolwalkDestination.HOME_SPLIT) {
                                CoolwalkIcons.Fullscreen
                            } else {
                                CoolwalkIcons.SplitScreen
                            },
                            contentDescription = "Cambia Split / Espansa",
                            tint = CoolwalkPalette.TextPrimary,
                            modifier = Modifier.size(17.dp),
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
        active -> CoolwalkPalette.StatusOnline
        partial -> CoolwalkPalette.StatusWarning
        else -> Color(0xFF4B5563)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = CoolwalkPalette.TextMuted,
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
    val bgColor = if (selected) {
        CoolwalkPalette.AccentBlue
    } else {
        Color.White.copy(alpha = 0.04f)
    }
    val border = if (selected) {
        BorderStroke(1.dp, CoolwalkPalette.AccentCyan.copy(alpha = 0.7f))
    } else {
        CoolwalkPalette.GlassBorder
    }
    val tint = if (selected) Color.White else CoolwalkPalette.TextSecondary

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = bgColor,
        border = border,
        modifier = Modifier.size(48.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(23.dp),
            )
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
        modifier = modifier.clip(CoolwalkPalette.CardShape),
        shape = CoolwalkPalette.CardShape,
        color = CoolwalkPalette.ElevatedSurface,
        border = CoolwalkPalette.GlassBorder,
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
                color = CoolwalkPalette.AccentBlue.copy(alpha = 0.22f),
                border = BorderStroke(1.dp, CoolwalkPalette.AccentCyan.copy(alpha = 0.5f)),
                modifier = Modifier.size(88.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = CoolwalkIcons.Mic,
                        contentDescription = "Parla ora",
                        tint = CoolwalkPalette.AccentCyan,
                        modifier = Modifier.size(40.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Assistente Vocale",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = CoolwalkPalette.TextPrimary,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Tocca il microfono per parlare tramite lo smartphone connesso",
                style = MaterialTheme.typography.bodyMedium,
                color = CoolwalkPalette.TextSecondary,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Esempi: \"Avanti\", \"Pausa\", \"Metti [canzone]\", \"Portami a casa\", \"Naviga verso Milano\", \"Annulla navigazione\"",
                style = MaterialTheme.typography.bodySmall,
                color = CoolwalkPalette.TextMuted,
            )
            Spacer(modifier = Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = onStartListening) {
                    Text("Ascolta Comando")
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

@Composable
private fun CompactPhoneTelemetryBadge(status: AutoMessage.PhoneDeviceStatus) {
    val lowBattery = status.batteryPercent < 20 && !status.isCharging
    val batteryColor = when {
        lowBattery -> Color(0xFFEF4444)
        status.isCharging -> Color(0xFF10B981)
        else -> CoolwalkPalette.TextPrimary
    }
    val signalColor = if (status.networkType.equals("Offline", ignoreCase = true) || status.signalLevel <= 0) {
        Color(0xFF6B7280)
    } else {
        CoolwalkPalette.AccentCyan
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        // Cellular Signal Bars + 4G/5G label
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Canvas(modifier = Modifier.size(width = 14.dp, height = 10.dp)) {
                val barW = size.width / 7f
                for (i in 0 until 4) {
                    val active = i < status.signalLevel
                    val h = size.height * ((i + 1) / 4f)
                    drawRoundRect(
                        color = if (active) signalColor else Color.White.copy(alpha = 0.2f),
                        topLeft = Offset(x = i * (barW * 1.75f), y = size.height - h),
                        size = Size(width = barW, height = h),
                        cornerRadius = CornerRadius(1f, 1f),
                    )
                }
            }
            Text(
                text = status.networkType.take(4),
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                color = signalColor,
                maxLines = 1,
            )
        }

        // Battery % + charging bolt (red below 20%) with tabular figures
        Text(
            text = "${if (status.isCharging) "⚡" else ""}${status.batteryPercent}%",
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum",
            ),
            color = batteryColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun CompactWeatherBadge(weather: AutoMessage.WeatherUpdate) {
    val (icon, tint) = resolveWeatherIconAndTint(weather.weatherCode, weather.isDay)
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color.White.copy(alpha = 0.06f),
        border = CoolwalkPalette.GlassBorder,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = "Meteo",
                tint = tint,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = "${weather.temperatureC}°",
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
                color = CoolwalkPalette.TextPrimary,
            )
        }
    }
}

private fun resolveWeatherIconAndTint(weatherCode: Int, isDay: Boolean): Pair<ImageVector, Color> {
    return when (weatherCode) {
        0, 1 -> if (isDay) {
            CoolwalkIcons.Sun to Color(0xFFFBBF24)
        } else {
            CoolwalkIcons.Moon to Color(0xFF93C5FD)
        }
        2, 3, 45, 48 -> CoolwalkIcons.WeatherCloud to Color(0xFFCBD5E1)
        51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82 ->
            CoolwalkIcons.WeatherRain to Color(0xFF38BDF8)
        71, 73, 75, 77, 85, 86 -> CoolwalkIcons.WeatherSnow to Color(0xFFE0F2FE)
        95, 96, 99 -> CoolwalkIcons.WeatherStorm to Color(0xFFF59E0B)
        else -> if (isDay) {
            CoolwalkIcons.Sun to Color(0xFFFBBF24)
        } else {
            CoolwalkIcons.Moon to Color(0xFF93C5FD)
        }
    }
}
