package com.autodrive.headunit.network

import android.os.Build
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.DeviceRole
import com.autodrive.protocol.NetworkConfig
import com.autodrive.protocol.ProtocolJson
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
import java.util.concurrent.atomic.AtomicLong

enum class ServerStatus {
    STOPPED,
    LISTENING,
    CONNECTED,
}

data class ConnectionState(
    val status: ServerStatus = ServerStatus.STOPPED,
    val port: Int = NetworkConfig.WS_PORT,
    val peerName: String? = null,
    val peerAppVersion: String? = null,
    val peerIp: String? = null,
    val peerCarBluetoothConnected: Boolean = false,
    val lastHeartbeatReceivedMs: Long? = null,
    val lastPingRttMs: Long? = null,
    val lastError: String? = null,
)

class AutoDriveServer(
    private val deviceName: String = Build.MODEL ?: "AutoDrive Headunit",
    private val appVersion: String = "0.1.0",
    private val appVersionCode: Long = 1L,
    private val port: Int = NetworkConfig.WS_PORT,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionMutex = Mutex()
    private val sendMutex = Mutex()

    private var server: EmbeddedServer<*, *>? = null
    private var activeSession: DefaultWebSocketServerSession? = null
    private val lastHeartbeatSentAtMs = AtomicLong(0L)

    private val _connectionState = MutableStateFlow(ConnectionState(port = port))
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _incomingMessages = MutableSharedFlow<AutoMessage>(extraBufferCapacity = 64)
    val incomingMessages: SharedFlow<AutoMessage> = _incomingMessages.asSharedFlow()

    fun start() {
        if (server != null) return

        try {
            val engine = embeddedServer(CIO, host = "0.0.0.0", port = port) {
                install(WebSockets) {
                    pingPeriodMillis = NetworkConfig.HEARTBEAT_INTERVAL_MS
                    timeoutMillis = NetworkConfig.HEARTBEAT_TIMEOUT_MS
                    maxFrameSize = Long.MAX_VALUE
                    masking = false
                }
                routing {
                    webSocket(WS_PATH) {
                        handleSession(this)
                    }
                }
            }
            engine.start(wait = false)
            server = engine
            _connectionState.value = ConnectionState(
                status = ServerStatus.LISTENING,
                port = port,
            )
        } catch (t: Throwable) {
            _connectionState.update {
                it.copy(
                    status = ServerStatus.STOPPED,
                    lastError = "Failed to start WebSocket server: ${t.message}",
                )
            }
        }
    }

    fun stop() {
        val currentServer = server
        server = null
        scope.launch {
            sessionMutex.withLock {
                activeSession?.let { session ->
                    runCatching {
                        session.close(CloseReason(CloseReason.Codes.GOING_AWAY, "Server stopping"))
                    }
                }
                activeSession = null
            }
            runCatching { currentServer?.stop(gracePeriodMillis = 500, timeoutMillis = 1500) }
            _connectionState.value = ConnectionState(
                status = ServerStatus.STOPPED,
                port = port,
            )
        }
    }

    suspend fun send(message: AutoMessage): Boolean {
        val session = sessionMutex.withLock { activeSession } ?: return false
        return sendToSession(session, message)
    }

    private suspend fun sendToSession(
        session: DefaultWebSocketServerSession,
        message: AutoMessage,
    ): Boolean {
        return sendMutex.withLock {
            runCatching {
                session.send(Frame.Text(ProtocolJson.encode(message)))
                true
            }.getOrDefault(false)
        }
    }

    private suspend fun handleSession(session: DefaultWebSocketServerSession) {
        // Single-session policy: replace any stale previous session cleanly.
        sessionMutex.withLock {
            val previous = activeSession
            activeSession = session
            if (previous != null && previous !== session) {
                runCatching {
                    previous.close(
                        CloseReason(CloseReason.Codes.NORMAL, "Replaced by new session"),
                    )
                }
            }
        }

        val lastActivityMs = AtomicLong(System.currentTimeMillis())
        val socketPeerIp = normalizePeerIp(
            runCatching { session.call.request.local.remoteAddress }.getOrNull(),
        )

        _connectionState.update {
            it.copy(
                status = ServerStatus.CONNECTED,
                peerIp = socketPeerIp ?: it.peerIp,
                lastError = null,
            )
        }

        sendToSession(
            session,
            AutoMessage.Handshake(
                deviceName = deviceName,
                appVersion = appVersion,
                role = DeviceRole.HEADUNIT,
                versionCode = appVersionCode,
            ),
        )

        val heartbeatJob = launchHeartbeatLoop(session, lastActivityMs)

        try {
            for (frame in session.incoming) {
                if (frame !is Frame.Text) continue
                val now = System.currentTimeMillis()
                lastActivityMs.set(now)

                val message = ProtocolJson.decodeOrNull(frame.readText()) ?: continue
                when (message) {
                    is AutoMessage.Handshake -> {
                        val handshakeIp = normalizePeerIp(message.localIp)
                        val resolvedPeerIp = socketPeerIp ?: handshakeIp
                        _connectionState.update {
                            it.copy(
                                status = ServerStatus.CONNECTED,
                                peerName = message.deviceName,
                                peerAppVersion = message.appVersion,
                                peerIp = resolvedPeerIp ?: it.peerIp,
                                lastError = null,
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
                        _connectionState.update {
                            it.copy(
                                status = ServerStatus.CONNECTED,
                                peerCarBluetoothConnected = message.carBluetoothConnected ?: it.peerCarBluetoothConnected,
                                lastHeartbeatReceivedMs = now,
                                lastPingRttMs = rtt,
                            )
                        }
                    }

                    else -> Unit
                }
                _incomingMessages.tryEmit(message)
            }
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (t: Throwable) {
            _connectionState.update { it.copy(lastError = t.message) }
        } finally {
            heartbeatJob.cancel()
            sessionMutex.withLock {
                if (activeSession === session) {
                    activeSession = null
                    val nextStatus = if (server != null) ServerStatus.LISTENING else ServerStatus.STOPPED
                    _connectionState.update {
                        it.copy(
                            status = nextStatus,
                            peerName = null,
                            peerAppVersion = null,
                            peerIp = null,
                            peerCarBluetoothConnected = false,
                            lastPingRttMs = null,
                        )
                    }
                }
            }
        }
    }

    private fun launchHeartbeatLoop(
        session: DefaultWebSocketServerSession,
        lastActivityMs: AtomicLong,
    ) = scope.launch {
        while (isActive) {
            delay(NetworkConfig.HEARTBEAT_INTERVAL_MS)
            val now = System.currentTimeMillis()
            if (now - lastActivityMs.get() > NetworkConfig.HEARTBEAT_TIMEOUT_MS) {
                _connectionState.update {
                    it.copy(lastError = "Client heartbeat timeout (${NetworkConfig.HEARTBEAT_TIMEOUT_MS}ms)")
                }
                runCatching {
                    session.close(CloseReason(CloseReason.Codes.GOING_AWAY, "Heartbeat timeout"))
                }
                cancel()
                break
            }

            lastHeartbeatSentAtMs.set(now)
            val sent = sendToSession(session, AutoMessage.Heartbeat(timestamp = now))
            if (!sent) {
                cancel()
                break
            }
        }
    }

    private fun normalizePeerIp(raw: String?): String? {
        val cleaned = raw
            ?.trim()
            ?.removePrefix("/")
            ?.removePrefix("::ffff:")
            ?.substringBefore('%')
            ?.trim()
            .orEmpty()
        if (cleaned.isBlank()) return null
        if (cleaned == "127.0.0.1" || cleaned == "0.0.0.0" || cleaned == "::1" || cleaned == "localhost") {
            return null
        }
        return cleaned
    }

    companion object {
        const val WS_PATH: String = "/ws"
    }
}
