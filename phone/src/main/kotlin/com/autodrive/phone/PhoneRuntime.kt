package com.autodrive.phone

import android.content.Context
import com.autodrive.phone.audio.PhoneTtsManager
import com.autodrive.phone.call.PhoneCallManager
import com.autodrive.phone.data.CarBluetoothPreferences
import com.autodrive.phone.data.ConfigBackupManager
import com.autodrive.phone.data.ParkingLocationStore
import com.autodrive.phone.data.PhonePreferences
import com.autodrive.phone.diagnostics.DiagnosticLogger
import com.autodrive.phone.media.PhoneVolumeController
import com.autodrive.phone.navigation.FavoritesRepository
import com.autodrive.phone.navigation.PhoneGpsStreamer
import com.autodrive.phone.navigation.PhoneMapBridge
import com.autodrive.phone.navigation.PhoneSpeedCameraDetector
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.LocalInternetProxyServer
import com.autodrive.phone.ota.OtaManagerPhone
import com.autodrive.phone.system.PhoneDeviceStatusMonitor
import com.autodrive.phone.trip.TripRecorder
import com.autodrive.phone.voice.OpenWakeWordManager
import com.autodrive.phone.voice.PhoneRemoteMicStreamer
import com.autodrive.phone.weather.PhoneWeatherManager

class PhoneRuntime private constructor(context: Context) {
    private val appContext = context.applicationContext

    val preferences = PhonePreferences(appContext)
    val carBluetoothPrefs = CarBluetoothPreferences(appContext)
    val connector = DualNetworkConnector(
        context = appContext,
        carBluetoothConnectedProvider = { carBluetoothPrefs.isCarBluetoothConnectedCached() },
    )
    val proxyServer = LocalInternetProxyServer(
        context = appContext,
        localWifiNetworkProvider = { connector.getLocalWifiNetwork() },
        cellularNetworkProvider = { connector.getCellularNetwork() },
    )
    val favoritesRepository = FavoritesRepository(appContext, connector)
    val ttsManager = PhoneTtsManager(appContext, connector)
    val speedCameraDetector = PhoneSpeedCameraDetector(appContext, connector)
    val mapBridge = PhoneMapBridge(
        context = appContext,
        connector = connector,
        preferences = preferences,
        ttsManager = ttsManager,
        onRouteCalculated = { fromLat, fromLon, toLat, toLon ->
            speedCameraDetector.onRouteCalculated(fromLat, fromLon, toLat, toLon)
        },
    )
    val parkingLocationStore = ParkingLocationStore(appContext)
    val tripRecorder = TripRecorder(appContext, connector)
    val deviceStatusMonitor = PhoneDeviceStatusMonitor(appContext, connector)
    val backupManager = ConfigBackupManager(preferences, carBluetoothPrefs, favoritesRepository)
    val weatherManager = PhoneWeatherManager(appContext, connector)
    val callManager = PhoneCallManager(appContext, connector, ttsManager)
    val gpsStreamer = PhoneGpsStreamer(
        context = appContext,
        connector = connector,
        preferences = preferences,
        onValidLocationFix = { lat, lon, speedMps, bearing, speedLimitKmh ->
            parkingLocationStore.updateLastKnownFix(lat, lon)
            tripRecorder.onLocationFix(lat, lon, speedMps)
            weatherManager.onLocationFix(lat, lon)
            speedCameraDetector.onLocationFix(lat, lon, speedMps, bearing, speedLimitKmh)
        },
    )
    val volumeController = PhoneVolumeController(appContext, connector)
    val otaManager = OtaManagerPhone(appContext, preferences, connector)
    val remoteMicStreamer = PhoneRemoteMicStreamer(appContext, connector)
    val wakeWordManager = OpenWakeWordManager(appContext, preferences, connector, remoteMicStreamer)

    init {
        DiagnosticLogger.init(appContext)
        DiagnosticLogger.attachConnector(connector)
    }

    companion object {
        @Volatile
        private var instance: PhoneRuntime? = null

        fun getInstance(context: Context): PhoneRuntime {
            return instance ?: synchronized(this) {
                instance ?: PhoneRuntime(context).also { instance = it }
            }
        }
    }
}
