package com.fx.jarvis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.sin

/** The floating Jarvis orb. All calls must come from the main thread. */
class Bubble(private val context: Context, private val onDismiss: () -> Unit) {
    private var hiddenUntil = 0L
    private var root: View? = null
    private var label: TextView? = null
    private var orb: OrbView? = null
    private var manager: WindowManager? = null

    fun show(text: String) {
        if (SystemClock.uptimeMillis() < hiddenUntil) return
        if (root == null) attach()
        label?.text = text
    }

    /** Gets out of the way so it is not in a screenshot. */
    fun blink() {
        hiddenUntil = SystemClock.uptimeMillis() + 1500
        hide()
    }

    fun level(rms: Float) {
        orb?.target = (rms / 10f).coerceIn(0f, 1f)
    }

    fun hide() {
        root?.let { runCatching { manager?.removeView(it) } }
        root = null
        label = null
        orb = null
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    @Suppress("DEPRECATION")
    private fun attach() {
        val access = JarvisAccess.instance
        val host: Context = access ?: context
        val type = when {
            access != null -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            Settings.canDrawOverlays(context) -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else -> return
        }
        context.getSystemService(PowerManager::class.java).newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "jarvis:bubble").acquire(8000)

        val style = OrbStyle.saved(context)
        val newOrb = style.create(host)
        val newLabel = TextView(host).apply {
            setTextColor(Color.parseColor("#F2F2F7"))
            textSize = 15f
            gravity = Gravity.CENTER
            maxLines = 8
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val card = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(12), dp(20), dp(18))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F20B0B0D"))
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), style.accent)
            }
            addView(newOrb, LinearLayout.LayoutParams(dp(150), dp(150)))
            addView(newLabel)
            setOnClickListener { hide(); onDismiss() }
        }
        val params = WindowManager.LayoutParams(
            dp(300), WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(48)
        }
        val windows = host.getSystemService(WindowManager::class.java)
        runCatching {
            windows.addView(card, params)
            manager = windows
            root = card
            label = newLabel
            orb = newOrb
        }
    }
}
