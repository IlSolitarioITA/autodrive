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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Automatically starts [CompanionForegroundService] when the phone connects to the car's
 * Bluetooth (ACL, A2DP, or HFP) and cleanly disconnects when the car's Bluetooth disconnects.
 * Acts as a reliable fallback alongside [CarCompanionDeviceService].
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
                    // Car turned off / target BT disconnected: save parking pin and immediately kill search loop, WS, proxy, and service.
                    carBtPrefs.setLastKnownTargetConnected(false)
                    carBtPrefs.recordBtEvent("BT disconnesso", "In attesa del Bluetooth auto")
                    runCatching { runtime.parkingLocationStore.saveCurrentParkingLocation() }
                    runCatching { runtime.proxyServer.stop() }
                    runCatching { runtime.connector.disconnectCleanly() }
                    runCatching { CompanionForegroundService.stop(appContext) }
                    return@launch
                }

                // Car turned on / target BT connected: immediately force CompanionForegroundService clean reconnect.
                carBtPrefs.setLastKnownTargetConnected(true)
                carBtPrefs.recordBtEvent("BT connesso", "Avvio riconnessione rapida...")
                runCatching {
                    CompanionForegroundService.startAutoConnect(appContext)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
