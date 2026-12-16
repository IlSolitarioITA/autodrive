package com.autodrive.phone.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.autodrive.protocol.NetworkConfig
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class ProxyServerState(
    val running: Boolean = false,
    val bindAddress: String = "0.0.0.0",
    val port: Int = NetworkConfig.PROXY_PORT,
    val activeConnections: Int = 0,
    val totalConnections: Long = 0L,
    val lastError: String? = null,
)

class LocalInternetProxyServer(
    context: Context,
    private val localWifiNetworkProvider: () -> Network?,
    private val cellularNetworkProvider: () -> Network?,
    private val port: Int = NetworkConfig.PROXY_PORT,
) {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private val connectionSemaphore = Semaphore(MAX_CONCURRENT_CONNECTIONS)
    private val openSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val activeCount = AtomicInteger(0)
    private val totalCount = AtomicLong(0L)

    @Volatile
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    private val _state = MutableStateFlow(ProxyServerState(port = port))
    val state: StateFlow<ProxyServerState> = _state.asStateFlow()

    fun start() {
        if (acceptJob?.isActive == true) return

        val localWifiAddr = resolveLocalWifiBindAddress()
        val displayHost = localWifiAddr?.hostAddress ?: "0.0.0.0"

        acceptJob = scope.launch {
            var server: ServerSocket? = null
            try {
                server = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), port), 64)
                }
                serverSocket = server

                _state.value = ProxyServerState(
                    running = true,
                    bindAddress = displayHost,
                    port = port,
                    activeConnections = 0,
                    totalConnections = totalCount.get(),
                )

                while (isActive && !server.isClosed) {
                    val clientSocket = try {
                        server.accept()
                    } catch (_: SocketException) {
                        break
                    }
                    launch {
                        handleClientWithPermit(clientSocket)
                    }
                }
            } catch (t: Throwable) {
                if (isActive) {
                    _state.update {
                        it.copy(
                            running = false,
                            lastError = "Proxy server error: ${t.message}",
                        )
                    }
                }
            } finally {
                runCatching { server?.close() }
                if (serverSocket === server) {
                    serverSocket = null
                }
                _state.update { it.copy(running = false, activeConnections = activeCount.get()) }
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null

        runCatching { serverSocket?.close() }
        serverSocket = null

        val socketsSnapshot = openSockets.toList()
        openSockets.clear()
        for (socket in socketsSnapshot) {
            runCatching { socket.close() }
        }
        activeCount.set(0)

        _state.update {
            it.copy(
                running = false,
                activeConnections = 0,
            )
        }
    }

    private suspend fun handleClientWithPermit(clientSocket: Socket) {
        connectionSemaphore.withPermit {
            openSockets.add(clientSocket)
            val currentActive = activeCount.incrementAndGet()
            val total = totalCount.incrementAndGet()
            _state.update { it.copy(activeConnections = currentActive, totalConnections = total) }

            try {
                clientSocket.soTimeout = CLIENT_READ_TIMEOUT_MS
                clientSocket.tcpNoDelay = true
                handleClient(clientSocket)
            } catch (_: Throwable) {
                // Individual client disconnect/reset is expected on mobile networks.
            } finally {
                openSockets.remove(clientSocket)
                runCatching { clientSocket.close() }
                val remaining = activeCount.decrementAndGet().coerceAtLeast(0)
                _state.update { it.copy(activeConnections = remaining) }
            }
        }
    }

    private suspend fun handleClient(clientSocket: Socket) {
        val clientIn = BufferedInputStream(clientSocket.getInputStream(), BUFFER_SIZE)
        val clientOut = BufferedOutputStream(clientSocket.getOutputStream(), BUFFER_SIZE)

        val requestLine = readHttpLine(clientIn) ?: return
        if (requestLine.isBlank()) return

        val parts = requestLine.split(' ')
        if (parts.size < 3) {
            writeHttpError(clientOut, 400, "Bad Request")
            return
        }

        val method = parts[0].uppercase()
        val target = parts[1]
        val httpVersion = parts[2]

        val headers = mutableListOf<Pair<String, String>>()
        while (true) {
            val line = readHttpLine(clientIn) ?: break
            if (line.isEmpty()) break
            val colonIdx = line.indexOf(':')
            if (colonIdx > 0) {
                val name = line.substring(0, colonIdx).trim()
                val value = line.substring(colonIdx + 1).trim()
                headers.add(name to value)
            }
        }

        if (method == "CONNECT") {
            handleConnectTunnel(target, clientSocket, clientIn, clientOut)
        } else {
            handleHttpForward(method, target, httpVersion, headers, clientIn, clientOut)
        }
    }

    private suspend fun handleConnectTunnel(
        authority: String,
        clientSocket: Socket,
        clientIn: InputStream,
        clientOut: OutputStream,
    ) {
        val (host, port) = parseHostPort(authority, defaultPort = 443) ?: run {
            writeHttpError(clientOut, 400, "Invalid CONNECT target")
            return
        }

        val upstream = openCellularSocket(host, port)
        if (upstream == null) {
            writeHttpError(clientOut, 502, "Cellular Gateway Unavailable")
            return
        }

        openSockets.add(upstream)
        try {
            clientSocket.soTimeout = TUNNEL_IDLE_TIMEOUT_MS
            upstream.soTimeout = TUNNEL_IDLE_TIMEOUT_MS
            upstream.tcpNoDelay = true

            clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.US_ASCII))
            clientOut.flush()

            val upstreamIn = upstream.getInputStream()
            val upstreamOut = upstream.getOutputStream()

            coroutineScope {
                val c2u = launch(Dispatchers.IO) {
                    pumpStream(clientIn, upstreamOut)
                    runCatching { upstream.shutdownOutput() }
                }
                val u2c = launch(Dispatchers.IO) {
                    pumpStream(upstreamIn, clientOut)
                    runCatching { clientSocket.shutdownOutput() }
                }
                c2u.join()
                u2c.join()
            }
        } finally {
            openSockets.remove(upstream)
            runCatching { upstream.close() }
        }
    }

    private suspend fun handleHttpForward(
        method: String,
        target: String,
        httpVersion: String,
        headers: List<Pair<String, String>>,
        clientIn: InputStream,
        clientOut: OutputStream,
    ) {
        val uri = runCatching { URI(target) }.getOrNull()
        val hostHeader = headers.firstOrNull { it.first.equals("Host", ignoreCase = true) }?.second
        val (host, port) = when {
            uri != null && !uri.host.isNullOrBlank() -> {
                uri.host to (if (uri.port > 0) uri.port else 80)
            }

            !hostHeader.isNullOrBlank() -> {
                parseHostPort(hostHeader, defaultPort = 80) ?: run {
                    writeHttpError(clientOut, 400, "Invalid Host header")
                    return
                }
            }

            else -> {
                writeHttpError(clientOut, 400, "Missing Host")
                return
            }
        }

        val pathAndQuery = buildString {
            val rawPath = uri?.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
            append(rawPath)
            val rawQuery = uri?.rawQuery
            if (!rawQuery.isNullOrEmpty()) {
                append('?').append(rawQuery)
            }
        }

        val upstream = openCellularSocket(host, port)
        if (upstream == null) {
            writeHttpError(clientOut, 502, "Cellular Gateway Unavailable")
            return
        }

        openSockets.add(upstream)
        try {
            upstream.soTimeout = CLIENT_READ_TIMEOUT_MS
            upstream.tcpNoDelay = true

            val upstreamOut = BufferedOutputStream(upstream.getOutputStream(), BUFFER_SIZE)
            val upstreamIn = BufferedInputStream(upstream.getInputStream(), BUFFER_SIZE)

            val requestBuilder = StringBuilder()
            requestBuilder.append("$method $pathAndQuery $httpVersion\r\n")
            var hasHost = false
            var contentLength = 0L

            for ((name, value) in headers) {
                if (name.equals("Proxy-Connection", ignoreCase = true) ||
                    name.equals("Connection", ignoreCase = true)
                ) {
                    continue
                }
                if (name.equals("Host", ignoreCase = true)) hasHost = true
                if (name.equals("Content-Length", ignoreCase = true)) {
                    contentLength = value.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                }
                requestBuilder.append("$name: $value\r\n")
            }
            if (!hasHost) {
                val hostVal = if (port == 80) host else "$host:$port"
                requestBuilder.append("Host: $hostVal\r\n")
            }
            requestBuilder.append("Connection: close\r\n\r\n")

            upstreamOut.write(requestBuilder.toString().toByteArray(Charsets.US_ASCII))
            if (contentLength > 0L) {
                copyFixedBytes(clientIn, upstreamOut, contentLength)
            }
            upstreamOut.flush()

            pumpStream(upstreamIn, clientOut)
            clientOut.flush()
        } finally {
            openSockets.remove(upstream)
            runCatching { upstream.close() }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveCellularNetwork(): Network? {
        cellularNetworkProvider()?.let { return it }
        return runCatching {
            connectivityManager.allNetworks.firstOrNull { network ->
                val caps = connectivityManager.getNetworkCapabilities(network)
                caps != null &&
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        }.getOrNull()
    }

    private fun openCellularSocket(host: String, port: Int): Socket? {
        val cellular = resolveCellularNetwork() ?: return null
        return try {
            val addresses = runCatching { cellular.getAllByName(host) }.getOrNull()
            val targetAddress = addresses?.firstOrNull { it is Inet4Address } ?: addresses?.firstOrNull()
            if (targetAddress != null) {
                val socket = cellular.socketFactory.createSocket()
                socket.connect(InetSocketAddress(targetAddress, port), UPSTREAM_CONNECT_TIMEOUT_MS)
                socket
            } else {
                cellular.socketFactory.createSocket(host, port)
            }
        } catch (err: Throwable) {
            _state.update { it.copy(lastError = "Upstream $host:$port failed: ${err.message}") }
            null
        }
    }

    private fun resolveLocalWifiBindAddress(): InetAddress? {
        val wifiNetwork = localWifiNetworkProvider() ?: return null
        val linkProps = connectivityManager.getLinkProperties(wifiNetwork) ?: return null
        return linkProps.linkAddresses
            .map { it.address }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress }
    }

    private fun pumpStream(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(BUFFER_SIZE)
        try {
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                output.write(buffer, 0, read)
                output.flush()
            }
        } catch (_: Throwable) {
            // Stream closed on peer disconnect or timeout.
        }
    }

    private fun copyFixedBytes(input: InputStream, output: OutputStream, length: Long) {
        val buffer = ByteArray(BUFFER_SIZE)
        var remaining = length
        while (remaining > 0L) {
            val toRead = minOf(remaining, buffer.size.toLong()).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read == -1) throw EOFException("Unexpected EOF while reading HTTP body")
            output.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun readHttpLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream(128)
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString(Charsets.US_ASCII.name())
            }
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.US_ASCII)
            }
            if (baos.size() >= MAX_HEADER_LINE_BYTES) {
                return null
            }
            baos.write(b)
            prev = b
        }
    }

    private fun parseHostPort(authority: String, defaultPort: Int): Pair<String, Int>? {
        val trimmed = authority.trim()
        if (trimmed.isEmpty()) return null
        val lastColon = trimmed.lastIndexOf(':')
        return if (lastColon > 0 && trimmed.indexOf(']') < lastColon) {
            val host = trimmed.substring(0, lastColon).trim().removeSurrounding("[", "]")
            val port = trimmed.substring(lastColon + 1).toIntOrNull() ?: return null
            if (host.isBlank() || port !in 1..65535) null else host to port
        } else {
            trimmed.removeSurrounding("[", "]") to defaultPort
        }
    }

    private fun writeHttpError(output: OutputStream, code: Int, message: String) {
        runCatching {
            val response = "HTTP/1.1 $code $message\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            output.write(response.toByteArray(Charsets.US_ASCII))
            output.flush()
        }
    }

    companion object {
        private const val MAX_CONCURRENT_CONNECTIONS: Int = 64
        private const val BUFFER_SIZE: Int = 16 * 1024
        private const val MAX_HEADER_LINE_BYTES: Int = 8 * 1024
        private const val UPSTREAM_CONNECT_TIMEOUT_MS: Int = 10_000
        private const val CLIENT_READ_TIMEOUT_MS: Int = 30_000
        private const val TUNNEL_IDLE_TIMEOUT_MS: Int = 120_000
    }
}
