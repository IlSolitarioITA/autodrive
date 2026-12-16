package com.autodrive.phone.network

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.autodrive.protocol.NetworkConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.UUID

data class SppWifiCredentials(
    val ssid: String,
    val pass: String,
    val ip: String,
    val port: Int,
)

/**
 * Connects over Bluetooth RFCOMM (SPP) to the paired car tablet's [BluetoothSppCredentialServer]
 * to fetch fresh Wi-Fi Direct / Hotspot credentials automatically.
 */
object BluetoothSppCredentialClient {

    private const val PER_DEVICE_TIMEOUT_MS: Long = 4_000L

    @SuppressLint("MissingPermission")
    suspend fun fetchCredentials(
        context: Context,
        preferredDevice: BluetoothDevice? = null,
    ): SppWifiCredentials? = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        if (!hasBluetoothPermission(appContext)) return@withContext null

        val adapter = runCatching {
            val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            manager?.adapter
        }.getOrNull() ?: return@withContext null

        if (!adapter.isEnabled) return@withContext null

        val candidates = LinkedHashMap<String, BluetoothDevice>()
        if (preferredDevice != null) {
            candidates[preferredDevice.address] = preferredDevice
        }
        runCatching { adapter.bondedDevices.orEmpty() }
            .getOrDefault(emptySet())
            .forEach { device ->
                candidates.putIfAbsent(device.address, device)
            }

        val sppUuid = UUID.fromString(NetworkConfig.BT_SPP_UUID)

        for (device in candidates.values) {
            val result = querySingleDevice(device, sppUuid)
            if (result != null) {
                return@withContext result
            }
        }
        null
    }

    @SuppressLint("MissingPermission")
    private suspend fun querySingleDevice(
        device: BluetoothDevice,
        sppUuid: UUID,
    ): SppWifiCredentials? {
        var socket: BluetoothSocket? = null
        return try {
            withTimeoutOrNull(PER_DEVICE_TIMEOUT_MS) {
                runCatching {
                    val rfcomm = device.createRfcommSocketToServiceRecord(sppUuid)
                    socket = rfcomm
                    rfcomm.connect()
                    val reader = BufferedReader(InputStreamReader(rfcomm.inputStream, Charsets.UTF_8))
                    val line = reader.readLine()?.trim()
                    if (line.isNullOrBlank()) return@runCatching null

                    val json = JSONObject(line)
                    val ssid = json.optString("ssid", "").trim()
                    val pass = json.optString("pass", "").trim()
                    val ip = json.optString("ip", DualNetworkConnector.DEFAULT_GATEWAY_IP).trim()
                    val port = json.optInt("port", NetworkConfig.WS_PORT)
                    if (ssid.isBlank()) return@runCatching null

                    SppWifiCredentials(
                        ssid = ssid,
                        pass = pass,
                        ip = ip.ifBlank { DualNetworkConnector.DEFAULT_GATEWAY_IP },
                        port = port,
                    )
                }.getOrNull()
            }
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun hasBluetoothPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }
}
