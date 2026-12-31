package com.autodrive.phone.voice

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import com.autodrive.phone.service.CompanionForegroundService

/**
 * Transparent micro-Activity used to acquire a valid foreground microphone FGS token on Android 12-15
 * when AutoDrive connects to the car while the phone screen is locked.
 *
 * Requires SYSTEM_ALERT_WINDOW ("Appare in alto"). Immediately promotes CompanionForegroundService
 * with FOREGROUND_SERVICE_TYPE_MICROPHONE, resumes OpenWakeWordManager, and finishes after 350ms
 * with zero transition animation.
 */
class VoiceWakeBootstrapActivity : Activity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val finishRunnable = Runnable {
        if (!isFinishing && !isDestroyed) {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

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

        CompanionForegroundService.promoteMicrophoneForeground(applicationContext)
        mainHandler.postDelayed(finishRunnable, BOOTSTRAP_HOLD_MS)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(finishRunnable)
        super.onDestroy()
    }

    companion object {
        private const val BOOTSTRAP_HOLD_MS: Long = 350L
    }
}
