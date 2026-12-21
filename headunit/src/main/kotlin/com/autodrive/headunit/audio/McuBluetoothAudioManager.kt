package com.autodrive.headunit.audio

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.ComponentName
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
import com.autodrive.headunit.data.McuAudioUnlockMode
import com.autodrive.headunit.service.HeadunitCoreService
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
    val activityName: String = "",
    val iconBitmap: Bitmap? = null,
) {
    val componentKey: String
        get() = if (activityName.isNotBlank()) "$packageName/$activityName" else packageName
}

data class BluetoothAudioState(
    val configuredPackage: String = "",
    val configuredActivity: String = "",
    val unlockMode: McuAudioUnlockMode = McuAudioUnlockMode.AUTO,
    val detectedKnownMcuPackage: String? = null,
    val a2dpConnected: Boolean = false,
    val hfpConnected: Boolean = false,
    val lastUnlockTimestampMs: Long? = null,
    val statusMessage: String = "Idle",
) {
    val configuredComponentKey: String
        get() = if (configuredActivity.isNotBlank()) "$configuredPackage/$configuredActivity" else configuredPackage

    val effectivePackage: String
        get() = configuredPackage.ifBlank { detectedKnownMcuPackage.orEmpty() }
}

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
    @Volatile
    private var mainTaskId: Int = -1
    private val lastUnlockAttemptMs = AtomicLong(0L)

    private val _state = MutableStateFlow(
        BluetoothAudioState(detectedKnownMcuPackage = detectInstalledKnownMcuPackage()),
    )
    val state: StateFlow<BluetoothAudioState> = _state.asStateFlow()

    init {
        scope.launch {
            preferences.settings.collect { settings ->
                val detected = detectInstalledKnownMcuPackage()
                _state.update {
                    it.copy(
                        configuredPackage = settings.btMusicPackage,
                        configuredActivity = settings.btMusicActivity,
                        unlockMode = settings.mcuUnlockMode,
                        detectedKnownMcuPackage = detected,
                    )
                }
            }
        }
    }

    fun updateMainTaskId(taskId: Int) {
        if (taskId > 0) {
            mainTaskId = taskId
        }
    }

    fun setUnlockMode(mode: McuAudioUnlockMode) {
        scope.launch {
            preferences.saveMcuUnlockMode(mode)
            _state.update {
                it.copy(
                    unlockMode = mode,
                    statusMessage = when (mode) {
                        McuAudioUnlockMode.AUTO -> "Modalità MCU: Auto"
                        McuAudioUnlockMode.ALWAYS -> "Modalità MCU: Sempre"
                        McuAudioUnlockMode.DISABLED -> "Modalità MCU: Disattivato"
                    },
                )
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
                                "A2DP audio connesso"
                            } else {
                                "A2DP disconnesso"
                            },
                        )
                    }
                }

                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                    val connected = stateExtra == BluetoothProfile.STATE_CONNECTED
                    _state.update {
                        it.copy(
                            hfpConnected = connected,
                            statusMessage = if (connected) {
                                "HFP vivavoce connesso"
                            } else {
                                "HFP disconnesso"
                            },
                        )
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

    fun setBtMusicComponent(packageName: String, activityName: String = "") {
        val cleanPkg = packageName.trim()
        val cleanAct = activityName.trim()
        scope.launch {
            preferences.saveBtMusicComponent(cleanPkg, cleanAct)
            _state.update {
                it.copy(
                    configuredPackage = cleanPkg,
                    configuredActivity = cleanAct,
                    statusMessage = "BT Music salvata: ${if (cleanAct.isNotBlank()) "$cleanPkg/$cleanAct" else cleanPkg}",
                )
            }
        }
    }

    suspend fun loadInstalledApps(): List<InstalledApp> = withContext(Dispatchers.IO) {
        val pm = appContext.packageManager
        val byComponent = LinkedHashMap<String, InstalledApp>()

        // List EVERY launchable Activity (ACTION_MAIN + CATEGORY_LAUNCHER) WITHOUT deduplicating by packageName.
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(mainIntent, 0)
        }
        for (info in activities) {
            val activityInfo = info.activityInfo ?: continue
            val pkg = activityInfo.packageName ?: continue
            val actName = activityInfo.name ?: continue
            if (pkg == appContext.packageName) continue
            val label = runCatching { info.loadLabel(pm)?.toString() }.getOrNull().orEmpty().ifBlank { actName }
            val icon = runCatching { drawableToBitmap(info.loadIcon(pm)) }.getOrNull()
            val entry = InstalledApp(
                label = label,
                packageName = pkg,
                activityName = actName,
                iconBitmap = icon,
            )
            byComponent[entry.componentKey] = entry
        }

        byComponent.values.sortedWith(
            compareByDescending<InstalledApp> { isPriorityMcuBtApp(it) }
                .thenBy { it.label.lowercase() }
                .thenBy { it.packageName.lowercase() }
                .thenBy { it.activityName.lowercase() },
        )
    }

    fun testLaunchComponent(
        packageName: String,
        activityName: String = "",
        returnToActivity: Class<*>? = returnActivityClass,
    ) {
        val pkg = packageName.trim()
        val act = activityName.trim()
        if (pkg.isBlank()) {
            _state.update { it.copy(statusMessage = "Inserisci un package name valido per il test") }
            return
        }
        scope.launch {
            launchComponentAndReturn(pkg, act, returnToActivity)
        }
    }

    fun unlockMcuAudioChannel(
        returnToActivity: Class<*>? = returnActivityClass,
        force: Boolean = false,
        carBtConfirmed: Boolean = true,
    ) {
        val currentState = _state.value
        val mode = currentState.unlockMode

        if (!force && mode == McuAudioUnlockMode.DISABLED) {
            _state.update { it.copy(statusMessage = "Sblocco MCU disattivato (audio BT nativo)") }
            return
        }

        val configuredPkg = currentState.configuredPackage.trim()
        val configuredAct = currentState.configuredActivity.trim()
        val detectedMcuPkg = currentState.detectedKnownMcuPackage ?: detectInstalledKnownMcuPackage()

        val targetPkg: String
        val targetAct: String
        if (configuredPkg.isNotBlank()) {
            targetPkg = configuredPkg
            targetAct = configuredAct
        } else if (!detectedMcuPkg.isNullOrBlank()) {
            targetPkg = detectedMcuPkg
            targetAct = ""
        } else {
            _state.update {
                it.copy(
                    statusMessage = if (mode == McuAudioUnlockMode.AUTO) {
                        "Auto: nessuna app MCU rilevata, audio BT nativo"
                    } else {
                        "Nessuna app Musica Bluetooth configurata"
                    },
                )
            }
            return
        }

        val now = System.currentTimeMillis()
        val prev = lastUnlockAttemptMs.get()
        if (!force && carBtConfirmed && now - prev < UNLOCK_COOLDOWN_MS) return
        // Do NOT start the 10-minute cooldown until carBluetoothConnected == true (or manual force).
        if (force || carBtConfirmed) {
            lastUnlockAttemptMs.set(now)
        }

        scope.launch {
            launchComponentAndReturn(targetPkg, targetAct, returnToActivity)
        }
    }

    private suspend fun launchComponentAndReturn(
        pkg: String,
        activityName: String,
        returnToActivity: Class<*>?,
    ) {
        val launchIntent = if (activityName.isNotBlank()) {
            Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                component = ComponentName(pkg, activityName)
            }
        } else {
            appContext.packageManager.getLaunchIntentForPackage(pkg)
        }

        if (launchIntent == null) {
            _state.update {
                it.copy(statusMessage = "Impossibile avviare $pkg (nessuna Activity di lancio trovata)")
            }
            return
        }

        val targetDesc = if (activityName.isNotBlank()) "$pkg/$activityName" else pkg
        withContext(Dispatchers.Main) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { appContext.startActivity(launchIntent) }
                .onFailure { err ->
                    _state.update {
                        it.copy(statusMessage = "Avvio fallito per $targetDesc: ${err.message}")
                    }
                }
        }

        if (returnToActivity != null) {
            // Check at 1200ms, 2200ms and 3200ms after launching BT Music; if AutoDrive is not
            // in foreground yet, force MainActivity back to front.
            val checkOffsetsMs = listOf(1_200L, 1_000L, 1_000L)
            for (waitMs in checkOffsetsMs) {
                delay(waitMs)
                if (!HeadunitCoreService.isMainActivityResumed) {
                    bringAutoDriveToFront(returnToActivity)
                } else {
                    break
                }
            }
        }

        _state.update {
            it.copy(
                lastUnlockTimestampMs = System.currentTimeMillis(),
                statusMessage = "MCU audio sbloccato tramite $targetDesc",
            )
        }
    }

    private suspend fun bringAutoDriveToFront(returnToActivity: Class<*>) {
        withContext(Dispatchers.Main) {
            val activityManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (activityManager != null) {
                val resolvedTaskId = mainTaskId.takeIf { it > 0 }
                    ?: runCatching {
                        activityManager.appTasks.firstOrNull()?.taskInfo?.let { info ->
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                info.taskId
                            } else {
                                @Suppress("DEPRECATION")
                                info.id
                            }
                        }
                    }.getOrNull()
                    ?: -1

                if (resolvedTaskId > 0) {
                    runCatching {
                        activityManager.moveTaskToFront(
                            resolvedTaskId,
                            ActivityManager.MOVE_TASK_WITH_HOME,
                        )
                    }
                }
            }

            val bringBackIntent = Intent(appContext, returnToActivity).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
            }
            runCatching { appContext.startActivity(bringBackIntent) }
        }
    }

    private fun detectInstalledKnownMcuPackage(): String? {
        val pm = appContext.packageManager
        return KNOWN_MCU_PACKAGES.firstOrNull { pkg ->
            runCatching { pm.getLaunchIntentForPackage(pkg) != null }.getOrDefault(false)
        }
    }

    private fun isPriorityMcuBtApp(app: InstalledApp): Boolean {
        val haystack = "${app.label} ${app.packageName} ${app.activityName}".lowercase()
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
        const val MCU_RETURN_DELAY_MS: Long = 800L
        private const val MCU_SECOND_RETURN_CHECK_MS: Long = 500L
        private const val UNLOCK_COOLDOWN_MS: Long = 10 * 60 * 1_000L // 10 minutes cooldown against WS reconnects
        private const val ICON_SIZE_PX: Int = 48
        private val KNOWN_MCU_PACKAGES: List<String> = listOf(
            "com.qf.bluetooth",
            "com.syu.bt",
            "com.tw.bt",
            "com.microntek.bluetooth",
        )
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
