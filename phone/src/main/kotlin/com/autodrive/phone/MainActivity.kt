package com.autodrive.phone

import android.Manifest
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.util.Locale
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.autodrive.phone.data.BondedBtDevice
import com.autodrive.phone.diagnostics.DiagnosticLogger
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
    private var pendingAssociationMac: String? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ -> }

    private val companionAssociationLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val mac = pendingAssociationMac
        pendingAssociationMac = null
        if (result.resultCode == RESULT_OK && !mac.isNullOrBlank()) {
            runtime.carBluetoothPrefs.observeDevicePresenceIfSupported(mac)
            Toast.makeText(
                this,
                "Dispositivo associato per avvio automatico in background",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        runtime = PhoneRuntime.getInstance(applicationContext)
        handleIncomingNavigationIntent(intent)

        // Ensure RECORD_AUDIO is requested in runtime if missing so Smartphone Mic mode works immediately.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
        }

        // Strict Bluetooth-driven auto-connect on manual app launch using live A2DP/HEADSET profile proxies:
        // If target car Bluetooth is already connected, immediately start CompanionForegroundService.
        lifecycleScope.launch(Dispatchers.IO) {
            val carBtPrefs = runtime.carBluetoothPrefs
            val autoBtEnabled = carBtPrefs.state.value.autoTriggerEnabled
            val targetBtConnected = carBtPrefs.queryActiveTargetBluetoothConnected()

            if (autoBtEnabled && targetBtConnected && runtime.connector.state.value.wsStatus != WsClientStatus.CONNECTED) {
                CompanionForegroundService.startAutoConnect(this@MainActivity)
            }
        }

        setContent {
            var bondedBtDevices by remember { mutableStateOf<List<BondedBtDevice>>(emptyList()) }
            var carBtConnected by remember { mutableStateOf(false) }
            var ignoringBatteryOptimizations by remember {
                mutableStateOf(isIgnoringBatteryOptimizations())
            }
            var hasLastCrash by remember {
                mutableStateOf(!PhoneApplication.readLastCrash(this@MainActivity).isNullOrBlank())
            }

            LaunchedEffect(Unit) {
                bondedBtDevices = runtime.carBluetoothPrefs.loadBondedDevices()
                carBtConnected = runtime.carBluetoothPrefs.queryActiveTargetBluetoothConnected()
                ignoringBatteryOptimizations = isIgnoringBatteryOptimizations()
                if (runtime.carBluetoothPrefs.state.value.autoTriggerEnabled &&
                    carBtConnected &&
                    runtime.connector.state.value.wsStatus != WsClientStatus.CONNECTED
                ) {
                    CompanionForegroundService.startAutoConnect(this@MainActivity)
                }
            }

            MaterialTheme(colorScheme = PhoneAutomotiveColorScheme) {
                PhonePhase1Screen(
                    settingsFlow = runtime.preferences.settings,
                    carBluetoothFlow = runtime.carBluetoothPrefs.state,
                    bondedBtDevices = bondedBtDevices,
                    carBtConnected = carBtConnected,
                    ignoringBatteryOptimizations = ignoringBatteryOptimizations,
                    connectionStateFlow = runtime.connector.state,
                    proxyStateFlow = runtime.proxyServer.state,
                    mediaBridgeActiveFlow = MediaBridgeListener.listenerConnected,
                    placesFlow = runtime.favoritesRepository.places,
                    otaStateFlow = runtime.otaManager.state,
                    onToggleAutoCarBt = { enabled ->
                        runtime.carBluetoothPrefs.setAutoTriggerEnabled(enabled)
                        if (enabled) {
                            lifecycleScope.launch {
                                val connected = runtime.carBluetoothPrefs.queryActiveTargetBluetoothConnected()
                                carBtConnected = connected
                                if (connected && runtime.connector.state.value.wsStatus != WsClientStatus.CONNECTED) {
                                    CompanionForegroundService.startAutoConnect(this@MainActivity)
                                }
                            }
                        }
                    },
                    onToggleTargetCarBtDevice = { dev ->
                        val nowSelected = runtime.carBluetoothPrefs.toggleTargetDevice(dev)
                        if (nowSelected) {
                            requestCompanionAssociation(dev.address)
                        }
                        lifecycleScope.launch {
                            val connected = runtime.carBluetoothPrefs.queryActiveTargetBluetoothConnected()
                            carBtConnected = connected
                            if (nowSelected &&
                                runtime.carBluetoothPrefs.state.value.autoTriggerEnabled &&
                                connected &&
                                runtime.connector.state.value.wsStatus != WsClientStatus.CONNECTED
                            ) {
                                CompanionForegroundService.startAutoConnect(this@MainActivity)
                            }
                        }
                    },
                    onRefreshBondedBtDevices = {
                        bondedBtDevices = runtime.carBluetoothPrefs.loadBondedDevices()
                        ignoringBatteryOptimizations = isIgnoringBatteryOptimizations()
                        lifecycleScope.launch {
                            val connected = runtime.carBluetoothPrefs.queryActiveTargetBluetoothConnected()
                            carBtConnected = connected
                            if (runtime.carBluetoothPrefs.state.value.autoTriggerEnabled &&
                                connected &&
                                runtime.connector.state.value.wsStatus != WsClientStatus.CONNECTED
                            ) {
                                CompanionForegroundService.startAutoConnect(this@MainActivity)
                            }
                        }
                    },
                    onRequestIgnoreBatteryOptimizations = {
                        requestIgnoreBatteryOptimizations()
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
                    onSaveTomTomApiKey = { key ->
                        lifecycleScope.launch {
                            runtime.preferences.saveTomTomApiKey(key)
                            Toast.makeText(
                                this@MainActivity,
                                if (key.isBlank()) "TomTom API Key rimossa (fallback OSRM)" else "TomTom API Key salvata",
                                Toast.LENGTH_SHORT,
                            ).show()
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
                    hasLastCrash = hasLastCrash,
                    onCopyLastCrash = {
                        val crash = PhoneApplication.readLastCrash(this@MainActivity)
                        if (!crash.isNullOrBlank()) {
                            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(ClipData.newPlainText("AutoDrive Crash", crash))
                            Toast.makeText(
                                this@MainActivity,
                                "Ultimo crash copiato negli appunti",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                    onClearLastCrash = {
                        PhoneApplication.clearLastCrash(this@MainActivity)
                        hasLastCrash = false
                        Toast.makeText(
                            this@MainActivity,
                            "Log crash eliminato",
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                    diagnosticLogLineCountFlow = DiagnosticLogger.unifiedLogLineCount,
                    onCopyUnifiedLogs = {
                        val logs = DiagnosticLogger.readUnifiedLogs(this@MainActivity)
                        if (logs.isBlank()) {
                            Toast.makeText(this@MainActivity, "Nessun log disponibile", Toast.LENGTH_SHORT).show()
                        } else {
                            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(ClipData.newPlainText("AutoDrive Logs", logs))
                            Toast.makeText(this@MainActivity, "Log copiati negli appunti", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onShareUnifiedLogs = {
                        val logFile = DiagnosticLogger.getUnifiedLogFile(this@MainActivity)
                        if (logFile.length() == 0L) {
                            Toast.makeText(this@MainActivity, "Nessun log da condividere", Toast.LENGTH_SHORT).show()
                        } else {
                            runCatching {
                                val uri = FileProvider.getUriForFile(
                                    this@MainActivity,
                                    "${applicationContext.packageName}.fileprovider",
                                    logFile,
                                )
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    putExtra(Intent.EXTRA_SUBJECT, "AutoDrive Diagnostic Logs")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                startActivity(Intent.createChooser(shareIntent, "Condividi log AutoDrive"))
                            }.onFailure { err ->
                                Toast.makeText(
                                    this@MainActivity,
                                    "Errore condivisione log: ${err.message}",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    },
                    onClearUnifiedLogs = {
                        DiagnosticLogger.clearUnifiedLogs(this@MainActivity)
                        Toast.makeText(this@MainActivity, "Log unificati puliti", Toast.LENGTH_SHORT).show()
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

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return runCatching { pm.isIgnoringBatteryOptimizations(packageName) }.getOrDefault(true)
    }

    private fun requestIgnoreBatteryOptimizations() {
        val intent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName"),
        )
        runCatching { startActivity(intent) }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    private fun requestCompanionAssociation(macAddress: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val cleanMac = macAddress.trim().uppercase(Locale.US)
        if (cleanMac.isBlank()) return

        if (runtime.carBluetoothPrefs.isMacAssociated(cleanMac)) {
            runtime.carBluetoothPrefs.observeDevicePresenceIfSupported(cleanMac)
            return
        }

        val cdm = getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager ?: return
        runCatching {
            val deviceFilter = BluetoothDeviceFilter.Builder()
                .setAddress(cleanMac)
                .build()
            val request = AssociationRequest.Builder()
                .addDeviceFilter(deviceFilter)
                .setSingleDevice(true)
                .build()

            pendingAssociationMac = cleanMac
            val callback = object : CompanionDeviceManager.Callback() {
                @Deprecated("Deprecated in API 33")
                override fun onDeviceFound(chooserLauncher: IntentSender) {
                    runOnUiThread {
                        runCatching {
                            companionAssociationLauncher.launch(
                                IntentSenderRequest.Builder(chooserLauncher).build(),
                            )
                        }
                    }
                }

                override fun onAssociationPending(intentSender: IntentSender) {
                    runOnUiThread {
                        runCatching {
                            companionAssociationLauncher.launch(
                                IntentSenderRequest.Builder(intentSender).build(),
                            )
                        }
                    }
                }

                override fun onAssociationCreated(associationInfo: AssociationInfo) {
                    runtime.carBluetoothPrefs.observeDevicePresenceIfSupported(cleanMac)
                }

                override fun onFailure(error: CharSequence?) {
                    pendingAssociationMac = null
                    // Fallback to direct observation attempt if already permitted
                    runtime.carBluetoothPrefs.observeDevicePresenceIfSupported(cleanMac)
                }
            }
            cdm.associate(request, callback, null)
        }
    }

    private fun requestPhase1Permissions() {
        val perms = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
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
