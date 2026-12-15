package com.autodrive.headunit.audio

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.core.content.ContextCompat
import com.autodrive.headunit.data.HeadunitPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

data class InstalledApp(
    val label: String,
    val packageName: String,
    val iconBitmap: Bitmap? = null,
)

data class BluetoothAudioState(
    val configuredPackage: String = "",
    val a2dpConnected: Boolean = false,
    val hfpConnected: Boolean = false,
    val lastUnlockTimestampMs: Long? = null,
    val statusMessage: String = "Idle",
)

class McuBluetoothAudioManager(
    private val context: Context,
    private val preferences: HeadunitPreferences,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val bluetoothManager =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    private var a2dpProxy: BluetoothA2dp? = null
    private var headsetProxy: BluetoothHeadset? = null
    private var receiverRegistered: Boolean = false
    private var returnActivityClass: Class<*>? = null
    private val lastUnlockAttemptMs = AtomicLong(0L)

    private val _state = MutableStateFlow(BluetoothAudioState())
    val state: StateFlow<BluetoothAudioState> = _state.asStateFlow()

    init {
        scope.launch {
            preferences.settings.collect { settings ->
                _state.update { it.copy(configuredPackage = settings.btMusicPackage) }
            }
        }
    }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        @SuppressLint("MissingPermission")
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            when (profile) {
                BluetoothProfile.A2DP -> {
                    a2dpProxy = proxy as? BluetoothA2dp
                    val connected = hasBluetoothConnectPermission() &&
                        runCatching { proxy.connectedDevices.isNotEmpty() }.getOrDefault(false)
                    _state.update { it.copy(a2dpConnected = connected) }
                }

                BluetoothProfile.HEADSET -> {
                    headsetProxy = proxy as? BluetoothHeadset
                    val connected = hasBluetoothConnectPermission() &&
                        runCatching { proxy.connectedDevices.isNotEmpty() }.getOrDefault(false)
                    _state.update { it.copy(hfpConnected = connected) }
                }
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            when (profile) {
                BluetoothProfile.A2DP -> {
                    a2dpProxy = null
                    _state.update { it.copy(a2dpConnected = false) }
                }

                BluetoothProfile.HEADSET -> {
                    headsetProxy = null
                    _state.update { it.copy(hfpConnected = false) }
                }
            }
        }
    }

    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val stateExtra = intent.getIntExtra(
                BluetoothProfile.EXTRA_STATE,
                BluetoothProfile.STATE_DISCONNECTED,
            )
            when (intent.action) {
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                    val connected = stateExtra == BluetoothProfile.STATE_CONNECTED
                    _state.update {
                        it.copy(
                            a2dpConnected = connected,
                            statusMessage = if (connected) {
                                "A2DP audio connected"
                            } else {
                                "A2DP disconnected — attempting MCU audio re-engage"
                            },
                        )
                    }
                    if (!connected || stateExtra == BluetoothProfile.STATE_CONNECTED) {
                        scheduleAutoUnlockIfConfigured()
                    }
                }

                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                    val connected = stateExtra == BluetoothProfile.STATE_CONNECTED
                    _state.update {
                        it.copy(
                            hfpConnected = connected,
                            statusMessage = if (connected) {
                                "HFP hands-free connected"
                            } else {
                                "HFP disconnected"
                            },
                        )
                    }
                    if (!connected) {
                        scheduleAutoUnlockIfConfigured()
                    }
                }
            }
        }
    }

    fun startMonitoring(returnToActivity: Class<*>) {
        returnActivityClass = returnToActivity

        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(btStateReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appContext.registerReceiver(btStateReceiver, filter)
            }
            receiverRegistered = true
        }

        val adapter = bluetoothAdapter
        if (adapter != null && hasBluetoothConnectPermission()) {
            runCatching {
                adapter.getProfileProxy(appContext, profileListener, BluetoothProfile.A2DP)
                adapter.getProfileProxy(appContext, profileListener, BluetoothProfile.HEADSET)
            }
        }
    }

    fun stopMonitoring() {
        if (receiverRegistered) {
            try {
                appContext.unregisterReceiver(btStateReceiver)
            } catch (_: IllegalArgumentException) {
            }
            receiverRegistered = false
        }
        bluetoothAdapter?.let { adapter ->
            a2dpProxy?.let { adapter.closeProfileProxy(BluetoothProfile.A2DP, it) }
            headsetProxy?.let { adapter.closeProfileProxy(BluetoothProfile.HEADSET, it) }
        }
        a2dpProxy = null
        headsetProxy = null
    }

    fun setBtMusicPackage(packageName: String) {
        scope.launch {
            preferences.saveBtMusicPackage(packageName)
            _state.update {
                it.copy(
                    configuredPackage = packageName.trim(),
                    statusMessage = "BT Music app saved: ${packageName.trim()}",
                )
            }
        }
    }

    suspend fun loadInstalledApps(): List<InstalledApp> = withContext(Dispatchers.IO) {
        val pm = appContext.packageManager
        val byPackage = LinkedHashMap<String, InstalledApp>()

        // 1. All launcher activities
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(mainIntent, 0)
        }
        for (info in activities) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (pkg == appContext.packageName) continue
            val label = runCatching { info.loadLabel(pm)?.toString() }.getOrNull().orEmpty().ifBlank { pkg }
            val icon = runCatching { drawableToBitmap(info.loadIcon(pm)) }.getOrNull()
            byPackage[pkg] = InstalledApp(label = label, packageName = pkg, iconBitmap = icon)
        }

        // 2. ALL installed packages including system apps (no system-app filter)
        val installedApps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledApplications(0)
        }
        for (appInfo in installedApps) {
            val pkg = appInfo.packageName ?: continue
            if (pkg == appContext.packageName || byPackage.containsKey(pkg)) continue
            val label = runCatching { pm.getApplicationLabel(appInfo)?.toString() }.getOrNull().orEmpty().ifBlank { pkg }
            val icon = runCatching { drawableToBitmap(pm.getApplicationIcon(appInfo)) }.getOrNull()
            byPackage[pkg] = InstalledApp(label = label, packageName = pkg, iconBitmap = icon)
        }

        byPackage.values.sortedWith(
            compareByDescending<InstalledApp> { isPriorityMcuBtApp(it) }
                .thenBy { it.label.lowercase() }
                .thenBy { it.packageName.lowercase() },
        )
    }

    fun testLaunchPackage(
        packageName: String,
        returnToActivity: Class<*>? = returnActivityClass,
    ) {
        val pkg = packageName.trim()
        if (pkg.isBlank()) {
            _state.update { it.copy(statusMessage = "Inserisci un package name valido per il test") }
            return
        }
        scope.launch {
            launchPackageAndReturn(pkg, returnToActivity)
        }
    }

    fun unlockMcuAudioChannel(
        returnToActivity: Class<*>? = returnActivityClass,
        force: Boolean = false,
    ) {
        val pkg = _state.value.configuredPackage
        if (pkg.isBlank()) {
            _state.update { it.copy(statusMessage = "No BT Music package configured") }
            return
        }

        val now = System.currentTimeMillis()
        val prev = lastUnlockAttemptMs.get()
        if (!force && now - prev < UNLOCK_COOLDOWN_MS) return
        lastUnlockAttemptMs.set(now)

        scope.launch {
            launchPackageAndReturn(pkg, returnToActivity)
        }
    }

    private suspend fun launchPackageAndReturn(
        pkg: String,
        returnToActivity: Class<*>?,
    ) {
        val launchIntent = appContext.packageManager.getLaunchIntentForPackage(pkg)
        if (launchIntent == null) {
            _state.update {
                it.copy(statusMessage = "Impossibile avviare $pkg (nessuna Activity di lancio trovata)")
            }
            return
        }

        withContext(Dispatchers.Main) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { appContext.startActivity(launchIntent) }
                .onFailure { err ->
                    _state.update {
                        it.copy(statusMessage = "Avvio fallito per $pkg: ${err.message}")
                    }
                }
        }

        delay(MCU_RETURN_DELAY_MS)

        if (returnToActivity != null) {
            withContext(Dispatchers.Main) {
                val bringBackIntent = Intent(appContext, returnToActivity).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    )
                }
                runCatching { appContext.startActivity(bringBackIntent) }
            }
        }

        _state.update {
            it.copy(
                lastUnlockTimestampMs = System.currentTimeMillis(),
                statusMessage = "MCU audio sbloccato tramite $pkg",
            )
        }
    }

    private fun isPriorityMcuBtApp(app: InstalledApp): Boolean {
        val haystack = "${app.label} ${app.packageName}".lowercase()
        return PRIORITY_BT_KEYWORDS.any { keyword -> haystack.contains(keyword) }
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return Bitmap.createScaledBitmap(drawable.bitmap, ICON_SIZE_PX, ICON_SIZE_PX, true)
        }
        val bitmap = Bitmap.createBitmap(ICON_SIZE_PX, ICON_SIZE_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }

    private fun scheduleAutoUnlockIfConfigured() {
        if (_state.value.configuredPackage.isNotBlank()) {
            unlockMcuAudioChannel(returnToActivity = returnActivityClass, force = false)
        }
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
        const val MCU_RETURN_DELAY_MS: Long = 600L
        private const val UNLOCK_COOLDOWN_MS: Long = 5_000L
        private const val ICON_SIZE_PX: Int = 48
        private val PRIORITY_BT_KEYWORDS: List<String> = listOf(
            "bt",
            "bluetooth",
            "music",
            "audio",
            "qf",
            "syu",
            "tw",
        )
    }
}
