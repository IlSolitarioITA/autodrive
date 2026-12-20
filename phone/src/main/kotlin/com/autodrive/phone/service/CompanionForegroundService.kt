package com.autodrive.phone.service

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.autodrive.phone.MainActivity
import com.autodrive.phone.PhoneRuntime
import com.autodrive.phone.network.BluetoothSppCredentialClient
import com.autodrive.phone.network.PhoneConnectionState
import com.autodrive.phone.network.WsClientStatus
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class CompanionForegroundService : Service() {

    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + exceptionHandler)
    private lateinit var runtime: PhoneRuntime

    override fun onCreate() {
        super.onCreate()
        runtime = PhoneRuntime.getInstance(applicationContext)
        createNotificationChannel()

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
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP, ACTION_STOP_AUTO_CONNECT -> {
                runCatching { runtime.proxyServer.stop() }
                runCatching { runtime.connector.disconnect() }
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START_AUTO_CONNECT -> {
                startForegroundWithType(buildNotification(runtime.connector.state.value))
                serviceScope.launch(Dispatchers.IO) {
                    runCatching { runtime.proxyServer.stop() }
                    runCatching { runtime.connector.disconnectCleanly() }
                    delay(400L)

                    val sppCreds = BluetoothSppCredentialClient.fetchCredentials(applicationContext)
                    if (sppCreds != null) {
                        runtime.preferences.saveWifiConfig(
                            ssid = sppCreds.ssid,
                            passphrase = sppCreds.pass,
                            hostIpOverride = sppCreds.ip,
                            useExistingWifi = false,
                        )
                        runtime.connector.connect(
                            ssid = sppCreds.ssid,
                            passphrase = sppCreds.pass,
                            hostOverride = sppCreds.ip,
                            useExistingWifi = false,
                        )
                    } else {
                        val saved = runtime.preferences.settings.first()
                        if (saved.wifiSsid.isNotBlank() || saved.useExistingWifi) {
                            runtime.connector.connect(
                                ssid = saved.wifiSsid,
                                passphrase = saved.wifiPassphrase,
                                hostOverride = saved.hostIpOverride,
                                useExistingWifi = saved.useExistingWifi,
                            )
                        }
                    }
                }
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
        runCatching { runtime.proxyServer.stop() }
        runCatching { runtime.connector.disconnect() }
        serviceScope.cancel()
        super.onDestroy()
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
                startForeground(NOTIFICATION_ID, notification, serviceTypes)
            }.onFailure {
                // On Android 14+ background starts, microphone/location FGS types may be restricted;
                // fall back gracefully to connectedDevice so the service never crashes.
                runCatching {
                    startForeground(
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
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val statusText = when (state.wsStatus) {
            WsClientStatus.CONNECTED -> "Connected to ${state.peerName ?: state.wifiGatewayIp}"
            WsClientStatus.CONNECTING -> "Connecting to ${state.wifiGatewayIp}..."
            WsClientStatus.RECONNECTING -> "Reconnecting (attempt #${state.reconnectAttempt})..."
            WsClientStatus.DISCONNECTED -> "Wi-Fi: ${state.wifiStatus.name}"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("AutoDrive Companion")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPendingIntent)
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
        const val EXTRA_SSID: String = "extra_ssid"
        const val EXTRA_PASSPHRASE: String = "extra_passphrase"
        const val EXTRA_HOST_OVERRIDE: String = "extra_host_override"
        const val EXTRA_USE_EXISTING_WIFI: String = "extra_use_existing_wifi"

        private const val TAG: String = "CompanionFgService"
        private const val CHANNEL_ID: String = "autodrive_companion_channel"
        private const val NOTIFICATION_ID: Int = 1001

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
