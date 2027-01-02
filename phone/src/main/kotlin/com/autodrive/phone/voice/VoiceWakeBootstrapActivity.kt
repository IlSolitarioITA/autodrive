package com.autodrive.phone.voice

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import com.autodrive.phone.PhoneRuntime
import com.autodrive.phone.service.CompanionForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Transparent micro-Activity used to acquire a valid foreground microphone FGS token on Android 12-15
 * when AutoDrive connects to the car while the phone screen is locked.
 *
 * Modes:
 * 1. Default (`EXTRA_START_SPEECH = false`): promotes CompanionForegroundService with
 *    FOREGROUND_SERVICE_TYPE_MICROPHONE and holds foreground focus until OpenWakeWordManager
 *    reads its first non-zero, un-silenced AudioRecord buffer (hard safety timeout 1800ms).
 * 2. Speech retry (`EXTRA_START_SPEECH = true`): holds foreground focus for the full duration
 *    of a lockscreen SpeechRecognizer utterance, finishing automatically once speech completes.
 */
class VoiceWakeBootstrapActivity : Activity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var waitJob: Job? = null

    private val finishSafelyRunnable = Runnable { finishCleanly() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val runtime = PhoneRuntime.getInstance(applicationContext)
        val startSpeech = intent?.getBooleanExtra(EXTRA_START_SPEECH, false) == true

        if (startSpeech) {
            // Hold foreground focus for the entire lockscreen SpeechRecognizer session (max 12s safety).
            mainHandler.postDelayed(finishSafelyRunnable, SPEECH_BOOTSTRAP_MAX_WAIT_MS)
            runtime.remoteMicStreamer.startSpeechFromForegroundBootstrap {
                mainHandler.post { finishCleanly() }
            }
        } else {
            runtime.wakeWordManager.markBootstrapStarted()
            CompanionForegroundService.promoteMicrophoneForeground(applicationContext)

            // Wait until AudioRecord actually produces a non-zero un-silenced buffer, or 1800ms max.
            waitJob = activityScope.launch {
                withTimeoutOrNull(BOOTSTRAP_MAX_WAIT_MS) {
                    runtime.wakeWordManager.micVerifiedActive.first { it }
                }
                runtime.wakeWordManager.onBootstrapFinished()
                finishCleanly()
            }
        }
    }

    private fun finishCleanly() {
        if (!isFinishing && !isDestroyed) {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(finishSafelyRunnable)
        waitJob?.cancel()
        activityScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_START_SPEECH: String = "extra_start_speech"
        private const val BOOTSTRAP_MAX_WAIT_MS: Long = 1_800L
        private const val SPEECH_BOOTSTRAP_MAX_WAIT_MS: Long = 12_000L
    }
}
