package com.autodrive.headunit.network

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.autodrive.protocol.NetworkConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/**
 * Lightweight Bluetooth RFCOMM (SPP) credential server running inside [HeadunitCoreService].
 * When the paired phone connects via Bluetooth, it immediately sends a single JSON line with
 * the current Wi-Fi Direct / Hotspot credentials and WebSocket endpoint so the phone can
 * reconnect 100% automatically without scanning a QR code.
 */
class BluetoothSppCredentialServer(
    context: Context,
    private val wifiStateProvider: () -> WifiHostState,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var serverSocket: BluetoothServerSocket? = null
    private var acceptJob: Job? = null

    fun start() {
        if (acceptJob?.isActive == true) return
        acceptJob = scope.launch {
            while (isActive) {
                if (!hasBluetoothPermission()) {
                    delay(RETRY_DELAY_MS)
                    continue
                }

                val adapter = runCatching {
                    val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                    manager?.adapter
                }.getOrNull()

                if (adapter == null || !adapter.isEnabled) {
                    delay(RETRY_DELAY_MS)
                    continue
                }

                val socket = openServerSocket(adapter)
                if (socket == null) {
                    delay(RETRY_DELAY_MS)
                    continue
                }
                serverSocket = socket

                try {
                    while (isActive) {
                        val client = try {
                            socket.accept()
                        } catch (_: IOException) {
                            break
                        }

                        runCatching {
                            val wifi = wifiStateProvider()
                            val jsonLine = JSONObject().apply {
                                put("ssid", wifi.ssid.orEmpty())
                                put("pass", wifi.passphrase.orEmpty())
                                put("ip", wifi.hostAddress.ifBlank { WifiHostState.DEFAULT_P2P_HOST_IP })
                                put("port", NetworkConfig.WS_PORT)
                            }.toString() + "\n"

                            val out = client.outputStream
                            out.write(jsonLine.toByteArray(Charsets.UTF_8))
                            out.flush()
                            // Give the remote Bluetooth stack a brief moment to drain the buffer.
                            delay(250L)
                        }
                        runCatching { client.close() }
                    }
                } finally {
                    runCatching { socket.close() }
                    if (serverSocket === socket) {
                        serverSocket = null
                    }
                }

                if (isActive) {
                    delay(RETRY_DELAY_MS)
                }
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    @SuppressLint("MissingPermission")
    private fun openServerSocket(adapter: android.bluetooth.BluetoothAdapter): BluetoothServerSocket? {
        val uuid = UUID.fromString(NetworkConfig.BT_SPP_UUID)
        return runCatching {
            adapter.listenUsingRfcommWithServiceRecord(SERVICE_NAME, uuid)
        }.getOrNull()
    }

    private fun hasBluetoothPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    companion object {
        private const val SERVICE_NAME: String = "AutoDriveSPP"
        private const val RETRY_DELAY_MS: Long = 5_000L
    }
}
