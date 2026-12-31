package com.autodrive.phone.service

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.autodrive.phone.MainActivity
import com.autodrive.phone.PhoneRuntime
import com.autodrive.phone.R
import com.autodrive.phone.network.BluetoothSppCredentialClient
import com.autodrive.phone.network.PhoneConnectionState
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.phone.voice.VoiceWakeBootstrapActivity
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class CompanionForegroundService : Service() {

    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + exceptionHandler)
    private lateinit var runtime: PhoneRuntime
    private var autoConnectLoopJob: Job? = null
    private var sessionWakeLock: PowerManager.WakeLock? = null
    private var sessionWifiLock: WifiManager.WifiLock? = null
    private var wifiStateReceiverRegistered: Boolean = false
    private var userPresentReceiverRegistered: Boolean = false

    @Volatile
    private var voiceBootstrapAttemptedForSession: Boolean = false

    @Volatile
    private var userPresentResumeAttemptedForSession: Boolean = false

    @Volatile
    private var waitingForWifiEnable: Boolean = false

    @Volatile
    private var wifiOffTtsSpokenForCurrentOutage: Boolean = false

    private val wifiStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != WifiManager.WIFI_STATE_CHANGED_ACTION) return
            val state = intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_UNKNOWN)
            if (state == WifiManager.WIFI_STATE_ENABLED && waitingForWifiEnable) {
                waitingForWifiEnable = false
                wifiOffTtsSpokenForCurrentOutage = false
                cancelWifiOffNotification()
                runtime.carBluetoothPrefs.updateAttemptStatus("Wi-Fi attivato — avvio connessione...")
                startAutoConnectLoop()
            }
        }
    }

    private val userPresentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_USER_PRESENT) return
            val wsConnected = runtime.connector.state.value.wsStatus == WsClientStatus.CONNECTED
            if (wsConnected &&
                runtime.wakeWordManager.isSuspendedBySystem.value &&
                !userPresentResumeAttemptedForSession
            ) {
                userPresentResumeAttemptedForSession = true
                startForegroundWithType(buildNotification(runtime.connector.state.value))
                runtime.wakeWordManager.resumeFromForeground()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        runtime = PhoneRuntime.getInstance(applicationContext)
        createNotificationChannel()
        registerWifiStateReceiver()
        registerUserPresentReceiver()

        serviceScope.launch {
            runtime.connector.state.collect { state ->
                if (state.serviceRunning) {
                    updateNotification(state)
                }
                if (state.wifiStatus == com.autodrive.phone.network.WifiLinkStatus.CONNECTED ||
                    state.wsStatus == WsClientStatus.CONNECTED
                ) {
                    runtime.proxyServer.start()
                } else {
                    runtime.proxyServer.stop()
                }
                if (state.wsStatus == WsClientStatus.CONNECTED) {
                    runtime.carBluetoothPrefs.updateAttemptStatus("Collegato al tablet ✓")
                }
            }
        }

        // Hold PARTIAL_WAKE_LOCK + WifiLock for the ENTIRE connected tablet session
        // (keeps GPS + HTTP proxy :8766 + wake-word responsive even while phone screen is locked).
        serviceScope.launch {
            runtime.connector.state
                .map { state ->
                    state.wsStatus == WsClientStatus.CONNECTED ||
                        state.wifiStatus == com.autodrive.phone.network.WifiLinkStatus.CONNECTED
                }
                .distinctUntilChanged()
                .collect { connectedToTablet ->
                    if (connectedToTablet) {
                        acquireSessionLocks()
                        startForegroundWithType(buildNotification(runtime.connector.state.value))
                    } else {
                        voiceBootstrapAttemptedForSession = false
                        userPresentResumeAttemptedForSession = false
                        releaseSessionLocks()
                    }
                }
        }

        // One-shot transparent bootstrap Activity when wake-word is silenced by OS on locked-screen start
        // and SYSTEM_ALERT_WINDOW ("Appare in alto") is granted.
        serviceScope.launch {
            combine(
                runtime.connector.state.map { it.wsStatus == WsClientStatus.CONNECTED }.distinctUntilChanged(),
                runtime.wakeWordManager.isSuspendedBySystem,
            ) { wsConnected, suspended ->
                wsConnected && suspended
            }.distinctUntilChanged().collect { needsBootstrap ->
                if (needsBootstrap && !voiceBootstrapAttemptedForSession) {
                    if (Settings.canDrawOverlays(this@CompanionForegroundService)) {
                        voiceBootstrapAttemptedForSession = true
                        runCatching {
                            val bootstrapIntent = Intent(
                                this@CompanionForegroundService,
                                VoiceWakeBootstrapActivity::class.java,
                            ).apply {
                                addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK or
                                        Intent.FLAG_ACTIVITY_NO_ANIMATION,
                                )
                            }
                            startActivity(bootstrapIntent)
                        }
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP, ACTION_STOP_AUTO_CONNECT -> {
                if (intent.action == ACTION_STOP_AUTO_CONNECT) {
                    runCatching { runtime.parkingLocationStore.saveCurrentParkingLocation() }
                }
                waitingForWifiEnable = false
                wifiOffTtsSpokenForCurrentOutage = false
                cancelWifiOffNotification()
                autoConnectLoopJob?.cancel()
                autoConnectLoopJob = null
                releaseSessionLocks()
                runCatching { runtime.proxyServer.stop() }
                runCatching { runtime.connector.disconnect() }
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_PROMOTE_MIC_FGS -> {
                startForegroundWithType(buildNotification(runtime.connector.state.value))
                runtime.wakeWordManager.resumeFromForeground()
                return START_STICKY
            }

            ACTION_START_AUTO_CONNECT -> {
                startForegroundWithType(buildNotification(runtime.connector.state.value))
                startAutoConnectLoop()
                return START_STICKY
            }

            else -> {
                startForegroundWithType(buildNotification(runtime.connector.state.value))
                val extraSsid = intent?.getStringExtra(EXTRA_SSID)
                val extraPass = intent?.getStringExtra(EXTRA_PASSPHRASE)
                val extraHost = intent?.getStringExtra(EXTRA_HOST_OVERRIDE)
                val hasExtraUseExisting = intent?.hasExtra(EXTRA_USE_EXISTING_WIFI) == true
                val extraUseExisting = intent?.getBooleanExtra(EXTRA_USE_EXISTING_WIFI, false) ?: false

                serviceScope.launch {
                    if (!ensureWifiReadyForConnection()) return@launch
                    val saved = runtime.preferences.settings.first()
                    val ssid = extraSsid ?: saved.wifiSsid
                    val passphrase = extraPass ?: saved.wifiPassphrase
                    val hostOverride = extraHost ?: saved.hostIpOverride
                    val useExistingWifi = if (hasExtraUseExisting) extraUseExisting else saved.useExistingWifi
                    runtime.connector.connect(
                        ssid = ssid,
                        passphrase = passphrase,
                        hostOverride = hostOverride,
                        useExistingWifi = useExistingWifi,
                    )
                }
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        waitingForWifiEnable = false
        wifiOffTtsSpokenForCurrentOutage = false
        cancelWifiOffNotification()
        unregisterWifiStateReceiver()
        unregisterUserPresentReceiver()
        autoConnectLoopJob?.cancel()
        autoConnectLoopJob = null
        releaseSessionLocks()
        runCatching { runtime.proxyServer.stop() }
        runCatching { runtime.connector.disconnect() }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startAutoConnectLoop() {
        autoConnectLoopJob?.cancel()
        autoConnectLoopJob = serviceScope.launch(Dispatchers.IO) {
            if (!ensureWifiReadyForConnection()) {
                return@launch
            }

            runCatching { runtime.proxyServer.stop() }
            runCatching { runtime.connector.disconnectCleanly() }
            delay(200L)

            // Run optional RFCOMM credential refresh in a separate cancellable coroutine (strict 2s timeout)
            // so it NEVER blocks the immediate Wi-Fi Direct + WebSocket reconnect loop.
            val rfcommJob = launch(Dispatchers.IO) {
                val sppCreds = runCatching {
                    withTimeoutOrNull(RFCOMM_FALLBACK_TIMEOUT_MS) {
                        BluetoothSppCredentialClient.fetchCredentials(applicationContext)
                    }
                }.getOrNull()
                if (sppCreds != null) {
                    runtime.preferences.saveWifiConfig(
                        ssid = sppCreds.ssid,
                        passphrase = sppCreds.pass,
                        hostIpOverride = sppCreds.ip,
                        useExistingWifi = false,
                    )
                }
            }

            for (attempt in 1..MAX_AUTO_CONNECT_ATTEMPTS) {
                if (!isActive || !runtime.carBluetoothPrefs.state.value.autoTriggerEnabled) break
                if (runtime.connector.state.value.wsStatus == WsClientStatus.CONNECTED) {
                    runtime.carBluetoothPrefs.updateAttemptStatus("Collegato al tablet ✓")
                    rfcommJob.cancel()
                    break
                }

                val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                if (wifiManager != null && !wifiManager.isWifiEnabled) {
                    rfcommJob.cancel()
                    ensureWifiReadyForConnection()
                    return@launch
                }

                // Always clean up previous NetworkCallback before each new attempt.
                runCatching { runtime.connector.disconnectCleanly() }

                val saved = runtime.preferences.settings.first()
                val hasSavedCreds = saved.wifiSsid.isNotBlank() || saved.useExistingWifi

                if (hasSavedCreds) {
                    runtime.carBluetoothPrefs.updateAttemptStatus(
                        "Wi-Fi tentativo #$attempt/$MAX_AUTO_CONNECT_ATTEMPTS...",
                    )
                    runtime.connector.connect(
                        ssid = saved.wifiSsid,
                        passphrase = saved.wifiPassphrase,
                        hostOverride = saved.hostIpOverride,
                        useExistingWifi = saved.useExistingWifi,
                    )
                } else {
                    // No saved Wi-Fi credentials yet: try non-blocking 2s RFCOMM fallback.
                    runtime.carBluetoothPrefs.updateAttemptStatus(
                        "RFCOMM tentativo #$attempt/$MAX_AUTO_CONNECT_ATTEMPTS...",
                    )
                    val sppCreds = runCatching {
                        withTimeoutOrNull(RFCOMM_FALLBACK_TIMEOUT_MS) {
                            BluetoothSppCredentialClient.fetchCredentials(applicationContext)
                        }
                    }.getOrNull()
                    if (sppCreds != null) {
                        runtime.preferences.saveWifiConfig(
                            ssid = sppCreds.ssid,
                            passphrase = sppCreds.pass,
                            hostIpOverride = sppCreds.ip,
                            useExistingWifi = false,
                        )
                        runtime.carBluetoothPrefs.updateAttemptStatus(
                            "Wi-Fi tentativo #$attempt/$MAX_AUTO_CONNECT_ATTEMPTS...",
                        )
                        runtime.connector.connect(
                            ssid = sppCreds.ssid,
                            passphrase = sppCreds.pass,
                            hostOverride = sppCreds.ip,
                            useExistingWifi = false,
                        )
                    }
                }

                // Poll every 500ms for up to 5s per cycle (total window >= 90s for cold boot).
                var waitedMs = 0L
                while (isActive && waitedMs < AUTO_RETRY_INTERVAL_MS) {
                    delay(500L)
                    waitedMs += 500L
                    val st = runtime.connector.state.value
                    if (st.wsStatus == WsClientStatus.CONNECTED) {
                        runtime.carBluetoothPrefs.updateAttemptStatus("Collegato al tablet ✓")
                        rfcommJob.cancel()
                        return@launch
                    }
                }

                if (!runtime.carBluetoothPrefs.isCarBluetoothConnectedCached()) {
                    runtime.carBluetoothPrefs.updateAttemptStatus("Bluetooth auto scollegato")
                    rfcommJob.cancel()
                    break
                }
            }

            rfcommJob.cancel()
            if (runtime.connector.state.value.wsStatus != WsClientStatus.CONNECTED) {
                runtime.carBluetoothPrefs.updateAttemptStatus("Tablet non raggiunto ($MAX_AUTO_CONNECT_ATTEMPTS tentativi)")
            }
        }
    }

    private suspend fun ensureWifiReadyForConnection(): Boolean {
        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return true
        if (wifiManager.isWifiEnabled) {
            waitingForWifiEnable = false
            wifiOffTtsSpokenForCurrentOutage = false
            cancelWifiOffNotification()
            return true
        }

        // Android < 10: try enabling Wi-Fi programmatically.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION")
            val enabled = runCatching { wifiManager.setWifiEnabled(true) }.getOrDefault(false)
            if (enabled) {
                delay(1_200L)
                if (wifiManager.isWifiEnabled) return true
            }
        }

        // Android 10+: do not spam failed connection retries; alert driver via TTS + 1-tap Settings Panel
        // notification and wait passively for WIFI_STATE_ENABLED.
        waitingForWifiEnable = true
        runtime.carBluetoothPrefs.updateAttemptStatus("Wi-Fi spento — attivalo per collegare il tablet")
        if (!wifiOffTtsSpokenForCurrentOutage) {
            wifiOffTtsSpokenForCurrentOutage = true
            runCatching {
                runtime.ttsManager.speak(
                    "Il Wi-Fi del telefono è spento, attivalo per collegare AutoDrive",
                    priority = true,
                )
            }
        }
        showWifiOffQuickPanelNotification()
        return false
    }

    private fun showWifiOffQuickPanelNotification() {
        runCatching {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val wifiPanelIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Intent(Settings.Panel.ACTION_WIFI).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                Intent(Settings.ACTION_WIFI_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            val pendingIntent = PendingIntent.getActivity(
                this,
                WIFI_OFF_NOTIFICATION_ID,
                wifiPanelIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_autodrive)
                .setContentTitle("Wi-Fi spento — AutoDrive in attesa")
                .setContentText("Tocca per aprire il pannello Wi-Fi e collegarti subito all'auto.")
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .addAction(
                    android.R.drawable.ic_menu_manage,
                    "Attiva Wi-Fi",
                    pendingIntent,
                )
                .build()
            manager.notify(WIFI_OFF_NOTIFICATION_ID, notification)
        }
    }

    private fun cancelWifiOffNotification() {
        runCatching {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.cancel(WIFI_OFF_NOTIFICATION_ID)
        }
    }

    private fun registerWifiStateReceiver() {
        if (wifiStateReceiverRegistered) return
        val filter = IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(wifiStateReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(wifiStateReceiver, filter)
            }
            wifiStateReceiverRegistered = true
        }
    }

    private fun unregisterWifiStateReceiver() {
        if (!wifiStateReceiverRegistered) return
        runCatching { unregisterReceiver(wifiStateReceiver) }
        wifiStateReceiverRegistered = false
    }

    private fun registerUserPresentReceiver() {
        if (userPresentReceiverRegistered) return
        val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(userPresentReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(userPresentReceiver, filter)
            }
            userPresentReceiverRegistered = true
        }
    }

    private fun unregisterUserPresentReceiver() {
        if (!userPresentReceiverRegistered) return
        runCatching { unregisterReceiver(userPresentReceiver) }
        userPresentReceiverRegistered = false
    }

    private fun acquireSessionLocks() {
        runCatching {
            val current = sessionWakeLock
            if (current == null || !current.isHeld) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm != null) {
                    sessionWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoDrive:SessionWakeLock").apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                }
            }
        }
        runCatching {
            val currentWifi = sessionWifiLock
            if (currentWifi == null || !currentWifi.isHeld) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                if (wm != null) {
                    val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        @Suppress("DEPRECATION")
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    sessionWifiLock = wm.createWifiLock(lockMode, "AutoDrive:SessionWifiLock").apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                }
            }
        }
    }

    private fun releaseSessionLocks() {
        runCatching {
            val current = sessionWakeLock
            if (current != null && current.isHeld) {
                current.release()
            }
        }
        sessionWakeLock = null
        runCatching {
            val currentWifi = sessionWifiLock
            if (currentWifi != null && currentWifi.isHeld) {
                currentWifi.release()
            }
        }
        sessionWifiLock = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundWithType(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var serviceTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            val hasLocation = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
            if (hasLocation) {
                serviceTypes = serviceTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            val hasMic = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
            if (hasMic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                serviceTypes = serviceTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }

            runCatching {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceTypes)
            }.onFailure {
                // On Android 14+ background starts, microphone/location FGS types may be restricted;
                // fall back gracefully to connectedDevice so the service never crashes.
                runCatching {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                    )
                }
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(state: PhoneConnectionState) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(state))
    }

    private fun buildNotification(state: PhoneConnectionState): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, CompanionForegroundService::class.java).apply {
            action = ACTION_STOP_AUTO_CONNECT
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val carName = runtime.carBluetoothPrefs.state.value.selectedDevices.firstOrNull()?.name
            ?.takeIf { it.isNotBlank() }
            ?: state.peerName
            ?: "Auto"
        val jarvisStatus = runtime.wakeWordManager.statusText.value
        val jarvisListening = jarvisStatus.contains("Attiva", ignoreCase = true)

        val (titleText, bodyText) = when (state.wsStatus) {
            WsClientStatus.CONNECTED -> {
                val netPart = if (state.cellularActive) "4G/5G attivo" else "Rete locale"
                val voicePart = if (jarvisListening) "Jarvis in ascolto" else "Proxy attivo"
                "AutoDrive • Connesso a $carName" to "$netPart • $voicePart"
            }

            WsClientStatus.CONNECTING ->
                "AutoDrive • Connessione in corso" to "Collegamento a ${state.wifiGatewayIp}..."

            WsClientStatus.RECONNECTING ->
                "AutoDrive • Riconnessione in corso" to "Tentativo #${state.reconnectAttempt.coerceAtLeast(1)} verso $carName..."

            WsClientStatus.DISCONNECTED ->
                "AutoDrive • In attesa del tablet" to "Wi-Fi Direct: ${state.wifiStatus.name}"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_autodrive)
            .setContentTitle(titleText)
            .setContentText(bodyText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Disconnetti",
                stopPendingIntent,
            )
            .build()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AutoDrive Companion Link",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Persistent local Wi-Fi and WebSocket link to AutoDrive Headunit"
        }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val ACTION_START: String = "com.autodrive.phone.action.START"
        const val ACTION_STOP: String = "com.autodrive.phone.action.STOP"
        const val ACTION_START_AUTO_CONNECT: String = "com.autodrive.phone.action.START_AUTO_CONNECT"
        const val ACTION_STOP_AUTO_CONNECT: String = "com.autodrive.phone.action.STOP_AUTO_CONNECT"
        const val ACTION_PROMOTE_MIC_FGS: String = "com.autodrive.phone.action.PROMOTE_MIC_FGS"
        const val EXTRA_SSID: String = "extra_ssid"
        const val EXTRA_PASSPHRASE: String = "extra_passphrase"
        const val EXTRA_HOST_OVERRIDE: String = "extra_host_override"
        const val EXTRA_USE_EXISTING_WIFI: String = "extra_use_existing_wifi"

        private const val TAG: String = "CompanionFgService"
        private const val WIFI_OFF_NOTIFICATION_ID: Int = 4103
        private const val CHANNEL_ID: String = "autodrive_companion_channel"
        private const val NOTIFICATION_ID: Int = 1001
        private const val AUTO_RETRY_INTERVAL_MS: Long = 5_000L
        private const val MAX_AUTO_CONNECT_ATTEMPTS: Int = 18 // 18 * 5s = 90s cold-boot window
        private const val RFCOMM_FALLBACK_TIMEOUT_MS: Long = 2_000L

        fun start(
            context: Context,
            ssid: String? = null,
            passphrase: String? = null,
            hostOverride: String? = null,
            useExistingWifi: Boolean? = null,
        ): Boolean {
            val intent = Intent(context, CompanionForegroundService::class.java).apply {
                action = ACTION_START
                if (ssid != null) putExtra(EXTRA_SSID, ssid)
                if (passphrase != null) putExtra(EXTRA_PASSPHRASE, passphrase)
                if (hostOverride != null) putExtra(EXTRA_HOST_OVERRIDE, hostOverride)
                if (useExistingWifi != null) putExtra(EXTRA_USE_EXISTING_WIFI, useExistingWifi)
            }
            return safeStartForegroundService(context, intent)
        }

        fun startAutoConnect(context: Context): Boolean {
            val intent = Intent(context, CompanionForegroundService::class.java).apply {
                action = ACTION_START_AUTO_CONNECT
            }
            return safeStartForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, CompanionForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }

        fun stopAutoConnect(context: Context) {
            val intent = Intent(context, CompanionForegroundService::class.java).apply {
                action = ACTION_STOP_AUTO_CONNECT
            }
            runCatching { context.startService(intent) }
        }

        fun promoteMicrophoneForeground(context: Context) {
            val intent = Intent(context, CompanionForegroundService::class.java).apply {
                action = ACTION_PROMOTE_MIC_FGS
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        private fun safeStartForegroundService(context: Context, intent: Intent): Boolean {
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (e: Throwable) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    e is ForegroundServiceStartNotAllowedException
                ) {
                    Log.w(TAG, "ForegroundServiceStartNotAllowedException: ${e.message}")
                } else {
                    Log.w(TAG, "Failed to start CompanionForegroundService: ${e.message}")
                }
                false
            }
        }
    }
}
