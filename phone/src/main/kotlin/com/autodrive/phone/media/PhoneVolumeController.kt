package com.autodrive.phone.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.protocol.AutoMessage
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Bidirectional media volume controller on `:phone` (AudioManager.STREAM_MUSIC).
 * Controls Bluetooth A2DP audio volume directly on the phone in real time without
 * being blocked by car headunit MCUs.
 */
class PhoneVolumeController(
    context: Context,
    private val connector: DualNetworkConnector,
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    @Volatile
    var headunitVolumeLevel: Int = 0
        private set

    @Volatile
    var headunitMaxVolume: Int = 15
        private set

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == VOLUME_CHANGED_ACTION) {
                scope.launch { pushCurrentVolume() }
            }
        }
    }

    init {
        registerVolumeReceiver()

        scope.launch {
            connector.state
                .map { it.wsStatus == WsClientStatus.CONNECTED }
                .distinctUntilChanged()
                .collect { connected ->
                    if (connected) {
                        pushCurrentVolume()
                    }
                }
        }

        scope.launch {
            connector.incomingMessages.collect { message ->
                when (message) {
                    is AutoMessage.SetVolume -> applyVolume(message.level)
                    is AutoMessage.VolumeState -> {
                        headunitMaxVolume = message.max.coerceAtLeast(1)
                        headunitVolumeLevel = message.level.coerceIn(0, headunitMaxVolume)
                    }
                    else -> Unit
                }
            }
        }
    }

    private suspend fun applyVolume(targetLevel: Int) {
        val max = readMaxVolume()
        val clamped = targetLevel.coerceIn(0, max)
        runCatching {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, clamped, 0)
        }
        pushCurrentVolume()
    }

    private suspend fun pushCurrentVolume() {
        val level = readVolume()
        val max = readMaxVolume()
        connector.send(AutoMessage.VolumeState(level = level, max = max))
    }

    private fun readVolume(): Int {
        return runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }
            .getOrDefault(0)
            .coerceAtLeast(0)
    }

    private fun readMaxVolume(): Int {
        return runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }
            .getOrDefault(15)
            .coerceAtLeast(1)
    }

    private fun registerVolumeReceiver() {
        val filter = IntentFilter(VOLUME_CHANGED_ACTION)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(volumeReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appContext.registerReceiver(volumeReceiver, filter)
            }
        }
    }

    companion object {
        private const val VOLUME_CHANGED_ACTION: String = "android.media.VOLUME_CHANGED_ACTION"
    }
}
