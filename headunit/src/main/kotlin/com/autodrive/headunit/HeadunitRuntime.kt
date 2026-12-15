package com.autodrive.headunit

import android.content.Context
import android.os.Build
import com.autodrive.headunit.audio.McuBluetoothAudioManager
import com.autodrive.headunit.data.HeadunitPreferences
import com.autodrive.headunit.media.HeadunitMediaRepository
import com.autodrive.headunit.navigation.FavoritesRepository
import com.autodrive.headunit.navigation.GoogleMapsLauncher
import com.autodrive.headunit.network.AutoDriveServer
import com.autodrive.headunit.network.LocalWifiHostManager
import com.autodrive.headunit.network.ServerStatus
import com.autodrive.headunit.network.TabletProxyManager
import com.autodrive.headunit.notifications.HeadunitNotificationRepository
import com.autodrive.headunit.ota.OtaManagerHeadunit
import com.autodrive.headunit.voice.LocalVoiceAssistant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class HeadunitRuntime private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val preferences = HeadunitPreferences(appContext)
    val wifiHostManager = LocalWifiHostManager(appContext, preferences)
    val server = AutoDriveServer(appVersion = resolveAppVersionTag(appContext))
    val btAudioManager = McuBluetoothAudioManager(appContext, preferences)
    val mediaRepository = HeadunitMediaRepository(server)
    val notificationRepository = HeadunitNotificationRepository(server)
    val tabletProxyManager = TabletProxyManager(appContext)
    val favoritesRepository = FavoritesRepository(appContext, server)
    val mapsLauncher = GoogleMapsLauncher(appContext, server, favoritesRepository)
    val otaManager = OtaManagerHeadunit(appContext, server)
    val voiceAssistant = LocalVoiceAssistant(
        context = appContext,
        preferences = preferences,
        mediaRepository = mediaRepository,
        favoritesRepository = favoritesRepository,
        mapsLauncher = mapsLauncher,
    )

    private var started = false

    fun ensureStarted(returnActivityClass: Class<*>) {
        mapsLauncher.attachReturnActivity(returnActivityClass)
        if (started) return
        started = true

        btAudioManager.startMonitoring(returnActivityClass)
        server.start()
        if (wifiHostManager.hasRequiredPermissions()) {
            wifiHostManager.start()
        }

        // Unlock MCU A2DP audio channel on headunit startup if a BT Music app is configured.
        btAudioManager.unlockMcuAudioChannel(returnToActivity = returnActivityClass, force = false)

        // Also unlock MCU audio channel whenever a phone establishes a WebSocket session.
        scope.launch {
            server.connectionState
                .map { it.status == ServerStatus.CONNECTED }
                .distinctUntilChanged()
                .collect { connected ->
                    if (connected) {
                        btAudioManager.unlockMcuAudioChannel(
                            returnToActivity = returnActivityClass,
                            force = false,
                        )
                    }
                }
        }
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
