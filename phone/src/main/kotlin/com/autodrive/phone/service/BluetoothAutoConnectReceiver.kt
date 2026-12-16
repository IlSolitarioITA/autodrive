package com.autodrive.phone.service

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.autodrive.phone.PhoneRuntime
import com.autodrive.phone.network.WsClientStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Automatically starts [CompanionForegroundService] and reconnects the WebSocket
 * when the phone connects to the car's Bluetooth (ACL or A2DP).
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

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val runtime = PhoneRuntime.getInstance(appContext)
                val currentState = runtime.connector.state.value
                if (currentState.serviceRunning && currentState.wsStatus == WsClientStatus.CONNECTED) {
                    return@launch
                }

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
