package com.autodrive.headunit

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.autodrive.headunit.audio.InstalledApp
import com.autodrive.headunit.data.HeadunitSettings
import com.autodrive.headunit.data.MapThemePreference
import com.autodrive.headunit.navigation.QuickReturnOverlayService
import com.autodrive.headunit.ui.AutomotiveDarkColorScheme
import com.autodrive.headunit.ui.CoolwalkDashboardScreen
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var runtime: HeadunitRuntime

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        runtime.btAudioManager.startMonitoring(MainActivity::class.java)
        runtime.tabletProxyManager.refreshSystemState()
    }

    override fun onResume() {
        super.onResume()
        com.autodrive.headunit.service.HeadunitCoreService.setMainActivityResumed(true)
        if (::runtime.isInitialized) {
            runtime.btAudioManager.updateMainTaskId(taskId)
            runtime.mapsLauncher.refreshOverlayPermission()
            QuickReturnOverlayService.hide(applicationContext)
        }
    }

    override fun onPause() {
        com.autodrive.headunit.service.HeadunitCoreService.setMainActivityResumed(false)
        super.onPause()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (::runtime.isInitialized &&
            (keyCode == KeyEvent.KEYCODE_VOICE_ASSIST || keyCode == KeyEvent.KEYCODE_SEARCH)
        ) {
            runtime.voiceAssistant.startCommandListening()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runtime = HeadunitRuntime.getInstance(applicationContext)
        runtime.btAudioManager.updateMainTaskId(taskId)
        runtime.ensureStarted(MainActivity::class.java)

        setContent {
            var installedApps by remember { mutableStateOf<List<InstalledApp>>(emptyList()) }
            val settings by runtime.preferences.settings.collectAsState(initial = HeadunitSettings())

            LaunchedEffect(Unit) {
                installedApps = runtime.btAudioManager.loadInstalledApps()
                runtime.tabletProxyManager.refreshSystemState()
            }

            MaterialTheme(colorScheme = AutomotiveDarkColorScheme) {
                CoolwalkDashboardScreen(
                    wifiStateFlow = runtime.wifiHostManager.state,
                    serverStateFlow = runtime.server.connectionState,
                    btAudioStateFlow = runtime.btAudioManager.state,
                    mediaStateFlow = runtime.mediaRepository.mediaState,
                    mediaLibraryStateFlow = runtime.mediaRepository.libraryState,
                    notificationStateFlow = runtime.notificationRepository.state,
                    proxyStateFlow = runtime.tabletProxyManager.state,
                    navStateFlow = runtime.mapsLauncher.state,
                    placesFlow = runtime.favoritesRepository.places,
                    otaStateFlow = runtime.otaManager.state,
                    voiceStateFlow = runtime.voiceAssistant.state,
                    weatherStateFlow = runtime.weatherState,
                    tripStatsFlow = runtime.tripStatsState,
                    phoneDeviceStatusFlow = runtime.phoneDeviceStatus,
                    audioRouteStateFlow = runtime.audioRouteState,
                    voiceKaraokeEventsFlow = runtime.voiceKaraokeEvents,
                    mapThemeMode = settings.mapThemeMode,
                    volumeControlTarget = settings.volumeControlTarget,
                    voiceMicSource = settings.voiceMicSource,
                    installedApps = installedApps,
                    onSelectMapThemeMode = { mode ->
                        lifecycleScope.launch { runtime.preferences.saveMapThemeMode(mode) }
                    },
                    onSelectVolumeControlTarget = { target ->
                        lifecycleScope.launch { runtime.preferences.saveVolumeControlTarget(target) }
                    },
                    onSelectVoiceMicSource = { source ->
                        lifecycleScope.launch { runtime.preferences.saveVoiceMicSource(source) }
                    },
                    onStartWifiHost = { mode ->
                        com.autodrive.headunit.service.HeadunitCoreService.startWifiHost(applicationContext, mode)
                    },
                    onStopWifiHost = {
                        com.autodrive.headunit.service.HeadunitCoreService.stopWifiHost(applicationContext)
                    },
                    onStartServer = {
                        com.autodrive.headunit.service.HeadunitCoreService.startServer(applicationContext)
                    },
                    onStopServer = {
                        com.autodrive.headunit.service.HeadunitCoreService.stopServer(applicationContext)
                    },
                    onSelectBtPackage = { pkg, act ->
                        runtime.btAudioManager.setBtMusicComponent(pkg, act)
                    },
                    onTestLaunchBtPackage = { pkg, act ->
                        runtime.btAudioManager.testLaunchComponent(
                            packageName = pkg,
                            activityName = act,
                            returnToActivity = MainActivity::class.java,
                        )
                    },
                    onSelectMcuUnlockMode = { mode ->
                        runtime.btAudioManager.setUnlockMode(mode)
                    },
                    onUnlockMcuAudio = {
                        lifecycleScope.launch {
                            runtime.server.send(
                                com.autodrive.protocol.AutoMessage.RequestAudioRecovery(
                                    timestamp = System.currentTimeMillis(),
                                ),
                            )
                        }
                        runtime.btAudioManager.unlockMcuAudioChannel(
                            returnToActivity = MainActivity::class.java,
                            force = true,
                        )
                    },
                    onApplyProxy = { host ->
                        val applied = runtime.tabletProxyManager.applyGlobalProxyOrGuide(host)
                        if (!applied) {
                            runtime.tabletProxyManager.openWifiSettings()
                        }
                    },
                    onClearProxy = { runtime.tabletProxyManager.clearGlobalProxy() },
                    onOpenWifiSettings = { runtime.tabletProxyManager.openWifiSettings() },
                    onTestInternet = { host -> runtime.tabletProxyManager.checkInternetReachability(host) },
                    onDismissNotification = { id -> runtime.notificationRepository.dismissBanner(id) },
                    onReadNotificationAloud = { appName, sender, text ->
                        runtime.voiceAssistant.speakNotification(appName, sender, text)
                    },
                    onQuickReplyNotification = { id, text ->
                        runtime.notificationRepository.sendQuickReply(id, text)
                    },
                    onReadChatMessage = { key -> runtime.notificationRepository.readChatMessage(key) },
                    onReplyChatMessageVoice = { key -> runtime.notificationRepository.replyChatMessageVoice(key) },
                    onDismissChatMessage = { key -> runtime.notificationRepository.dismissChatMessage(key) },
                    onAnswerIncomingCall = { runtime.notificationRepository.answerIncomingCall() },
                    onRejectIncomingCall = { runtime.notificationRepository.rejectIncomingCall() },
                    onAcceptOta = { runtime.otaManager.acceptOffer() },
                    onDeclineOta = { runtime.otaManager.declineOffer() },
                    onDismissOta = { runtime.otaManager.dismissBanner() },
                    onStartVoiceListening = { runtime.voiceAssistant.startCommandListening() },
                    onStopVoiceListening = { runtime.voiceAssistant.stopListening() },
                    onToggleWakeWord = { enabled -> runtime.voiceAssistant.setWakeWordEnabled(enabled) },
                    onRequestPermissions = { requestPermissions() },
                    onLaunchGoogleMaps = { runtime.mapsLauncher.openMapsHome() },
                    onNavigateQuery = { query -> runtime.mapsLauncher.startNavigation(query = query) },
                    onSearchPoi = { poi -> runtime.mapsLauncher.searchPoi(poi) },
                    onNavigatePlace = { place -> runtime.mapsLauncher.navigateToPlace(place) },
                    onSelectSearchResult = { place -> runtime.mapsLauncher.selectSearchResult(place) },
                    onClearSearchResults = { runtime.mapsLauncher.clearSearchResults() },
                    onStopNavigation = { runtime.mapsLauncher.stopNavigationAndReturn() },
                    onToggleAvoidTolls = { runtime.mapsLauncher.toggleAvoidTolls() },
                    onSelectPreviewRoute = { idx -> runtime.mapsLauncher.selectPreviewRoute(idx) },
                    onConfirmStartPreviewRoute = { runtime.mapsLauncher.confirmStartPreviewRoute() },
                    onSearchPoiAlongRoute = { cat -> runtime.mapsLauncher.searchPoiAlongRoute(cat) },
                    onAddPoiWaypoint = { poi -> runtime.mapsLauncher.addPoiAsWaypoint(poi) },
                    onClearAlongRoutePois = { runtime.mapsLauncher.clearAlongRoutePois() },
                    onToggleVoiceGuidanceMuted = { runtime.mapsLauncher.toggleVoiceGuidanceMuted() },
                    onUpdateGpsLocation = { lat, lon -> runtime.mapsLauncher.updateGpsLocation(lat, lon) },
                    onSaveHome = { address -> runtime.favoritesRepository.saveHome(address) },
                    onSaveWork = { address -> runtime.favoritesRepository.saveWork(address) },
                    onSaveFavorite = { label, address ->
                        runtime.favoritesRepository.saveFavorite(label, address)
                    },
                    onRequestOverlayPermission = {
                        runtime.mapsLauncher.openOverlayPermissionSettings()
                    },
                    onPlayPause = { runtime.mediaRepository.togglePlayPause() },
                    onNext = { runtime.mediaRepository.skipNext() },
                    onPrev = { runtime.mediaRepository.skipPrevious() },
                    onSeek = { pos -> runtime.mediaRepository.seekTo(pos) },
                    onVolumeUp = { runtime.mediaRepository.volumeUp() },
                    onVolumeDown = { runtime.mediaRepository.volumeDown() },
                    onSetVolume = { level -> runtime.mediaRepository.setVolume(level) },
                    onToggleFavorite = { runtime.mediaRepository.toggleFavorite() },
                    onOpenMediaLibrary = { runtime.mediaRepository.openMediaLibraryRoot() },
                    onBrowseLibraryFolder = { id, title -> runtime.mediaRepository.browseLibraryFolder(id, title) },
                    onNavigateLibraryBack = { runtime.mediaRepository.navigateLibraryBack() },
                    onPlayLibraryItem = { id -> runtime.mediaRepository.playLibraryItem(id) },
                    onPlayQueueItem = { qId, mId -> runtime.mediaRepository.playQueueItem(qId, mId) },
                    onSearchAndPlayMusic = { query -> runtime.mediaRepository.searchAndPlayMusic(query) },
                )
            }
        }
    }

    private fun requestPermissions() {
        val perms = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
                add(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }
        if (perms.isNotEmpty()) {
            permissionLauncher.launch(perms.toTypedArray())
        }
        if (!Settings.canDrawOverlays(this)) {
            val overlayIntent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName"),
            )
            runCatching { startActivity(overlayIntent) }
        }
    }
}
