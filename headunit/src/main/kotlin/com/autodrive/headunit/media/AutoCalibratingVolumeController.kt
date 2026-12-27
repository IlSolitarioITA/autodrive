package com.autodrive.headunit.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/**
 * Auto-calibrating local car headunit volume controller (`AudioManager.STREAM_MUSIC`).
 *
 * Many Android car headunit MCUs report a nominal `getStreamMaxVolume()` of 15 even though
 * the physical rotary/steering-wheel MCU scale goes up to 20, 30, 40, or more.
 *
 * Strategy:
 * 1. At startup, reads `audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)`, inspects
 *    common MCU system properties (`persist.sys.max_volume`, `sys.max_volume`,
 *    `ro.config.media_vol_steps`, `persist.car.max_volume`) via safe reflection, and loads any
 *    previously calibrated maximum from `SharedPreferences`.
 * 2. Listens to `android.media.VOLUME_CHANGED_ACTION` (`EXTRA_VOLUME_STREAM_VALUE` /
 *    `EXTRA_PREV_VOLUME_STREAM_VALUE`) and `Settings.System` changes: whenever the MCU reports
 *    a higher value than the known max, automatically updates and persists `maxVolume`.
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
    private var lastObservedVolume: Int = 0

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != VOLUME_CHANGED_ACTION) return
            val streamType = intent.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, AudioManager.STREAM_MUSIC)
            if (streamType != AudioManager.STREAM_MUSIC) return

            val newVal = intent.getIntExtra(EXTRA_VOLUME_STREAM_VALUE, -1)
            val prevVal = intent.getIntExtra(EXTRA_PREV_VOLUME_STREAM_VALUE, -1)
            val observedMax = maxOf(newVal, prevVal)
            if (observedMax > calibratedMaxVolume) {
                updateCalibratedMax(observedMax)
            }
            val current = if (newVal >= 0) newVal else readVolume()
            lastObservedVolume = current.coerceAtLeast(0)
            onVolumeChanged(lastObservedVolume, calibratedMaxVolume)
        }
    }

    private val volumeContentObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            super.onChange(selfChange)
            val current = readVolume()
            if (current > calibratedMaxVolume) {
                updateCalibratedMax(current)
            }
            lastObservedVolume = current
            onVolumeChanged(current, calibratedMaxVolume)
        }
    }

    init {
        calibratedMaxVolume = detectInitialMaxVolume()
        lastObservedVolume = readVolume()
        if (lastObservedVolume > calibratedMaxVolume) {
            updateCalibratedMax(lastObservedVolume)
        }
        registerObservers()
    }

    fun readVolume(): Int {
        val current = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }
            .getOrDefault(lastObservedVolume)
            .coerceAtLeast(0)
        if (current > calibratedMaxVolume) {
            updateCalibratedMax(current)
        }
        lastObservedVolume = current
        return current
    }

    fun readMaxVolume(): Int = calibratedMaxVolume.coerceAtLeast(1)

    fun setVolume(targetLevel: Int): Pair<Int, Int> {
        val maxVol = readMaxVolume()
        val clamped = targetLevel.coerceIn(0, maxVol)
        val before = readVolume()
        if (clamped != before) {
            runCatching {
                audioManager.setStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    clamped,
                    AudioManager.FLAG_SHOW_UI,
                )
            }
            // Fallback for car headunit MCUs that ignore direct setStreamVolume calls:
            // step the volume using adjustStreamVolume with FLAG_SHOW_UI.
            val afterSet = readVolume()
            if (afterSet != clamped) {
                val diff = clamped - afterSet
                val direction = if (diff > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                val steps = kotlin.math.abs(diff).coerceAtMost(maxVol)
                repeat(steps) {
                    runCatching {
                        audioManager.adjustStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            direction,
                            AudioManager.FLAG_SHOW_UI,
                        )
                    }
                }
            }
        }
        val finalVol = readVolume().takeIf { it == clamped } ?: clamped
        lastObservedVolume = finalVol
        val updatedMax = readMaxVolume()
        onVolumeChanged(finalVol, updatedMax)
        return finalVol to updatedMax
    }

    fun volumeUp(): Pair<Int, Int> = setVolume(readVolume() + 1)

    fun volumeDown(): Pair<Int, Int> = setVolume(readVolume() - 1)

    private fun detectInitialMaxVolume(): Int {
        val apiMax = runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }
            .getOrDefault(15)
            .coerceAtLeast(1)
        val savedMax = prefs.getInt(KEY_CALIBRATED_MAX_VOLUME, apiMax).coerceAtLeast(1)
        val sysPropMax = readMcuMaxVolumeFromSystemProperties() ?: 1
        val best = maxOf(apiMax, savedMax, sysPropMax).coerceIn(1, 100)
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
        private const val PREFS_NAME: String = "headunit_volume_calibration"
        private const val KEY_CALIBRATED_MAX_VOLUME: String = "calibrated_max_volume"
        private const val VOLUME_CHANGED_ACTION: String = "android.media.VOLUME_CHANGED_ACTION"
        private const val EXTRA_VOLUME_STREAM_TYPE: String = "android.media.EXTRA_VOLUME_STREAM_TYPE"
        private const val EXTRA_VOLUME_STREAM_VALUE: String = "android.media.EXTRA_VOLUME_STREAM_VALUE"
        private const val EXTRA_PREV_VOLUME_STREAM_VALUE: String = "android.media.EXTRA_PREV_VOLUME_STREAM_VALUE"

        private val MCU_MAX_VOLUME_SYSPROPS: List<String> = listOf(
            "persist.sys.max_volume",
            "sys.max_volume",
            "ro.config.media_vol_steps",
            "persist.car.max_volume",
        )
    }
}
