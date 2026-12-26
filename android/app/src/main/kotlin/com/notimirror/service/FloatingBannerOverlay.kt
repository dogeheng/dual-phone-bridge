package com.notimirror.service

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.notimirror.MainActivity
import com.notimirror.R

private const val TAG = "FloatingBannerOverlay"

/**
 * Displays a sleek cyber-minimalist real-time floating banner at the top of the screen
 * whenever an iPhone message or call arrives, bypassing Samsung One UI heads-up suppression.
 */
class FloatingBannerOverlay(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var currentView: View? = null
    private var dismissRunnable: Runnable? = null

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    fun show(appName: String, title: String, body: String, durationMs: Long = 5_000L) {
        if (!canDrawOverlays()) return

        mainHandler.post {
            removeCurrentView()
            try {
                val view = LayoutInflater.from(context).inflate(R.layout.overlay_cyber_banner, null)
                view.findViewById<TextView>(R.id.overlay_app).text = "IPHONE // ${appName.uppercase()}"
                val titleView = view.findViewById<TextView>(R.id.overlay_title)
                val bodyView = view.findViewById<TextView>(R.id.overlay_body)

                if (title.isNotBlank()) {
                    titleView.visibility = View.VISIBLE
                    titleView.text = title
                } else {
                    titleView.visibility = View.GONE
                }

                if (body.isNotBlank()) {
                    bodyView.visibility = View.VISIBLE
                    bodyView.text = body
                } else {
                    bodyView.visibility = View.GONE
                }

                view.findViewById<View>(R.id.overlay_dismiss).setOnClickListener {
                    removeCurrentView()
                }
                view.setOnClickListener {
                    removeCurrentView()
                    val openIntent = Intent(context, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    }
                    context.startActivity(openIntent)
                }

                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = 90
                }

                windowManager.addView(view, params)
                currentView = view

                val runnable = Runnable { removeCurrentView() }
                dismissRunnable = runnable
                mainHandler.postDelayed(runnable, durationMs)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to show floating banner overlay", e)
            }
        }
    }

    fun dismiss() {
        mainHandler.post { removeCurrentView() }
    }

    private fun removeCurrentView() {
        dismissRunnable?.let { mainHandler.removeCallbacks(it) }
        dismissRunnable = null
        currentView?.let { v ->
            try {
                windowManager.removeView(v)
            } catch (_: Exception) {
            }
        }
        currentView = null
    }
}
