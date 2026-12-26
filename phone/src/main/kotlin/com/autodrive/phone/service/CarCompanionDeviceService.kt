package com.autodrive.phone.service

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.os.Build
import androidx.annotation.RequiresApi
import com.autodrive.phone.PhoneRuntime

/**
 * Android 12+ CompanionDeviceService allowing the OS to wake `:phone` and start
 * [CompanionForegroundService] reliably even when the screen is off.
 */
@RequiresApi(Build.VERSION_CODES.S)
class CarCompanionDeviceService : CompanionDeviceService() {

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onDeviceAppeared(address: String) {
        val runtime = PhoneRuntime.getInstance(applicationContext)
        if (!runtime.carBluetoothPrefs.state.value.autoTriggerEnabled) return
        if (!runtime.carBluetoothPrefs.matchesTarget(address)) return
        runtime.carBluetoothPrefs.setLastKnownTargetConnected(true)
        runtime.carBluetoothPrefs.recordBtEvent("BT connesso", "Avvio riconnessione rapida...")
        CompanionForegroundService.startAutoConnect(applicationContext)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        val runtime = PhoneRuntime.getInstance(applicationContext)
        if (!runtime.carBluetoothPrefs.state.value.autoTriggerEnabled) return
        val mac = associationInfo.deviceMacAddress?.toString()
        val name = associationInfo.displayName?.toString()
        if (!runtime.carBluetoothPrefs.matchesTarget(mac, name)) return
        runtime.carBluetoothPrefs.setLastKnownTargetConnected(true)
        runtime.carBluetoothPrefs.recordBtEvent("BT connesso", "Avvio riconnessione rapida...")
        CompanionForegroundService.startAutoConnect(applicationContext)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onDeviceDisappeared(address: String) {
        val runtime = PhoneRuntime.getInstance(applicationContext)
        if (!runtime.carBluetoothPrefs.state.value.autoTriggerEnabled) return
        if (!runtime.carBluetoothPrefs.matchesTarget(address)) return
        runtime.carBluetoothPrefs.setLastKnownTargetConnected(false)
        runtime.carBluetoothPrefs.recordBtEvent("BT disconnesso", "In attesa del Bluetooth auto")
        runCatching { runtime.parkingLocationStore.saveCurrentParkingLocation() }
        CompanionForegroundService.stopAutoConnect(applicationContext)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        val runtime = PhoneRuntime.getInstance(applicationContext)
        if (!runtime.carBluetoothPrefs.state.value.autoTriggerEnabled) return
        val mac = associationInfo.deviceMacAddress?.toString()
        val name = associationInfo.displayName?.toString()
        if (!runtime.carBluetoothPrefs.matchesTarget(mac, name)) return
        runtime.carBluetoothPrefs.setLastKnownTargetConnected(false)
        runtime.carBluetoothPrefs.recordBtEvent("BT disconnesso", "In attesa del Bluetooth auto")
        runCatching { runtime.parkingLocationStore.saveCurrentParkingLocation() }
        CompanionForegroundService.stopAutoConnect(applicationContext)
    }
}
