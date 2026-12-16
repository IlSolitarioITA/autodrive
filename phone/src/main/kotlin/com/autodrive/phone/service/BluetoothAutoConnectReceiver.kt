package com.autodrive.phone.service

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.autodrive.phone.PhoneRuntime
import com.autodrive.phone.network.BluetoothSppCredentialClient
import com.autodrive.phone.network.WsClientStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Automatically starts [CompanionForegroundService] and reconnects the WebSocket
 * when the phone connects to the car's Bluetooth (ACL or A2DP).
 * Attempts to read fresh Wi-Fi credentials over Bluetooth SPP from the paired headunit first,
 * falling back to previously saved QR credentials.
 */
class BluetoothAutoConnectReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val shouldTrigger = when (action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> true
            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                val state = intent.getIntExtra(
                    BluetoothProfile.EXTRA_STATE,
                    BluetoothProfile.STATE_DISCONNECTED,
                )
                state == BluetoothProfile.STATE_CONNECTED
            }

            else -> false
        }
        if (!shouldTrigger) return

        val connectedDevice: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val runtime = PhoneRuntime.getInstance(appContext)
                val currentState = runtime.connector.state.value
                if (currentState.serviceRunning && currentState.wsStatus == WsClientStatus.CONNECTED) {
                    return@launch
                }

                // 1. Try fetching fresh credentials from the tablet via Bluetooth SPP RFCOMM.
                val sppCreds = BluetoothSppCredentialClient.fetchCredentials(
                    context = appContext,
                    preferredDevice = connectedDevice,
                )
                if (sppCreds != null) {
                    runtime.preferences.saveWifiConfig(
                        ssid = sppCreds.ssid,
                        passphrase = sppCreds.pass,
                        hostIpOverride = sppCreds.ip,
                        useExistingWifi = false,
                    )
                    runCatching {
                        CompanionForegroundService.start(
                            context = appContext,
                            ssid = sppCreds.ssid,
                            passphrase = sppCreds.pass,
                            hostOverride = sppCreds.ip,
                            useExistingWifi = false,
                        )
                    }
                    return@launch
                }

                // 2. Fallback to saved QR credentials.
                val saved = runtime.preferences.settings.first()
                if (saved.wifiSsid.isBlank() && !saved.useExistingWifi) {
                    return@launch
                }

                runCatching {
                    CompanionForegroundService.start(
                        context = appContext,
                        ssid = saved.wifiSsid,
                        passphrase = saved.wifiPassphrase,
                        hostOverride = saved.hostIpOverride,
                        useExistingWifi = saved.useExistingWifi,
                    )
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
