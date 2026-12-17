package com.autodrive.phone.data

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class BondedBtDevice(
    val address: String,
    val name: String,
)

data class CarBluetoothSettings(
    val autoTriggerEnabled: Boolean = true,
    val selectedDevices: List<BondedBtDevice> = emptyList(),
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

    fun setAutoTriggerEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_BT_ENABLED, enabled).apply()
        _state.value = readSettings()
    }

    fun toggleTargetDevice(device: BondedBtDevice) {
        val current = _state.value.selectedDevices.toMutableList()
        val existingIndex = current.indexOfFirst { it.address.equals(device.address, ignoreCase = true) }
        if (existingIndex >= 0) {
            current.removeAt(existingIndex)
        } else {
            current.add(device)
        }
        val encoded = current.map { "${it.address}$SEP${it.name}" }.toSet()
        prefs.edit().putStringSet(KEY_TARGET_DEVICES, encoded).apply()
        _state.value = readSettings()
    }

    fun matchesTargetDevice(device: BluetoothDevice?): Boolean {
        val selected = _state.value.selectedDevices
        if (selected.isEmpty()) return true
        val addr = device?.address?.trim().orEmpty()
        if (addr.isBlank()) return false
        return selected.any { it.address.equals(addr, ignoreCase = true) }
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
                if (isDeviceAclConnected(dev)) return true
            }
            return false
        }

        // No specific target selected yet: check if any A2DP/HFP or bonded device is connected.
        val a2dpConnected = runCatching {
            adapter.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothProfile.STATE_CONNECTED
        }.getOrDefault(false)
        val hfpConnected = runCatching {
            adapter.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothProfile.STATE_CONNECTED
        }.getOrDefault(false)
        if (a2dpConnected || hfpConnected) return true

        return bonded.any { isDeviceAclConnected(it) }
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
