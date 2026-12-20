package com.autodrive.phone.service

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.autodrive.phone.PhoneRuntime
import com.autodrive.phone.network.BluetoothSppCredentialClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Automatically starts [CompanionForegroundService] when the phone connects to the car's
 * Bluetooth (ACL or A2DP) and cleanly disconnects within 1-2s when the car's Bluetooth disconnects.
 * On connect, always runs disconnectCleanly() -> 400ms settle -> RFCOMM credential fetch
 * (with immediate fallback to last saved credentials) -> auto-retry every 3s.
 */
class BluetoothAutoConnectReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return

        val isConnectedEvent = when (action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> true
            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
            BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
            -> {
                val state = intent.getIntExtra(
                    BluetoothProfile.EXTRA_STATE,
                    BluetoothProfile.STATE_DISCONNECTED,
                )
                state == BluetoothProfile.STATE_CONNECTED
            }

            else -> false
        }

        val isDisconnectedEvent = when (action) {
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> true
            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
            BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
            -> {
                val state = intent.getIntExtra(
                    BluetoothProfile.EXTRA_STATE,
                    BluetoothProfile.STATE_DISCONNECTED,
                )
                state == BluetoothProfile.STATE_DISCONNECTED
            }

            else -> false
        }

        if (!isConnectedEvent && !isDisconnectedEvent) return

        val btDevice: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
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
                val carBtPrefs = runtime.carBluetoothPrefs

                // Respect the user's auto-start/stop toggle and target car Bluetooth filter.
                if (!carBtPrefs.state.value.autoTriggerEnabled) {
                    return@launch
                }
                if (!carBtPrefs.matchesTargetDevice(btDevice)) {
                    return@launch
                }

                if (isDisconnectedEvent) {
                    // Car turned off / target BT disconnected: immediately kill search loop, WS, proxy, and service.
                    runCatching { runtime.proxyServer.stop() }
                    runCatching { runtime.connector.disconnectCleanly() }
                    runCatching { CompanionForegroundService.stop(appContext) }
                    return@launch
                }

                // Car turned on / target BT connected: clean up stale sockets, settle 400ms, then connect.
                runCatching { runtime.proxyServer.stop() }
                runCatching { runtime.connector.disconnectCleanly() }
                delay(400L)

                // 1. Try fetching fresh credentials from the tablet via Bluetooth SPP RFCOMM.
                val sppCreds = BluetoothSppCredentialClient.fetchCredentials(
                    context = appContext,
                    preferredDevice = btDevice,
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

                // 2. Immediate fallback to last saved QR credentials.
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
