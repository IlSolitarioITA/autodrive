package com.autodrive.phone

import android.Manifest
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.autodrive.phone.data.BondedBtDevice
import com.autodrive.phone.media.MediaBridgeListener
import com.autodrive.phone.network.BluetoothSppCredentialClient
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.phone.service.CompanionForegroundService
import com.autodrive.phone.ui.PhoneAutomotiveColorScheme
import com.autodrive.phone.ui.PhonePhase1Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var runtime: PhoneRuntime

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        runtime = PhoneRuntime.getInstance(applicationContext)
        handleIncomingNavigationIntent(intent)

        // Strict Bluetooth-driven auto-connect on manual app launch:
        // Only auto-start searching/connecting if target car Bluetooth is currently connected.
        // Otherwise stay idle in "In attesa del Bluetooth auto (...)" while keeping "Collega ora" available.
        lifecycleScope.launch(Dispatchers.IO) {
            val carBtPrefs = runtime.carBluetoothPrefs
            val autoBtEnabled = carBtPrefs.state.value.autoTriggerEnabled
            val targetBtConnected = carBtPrefs.isAnyTargetBluetoothConnected()

            if (autoBtEnabled && targetBtConnected && runtime.connector.state.value.wsStatus != WsClientStatus.CONNECTED) {
                runCatching { runtime.proxyServer.stop() }
                runCatching { runtime.connector.disconnectCleanly() }
                delay(400L)

                val sppCreds = BluetoothSppCredentialClient.fetchCredentials(applicationContext)
                if (sppCreds != null) {
                    runtime.preferences.saveWifiConfig(
                        ssid = sppCreds.ssid,
                        passphrase = sppCreds.pass,
                        hostIpOverride = sppCreds.ip,
                        useExistingWifi = false,
                    )
                    CompanionForegroundService.start(
                        context = this@MainActivity,
                        ssid = sppCreds.ssid,
                        passphrase = sppCreds.pass,
                        hostOverride = sppCreds.ip,
                        useExistingWifi = false,
                    )
                } else {
                    val saved = runtime.preferences.settings.first()
                    if (saved.wifiSsid.isNotBlank() || saved.useExistingWifi) {
                        CompanionForegroundService.start(
                            context = this@MainActivity,
                            ssid = saved.wifiSsid,
                            passphrase = saved.wifiPassphrase,
                            hostOverride = saved.hostIpOverride,
                            useExistingWifi = saved.useExistingWifi,
                        )
                    }
                }
            }
        }

        setContent {
            var bondedBtDevices by remember { mutableStateOf<List<BondedBtDevice>>(emptyList()) }
            var carBtConnected by remember { mutableStateOf(false) }

            LaunchedEffect(Unit) {
                bondedBtDevices = runtime.carBluetoothPrefs.loadBondedDevices()
                carBtConnected = runtime.carBluetoothPrefs.isAnyTargetBluetoothConnected()
            }

            MaterialTheme(colorScheme = PhoneAutomotiveColorScheme) {
                PhonePhase1Screen(
                    settingsFlow = runtime.preferences.settings,
                    carBluetoothFlow = runtime.carBluetoothPrefs.state,
                    bondedBtDevices = bondedBtDevices,
                    carBtConnected = carBtConnected,
                    connectionStateFlow = runtime.connector.state,
                    proxyStateFlow = runtime.proxyServer.state,
                    mediaBridgeActiveFlow = MediaBridgeListener.listenerConnected,
                    placesFlow = runtime.favoritesRepository.places,
                    otaStateFlow = runtime.otaManager.state,
                    onToggleAutoCarBt = { enabled ->
                        runtime.carBluetoothPrefs.setAutoTriggerEnabled(enabled)
                    },
                    onToggleTargetCarBtDevice = { dev ->
                        runtime.carBluetoothPrefs.toggleTargetDevice(dev)
                        carBtConnected = runtime.carBluetoothPrefs.isAnyTargetBluetoothConnected()
                    },
                    onRefreshBondedBtDevices = {
                        bondedBtDevices = runtime.carBluetoothPrefs.loadBondedDevices()
                        carBtConnected = runtime.carBluetoothPrefs.isAnyTargetBluetoothConnected()
                    },
                    onSaveConfig = { ssid, passphrase, hostOverride, useExistingWifi ->
                        lifecycleScope.launch {
                            runtime.preferences.saveWifiConfig(
                                ssid = ssid,
                                passphrase = passphrase,
                                hostIpOverride = hostOverride,
                                useExistingWifi = useExistingWifi,
                            )
                        }
                    },
                    onStartService = { ssid, passphrase, hostOverride, useExistingWifi ->
                        CompanionForegroundService.start(
                            context = this@MainActivity,
                            ssid = ssid,
                            passphrase = passphrase,
                            hostOverride = hostOverride,
                            useExistingWifi = useExistingWifi,
                        )
                    },
                    onStopService = {
                        CompanionForegroundService.stop(this@MainActivity)
                    },
                    onSendDestination = { raw ->
                        sendParsedDestination(raw)
                    },
                    onSendPlace = { place ->
                        runtime.favoritesRepository.sendDestinationToCar(
                            query = place.address ?: place.label,
                            lat = place.lat,
                            lon = place.lon,
                            label = place.label,
                        )
                    },
                    onSaveHome = { address -> runtime.favoritesRepository.saveHome(address) },
                    onSaveWork = { address -> runtime.favoritesRepository.saveWork(address) },
                    onSaveOtaRepo = { repo ->
                        lifecycleScope.launch {
                            runtime.preferences.saveOtaRepoUrl(repo)
                        }
                    },
                    onCheckOtaUpdates = { repo ->
                        runtime.otaManager.checkForUpdates(repo)
                    },
                    onInstallPhoneUpdate = {
                        runtime.otaManager.downloadAndInstallPhoneUpdate()
                    },
                    onRequestPermissions = { requestPhase1Permissions() },
                    onRequestCameraPermission = {
                        permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
                    },
                    onOpenNotificationAccess = {
                        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingNavigationIntent(intent)
    }

    private fun handleIncomingNavigationIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return
                if (uri.scheme.equals("geo", ignoreCase = true)) {
                    parseGeoUriAndSend(uri)
                }
            }

            Intent.ACTION_SEND -> {
                if (intent.type == "text/plain") {
                    val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
                    val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()
                    if (!sharedText.isNullOrBlank()) {
                        sendParsedDestination(sharedText, fallbackLabel = subject)
                    }
                }
            }
        }
    }

    private fun parseGeoUriAndSend(uri: Uri) {
        val ssp = uri.schemeSpecificPart.orEmpty()
        val queryIndex = ssp.indexOf('?')
        val coordsPart = if (queryIndex >= 0) ssp.substring(0, queryIndex) else ssp
        val queryParam = uri.getQueryParameter("q")

        val coords = parseLatLonPair(coordsPart)
        if (coords != null && (coords.first != 0.0 || coords.second != 0.0)) {
            runtime.favoritesRepository.sendDestinationToCar(
                query = queryParam,
                lat = coords.first,
                lon = coords.second,
                label = queryParam ?: "${coords.first}, ${coords.second}",
            )
        } else if (!queryParam.isNullOrBlank()) {
            sendParsedDestination(queryParam)
        }
    }

    private fun sendParsedDestination(raw: String, fallbackLabel: String? = null) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return

        // Extract coordinates from Google Maps URLs like .../@45.4642,9.1900,15z or ?q=45.46,9.19
        val coordMatch = COORD_REGEX.find(trimmed)
        if (coordMatch != null) {
            val lat = coordMatch.groupValues[1].toDoubleOrNull()
            val lon = coordMatch.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) {
                runtime.favoritesRepository.sendDestinationToCar(
                    query = fallbackLabel ?: trimmed,
                    lat = lat,
                    lon = lon,
                    label = fallbackLabel ?: "$lat, $lon",
                )
                return
            }
        }

        // If shared text contains a title + URL on separate lines, prefer the readable address/title.
        val firstLine = trimmed.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: trimmed
        val cleanQuery = if (firstLine.startsWith("http", ignoreCase = true)) {
            Uri.parse(firstLine).getQueryParameter("q") ?: firstLine
        } else {
            firstLine
        }

        runtime.favoritesRepository.sendDestinationToCar(
            query = cleanQuery,
            label = fallbackLabel ?: cleanQuery,
        )
    }

    private fun parseLatLonPair(raw: String): Pair<Double, Double>? {
        val parts = raw.split(',')
        if (parts.size < 2) return null
        val lat = parts[0].trim().toDoubleOrNull() ?: return null
        val lon = parts[1].trim().toDoubleOrNull() ?: return null
        return lat to lon
    }

    private fun requestPhase1Permissions() {
        val perms = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }
        if (perms.isNotEmpty()) {
            permissionLauncher.launch(perms.toTypedArray())
        }
    }

    companion object {
        private val COORD_REGEX = Regex("""(-?\d{1,2}\.\d{3,}),\s*(-?\d{1,3}\.\d{3,})""")
    }
}
