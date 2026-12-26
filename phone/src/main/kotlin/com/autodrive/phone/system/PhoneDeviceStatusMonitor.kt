package com.autodrive.phone.system

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.protocol.AutoMessage
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Monitors phone battery level/charging state and cellular 4G/5G signal strength,
 * sending [AutoMessage.PhoneDeviceStatus] to `:headunit` on WebSocket connect,
 * every 30 seconds, and immediately on battery/charging state changes.
 */
class PhoneDeviceStatusMonitor(
    context: Context,
    private val connector: DualNetworkConnector,
) {
    private val appContext = context.applicationContext
    private val batteryManager = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
    private val telephonyManager = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    private val connectivityManager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    private var periodicJob: Job? = null

    @Volatile
    private var lastBatteryPercent: Int = -1

    @Volatile
    private var lastCharging: Boolean = false

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_BATTERY_CHANGED) return
            if (connector.state.value.wsStatus != WsClientStatus.CONNECTED) return
            val (pct, charging) = parseBatteryIntent(intent)
            if (pct != lastBatteryPercent || charging != lastCharging) {
                lastBatteryPercent = pct
                lastCharging = charging
                sendCurrentStatus()
            }
        }
    }

    init {
        registerBatteryReceiver()
        scope.launch {
            connector.state
                .map { it.wsStatus == WsClientStatus.CONNECTED }
                .distinctUntilChanged()
                .collect { connected ->
                    periodicJob?.cancel()
                    periodicJob = null
                    if (connected) {
                        sendCurrentStatus()
                        periodicJob = scope.launch {
                            while (isActive) {
                                delay(POLL_INTERVAL_MS)
                                sendCurrentStatus()
                            }
                        }
                    }
                }
        }
    }

    private fun registerBatteryReceiver() {
        runCatching {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(batteryReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appContext.registerReceiver(batteryReceiver, filter)
            }
        }
    }

    private fun sendCurrentStatus() {
        scope.launch {
            if (connector.state.value.wsStatus != WsClientStatus.CONNECTED) return@launch
            val status = captureCurrentStatus()
            connector.send(status)
        }
    }

    private fun captureCurrentStatus(): AutoMessage.PhoneDeviceStatus {
        val (batteryPct, isCharging) = readBatteryStatus()
        lastBatteryPercent = batteryPct
        lastCharging = isCharging
        val (signalLevel, networkType) = readSignalAndNetworkType()
        return AutoMessage.PhoneDeviceStatus(
            batteryPercent = batteryPct,
            isCharging = isCharging,
            signalLevel = signalLevel,
            networkType = networkType,
        )
    }

    private fun readBatteryStatus(): Pair<Int, Boolean> {
        return runCatching {
            val sticky = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (sticky != null) {
                parseBatteryIntent(sticky)
            } else {
                val pct = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                    ?.coerceIn(0, 100) ?: 100
                val charging = batteryManager?.isCharging ?: false
                pct to charging
            }
        }.getOrDefault(100 to false)
    }

    private fun parseBatteryIntent(intent: Intent): Pair<Int, Boolean> {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val pct = if (level >= 0) ((level * 100) / scale).coerceIn(0, 100) else 100
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return pct to charging
    }

    @SuppressLint("MissingPermission")
    private fun readSignalAndNetworkType(): Pair<Int, String> {
        return runCatching {
            val hasCellularInternet = hasActiveCellularNetwork()
            val level = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { telephonyManager?.signalStrength?.level?.coerceIn(0, 4) }.getOrNull() ?: if (hasCellularInternet) 3 else 0
            } else {
                if (hasCellularInternet) 3 else 0
            }

            if (!hasCellularInternet) {
                return@runCatching 0 to "Offline"
            }

            val hasPhonePerm = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.READ_PHONE_STATE,
            ) == PackageManager.PERMISSION_GRANTED

            val tm = telephonyManager
            val netLabel = if (hasPhonePerm && tm != null) {
                val dataType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    runCatching { tm.dataNetworkType }.getOrDefault(TelephonyManager.NETWORK_TYPE_UNKNOWN)
                } else {
                    @Suppress("DEPRECATION")
                    runCatching { tm.networkType }.getOrDefault(TelephonyManager.NETWORK_TYPE_UNKNOWN)
                }
                when (dataType) {
                    TelephonyManager.NETWORK_TYPE_NR -> "5G"
                    TelephonyManager.NETWORK_TYPE_LTE -> "4G"
                    TelephonyManager.NETWORK_TYPE_HSPAP,
                    TelephonyManager.NETWORK_TYPE_HSPA,
                    TelephonyManager.NETWORK_TYPE_HSDPA,
                    TelephonyManager.NETWORK_TYPE_HSUPA,
                    TelephonyManager.NETWORK_TYPE_UMTS,
                    -> "3G"
                    TelephonyManager.NETWORK_TYPE_EDGE,
                    TelephonyManager.NETWORK_TYPE_GPRS,
                    -> "2G"
                    else -> "4G"
                }
            } else {
                "4G"
            }
            level to netLabel
        }.getOrDefault(0 to "Offline")
    }

    @Suppress("DEPRECATION")
    private fun hasActiveCellularNetwork(): Boolean {
        if (connector.getCellularNetwork() != null) return true
        val cm = connectivityManager ?: return false
        return runCatching {
            cm.allNetworks.any { net ->
                val caps = cm.getNetworkCapabilities(net)
                caps != null &&
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        }.getOrDefault(false)
    }

    companion object {
        private const val POLL_INTERVAL_MS: Long = 30_000L
    }
}
