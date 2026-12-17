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
    private var orb: Orb? = null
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

        val newOrb = Orb(host)
        val newLabel = TextView(host).apply {
            setTextColor(Color.parseColor("#F5E6B3"))
            textSize = 16f
            gravity = Gravity.CENTER
            maxLines = 3
        }
        val card = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(12), dp(20), dp(18))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F20B0B0D"))
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), Color.parseColor("#D4AF37"))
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

    /** Glowing gold core with counter-rotating arcs that swell with your voice. */
    private class Orb(context: Context) : View(context) {
        var target = 0f
        private var level = 0f
        private val gold = Color.parseColor("#D4AF37")
        private val core = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val oval = RectF()

        override fun onDraw(canvas: Canvas) {
            val t = SystemClock.uptimeMillis() / 1000f
            level += (target - level) * 0.2f
            val cx = width / 2f
            val cy = height / 2f
            val unit = width / 2f
            val radius = unit * (0.34f + 0.04f * sin(t * 3f) + 0.14f * level)

            core.shader = RadialGradient(cx, cy, radius * 1.6f,
                intArrayOf(Color.WHITE, gold, Color.TRANSPARENT),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, radius * 1.6f, core)

            for (ring in 0..2) {
                val r = unit * (0.64f + ring * 0.13f) + unit * 0.05f * level
                oval.set(cx - r, cy - r, cx + r, cy + r)
                line.color = gold
                line.alpha = 255 - ring * 70
                line.strokeWidth = unit * (0.028f - ring * 0.006f)
                val spin = t * (90f - ring * 25f) * if (ring % 2 == 0) 1f else -1f
                for (arc in 0..2) canvas.drawArc(oval, spin + arc * 120f, 70f - ring * 10f, false, line)
            }
            postInvalidateOnAnimation()
        }
    }
}
