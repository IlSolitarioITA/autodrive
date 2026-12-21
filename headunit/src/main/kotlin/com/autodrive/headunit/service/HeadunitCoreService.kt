package com.autodrive.headunit.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.autodrive.headunit.HeadunitRuntime
import com.autodrive.headunit.MainActivity
import com.autodrive.headunit.data.WifiHostMode
import com.autodrive.headunit.network.ConnectionState
import com.autodrive.headunit.network.ServerStatus
import com.autodrive.headunit.network.WifiHostState
import com.autodrive.headunit.network.WifiHostStatus
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.DeviceRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class HeadunitCoreService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var runtime: HeadunitRuntime

    private val needsPlayUnlockAfterDisconnect = AtomicBoolean(true)
    private val unlockedForConfirmedCarBt = AtomicBoolean(false)
    private var observersAttached = false
    private var wifiLock: WifiManager.WifiLock? = null

    @Suppress("DEPRECATION")
    private fun acquireHeadunitWifiLock() {
        runCatching {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                wifiLock = wm?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "AutoDrive:HeadunitWifiLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        }
    }

    private fun releaseHeadunitWifiLock() {
        runCatching {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        runtime = HeadunitRuntime.getInstance(applicationContext)
        createNotificationChannel()
        attachServiceObservers()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                releaseHeadunitWifiLock()
                runtime.btSppServer.stop()
                runtime.wifiHostManager.stop()
                runtime.server.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_STOP_WIFI -> {
                startForegroundWithType(
                    buildNotification(
                        runtime.wifiHostManager.state.value,
                        runtime.server.connectionState.value,
                    ),
                )
                runtime.wifiHostManager.stop()
                return START_STICKY
            }

            ACTION_STOP_SERVER -> {
                startForegroundWithType(
                    buildNotification(
                        runtime.wifiHostManager.state.value,
                        runtime.server.connectionState.value,
                    ),
                )
                runtime.server.stop()
                return START_STICKY
            }

            ACTION_START_WIFI -> {
                startForegroundWithType(
                    buildNotification(
                        runtime.wifiHostManager.state.value,
                        runtime.server.connectionState.value,
                    ),
                )
                val modeName = intent.getStringExtra(EXTRA_WIFI_MODE)
                val mode = WifiHostMode.entries.firstOrNull { it.name == modeName }
                    ?: runtime.wifiHostManager.getPreferredHostMode()
                runtime.wifiHostManager.start(mode)
                return START_STICKY
            }

            ACTION_START_SERVER -> {
                startForegroundWithType(
                    buildNotification(
                        runtime.wifiHostManager.state.value,
                        runtime.server.connectionState.value,
                    ),
                )
                runtime.server.start()
                return START_STICKY
            }

            else -> {
                startForegroundWithType(
                    buildNotification(
                        runtime.wifiHostManager.state.value,
                        runtime.server.connectionState.value,
                    ),
                )
                runtime.btAudioManager.startMonitoring(MainActivity::class.java)
                acquireHeadunitWifiLock()
                runtime.server.start()
                runtime.btSppServer.start()
                if (runtime.wifiHostManager.hasRequiredPermissions() &&
                    runtime.wifiHostManager.state.value.status == WifiHostStatus.STOPPED
                ) {
                    runtime.wifiHostManager.start(runtime.wifiHostManager.getPreferredHostMode())
                }
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        releaseHeadunitWifiLock()
        runtime.btSppServer.stop()
        runtime.wifiHostManager.stop()
        runtime.server.stop()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun attachServiceObservers() {
        if (observersAttached) return
        observersAttached = true

        serviceScope.launch {
            combine(
                runtime.wifiHostManager.state,
                runtime.server.connectionState,
            ) { wifi, server -> wifi to server }
                .collect { (wifi, server) ->
                    updateNotification(wifi, server)
                    if (server.status != ServerStatus.CONNECTED) {
                        needsPlayUnlockAfterDisconnect.set(true)
                        unlockedForConfirmedCarBt.set(false)
                    }
                }
        }

        serviceScope.launch {
            runtime.server.connectionState
                .map { it.peerIp }
                .distinctUntilChanged()
                .collect { peerIp ->
                    val hostIp = runtime.wifiHostManager.state.value.hostAddress
                    if (!peerIp.isNullOrBlank() &&
                        peerIp != hostIp &&
                        peerIp != WifiHostState.DEFAULT_P2P_HOST_IP
                    ) {
                        runtime.tabletProxyManager.onPhoneIpDetected(peerIp)
                    }
                }
        }

        // Smart MCU Bluetooth unlock:
        // 1) Right after the phone completes the WebSocket Handshake (without locking 10m cooldown if carBT isn't true yet)
        // 2) Again as soon as Heartbeat confirms carBluetoothConnected == true while WS is connected
        // 3) Or when the first PLAYING MediaState arrives after a disconnection
        serviceScope.launch {
            runtime.server.incomingMessages.collect { message ->
                when (message) {
                    is AutoMessage.Handshake -> {
                        if (message.role == DeviceRole.PHONE) {
                            val carBtReady = runtime.server.connectionState.value.peerCarBluetoothConnected
                            if (carBtReady) {
                                unlockedForConfirmedCarBt.set(true)
                            }
                            runtime.btAudioManager.unlockMcuAudioChannel(
                                returnToActivity = MainActivity::class.java,
                                force = false,
                                carBtConfirmed = carBtReady,
                            )
                        }
                    }

                    is AutoMessage.Heartbeat -> {
                        if (message.carBluetoothConnected == true &&
                            runtime.server.connectionState.value.status == ServerStatus.CONNECTED &&
                            unlockedForConfirmedCarBt.compareAndSet(false, true)
                        ) {
                            runtime.btAudioManager.unlockMcuAudioChannel(
                                returnToActivity = MainActivity::class.java,
                                force = false,
                                carBtConfirmed = true,
                            )
                        }
                    }

                    is AutoMessage.MediaState -> {
                        if (message.isPlaying && needsPlayUnlockAfterDisconnect.compareAndSet(true, false)) {
                            val carBtReady = runtime.server.connectionState.value.peerCarBluetoothConnected
                            if (carBtReady) {
                                unlockedForConfirmedCarBt.set(true)
                            }
                            runtime.btAudioManager.unlockMcuAudioChannel(
                                returnToActivity = MainActivity::class.java,
                                force = false,
                                carBtConfirmed = carBtReady,
                            )
                        }
                    }

                    else -> Unit
                }
            }
        }
    }

    private fun startForegroundWithType(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(wifiState: WifiHostState, serverState: ConnectionState) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(wifiState, serverState))
    }

    private fun buildNotification(
        wifiState: WifiHostState,
        serverState: ConnectionState,
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val wifiLabel = when (wifiState.status) {
            WifiHostStatus.ACTIVE -> wifiState.ssid ?: wifiState.mode.name
            WifiHostStatus.STARTING -> "Avvio Wi-Fi..."
            WifiHostStatus.ERROR -> "Errore Wi-Fi"
            WifiHostStatus.STOPPED -> "Wi-Fi fermo"
        }
        val wsLabel = when (serverState.status) {
            ServerStatus.CONNECTED -> "Connesso: ${serverState.peerName ?: "Telefono"}"
            ServerStatus.LISTENING -> "In ascolto :${serverState.port}"
            ServerStatus.STOPPED -> "Server fermo"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("AutoDrive Headunit")
            .setContentText("$wsLabel • $wifiLabel")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .build()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AutoDrive Headunit Core",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Mantiene attivi Wi-Fi locale e server WebSocket in background"
        }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(channel)
    }

    companion object {
        @Volatile
        var isMainActivityResumed: Boolean = false
            private set

        fun setMainActivityResumed(resumed: Boolean) {
            isMainActivityResumed = resumed
        }

        const val ACTION_START: String = "com.autodrive.headunit.action.START_CORE"
        const val ACTION_STOP: String = "com.autodrive.headunit.action.STOP_CORE"
        const val ACTION_START_WIFI: String = "com.autodrive.headunit.action.START_WIFI"
        const val ACTION_STOP_WIFI: String = "com.autodrive.headunit.action.STOP_WIFI"
        const val ACTION_START_SERVER: String = "com.autodrive.headunit.action.START_SERVER"
        const val ACTION_STOP_SERVER: String = "com.autodrive.headunit.action.STOP_SERVER"
        const val EXTRA_WIFI_MODE: String = "extra_wifi_mode"

        private const val CHANNEL_ID: String = "autodrive_headunit_core_channel"
        private const val NOTIFICATION_ID: Int = 2001

        fun start(context: Context) {
            val intent = Intent(context, HeadunitCoreService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startWifiHost(context: Context, mode: WifiHostMode) {
            val intent = Intent(context, HeadunitCoreService::class.java).apply {
                action = ACTION_START_WIFI
                putExtra(EXTRA_WIFI_MODE, mode.name)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopWifiHost(context: Context) {
            val intent = Intent(context, HeadunitCoreService::class.java).apply {
                action = ACTION_STOP_WIFI
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startServer(context: Context) {
            val intent = Intent(context, HeadunitCoreService::class.java).apply {
                action = ACTION_START_SERVER
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopServer(context: Context) {
            val intent = Intent(context, HeadunitCoreService::class.java).apply {
                action = ACTION_STOP_SERVER
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, HeadunitCoreService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
