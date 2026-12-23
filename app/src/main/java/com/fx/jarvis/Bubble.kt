package com.fx.jarvis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The floating Jarvis orb. No card behind it: the orb floats on the screen with live captions underneath.
 * It can shrink into a small draggable orb. All calls must come from the main thread.
 */
class Bubble(
    private val context: Context,
    private val onDismiss: () -> Unit,
    private val onTap: () -> Unit,
    private val onChat: () -> Unit,
) {
    private val prefs = context.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private var hiddenUntil = 0L
    private var root: View? = null
    private var caption: TextView? = null
    private var orb: OrbView? = null
    private var manager: WindowManager? = null
    private var mini = false
    private var state = OrbState.IDLE

    /** True when he chose to keep the small orb on screen between conversations. */
    private var docked: Boolean
        get() = prefs.getBoolean("docked", false)
        set(v) { prefs.edit().putBoolean("docked", v).apply() }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    /** Shows the full orb with this caption. */
    fun show(text: String) {
        if (SystemClock.uptimeMillis() < hiddenUntil) return
        if (root == null || mini) { detach(); attach(false) }
        caption?.text = text
    }

    /** Karaoke-style caption: the part already spoken is bright, the rest is dim. */
    fun speaking(text: String, spokenEnd: Int) {
        if (root == null || mini) return
        val span = SpannableString(text)
        val end = spokenEnd.coerceIn(0, text.length)
        span.setSpan(ForegroundColorSpan(Color.parseColor("#9AA0B4")), end, text.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        caption?.text = span
    }

    fun setState(next: OrbState) {
        state = next
        orb?.state = next
    }

    fun level(rms: Float) {
        orb?.target = (rms / 10f).coerceIn(0f, 1f)
    }

    /** Gets out of the way so it is not in a screenshot. */
    fun blink() {
        hiddenUntil = SystemClock.uptimeMillis() + 1500
        detach()
    }

    /** Conversation finished: go back to the small orb if he docked it, otherwise disappear. */
    fun rest() {
        if (docked) { detach(); attach(true) } else hide()
    }

    /** Called when Jarvis starts: shows the small orb straight away if he left it docked. */
    fun restoreDock() {
        if (docked && root == null) attach(true)
    }

    fun hide() {
        detach()
    }

    private fun detach() {
        root?.let { runCatching { manager?.removeView(it) } }
        root = null; caption = null; orb = null
    }

    private fun windowType(): Int? {
        val access = JarvisAccess.instance
        return when {
            access != null -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            Settings.canDrawOverlays(context) -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else -> null
        }
    }

    @Suppress("DEPRECATION")
    private fun attach(small: Boolean) {
        val type = windowType() ?: return
        val host: Context = JarvisAccess.instance ?: context
        if (!small) {
            context.getSystemService(PowerManager::class.java).newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "jarvis:bubble").acquire(8000)
        }
        mini = small
        val style = OrbStyle.saved(context)
        val newOrb = style.create(host).also { it.state = if (small) OrbState.IDLE else state }
        val windows = host.getSystemService(WindowManager::class.java)

        if (small) {
            val size = dp(60)
            val holder = FrameLayout(host).apply { addView(newOrb, FrameLayout.LayoutParams(size, size)) }
            val params = WindowManager.LayoutParams(size, size, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT).apply {
                gravity = Gravity.TOP or Gravity.START
                x = prefs.getInt("dock_x", context.resources.displayMetrics.widthPixels - size - dp(12))
                y = prefs.getInt("dock_y", context.resources.displayMetrics.heightPixels / 2)
            }
            var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false; var longPressed = false
            val longPress = Runnable { longPressed = true; hide(); docked = false; onDismiss() }
            holder.setOnTouchListener { _, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX; downY = e.rawY; startX = params.x; startY = params.y
                        moved = false; longPressed = false
                        main.postDelayed(longPress, 900)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - downX; val dy = e.rawY - downY
                        if (moved || dx * dx + dy * dy > dp(8) * dp(8)) {
                            moved = true
                            main.removeCallbacks(longPress)
                            params.x = (startX + dx).toInt(); params.y = (startY + dy).toInt()
                            runCatching { windows.updateViewLayout(holder, params) }
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        main.removeCallbacks(longPress)
                        if (moved) prefs.edit().putInt("dock_x", params.x).putInt("dock_y", params.y).apply()
                        else if (!longPressed) onTap()
                    }
                    MotionEvent.ACTION_CANCEL -> main.removeCallbacks(longPress)
                }
                true
            }
            runCatching { windows.addView(holder, params); manager = windows; root = holder; orb = newOrb }
            return
        }

        val text = TextView(host).apply {
            setTextColor(Color.parseColor("#F2F2F7"))
            textSize = 17f
            gravity = Gravity.CENTER
            maxLines = 7
            ellipsize = android.text.TextUtils.TruncateAt.END
            setShadowLayer(dp(6).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val buttons = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(IconButton(host, IconButton.MINIMIZE) { docked = true; rest() }, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(IconButton(host, IconButton.CHAT) { onChat() }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(18); marginEnd = dp(18) })
            addView(IconButton(host, IconButton.CLOSE) { docked = false; hide(); onDismiss() }, LinearLayout.LayoutParams(dp(44), dp(44)))
        }
        val column = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(12), 0, dp(12), dp(10))
            addView(newOrb, LinearLayout.LayoutParams(dp(190), dp(190)))
            addView(text, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        }
        val params = WindowManager.LayoutParams(dp(340), WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(36)
        }
        runCatching { windows.addView(column, params); manager = windows; root = column; caption = text; orb = newOrb }
    }
}

/** Small round icon button drawn with paths, so no image files or emoji are needed. */
class IconButton(context: Context, private val kind: Int, private val action: () -> Unit) : View(context) {
    companion object { const val MINIMIZE = 0; const val CHAT = 1; const val CLOSE = 2 }

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.parseColor("#55FFFFFF") }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#33000000") }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    init { setOnClickListener { action() } }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val u = w / 44f
        ring.strokeWidth = u; ink.strokeWidth = 2.2f * u
        canvas.drawCircle(w / 2, h / 2, w / 2 - u, fill)
        canvas.drawCircle(w / 2, h / 2, w / 2 - u, ring)
        val p = Path()
        when (kind) {
            MINIMIZE -> { p.moveTo(14 * u, 17 * u); p.lineTo(22 * u, 26 * u); p.lineTo(30 * u, 17 * u) }
            CLOSE -> { p.moveTo(15 * u, 15 * u); p.lineTo(29 * u, 29 * u); p.moveTo(29 * u, 15 * u); p.lineTo(15 * u, 29 * u) }
            else -> { // speech bubble
                p.moveTo(14 * u, 16 * u); p.lineTo(30 * u, 16 * u); p.lineTo(30 * u, 27 * u)
                p.lineTo(21 * u, 27 * u); p.lineTo(15 * u, 32 * u); p.lineTo(15 * u, 27 * u); p.lineTo(14 * u, 27 * u); p.close()
            }
        }
        canvas.drawPath(p, ink)
    }
}
