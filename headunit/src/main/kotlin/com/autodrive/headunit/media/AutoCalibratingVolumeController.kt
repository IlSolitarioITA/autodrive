package com.autodrive.headunit.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LocalVolumeState(
    val currentVolume: Int = 0,
    val maxVolume: Int = 15,
    val minVolume: Int = 0,
)

/**
 * Auto-calibrating local car headunit volume controller (`AudioManager.STREAM_MUSIC`).
 *
 * Exclusively owns the tablet/MCU volume state exposed via [volumeState] so the headunit UI
 * always matches the exact number shown in the car's top status bar (never overwritten by phone volume).
 */
class AutoCalibratingVolumeController(
    context: Context,
    private val onVolumeChanged: (currentVolume: Int, maxVolume: Int) -> Unit,
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var calibratedMaxVolume: Int = 15

    @Volatile
    private var minStreamVolume: Int = 0

    @Volatile
    private var lastObservedVolume: Int = 0

    private val _volumeState = MutableStateFlow(LocalVolumeState())
    val volumeState: StateFlow<LocalVolumeState> = _volumeState.asStateFlow()

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != VOLUME_CHANGED_ACTION) return
            val streamType = intent.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, AudioManager.STREAM_MUSIC)
            val newVal = intent.getIntExtra(EXTRA_VOLUME_STREAM_VALUE, -1)
            val prevVal = intent.getIntExtra(EXTRA_PREV_VOLUME_STREAM_VALUE, -1)

            if (streamType != AudioManager.STREAM_MUSIC) {
                // Ignore non-media streams like ring/alarm/notification unless it looks like a custom MCU stream.
                val isStandardNonMediaStream = streamType == AudioManager.STREAM_RING ||
                    streamType == AudioManager.STREAM_ALARM ||
                    streamType == AudioManager.STREAM_NOTIFICATION ||
                    streamType == AudioManager.STREAM_SYSTEM ||
                    streamType == AudioManager.STREAM_VOICE_CALL ||
                    streamType == AudioManager.STREAM_DTMF
                if (isStandardNonMediaStream || newVal !in 0..100) return
                Log.d(TAG, "MCU non-standard streamType=$streamType value=$newVal prev=$prevVal")
            }

            val observedMax = maxOf(newVal, prevVal)
            if (observedMax > calibratedMaxVolume) {
                updateCalibratedMax(observedMax)
            }
            val current = if (newVal >= 0) newVal else readVolume()
            publishState(current.coerceAtLeast(minStreamVolume))
        }
    }

    private val volumeContentObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            super.onChange(selfChange)
            val current = readVolume()
            publishState(current)
        }
    }

    init {
        minStreamVolume = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC) }
                .getOrDefault(0)
                .coerceAtLeast(0)
        } else {
            0
        }
        calibratedMaxVolume = detectInitialMaxVolume()
        val initialVol = readVolume()
        publishState(initialVol, notifyCallback = false)
        registerObservers()
    }

    fun readVolume(): Int {
        val current = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }
            .getOrDefault(lastObservedVolume)
            .coerceAtLeast(minStreamVolume)
        if (current > calibratedMaxVolume) {
            updateCalibratedMax(current)
        }
        lastObservedVolume = current
        return current
    }

    fun readMaxVolume(): Int = calibratedMaxVolume.coerceAtLeast(1)

    fun setVolume(targetLevel: Int): Pair<Int, Int> {
        val maxVol = readMaxVolume()
        val clamped = targetLevel.coerceIn(minStreamVolume, maxVol)
        val before = readVolume()
        if (clamped != before) {
            runCatching {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, clamped, 0)
            }
            // Fallback for car headunit MCUs that ignore direct setStreamVolume calls:
            val afterSet = readVolume()
            if (afterSet != clamped) {
                val diff = clamped - afterSet
                val direction = if (diff > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                val steps = kotlin.math.abs(diff).coerceAtMost(maxVol)
                repeat(steps) {
                    runCatching {
                        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
                    }
                }
            }
        }
        // Always re-read the real effective value applied by Android/MCU so UI matches the car's top bar.
        val actualVol = readVolume()
        val updatedMax = readMaxVolume()
        publishState(actualVol)
        return actualVol to updatedMax
    }

    fun volumeUp(): Pair<Int, Int> {
        runCatching {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
        }
        val actualVol = readVolume()
        val updatedMax = readMaxVolume()
        publishState(actualVol)
        return actualVol to updatedMax
    }

    fun volumeDown(): Pair<Int, Int> {
        runCatching {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
        }
        val actualVol = readVolume()
        val updatedMax = readMaxVolume()
        publishState(actualVol)
        return actualVol to updatedMax
    }

    private fun publishState(currentVol: Int, notifyCallback: Boolean = true) {
        val safeVol = currentVol.coerceAtLeast(minStreamVolume)
        if (safeVol > calibratedMaxVolume) {
            updateCalibratedMax(safeVol)
        }
        lastObservedVolume = safeVol
        val maxVol = calibratedMaxVolume.coerceAtLeast(1)
        val next = LocalVolumeState(
            currentVolume = safeVol,
            maxVolume = maxVol,
            minVolume = minStreamVolume,
        )
        val changed = _volumeState.value != next
        _volumeState.value = next
        if (notifyCallback && changed) {
            onVolumeChanged(safeVol, maxVol)
        }
    }

    private fun detectInitialMaxVolume(): Int {
        val apiMax = runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }
            .getOrDefault(15)
            .coerceAtLeast(1)
        val savedMax = prefs.getInt(KEY_CALIBRATED_MAX_VOLUME, apiMax).coerceAtLeast(1)
        val sysPropMax = readMcuMaxVolumeFromSystemProperties() ?: 1
        val settingsMax = readMcuMaxVolumeFromSettings() ?: 1
        val best = maxOf(apiMax, savedMax, sysPropMax, settingsMax).coerceIn(1, 100)
        Log.d(TAG, "Initial max volume probe: api=$apiMax saved=$savedMax sysProp=$sysPropMax settings=$settingsMax -> best=$best")
        if (best > savedMax) {
            prefs.edit().putInt(KEY_CALIBRATED_MAX_VOLUME, best).apply()
        }
        return best
    }

    private fun updateCalibratedMax(newMax: Int) {
        val safeMax = newMax.coerceIn(1, 100)
        if (safeMax > calibratedMaxVolume) {
            calibratedMaxVolume = safeMax
            prefs.edit().putInt(KEY_CALIBRATED_MAX_VOLUME, safeMax).apply()
            Log.d(TAG, "Auto-calibrated new headunit maxVolume=$safeMax")
        }
    }

    private fun readMcuMaxVolumeFromSystemProperties(): Int? {
        return runCatching {
            val clazz = Class.forName("android.os.SystemProperties")
            val getMethod = clazz.getMethod("get", String::class.java, String::class.java)
            var best: Int? = null
            for (key in MCU_MAX_VOLUME_SYSPROPS) {
                val raw = (getMethod.invoke(null, key, "") as? String)?.trim().orEmpty()
                val parsed = raw.toIntOrNull()?.takeIf { it in 10..100 }
                if (parsed != null && (best == null || parsed > best)) {
                    best = parsed
                }
            }
            best
        }.getOrNull()
    }

    private fun readMcuMaxVolumeFromSettings(): Int? {
        var best: Int? = null
        fun probeTable(uri: Uri) {
            runCatching {
                appContext.contentResolver.query(
                    uri,
                    arrayOf("name", "value"),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    val nameIdx = cursor.getColumnIndex("name")
                    val valIdx = cursor.getColumnIndex("value")
                    if (nameIdx < 0 || valIdx < 0) return@use
                    while (cursor.moveToNext()) {
                        val key = cursor.getString(nameIdx)?.lowercase().orEmpty()
                        if (key.contains("max_vol") || key.contains("volume_music_max") || key.contains("vol_max")) {
                            val parsed = cursor.getString(valIdx)?.trim()?.toIntOrNull()?.takeIf { it in 10..100 }
                            if (parsed != null && (best == null || parsed > best!!)) {
                                best = parsed
                            }
                        }
                    }
                }
            }
        }
        probeTable(Settings.System.CONTENT_URI)
        probeTable(Settings.Global.CONTENT_URI)
        return best
    }

    private fun registerObservers() {
        val filter = IntentFilter(VOLUME_CHANGED_ACTION)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(volumeReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appContext.registerReceiver(volumeReceiver, filter)
            }
        }
        runCatching {
            appContext.contentResolver.registerContentObserver(
                Settings.System.CONTENT_URI,
                true,
                volumeContentObserver,
            )
        }
    }

    companion object {
        private const val TAG: String = "AutoDrive-VOLUME"
        private const val PREFS_NAME: String = "headunit_volume_calibration"
        private const val KEY_CALIBRATED_MAX_VOLUME: String = "calibrated_max_volume"
        private const val VOLUME_CHANGED_ACTION: String = "android.media.VOLUME_CHANGED_ACTION"
        private const val EXTRA_VOLUME_STREAM_TYPE: String = "android.media.EXTRA_VOLUME_STREAM_TYPE"
        private const val EXTRA_VOLUME_STREAM_VALUE: String = "android.media.EXTRA_VOLUME_STREAM_VALUE"
        private const val EXTRA_PREV_VOLUME_STREAM_VALUE: String = "android.media.EXTRA_PREV_VOLUME_STREAM_VALUE"

        private val MCU_MAX_VOLUME_SYSPROPS: List<String> = listOf(
            "persist.sys.max_volume",
            "sys.max_volume",
            "ro.qf.max_volume",
            "persist.qf.max_volume",
            "persist.car.max_volume",
            "ro.config.media_vol_steps",
        )
    }
}
