package com.autodrive.headunit.navigation

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.autodrive.headunit.HeadunitRuntime
import com.autodrive.headunit.MainActivity
import kotlin.math.abs

class QuickReturnOverlayService : Service() {

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            removeOverlay()
            stopSelf()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (overlayView == null) {
            showOverlay()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        removeOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun showOverlay() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val density = resources.displayMetrics.density
        val padH = (14 * density).toInt()
        val padV = (10 * density).toInt()
        val radius = 26f * density

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6141923"))
                cornerRadius = radius
                setStroke((1.5f * density).toInt(), Color.parseColor("#5B9CFF"))
            }
        }

        val returnBtn = TextView(this).apply {
            text = "AutoDrive"
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding((10 * density).toInt(), (6 * density).toInt(), (10 * density).toInt(), (6 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2C5EFF"))
                cornerRadius = 18f * density
            }
            setOnClickListener {
                val returnIntent = Intent(this@QuickReturnOverlayService, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    )
                }
                startActivity(returnIntent)
                removeOverlay()
                stopSelf()
            }
        }

        val spacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams((10 * density).toInt(), 1)
        }

        val nextBtn = TextView(this).apply {
            text = "⏭"
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding((12 * density).toInt(), (6 * density).toInt(), (12 * density).toInt(), (6 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#263244"))
                cornerRadius = 18f * density
            }
            setOnClickListener {
                HeadunitRuntime.getInstance(applicationContext).mediaRepository.skipNext()
            }
        }

        container.addView(returnBtn)
        container.addView(spacer)
        container.addView(nextBtn)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (24 * density).toInt()
            y = (120 * density).toInt()
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    false
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 6 || abs(dy) > 6) {
                        params.x = initialX + dx
                        params.y = initialY + dy
                        runCatching { wm.updateViewLayout(container, params) }
                        true
                    } else {
                        false
                    }
                }

                else -> false
            }
        }

        runCatching {
            wm.addView(container, params)
            overlayView = container
        }
    }

    private fun removeOverlay() {
        val view = overlayView ?: return
        overlayView = null
        runCatching { windowManager?.removeView(view) }
    }

    companion object {
        private const val ACTION_SHOW = "com.autodrive.headunit.overlay.SHOW"
        private const val ACTION_HIDE = "com.autodrive.headunit.overlay.HIDE"

        fun show(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, QuickReturnOverlayService::class.java).apply {
                action = ACTION_SHOW
            }
            runCatching { context.startService(intent) }
        }

        fun hide(context: Context) {
            val intent = Intent(context, QuickReturnOverlayService::class.java).apply {
                action = ACTION_HIDE
            }
            runCatching { context.startService(intent) }
        }
    }
}
