package com.autodrive.phone.data

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BondedBtDevice(
    val address: String,
    val name: String,
)

data class CarBluetoothSettings(
    val autoTriggerEnabled: Boolean = true,
    val selectedDevices: List<BondedBtDevice> = emptyList(),
    val lastBtEventSummary: String = "",
    val lastAttemptStatus: String = "",
) {
    val targetDisplayLabel: String
        get() = when {
            selectedDevices.isEmpty() -> "qualsiasi BT abbinato"
            selectedDevices.size == 1 -> selectedDevices.first().name
            else -> selectedDevices.joinToString(", ") { it.name }
        }
}

/**
 * Persists target car Bluetooth device(s) (MAC address + name) and auto-trigger toggle in SharedPreferences.
 */
class CarBluetoothPreferences(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(readSettings())
    val state: StateFlow<CarBluetoothSettings> = _state.asStateFlow()

    @Volatile
    private var lastKnownTargetConnected: Boolean = false

    fun setLastKnownTargetConnected(connected: Boolean) {
        lastKnownTargetConnected = connected
    }

    fun isCarBluetoothConnectedCached(): Boolean {
        if (lastKnownTargetConnected) return true
        return isAnyTargetBluetoothConnected()
    }

    fun recordBtEvent(eventLabel: String, attemptStatus: String? = null) {
        val hhmm = SimpleDateFormat("HH:mm", Locale.ITALIAN).format(Date())
        val summary = "$eventLabel $hhmm"
        val current = _state.value
        _state.value = current.copy(
            lastBtEventSummary = summary,
            lastAttemptStatus = attemptStatus ?: current.lastAttemptStatus,
        )
    }

    fun updateAttemptStatus(status: String) {
        val current = _state.value
        _state.value = current.copy(lastAttemptStatus = status)
    }

    fun setAutoTriggerEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_BT_ENABLED, enabled).apply()
        _state.value = readSettings()
    }

    fun restoreSettings(autoTriggerEnabled: Boolean, devices: List<BondedBtDevice>) {
        val encoded = devices.map { "${it.address}$SEP${it.name}" }.toSet()
        prefs.edit()
            .putBoolean(KEY_AUTO_BT_ENABLED, autoTriggerEnabled)
            .putStringSet(KEY_TARGET_DEVICES, encoded)
            .apply()
        _state.value = readSettings()
        for (dev in devices) {
            observeDevicePresenceIfSupported(dev.address)
        }
    }

    fun toggleTargetDevice(device: BondedBtDevice): Boolean {
        val current = _state.value.selectedDevices.toMutableList()
        val existingIndex = current.indexOfFirst { it.address.equals(device.address, ignoreCase = true) }
        val nowSelected: Boolean
        if (existingIndex >= 0) {
            current.removeAt(existingIndex)
            nowSelected = false
        } else {
            current.add(device)
            nowSelected = true
        }
        val encoded = current.map { "${it.address}$SEP${it.name}" }.toSet()
        prefs.edit().putStringSet(KEY_TARGET_DEVICES, encoded).apply()
        _state.value = readSettings()
        if (nowSelected) {
            observeDevicePresenceIfSupported(device.address)
        }
        return nowSelected
    }

    @SuppressLint("MissingPermission")
    fun isMacAssociated(macAddress: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val cleanMac = macAddress.trim()
        if (cleanMac.isBlank()) return false
        val cdm = appContext.getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager
            ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                cdm.myAssociations.any { assoc ->
                    assoc.deviceMacAddress?.toString().equals(cleanMac, ignoreCase = true)
                }
            } else {
                @Suppress("DEPRECATION")
                cdm.associations.any { it.equals(cleanMac, ignoreCase = true) }
            }
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun observeDevicePresenceIfSupported(macAddress: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val cleanMac = macAddress.trim()
        if (cleanMac.isBlank()) return
        runCatching {
            val cdm = appContext.getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager
            cdm?.startObservingDevicePresence(cleanMac)
        }
    }

    @SuppressLint("MissingPermission")
    fun matchesTargetDevice(device: BluetoothDevice?): Boolean {
        val selected = _state.value.selectedDevices
        if (selected.isEmpty()) return true
        if (device == null) return false
        val addr = runCatching { device.address }.getOrNull()?.trim().orEmpty()
        val name = runCatching { device.name }.getOrNull()?.trim().orEmpty()
        return matchesTarget(addr, name)
    }

    fun matchesTarget(address: String?, name: String? = null): Boolean {
        val selected = _state.value.selectedDevices
        if (selected.isEmpty()) return true
        val cleanAddr = address?.trim().orEmpty()
        val cleanName = name?.trim().orEmpty()
        if (cleanAddr.isNotBlank() && selected.any { it.address.equals(cleanAddr, ignoreCase = true) }) {
            return true
        }
        if (cleanName.isNotBlank() && selected.any { it.name.equals(cleanName, ignoreCase = true) }) {
            return true
        }
        return false
    }

    /**
     * Officially queries active BluetoothProfile.A2DP and BluetoothProfile.HEADSET proxies
     * to check if any selected target car Bluetooth device is currently connected.
     */
    @SuppressLint("MissingPermission")
    suspend fun queryActiveTargetBluetoothConnected(): Boolean {
        if (!hasBluetoothConnectPermission()) return false
        val adapter = runCatching {
            val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            manager?.adapter
        }.getOrNull() ?: return false

        if (!adapter.isEnabled) return false

        val a2dpMatched = checkProfileConnected(adapter, BluetoothProfile.A2DP)
        if (a2dpMatched) {
            lastKnownTargetConnected = true
            return true
        }

        val hfpMatched = checkProfileConnected(adapter, BluetoothProfile.HEADSET)
        if (hfpMatched) {
            lastKnownTargetConnected = true
            return true
        }

        // Fallback to ACL reflection check
        val fallbackConnected = isAnyTargetBluetoothConnected()
        lastKnownTargetConnected = fallbackConnected
        return fallbackConnected
    }

    @SuppressLint("MissingPermission")
    private suspend fun checkProfileConnected(
        adapter: BluetoothAdapter,
        profileType: Int,
    ): Boolean {
        val resultDeferred = CompletableDeferred<Boolean>()
        var capturedProxy: BluetoothProfile? = null

        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                capturedProxy = proxy
                val matched = runCatching {
                    proxy.connectedDevices.any { dev -> matchesTargetDevice(dev) }
                }.getOrDefault(false)
                if (!resultDeferred.isCompleted) {
                    resultDeferred.complete(matched)
                }
            }

            override fun onServiceDisconnected(profile: Int) {
                if (!resultDeferred.isCompleted) {
                    resultDeferred.complete(false)
                }
            }
        }

        val requested = withContext(Dispatchers.Main) {
            runCatching { adapter.getProfileProxy(appContext, listener, profileType) }.getOrDefault(false)
        }
        if (!requested) return false

        val matched = withTimeoutOrNull(1_500L) { resultDeferred.await() } ?: false
        capturedProxy?.let { proxy ->
            runCatching { adapter.closeProfileProxy(profileType, proxy) }
        }
        return matched
    }

    @SuppressLint("MissingPermission")
    fun loadBondedDevices(): List<BondedBtDevice> {
        if (!hasBluetoothConnectPermission()) return emptyList()
        val adapter = runCatching {
            val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            manager?.adapter
        }.getOrNull() ?: return emptyList()

        return runCatching {
            adapter.bondedDevices.orEmpty()
                .map { dev ->
                    BondedBtDevice(
                        address = dev.address.orEmpty(),
                        name = dev.name?.takeIf { it.isNotBlank() } ?: dev.address.orEmpty(),
                    )
                }
                .filter { it.address.isNotBlank() }
                .sortedBy { it.name.lowercase() }
        }.getOrDefault(emptyList())
    }

    @SuppressLint("MissingPermission")
    fun isAnyTargetBluetoothConnected(): Boolean {
        if (!hasBluetoothConnectPermission()) return false
        val adapter = runCatching {
            val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            manager?.adapter
        }.getOrNull() ?: return false

        if (!adapter.isEnabled) return false

        val selected = _state.value.selectedDevices
        val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrDefault(emptySet())

        if (selected.isNotEmpty()) {
            val selectedAddrs = selected.map { it.address.uppercase() }.toSet()
            val matchingBonded = bonded.filter { it.address?.uppercase() in selectedAddrs }
            for (dev in matchingBonded) {
                if (isDeviceAclConnected(dev)) {
                    lastKnownTargetConnected = true
                    return true
                }
            }
            lastKnownTargetConnected = false
            return false
        }

        // No specific target selected yet: check if any A2DP/HFP or bonded device is connected.
        val a2dpConnected = runCatching {
            adapter.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothProfile.STATE_CONNECTED
        }.getOrDefault(false)
        val hfpConnected = runCatching {
            adapter.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothProfile.STATE_CONNECTED
        }.getOrDefault(false)
        if (a2dpConnected || hfpConnected) {
            lastKnownTargetConnected = true
            return true
        }

        val anyAcl = bonded.any { isDeviceAclConnected(it) }
        lastKnownTargetConnected = anyAcl
        return anyAcl
    }

    private fun isDeviceAclConnected(device: BluetoothDevice): Boolean {
        return runCatching {
            val method = device.javaClass.getMethod("isConnected")
            (method.invoke(device) as? Boolean) == true
        }.getOrDefault(false)
    }

    private fun readSettings(): CarBluetoothSettings {
        val autoEnabled = prefs.getBoolean(KEY_AUTO_BT_ENABLED, true)
        val rawSet = prefs.getStringSet(KEY_TARGET_DEVICES, emptySet()).orEmpty()
        val parsed = rawSet.mapNotNull { entry ->
            val idx = entry.indexOf(SEP)
            if (idx <= 0) return@mapNotNull null
            val addr = entry.substring(0, idx).trim()
            val name = entry.substring(idx + 1).trim().ifBlank { addr }
            if (addr.isBlank()) null else BondedBtDevice(address = addr, name = name)
        }.sortedBy { it.name.lowercase() }
        return CarBluetoothSettings(
            autoTriggerEnabled = autoEnabled,
            selectedDevices = parsed,
        )
    }

    private fun hasBluetoothConnectPermission(): Boolean {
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
        private const val PREFS_NAME: String = "autodrive_car_bluetooth_prefs"
        private const val KEY_AUTO_BT_ENABLED: String = "auto_bt_trigger_enabled"
        private const val KEY_TARGET_DEVICES: String = "target_bt_devices"
        private const val SEP: Char = '|'
    }
}
