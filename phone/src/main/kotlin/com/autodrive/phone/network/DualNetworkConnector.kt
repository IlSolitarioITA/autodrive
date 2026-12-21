package com.autodrive.phone.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.DeviceRole
import com.autodrive.protocol.NetworkConfig
import com.autodrive.protocol.ProtocolJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Dns
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory
import kotlin.math.min

enum class WifiLinkStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    UNAVAILABLE,
}

enum class WsClientStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
}

data class PhoneConnectionState(
    val serviceRunning: Boolean = false,
    val wifiStatus: WifiLinkStatus = WifiLinkStatus.DISCONNECTED,
    val wsStatus: WsClientStatus = WsClientStatus.DISCONNECTED,
    val wifiGatewayIp: String = DualNetworkConnector.DEFAULT_GATEWAY_IP,
    val cellularActive: Boolean = false,
    val peerName: String? = null,
    val peerAppVersion: String? = null,
    val lastHeartbeatReceivedMs: Long? = null,
    val lastPingRttMs: Long? = null,
    val reconnectAttempt: Int = 0,
    val errorMessage: String? = null,
)

class DualNetworkConnector(
    context: Context,
    private val deviceName: String = Build.MODEL ?: "AutoDrive Phone",
    private val appVersion: String = "0.1.0",
    private val carBluetoothConnectedProvider: () -> Boolean = { false },
) {
    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private val sendMutex = Mutex()
    private val lastHeartbeatSentAtMs = AtomicLong(0L)

    @Volatile
    private var localWifiNetwork: Network? = null

    @Volatile
    private var cellularNetwork: Network? = null

    @Volatile
    private var activeSession: DefaultClientWebSocketSession? = null

    @Volatile
    private var hostIpOverride: String = ""

    @Volatile
    private var autoReconnectEnabled: Boolean = false

    @Volatile
    private var desiredSsid: String = ""

    @Volatile
    private var desiredPassphrase: String = ""

    @Volatile
    private var desiredUseExistingWifi: Boolean = false

    private val wifiManager =
        appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    @Suppress("DEPRECATION")
    private val wifiLock: WifiManager.WifiLock? = runCatching {
        wifiManager?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "AutoDrive:PhoneWifiLock")?.apply {
            setReferenceCounted(false)
        }
    }.getOrNull()

    private fun acquireWifiLock() {
        runCatching {
            if (wifiLock?.isHeld == false) {
                wifiLock.acquire()
            }
        }
    }

    private fun releaseWifiLock() {
        runCatching {
            if (wifiLock?.isHeld == true) {
                wifiLock.release()
            }
        }
    }

    private var wifiCallback: ConnectivityManager.NetworkCallback? = null
    private var cellularCallback: ConnectivityManager.NetworkCallback? = null
    private var wsLoopJob: Job? = null
    private var wifiConnectTimeoutJob: Job? = null
    private var reconnectSupervisorJob: Job? = null

    private val _state = MutableStateFlow(PhoneConnectionState())
    val state: StateFlow<PhoneConnectionState> = _state.asStateFlow()

    private val _incomingMessages = MutableSharedFlow<AutoMessage>(extraBufferCapacity = 64)
    val incomingMessages: SharedFlow<AutoMessage> = _incomingMessages.asSharedFlow()

    fun getLocalWifiNetwork(): Network? = localWifiNetwork

    fun getCellularNetwork(): Network? = cellularNetwork

    fun getLocalWifiIp(): String? = resolveLocalWifiIp(localWifiNetwork)

    fun connect(
        ssid: String,
        passphrase: String,
        hostOverride: String = "",
        useExistingWifi: Boolean = false,
    ) {
        disconnect()
        hostIpOverride = hostOverride.trim()
        val cleanSsid = ssid.trim()
        val cleanPass = passphrase.trim()
        desiredSsid = cleanSsid
        desiredPassphrase = cleanPass
        desiredUseExistingWifi = useExistingWifi

        if (!useExistingWifi && cleanSsid.isBlank()) {
            _state.update {
                it.copy(
                    wifiStatus = WifiLinkStatus.UNAVAILABLE,
                    errorMessage = "Inserisci l'SSID del tablet oppure abilita 'Usa Wi-Fi già connesso'.",
                )
            }
            return
        }

        autoReconnectEnabled = true
        _state.update {
            it.copy(
                serviceRunning = true,
                wifiStatus = WifiLinkStatus.CONNECTING,
                wsStatus = WsClientStatus.DISCONNECTED,
                reconnectAttempt = 0,
                errorMessage = null,
            )
        }

        registerCellularMonitor()
        attemptWifiAttachOrRequest()
        startReconnectSupervisor()
    }

    private fun startReconnectSupervisor() {
        reconnectSupervisorJob?.cancel()
        reconnectSupervisorJob = scope.launch {
            while (isActive && autoReconnectEnabled) {
                delay(AUTO_RECONNECT_INTERVAL_MS)
                if (!autoReconnectEnabled) break

                val currentWifi = localWifiNetwork
                val currentStatus = _state.value.wifiStatus
                if (currentWifi == null && currentStatus != WifiLinkStatus.CONNECTING) {
                    _state.update {
                        it.copy(
                            wifiStatus = WifiLinkStatus.CONNECTING,
                            wsStatus = WsClientStatus.RECONNECTING,
                            reconnectAttempt = it.reconnectAttempt + 1,
                        )
                    }
                    attemptWifiAttachOrRequest()
                } else if (currentWifi != null && (wsLoopJob == null || wsLoopJob?.isActive != true)) {
                    val gateway = resolveGatewayIp(connectivityManager.getLinkProperties(currentWifi))
                    startWebSocketLoop(currentWifi, gateway)
                }
            }
        }
    }

    private fun attemptWifiAttachOrRequest() {
        val cleanSsid = desiredSsid
        val cleanPass = desiredPassphrase
        val useExistingWifi = desiredUseExistingWifi

        // 1. Check if the phone is already connected to a matching Wi-Fi network (or user opted to reuse active Wi-Fi).
        val existingWifi = findExistingWifiNetwork(targetSsid = cleanSsid, acceptAnyWifi = useExistingWifi)
        if (existingWifi != null) {
            attachToWifiNetwork(existingWifi)
            return
        }

        if (useExistingWifi && cleanSsid.isBlank()) {
            _state.update {
                it.copy(
                    wifiStatus = WifiLinkStatus.UNAVAILABLE,
                    errorMessage = "In attesa di una rete Wi-Fi attiva… nuovo tentativo automatico tra pochi secondi.",
                )
            }
            return
        }

        // 2. Otherwise request the tablet's local Wi-Fi via WifiNetworkSpecifier with explicit 15s timeout.
        requestLocalWifiNetwork(ssid = cleanSsid, passphrase = cleanPass)
    }

    fun disconnect() {
        autoReconnectEnabled = false
        reconnectSupervisorJob?.cancel()
        reconnectSupervisorJob = null
        wifiConnectTimeoutJob?.cancel()
        wifiConnectTimeoutJob = null
        wsLoopJob?.cancel()
        wsLoopJob = null

        val sessionToClose = activeSession
        activeSession = null
        if (sessionToClose != null) {
            scope.launch {
                runCatching {
                    sessionToClose.close(CloseReason(CloseReason.Codes.NORMAL, "Client disconnected"))
                }
            }
        }

        localWifiNetwork = null
        releaseWifiLock()

        wifiCallback?.let { cb ->
            runCatching { connectivityManager.unregisterNetworkCallback(cb) }
        }
        wifiCallback = null

        cellularCallback?.let { cb ->
            runCatching { connectivityManager.unregisterNetworkCallback(cb) }
        }
        cellularCallback = null
        cellularNetwork = null

        _state.value = PhoneConnectionState(serviceRunning = false)
    }

    suspend fun disconnectCleanly() {
        autoReconnectEnabled = false
        reconnectSupervisorJob?.cancel()
        reconnectSupervisorJob = null
        wifiConnectTimeoutJob?.cancel()
        wifiConnectTimeoutJob = null
        wsLoopJob?.cancel()
        wsLoopJob = null

        val sessionToClose = activeSession
        activeSession = null
        if (sessionToClose != null) {
            runCatching {
                sessionToClose.close(CloseReason(CloseReason.Codes.NORMAL, "Clean disconnect"))
            }
        }

        localWifiNetwork = null
        releaseWifiLock()

        wifiCallback?.let { cb ->
            runCatching { connectivityManager.unregisterNetworkCallback(cb) }
        }
        wifiCallback = null

        cellularCallback?.let { cb ->
            runCatching { connectivityManager.unregisterNetworkCallback(cb) }
        }
        cellularCallback = null
        cellularNetwork = null

        _state.value = PhoneConnectionState(serviceRunning = false)
    }

    suspend fun send(message: AutoMessage): Boolean {
        val session = activeSession ?: return false
        return sendToSession(session, message)
    }

    private suspend fun sendToSession(
        session: DefaultClientWebSocketSession,
        message: AutoMessage,
    ): Boolean {
        return sendMutex.withLock {
            runCatching {
                session.send(Frame.Text(ProtocolJson.encode(message)))
                true
            }.getOrDefault(false)
        }
    }

    private fun registerCellularMonitor() {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                cellularNetwork = network
                _state.update { it.copy(cellularActive = true) }
            }

            override fun onLost(network: Network) {
                if (cellularNetwork == network) {
                    cellularNetwork = null
                    _state.update { it.copy(cellularActive = false) }
                }
            }
        }
        cellularCallback = callback
        runCatching { connectivityManager.registerNetworkCallback(request, callback) }
    }

    @Suppress("DEPRECATION")
    private fun findExistingWifiNetwork(
        targetSsid: String,
        acceptAnyWifi: Boolean,
    ): Network? {
        val wifiNetworks = connectivityManager.allNetworks.filter { network ->
            val caps = connectivityManager.getNetworkCapabilities(network)
            caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }
        if (wifiNetworks.isEmpty()) return null
        if (acceptAnyWifi) return wifiNetworks.first()

        if (targetSsid.isBlank()) return null

        for (network in wifiNetworks) {
            val caps = connectivityManager.getNetworkCapabilities(network)
            val infoFromCaps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                caps?.transportInfo as? WifiInfo
            } else {
                null
            }
            val currentSsid = (infoFromCaps?.ssid ?: runCatching { wifiManager?.connectionInfo?.ssid }.getOrNull())
                ?.removeSurrounding("\"")
                ?.trim()
                .orEmpty()

            if (currentSsid.isNotBlank() &&
                currentSsid != "<unknown ssid>" &&
                currentSsid.equals(targetSsid, ignoreCase = false)
            ) {
                return network
            }
        }
        return null
    }

    private fun attachToWifiNetwork(network: Network) {
        // CRITICAL: NEVER call connectivityManager.bindProcessToNetwork(network).
        // Only our OkHttp WebSocket client binds to network.socketFactory,
        // keeping cellular 4G/5G active for the phone and outbound traffic.
        wifiConnectTimeoutJob?.cancel()
        wifiConnectTimeoutJob = null
        localWifiNetwork = network
        acquireWifiLock()
        val linkProperties = connectivityManager.getLinkProperties(network)
        val gatewayIp = resolveGatewayIp(linkProperties)

        _state.update {
            it.copy(
                wifiStatus = WifiLinkStatus.CONNECTED,
                wifiGatewayIp = gatewayIp,
                errorMessage = null,
            )
        }
        startWebSocketLoop(network, gatewayIp)
    }

    private fun requestLocalWifiNetwork(ssid: String, passphrase: String) {
        wifiCallback?.let { prev ->
            runCatching { connectivityManager.unregisterNetworkCallback(prev) }
        }
        wifiCallback = null

        val requestBuilder = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val specifierBuilder = WifiNetworkSpecifier.Builder().setSsid(ssid)
            if (passphrase.isNotBlank()) {
                specifierBuilder.setWpa2Passphrase(passphrase)
            }
            requestBuilder.setNetworkSpecifier(specifierBuilder.build())
        }

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                attachToWifiNetwork(network)
            }

            override fun onLinkPropertiesChanged(
                network: Network,
                linkProperties: LinkProperties,
            ) {
                if (localWifiNetwork != network) return
                val updatedGateway = resolveGatewayIp(linkProperties)
                if (updatedGateway != _state.value.wifiGatewayIp) {
                    _state.update { it.copy(wifiGatewayIp = updatedGateway) }
                    startWebSocketLoop(network, updatedGateway)
                }
            }

            override fun onUnavailable() {
                wifiConnectTimeoutJob?.cancel()
                wifiConnectTimeoutJob = null
                localWifiNetwork = null
                wsLoopJob?.cancel()
                _state.update {
                    it.copy(
                        wifiStatus = WifiLinkStatus.UNAVAILABLE,
                        wsStatus = WsClientStatus.DISCONNECTED,
                        errorMessage = "Rete '$ssid' non trovata nelle vicinanze o connessione rifiutata.",
                    )
                }
            }

            override fun onLost(network: Network) {
                if (localWifiNetwork == network) {
                    localWifiNetwork = null
                    releaseWifiLock()
                    wsLoopJob?.cancel()
                    activeSession = null
                    _state.update {
                        it.copy(
                            wifiStatus = WifiLinkStatus.DISCONNECTED,
                            wsStatus = WsClientStatus.DISCONNECTED,
                            peerName = null,
                            peerAppVersion = null,
                            lastPingRttMs = null,
                            errorMessage = "Connessione Wi-Fi locale al tablet interrotta.",
                        )
                    }
                }
            }
        }

        wifiCallback = callback
        wifiConnectTimeoutJob?.cancel()
        wifiConnectTimeoutJob = scope.launch {
            delay(WIFI_CONNECT_TIMEOUT_MS)
            if (localWifiNetwork == null && _state.value.wifiStatus == WifiLinkStatus.CONNECTING) {
                wifiCallback?.let { cb ->
                    runCatching { connectivityManager.unregisterNetworkCallback(cb) }
                }
                wifiCallback = null
                _state.update {
                    it.copy(
                        wifiStatus = WifiLinkStatus.UNAVAILABLE,
                        wsStatus = WsClientStatus.DISCONNECTED,
                        errorMessage = "Rete '$ssid' non trovata nelle vicinanze (timeout 12s). Verifica l'hotspot sul tablet o abilita 'Usa Wi-Fi già connesso'.",
                    )
                }
            }
        }

        try {
            connectivityManager.requestNetwork(
                requestBuilder.build(),
                callback,
                WIFI_CONNECT_TIMEOUT_MS.toInt(),
            )
        } catch (t: Throwable) {
            wifiConnectTimeoutJob?.cancel()
            _state.update {
                it.copy(
                    wifiStatus = WifiLinkStatus.UNAVAILABLE,
                    errorMessage = "Richiesta Wi-Fi fallita: ${t.message}",
                )
            }
        }
    }

    private fun resolveGatewayIp(linkProperties: LinkProperties?): String {
        return buildCandidateHosts(linkProperties).firstOrNull() ?: DEFAULT_GATEWAY_IP
    }

    private fun buildCandidateHosts(linkProperties: LinkProperties?): List<String> {
        val candidates = LinkedHashSet<String>()
        if (hostIpOverride.isNotBlank()) {
            candidates.add(hostIpOverride)
        }
        if (linkProperties != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val dhcpServer = linkProperties.dhcpServerAddress?.hostAddress
                if (!dhcpServer.isNullOrBlank()) candidates.add(dhcpServer)
            }
            linkProperties.routes
                .mapNotNull { it.gateway }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
                .filter { it.isNotBlank() && it != "0.0.0.0" && !it.startsWith("127.") }
                .forEach { candidates.add(it) }
        }
        candidates.add(DEFAULT_GATEWAY_IP)
        return candidates.toList()
    }

    private fun startWebSocketLoop(wifiNetwork: Network, primaryHostIp: String) {
        wsLoopJob?.cancel()
        wsLoopJob = scope.launch {
            var attempt = 0
            while (isActive && localWifiNetwork == wifiNetwork) {
                attempt++
                _state.update {
                    it.copy(
                        wsStatus = if (attempt == 1) {
                            WsClientStatus.CONNECTING
                        } else {
                            WsClientStatus.RECONNECTING
                        },
                        reconnectAttempt = attempt,
                    )
                }

                val linkProps = connectivityManager.getLinkProperties(wifiNetwork)
                val hostsToTry = buildList {
                    if (primaryHostIp.isNotBlank()) add(primaryHostIp)
                    addAll(buildCandidateHosts(linkProps))
                }.distinct()

                var connectedOnce = false
                var lastErrorMsg: String? = null

                for (candidateHost in hostsToTry) {
                    if (!isActive || localWifiNetwork != wifiNetwork) break
                    _state.update { it.copy(wifiGatewayIp = candidateHost) }

                    val client = buildWifiBoundClient(wifiNetwork)
                    try {
                        client.webSocket(
                            host = candidateHost,
                            port = NetworkConfig.WS_PORT,
                            path = WS_PATH,
                        ) {
                            connectedOnce = true
                            attempt = 0
                            activeSession = this
                            runWebSocketSession(this)
                        }
                    } catch (t: Throwable) {
                        lastErrorMsg = t.message ?: "Connessione WebSocket fallita su $candidateHost"
                    } finally {
                        activeSession = null
                        client.close()
                    }

                    if (connectedOnce) break
                }

                if (!connectedOnce) {
                    _state.update {
                        it.copy(
                            wsStatus = WsClientStatus.RECONNECTING,
                            peerName = null,
                            peerAppVersion = null,
                            lastPingRttMs = null,
                            errorMessage = lastErrorMsg ?: "WebSocket non raggiungibile",
                        )
                    }
                }

                if (!isActive || localWifiNetwork != wifiNetwork) break

                val backoffMs = computeBackoffMs(attempt)
                delay(backoffMs)
            }
        }
    }

    private suspend fun runWebSocketSession(session: DefaultClientWebSocketSession) {
        val lastActivityMs = AtomicLong(System.currentTimeMillis())

        _state.update {
            it.copy(
                wsStatus = WsClientStatus.CONNECTED,
                reconnectAttempt = 0,
                errorMessage = null,
            )
        }

        sendToSession(
            session,
            AutoMessage.Handshake(
                deviceName = deviceName,
                appVersion = appVersion,
                role = DeviceRole.PHONE,
                localIp = resolveLocalWifiIp(localWifiNetwork),
            ),
        )

        // Immediately sync real car Bluetooth status right after Handshake.
        val initialNow = System.currentTimeMillis()
        lastHeartbeatSentAtMs.set(initialNow)
        sendToSession(
            session,
            AutoMessage.Heartbeat(
                timestamp = initialNow,
                carBluetoothConnected = runCatching { carBluetoothConnectedProvider() }.getOrDefault(false),
            ),
        )

        val heartbeatJob = scope.launch {
            while (isActive) {
                delay(NetworkConfig.HEARTBEAT_INTERVAL_MS)
                val now = System.currentTimeMillis()
                if (now - lastActivityMs.get() > NetworkConfig.HEARTBEAT_TIMEOUT_MS) {
                    _state.update {
                        it.copy(errorMessage = "Headunit heartbeat timeout (${NetworkConfig.HEARTBEAT_TIMEOUT_MS}ms)")
                    }
                    runCatching {
                        session.close(CloseReason(CloseReason.Codes.GOING_AWAY, "Heartbeat timeout"))
                    }
                    cancel()
                    break
                }

                lastHeartbeatSentAtMs.set(now)
                val carBtConnected = runCatching { carBluetoothConnectedProvider() }.getOrDefault(false)
                val sent = sendToSession(
                    session,
                    AutoMessage.Heartbeat(
                        timestamp = now,
                        carBluetoothConnected = carBtConnected,
                    ),
                )
                if (!sent) {
                    cancel()
                    break
                }
            }
        }

        try {
            for (frame in session.incoming) {
                if (frame !is Frame.Text) continue
                val now = System.currentTimeMillis()
                lastActivityMs.set(now)

                val message = ProtocolJson.decodeOrNull(frame.readText()) ?: continue
                when (message) {
                    is AutoMessage.Handshake -> {
                        _state.update {
                            it.copy(
                                wsStatus = WsClientStatus.CONNECTED,
                                peerName = message.deviceName,
                                peerAppVersion = message.appVersion,
                                errorMessage = null,
                            )
                        }
                    }

                    is AutoMessage.Heartbeat -> {
                        val sentAt = lastHeartbeatSentAtMs.get()
                        val rtt = if (sentAt > 0L && now >= sentAt) {
                            (now - sentAt).coerceAtMost(NetworkConfig.HEARTBEAT_TIMEOUT_MS)
                        } else {
                            null
                        }
                        _state.update {
                            it.copy(
                                wsStatus = WsClientStatus.CONNECTED,
                                lastHeartbeatReceivedMs = now,
                                lastPingRttMs = rtt,
                            )
                        }
                    }

                    else -> Unit
                }
                _incomingMessages.tryEmit(message)
            }
        } finally {
            heartbeatJob.cancel()
        }
    }

    private fun buildWifiBoundClient(wifiNetwork: Network): HttpClient {
        return HttpClient(OkHttp) {
            install(WebSockets) {
                pingIntervalMillis = NetworkConfig.HEARTBEAT_INTERVAL_MS
            }
            engine {
                config {
                    socketFactory(TcpNoDelaySocketFactory(wifiNetwork.socketFactory))
                    dns(
                        object : Dns {
                            override fun lookup(hostname: String): List<InetAddress> =
                                wifiNetwork.getAllByName(hostname).toList()
                        },
                    )
                    connectTimeout(5, TimeUnit.SECONDS)
                    readTimeout(0, TimeUnit.MILLISECONDS)
                    retryOnConnectionFailure(false)
                }
            }
        }
    }

    private fun resolveLocalWifiIp(wifiNetwork: Network?): String? {
        if (wifiNetwork == null) return null
        return runCatching {
            val linkProps = connectivityManager.getLinkProperties(wifiNetwork) ?: return null
            linkProps.linkAddresses
                .map { it.address }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
                .firstOrNull { !it.startsWith("127.") && it != "0.0.0.0" }
        }.getOrNull()
    }

    private fun computeBackoffMs(attempt: Int): Long {
        val shift = (attempt - 1).coerceIn(0, 5)
        return min(INITIAL_BACKOFF_MS * (1L shl shift), MAX_BACKOFF_MS)
    }

    private class TcpNoDelaySocketFactory(
        private val delegate: SocketFactory,
    ) : SocketFactory() {
        private fun Socket.configure(): Socket = apply {
            runCatching { tcpNoDelay = true }
        }

        override fun createSocket(): Socket = delegate.createSocket().configure()

        override fun createSocket(host: String?, port: Int): Socket =
            delegate.createSocket(host, port).configure()

        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            delegate.createSocket(host, port, localHost, localPort).configure()

        override fun createSocket(host: InetAddress?, port: Int): Socket =
            delegate.createSocket(host, port).configure()

        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            delegate.createSocket(address, port, localAddress, localPort).configure()
    }

    companion object {
        const val DEFAULT_GATEWAY_IP: String = "192.168.49.1"
        const val WS_PATH: String = "/ws"
        private const val WIFI_CONNECT_TIMEOUT_MS: Long = 12_000L
        private const val AUTO_RECONNECT_INTERVAL_MS: Long = 3_000L
        private const val INITIAL_BACKOFF_MS: Long = 3_000L
        private const val MAX_BACKOFF_MS: Long = 3_000L
    }
}
