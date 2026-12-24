package com.autodrive.phone

import android.content.Context
import com.autodrive.phone.data.CarBluetoothPreferences
import com.autodrive.phone.data.PhonePreferences
import com.autodrive.phone.diagnostics.DiagnosticLogger
import com.autodrive.phone.media.PhoneVolumeController
import com.autodrive.phone.navigation.FavoritesRepository
import com.autodrive.phone.navigation.PhoneGpsStreamer
import com.autodrive.phone.navigation.PhoneMapBridge
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.LocalInternetProxyServer
import com.autodrive.phone.ota.OtaManagerPhone
import com.autodrive.phone.voice.PhoneRemoteMicStreamer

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
    val mapBridge = PhoneMapBridge(appContext, connector, preferences)
    val gpsStreamer = PhoneGpsStreamer(appContext, connector)
    val volumeController = PhoneVolumeController(appContext, connector)
    val otaManager = OtaManagerPhone(appContext, preferences, connector)
    val remoteMicStreamer = PhoneRemoteMicStreamer(appContext, connector)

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
