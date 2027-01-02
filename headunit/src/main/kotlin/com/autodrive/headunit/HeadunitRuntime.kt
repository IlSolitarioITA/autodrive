package com.autodrive.headunit

import android.content.Context
import android.os.Build
import com.autodrive.headunit.audio.McuBluetoothAudioManager
import com.autodrive.headunit.data.HeadunitPreferences
import com.autodrive.headunit.diagnostics.DiagnosticLogger
import com.autodrive.headunit.media.HeadunitMediaRepository
import com.autodrive.headunit.navigation.FavoritesRepository
import com.autodrive.headunit.navigation.GoogleMapsLauncher
import com.autodrive.headunit.network.AutoDriveServer
import com.autodrive.headunit.network.BluetoothSppCredentialServer
import com.autodrive.headunit.network.LocalWifiHostManager
import com.autodrive.headunit.network.ServerStatus
import com.autodrive.headunit.network.TabletProxyManager
import com.autodrive.headunit.notifications.HeadunitNotificationRepository
import com.autodrive.headunit.ota.OtaManagerHeadunit
import com.autodrive.headunit.voice.LocalVoiceAssistant
import com.autodrive.protocol.AutoMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class HeadunitRuntime private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val preferences = HeadunitPreferences(appContext)
    val wifiHostManager = LocalWifiHostManager(appContext, preferences)
    val btSppServer = BluetoothSppCredentialServer(appContext) { wifiHostManager.state.value }
    val server = AutoDriveServer(
        appVersion = BuildConfig.VERSION_NAME,
        appVersionCode = BuildConfig.VERSION_CODE.toLong(),
    )
    val btAudioManager = McuBluetoothAudioManager(appContext, preferences)
    val mediaRepository = HeadunitMediaRepository(appContext, server, preferences)
    val notificationRepository = HeadunitNotificationRepository(server)
    val tabletProxyManager = TabletProxyManager(appContext)
    val favoritesRepository = FavoritesRepository(appContext, server)
    val mapsLauncher = GoogleMapsLauncher(
        context = appContext,
        server = server,
        favoritesRepository = favoritesRepository,
        proxyHostProvider = { tabletProxyManager.state.value.proxyHost },
    )
    val otaManager = OtaManagerHeadunit(appContext, server)
    val voiceAssistant = LocalVoiceAssistant(
        context = appContext,
        preferences = preferences,
        mediaRepository = mediaRepository,
        favoritesRepository = favoritesRepository,
        mapsLauncher = mapsLauncher,
        server = server,
    )

    private val _weatherState = MutableStateFlow<AutoMessage.WeatherUpdate?>(null)
    val weatherState: StateFlow<AutoMessage.WeatherUpdate?> = _weatherState.asStateFlow()

    private val _tripStatsState = MutableStateFlow<AutoMessage.TripStatsUpdate?>(null)
    val tripStatsState: StateFlow<AutoMessage.TripStatsUpdate?> = _tripStatsState.asStateFlow()

    private val _phoneDeviceStatus = MutableStateFlow<AutoMessage.PhoneDeviceStatus?>(null)
    val phoneDeviceStatus: StateFlow<AutoMessage.PhoneDeviceStatus?> = _phoneDeviceStatus.asStateFlow()

    private val _audioRouteState = MutableStateFlow(AutoMessage.AudioRouteState(isCarAudioActive = true))
    val audioRouteState: StateFlow<AutoMessage.AudioRouteState> = _audioRouteState.asStateFlow()

    private val _voiceKaraokeEvents = MutableSharedFlow<Boolean>(extraBufferCapacity = 4)
    val voiceKaraokeEvents: SharedFlow<Boolean> = _voiceKaraokeEvents.asSharedFlow()

    init {
        DiagnosticLogger.init(appContext)
        DiagnosticLogger.attachServer(server)
        scope.launch {
            server.incomingMessages
                .filterIsInstance<AutoMessage.WeatherUpdate>()
                .collect { update ->
                    _weatherState.value = update
                }
        }
        scope.launch {
            server.incomingMessages
                .filterIsInstance<AutoMessage.TripStatsUpdate>()
                .collect { stats ->
                    _tripStatsState.value = stats
                }
        }
        scope.launch {
            server.incomingMessages
                .filterIsInstance<AutoMessage.PhoneDeviceStatus>()
                .collect { status ->
                    _phoneDeviceStatus.value = status
                }
        }
        scope.launch {
            server.incomingMessages
                .filterIsInstance<AutoMessage.AudioRouteState>()
                .collect { routeState ->
                    _audioRouteState.value = routeState
                }
        }
        scope.launch {
            server.incomingMessages
                .filterIsInstance<AutoMessage.TriggerMcuAudioRecovery>()
                .collect {
                    btAudioManager.unlockMcuAudioChannel(force = true)
                }
        }
        scope.launch {
            server.incomingMessages
                .filterIsInstance<AutoMessage.VoiceKaraokeCommand>()
                .collect { cmd ->
                    _voiceKaraokeEvents.tryEmit(cmd.enable)
                }
        }
        scope.launch {
            server.connectionState
                .map { it.status == ServerStatus.CONNECTED }
                .distinctUntilChanged()
                .collect { connected ->
                    if (!connected) {
                        _audioRouteState.value = AutoMessage.AudioRouteState(isCarAudioActive = true)
                    }
                }
        }
    }

    private var started = false

    fun ensureStarted(returnActivityClass: Class<*>) {
        mapsLauncher.attachReturnActivity(returnActivityClass)
        btAudioManager.startMonitoring(returnActivityClass)
        if (!started) {
            started = true
        }
        com.autodrive.headunit.service.HeadunitCoreService.start(appContext)
    }

    private fun resolveAppVersionTag(context: Context): String {
        return runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            val name = info.versionName.orEmpty().ifBlank { "0.1.0" }
            "$name ($code)"
        }.getOrDefault("0.1.0 (1)")
    }

    companion object {
        @Volatile
        private var instance: HeadunitRuntime? = null

        fun getInstance(context: Context): HeadunitRuntime {
            return instance ?: synchronized(this) {
                instance ?: HeadunitRuntime(context).also { instance = it }
            }
        }
    }
}
