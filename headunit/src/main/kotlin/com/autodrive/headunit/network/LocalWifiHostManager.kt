package com.autodrive.headunit.network

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.autodrive.headunit.data.HeadunitPreferences
import com.autodrive.headunit.data.WifiHostMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface

enum class WifiHostStatus {
    STOPPED,
    STARTING,
    ACTIVE,
    ERROR,
}

data class WifiHostState(
    val status: WifiHostStatus = WifiHostStatus.STOPPED,
    val mode: WifiHostMode = WifiHostMode.WIFI_DIRECT,
    val ssid: String? = null,
    val passphrase: String? = null,
    val hostAddress: String = DEFAULT_P2P_HOST_IP,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
) {
    companion object {
        const val DEFAULT_P2P_HOST_IP: String = "192.168.49.1"
    }
}

class LocalWifiHostManager(
    private val context: Context,
    private val preferences: HeadunitPreferences,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val networkPrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val wifiManager =
        appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val wifiP2pManager =
        appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager

    private var p2pChannel: WifiP2pManager.Channel? = null
    private var p2pReceiverRegistered: Boolean = false
    private var hotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var p2pRetryJob: Job? = null
    private var startSequenceJob: Job? = null

    private val _state = MutableStateFlow(WifiHostState(mode = getPreferredHostMode()))
    val state: StateFlow<WifiHostState> = _state.asStateFlow()

    init {
        scope.launch {
            val saved = preferences.settings.first()
            val resolvedMode = getPreferredHostMode()
            _state.update { current ->
                current.copy(
                    mode = resolvedMode,
                    ssid = saved.wifiSsid.ifBlank { null },
                    passphrase = saved.wifiPassphrase.ifBlank { null },
                )
            }
        }
    }

    fun getPreferredHostMode(): WifiHostMode {
        val raw = networkPrefs.getString(KEY_LAST_HOST_MODE, null)
        return WifiHostMode.entries.firstOrNull { it.name == raw } ?: WifiHostMode.WIFI_DIRECT
    }

    private fun savePreferredHostMode(mode: WifiHostMode) {
        networkPrefs.edit().putString(KEY_LAST_HOST_MODE, mode.name).apply()
    }

    private val p2pReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION) {
                requestP2pGroupInfo()
            }
        }
    }

    fun start(mode: WifiHostMode = getPreferredHostMode()) {
        val hadActiveHost = hotspotReservation != null || p2pChannel != null
        stop()
        savePreferredHostMode(mode)
        scope.launch { preferences.saveHostMode(mode) }

        if (!hasRequiredPermissions()) {
            _state.update {
                it.copy(
                    status = WifiHostStatus.ERROR,
                    mode = mode,
                    statusMessage = null,
                    errorMessage = "Missing Wi-Fi / Location permission required to start local host.",
                )
            }
            return
        }

        val initialMessage = if (mode == WifiHostMode.WIFI_DIRECT) {
            "Avvio Wi-Fi Direct..."
        } else {
            "Avvio Hotspot locale..."
        }

        _state.update {
            it.copy(
                status = WifiHostStatus.STARTING,
                mode = mode,
                statusMessage = initialMessage,
                errorMessage = null,
            )
        }

        startSequenceJob = scope.launch {
            if (hadActiveHost) {
                delay(MODE_SWITCH_SETTLE_MS)
            }
            mainHandler.post {
                if (_state.value.status != WifiHostStatus.STARTING || _state.value.mode != mode) {
                    return@post
                }
                when (mode) {
                    WifiHostMode.WIFI_DIRECT -> startWifiDirectGroup()
                    WifiHostMode.LOCAL_ONLY_HOTSPOT -> startLocalOnlyHotspot()
                }
            }
        }
    }

    fun stop() {
        p2pRetryJob?.cancel()
        p2pRetryJob = null
        startSequenceJob?.cancel()
        startSequenceJob = null

        hotspotReservation?.close()
        hotspotReservation = null

        val manager = wifiP2pManager
        val channel = p2pChannel
        if (manager != null && channel != null) {
            try {
                manager.cancelConnect(channel, null)
            } catch (_: SecurityException) {
            }
            try {
                manager.removeGroup(channel, null)
            } catch (_: SecurityException) {
            }
        }
        unregisterP2pReceiver()
        p2pChannel = null

        _state.update {
            it.copy(
                status = WifiHostStatus.STOPPED,
                statusMessage = null,
                errorMessage = null,
            )
        }
    }

    fun hasRequiredPermissions(): Boolean {
        val hasWifiState = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_WIFI_STATE,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasWifiState) return false

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.NEARBY_WIFI_DEVICES,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    @SuppressLint("MissingPermission")
    private fun startWifiDirectGroup() {
        val manager = wifiP2pManager
        if (manager == null) {
            _state.update {
                it.copy(
                    status = WifiHostStatus.ERROR,
                    errorMessage = "WifiP2pManager unavailable on this device.",
                )
            }
            return
        }

        val channel = manager.initialize(appContext, Looper.getMainLooper(), null)
        if (channel == null) {
            _state.update {
                it.copy(
                    status = WifiHostStatus.ERROR,
                    errorMessage = "Failed to initialize Wi-Fi Direct channel.",
                )
            }
            return
        }
        p2pChannel = channel
        registerP2pReceiver()

        cleanupAndCreateP2pGroup(manager, channel, attempt = 1)
    }

    @SuppressLint("MissingPermission")
    private fun cleanupAndCreateP2pGroup(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
        attempt: Int,
    ) {
        if (p2pChannel !== channel || _state.value.mode != WifiHostMode.WIFI_DIRECT) return

        val proceedToRemoveGroup = {
            manager.removeGroup(
                channel,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        createP2pGroupInternal(manager, channel, attempt)
                    }

                    override fun onFailure(reason: Int) {
                        // No existing group or busy — proceed with creating a new group.
                        createP2pGroupInternal(manager, channel, attempt)
                    }
                },
            )
        }

        manager.cancelConnect(
            channel,
            object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    proceedToRemoveGroup()
                }

                override fun onFailure(reason: Int) {
                    proceedToRemoveGroup()
                }
            },
        )
    }

    @SuppressLint("MissingPermission")
    private fun createP2pGroupInternal(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
        attempt: Int,
    ) {
        if (p2pChannel !== channel || _state.value.mode != WifiHostMode.WIFI_DIRECT) return

        manager.createGroup(
            channel,
            object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    p2pRetryJob?.cancel()
                    p2pRetryJob = null
                    requestP2pGroupInfo()
                    // Some OEM tablets populate WifiP2pGroup asynchronously after onSuccess.
                    mainHandler.postDelayed({ requestP2pGroupInfo() }, 700L)
                }

                override fun onFailure(reason: Int) {
                    val isRetryable = reason == WifiP2pManager.BUSY || reason == WifiP2pManager.ERROR
                    if (isRetryable && attempt < MAX_P2P_RETRIES && p2pChannel === channel) {
                        _state.update {
                            it.copy(
                                status = WifiHostStatus.STARTING,
                                statusMessage = "Avvio Wi-Fi Direct... (tentativo ${attempt + 1}/$MAX_P2P_RETRIES)",
                                errorMessage = null,
                            )
                        }
                        p2pRetryJob?.cancel()
                        p2pRetryJob = scope.launch {
                            delay(P2P_RETRY_DELAY_MS)
                            mainHandler.post {
                                if (p2pChannel === channel &&
                                    _state.value.mode == WifiHostMode.WIFI_DIRECT &&
                                    _state.value.status == WifiHostStatus.STARTING
                                ) {
                                    cleanupAndCreateP2pGroup(manager, channel, attempt + 1)
                                }
                            }
                        }
                    } else {
                        _state.update {
                            it.copy(
                                status = WifiHostStatus.ERROR,
                                statusMessage = null,
                                errorMessage = "Wi-Fi Direct createGroup failed (code=$reason).",
                            )
                        }
                    }
                }
            },
        )
    }

    @SuppressLint("MissingPermission")
    private fun requestP2pGroupInfo() {
        val manager = wifiP2pManager ?: return
        val channel = p2pChannel ?: return
        manager.requestGroupInfo(channel) { group: WifiP2pGroup? ->
            if (group == null) return@requestGroupInfo
            val ssid = group.networkName?.takeIf { it.isNotBlank() } ?: return@requestGroupInfo
            val passphrase = group.passphrase?.takeIf { it.isNotBlank() } ?: return@requestGroupInfo
            val hostIp = resolveLocalIpv4Address(preferredPrefix = "192.168.49.")
                ?: WifiHostState.DEFAULT_P2P_HOST_IP

            scope.launch { preferences.saveWifiCredentials(ssid, passphrase) }
            _state.update {
                it.copy(
                    status = WifiHostStatus.ACTIVE,
                    mode = WifiHostMode.WIFI_DIRECT,
                    ssid = ssid,
                    passphrase = passphrase,
                    hostAddress = hostIp,
                    statusMessage = null,
                    errorMessage = null,
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocalOnlyHotspot() {
        val manager = wifiManager
        if (manager == null) {
            _state.update {
                it.copy(
                    status = WifiHostStatus.ERROR,
                    errorMessage = "WifiManager unavailable on this device.",
                )
            }
            return
        }

        try {
            manager.startLocalOnlyHotspot(
                object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation) {
                        hotspotReservation = reservation
                        val (ssid, passphrase) = extractHotspotCredentials(reservation)
                        val initialIp = resolveHotspotIpv4Address()
                            ?: resolveLocalIpv4Address(preferredPrefix = "192.168.")
                            ?: WifiHostState.DEFAULT_P2P_HOST_IP

                        if (!ssid.isNullOrBlank() && !passphrase.isNullOrBlank()) {
                            scope.launch { preferences.saveWifiCredentials(ssid, passphrase) }
                        }

                        _state.update {
                            it.copy(
                                status = WifiHostStatus.ACTIVE,
                                mode = WifiHostMode.LOCAL_ONLY_HOTSPOT,
                                ssid = ssid,
                                passphrase = passphrase,
                                hostAddress = initialIp,
                                statusMessage = null,
                                errorMessage = null,
                            )
                        }

                        // Hotspot AP interfaces (ap0/swlan0/wlan0) often receive their IPv4 slightly after onStarted.
                        scope.launch {
                            repeat(6) {
                                kotlinx.coroutines.delay(450L)
                                if (_state.value.status != WifiHostStatus.ACTIVE ||
                                    _state.value.mode != WifiHostMode.LOCAL_ONLY_HOTSPOT
                                ) {
                                    return@launch
                                }
                                val detected = resolveHotspotIpv4Address()
                                if (!detected.isNullOrBlank() && detected != _state.value.hostAddress) {
                                    _state.update { current -> current.copy(hostAddress = detected) }
                                }
                            }
                        }
                    }

                    override fun onStopped() {
                        hotspotReservation = null
                        _state.update {
                            it.copy(
                                status = WifiHostStatus.STOPPED,
                                errorMessage = null,
                            )
                        }
                    }

                    override fun onFailed(reason: Int) {
                        hotspotReservation = null
                        _state.update {
                            it.copy(
                                status = WifiHostStatus.ERROR,
                                errorMessage = "LocalOnlyHotspot failed (code=$reason).",
                            )
                        }
                    }
                },
                mainHandler,
            )
        } catch (t: Throwable) {
            _state.update {
                it.copy(
                    status = WifiHostStatus.ERROR,
                    errorMessage = "LocalOnlyHotspot error: ${t.message}",
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun extractHotspotCredentials(
        reservation: WifiManager.LocalOnlyHotspotReservation,
    ): Pair<String?, String?> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val config = reservation.softApConfiguration
            val ssid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                config.wifiSsid?.toString()?.removeSurrounding("\"") ?: config.ssid
            } else {
                config.ssid
            }
            ssid to config.passphrase
        } else {
            val config = reservation.wifiConfiguration
            config?.SSID?.removeSurrounding("\"") to config?.preSharedKey
        }
    }

    private fun registerP2pReceiver() {
        if (p2pReceiverRegistered) return
        val filter = IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(p2pReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            appContext.registerReceiver(p2pReceiver, filter)
        }
        p2pReceiverRegistered = true
    }

    private fun unregisterP2pReceiver() {
        if (!p2pReceiverRegistered) return
        try {
            appContext.unregisterReceiver(p2pReceiver)
        } catch (_: IllegalArgumentException) {
        }
        p2pReceiverRegistered = false
    }

    private fun resolveHotspotIpv4Address(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback }

            val apPriorityOrder = listOf("swlan", "ap0", "ap", "softap", "uap", "wlan1", "wlan0")
            for (prefix in apPriorityOrder) {
                val match = interfaces
                    .filter { it.name.lowercase().startsWith(prefix) }
                    .flatMap { it.inetAddresses.toList() }
                    .filterIsInstance<Inet4Address>()
                    .mapNotNull { it.hostAddress }
                    .firstOrNull { addr ->
                        addr.startsWith("192.168.") && addr != WifiHostState.DEFAULT_P2P_HOST_IP
                    }
                if (match != null) return match
            }

            interfaces
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
                .firstOrNull { it.startsWith("192.168.") && it != WifiHostState.DEFAULT_P2P_HOST_IP }
                ?: resolveLocalIpv4Address(preferredPrefix = "192.168.")
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveLocalIpv4Address(preferredPrefix: String): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val candidates = interfaces
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
            candidates.firstOrNull { it.startsWith(preferredPrefix) }
                ?: candidates.firstOrNull { it.startsWith("192.168.") || it.startsWith("10.") }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val PREFS_NAME: String = "headunit_network_prefs"
        private const val KEY_LAST_HOST_MODE: String = "last_wifi_host_mode"
        private const val MAX_P2P_RETRIES: Int = 10
        private const val P2P_RETRY_DELAY_MS: Long = 2_500L
        private const val MODE_SWITCH_SETTLE_MS: Long = 300L
    }
}
