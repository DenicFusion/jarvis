package com.fx.jarvis

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** The floating popup styles. The chosen one is stored under "orb_style". */
enum class OrbStyle(val id: String, val label: String, val accent: Int) {
    CORE("core", "Core", Color.parseColor("#3DDCFF")),
    NEBULA("nebula", "Nebula", Color.parseColor("#C04DFF")),
    GLASS("glass", "Glass", Color.parseColor("#7FE8FF")),
    HUD("hud", "HUD", Color.parseColor("#19E3FF")),
    PLASMA("plasma", "Plasma", Color.parseColor("#FF6A3D")),
    AURORA("aurora", "Aurora", Color.parseColor("#3DFFB0")),
    GOLD("gold", "Gold", Color.parseColor("#D4AF37"));

    fun create(context: Context): OrbView = when (this) {
        CORE -> CoreOrb(context)
        NEBULA -> NebulaOrb(context)
        GLASS -> GlassOrb(context)
        HUD -> HudOrb(context)
        PLASMA -> PlasmaOrb(context)
        AURORA -> AuroraOrb(context)
        GOLD -> GoldOrb(context)
    }

    companion object {
        fun from(id: String?): OrbStyle = values().firstOrNull { it.id == id } ?: CORE

        fun saved(context: Context): OrbStyle = from(
            context.getSharedPreferences("jarvis", Context.MODE_PRIVATE).getString("orb_style", null))

        fun save(context: Context, style: OrbStyle) {
            context.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                .edit().putString("orb_style", style.id).apply()
        }
    }
}

/** What the orb is doing. Every orb style reacts to it. */
enum class OrbState { IDLE, LISTENING, THINKING, SPEAKING, ACTING }

/** Base for every orb: animates itself by state, and swells with `target` (0..1, your voice level) while listening. */
abstract class OrbView(context: Context) : View(context) {
    /** Set true for a self-animated preview that needs no microphone. */
    var demo = false
    var target = 0f
    var state = OrbState.IDLE
    protected var level = 0f
    protected val density = context.resources.displayMetrics.density
    private var clock = 0f
    private var lastFrame = 0L

    init { setLayerType(LAYER_TYPE_SOFTWARE, null) } // needed for the soft glows

    protected abstract fun render(canvas: Canvas, t: Float)

    final override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrame == 0L) 0.016f else ((now - lastFrame) / 1000f).coerceAtMost(0.1f)
        lastFrame = now
        val wall = now / 1000f
        val speed = when (state) {
            OrbState.THINKING -> 2.2f
            OrbState.ACTING -> 2.8f
            OrbState.SPEAKING -> 1.5f
            OrbState.LISTENING -> 1.2f
            OrbState.IDLE -> 0.8f
        }
        clock += dt * speed
        val drive = if (demo) {
            0.35f + 0.35f * sin(wall * 2.2f)
        } else when (state) {
            OrbState.IDLE -> 0.10f + 0.06f * sin(wall * 1.4f)
            OrbState.LISTENING -> maxOf(target, 0.18f)
            OrbState.THINKING -> 0.30f + 0.22f * sin(wall * 7f)
            OrbState.SPEAKING -> 0.30f + 0.32f * abs(sin(wall * 3.3f)) * abs(sin(wall * 1.9f + 0.7f))
            OrbState.ACTING -> 0.75f
        }
        level += (drive - level) * 0.2f
        render(canvas, clock)
        postInvalidateOnAnimation()
    }

    protected fun stroke(width: Float, blur: Float = 0f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = width
        if (blur > 0f) maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
    }

    protected fun fill(blur: Float = 0f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        if (blur > 0f) maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
    }

    /** A wobbling closed curve around (cx, cy). */
    protected fun wobble(path: Path, cx: Float, cy: Float, radius: Float,
                         lobes: IntArray, amps: FloatArray, speeds: FloatArray, t: Float) {
        path.reset()
        val steps = 72
        for (i in 0..steps) {
            val a = (i.toFloat() / steps) * 2f * PI.toFloat()
            var r = 1f
            for (k in lobes.indices) r += amps[k] * sin(lobes[k] * a + t * speeds[k])
            val rr = radius * r
            val x = cx + rr * cos(a)
            val y = cy + rr * sin(a)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
    }

    protected fun spin(shader: Shader, cx: Float, cy: Float, degrees: Float) {
        val m = Matrix()
        m.postRotate(degrees, cx, cy)
        shader.setLocalMatrix(m)
    }
}

/** Glossy morphing blob: cyan, blue and magenta light around a deep blue core. */
class NebulaOrb(context: Context) : OrbView(context) {
    private val path = Path()
    private val glow = stroke(0f, 18f * density)
    private val rim = stroke(0f, 3f * density)
    private val body = fill()
    private val shine = stroke(0f, 4f * density)
    private val oval = RectF()
    private val colors = intArrayOf(
        Color.parseColor("#22F0F5"), Color.parseColor("#3B6BFF"),
        Color.parseColor("#FF2BD6"), Color.parseColor("#3B6BFF"), Color.parseColor("#22F0F5"))

    override fun render(canvas: Canvas, t: Float) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = width * 0.28f * (1f + 0.10f * level)
        wobble(path, cx, cy, radius, intArrayOf(3, 5, 2), floatArrayOf(0.07f, 0.045f, 0.04f + 0.08f * level),
            floatArrayOf(1.3f, -1.7f, 1.0f), t)

        val sweep = SweepGradient(cx, cy, colors, null)
        spin(sweep, cx, cy, t * 45f)
        glow.shader = sweep; glow.strokeWidth = width * 0.075f
        canvas.drawPath(path, glow)

        body.shader = RadialGradient(cx - radius * 0.1f, cy + radius * 0.25f, radius * 1.15f,
            intArrayOf(Color.parseColor("#6A63FF"), Color.parseColor("#2C3BB0"), Color.parseColor("#101A66")),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        canvas.drawPath(path, body)

        rim.shader = sweep; rim.strokeWidth = width * 0.03f
        canvas.drawPath(path, rim)

        shine.color = Color.WHITE; shine.alpha = 210; shine.strokeWidth = width * 0.022f
        val r = radius * 0.96f
        oval.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(oval, 195f + 20f * sin(t * 0.8f), 38f, false, shine)
    }
}

/** A soap-bubble sphere with a rainbow rim and slow glints. */
class GlassOrb(context: Context) : OrbView(context) {
    private val body = fill()
    private val rimGlow = stroke(0f, 8f * density)
    private val rim = stroke(0f, 1.5f * density)
    private val glint = stroke(0f, 2f * density)
    private val oval = RectF()
    private val colors = intArrayOf(
        Color.parseColor("#7FE8FF"), Color.parseColor("#FF7AD9"), Color.parseColor("#FFD27A"),
        Color.parseColor("#8AA0FF"), Color.parseColor("#7FE8FF"))

    override fun render(canvas: Canvas, t: Float) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = width * 0.30f * (1f + 0.07f * level + 0.015f * sin(t * 2f))

        body.shader = RadialGradient(cx, cy, radius,
            intArrayOf(Color.parseColor("#05FFFFFF"), Color.parseColor("#14BFE9FF"), Color.parseColor("#55FFFFFF")),
            floatArrayOf(0f, 0.7f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, radius, body)

        val sweep = SweepGradient(cx, cy, colors, null)
        spin(sweep, cx, cy, t * 30f)
        rimGlow.shader = sweep; rimGlow.strokeWidth = width * 0.04f; rimGlow.alpha = 170
        canvas.drawCircle(cx, cy, radius, rimGlow)
        rim.shader = sweep; rim.strokeWidth = width * 0.014f
        canvas.drawCircle(cx, cy, radius, rim)

        glint.color = Color.WHITE
        oval.set(cx - radius * 0.82f, cy - radius * 0.82f, cx + radius * 0.82f, cy + radius * 0.82f)
        glint.alpha = 230; glint.strokeWidth = width * 0.026f
        canvas.drawArc(oval, 205f, 40f, false, glint)
        glint.alpha = 120; glint.strokeWidth = width * 0.014f
        canvas.drawArc(oval, 20f, 22f, false, glint)
        val swirl = radius * (0.55f + 0.05f * level)
        oval.set(cx - swirl, cy - swirl, cx + swirl, cy + swirl)
        glint.alpha = 90; glint.strokeWidth = width * 0.012f
        canvas.drawArc(oval, t * 60f, 80f, false, glint)
        canvas.drawArc(oval, t * 60f + 180f, 80f, false, glint)
    }
}

/** Cyan targeting rings with a sweeping tick dial. */
class HudOrb(context: Context) : OrbView(context) {
    private val cyan = Color.parseColor("#19E3FF")
    private val pale = Color.parseColor("#BDF6FF")
    private val arc = stroke(0f, 1.5f * density)
    private val tick = stroke(0f)
    private val core = fill()
    private val oval = RectF()

    override fun render(canvas: Canvas, t: Float) {
        val cx = width / 2f
        val cy = height / 2f
        val unit = width / 2f

        val coreR = unit * (0.17f + 0.05f * sin(t * 3f) + 0.10f * level)
        core.shader = RadialGradient(cx, cy, coreR * 2.2f,
            intArrayOf(Color.WHITE, cyan, Color.TRANSPARENT), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, coreR * 2.2f, core)

        // Tick dial: a bright head sweeps around and fades behind it.
        val dial = unit * 0.62f
        val head = (t * 120f) % 360f
        tick.strokeWidth = unit * 0.016f
        for (i in 0 until 72) {
            val deg = i * 5f
            var behind = head - deg
            if (behind < 0f) behind += 360f
            tick.color = if (behind < 90f) pale else cyan
            tick.alpha = (60 + 195 * (1f - behind / 360f)).toInt().coerceIn(40, 255)
            val a = Math.toRadians(deg.toDouble())
            val inner = dial - unit * (if (i % 6 == 0) 0.09f else 0.05f)
            canvas.drawLine(cx + inner * cos(a).toFloat(), cy + inner * sin(a).toFloat(),
                cx + dial * cos(a).toFloat(), cy + dial * sin(a).toFloat(), tick)
        }

        // Two counter-rotating arc rings.
        for (ring in 0..1) {
            val r = unit * (0.80f + ring * 0.13f) + unit * 0.04f * level
            oval.set(cx - r, cy - r, cx + r, cy + r)
            arc.color = if (ring == 0) cyan else pale
            arc.alpha = 255 - ring * 80
            arc.strokeWidth = unit * (0.03f - ring * 0.01f)
            val spin = t * (70f + ring * 30f) * if (ring == 0) 1f else -1f
            for (part in 0..3) canvas.drawArc(oval, spin + part * 90f, 55f - ring * 15f, false, arc)
        }
    }
}

/** A sphere wrapped in glowing red-orange ribbons. */
class PlasmaOrb(context: Context) : OrbView(context) {
    private val base = fill()
    private val ribbon = stroke(0f)
    private val ribbonGlow = stroke(0f, 7f * density)
    private val rim = stroke(0f, 4f * density)
    private val oval = RectF()
    private val colors = intArrayOf(
        Color.parseColor("#FF3B30"), Color.parseColor("#FF9A3D"), Color.parseColor("#FFE08A"),
        Color.parseColor("#FF9A3D"), Color.parseColor("#FF3B30"))

    override fun render(canvas: Canvas, t: Float) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = width * 0.29f * (1f + 0.08f * level)

        base.shader = RadialGradient(cx, cy, radius,
            intArrayOf(Color.parseColor("#5A1020"), Color.parseColor("#3A0A1A"), Color.parseColor("#1A0610")),
            floatArrayOf(0f, 0.7f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, radius, base)

        val sweep = SweepGradient(cx, cy, colors, null)
        spin(sweep, cx, cy, t * 50f)
        for (i in 0..3) {
            canvas.save()
            val dir = if (i % 2 == 0) 1f else -1f
            canvas.rotate(t * (22f + i * 9f) * dir + i * 45f, cx, cy)
            val squash = 0.45f + 0.25f * sin(t * (0.9f + i * 0.3f) + i) + 0.2f * level
            oval.set(cx - radius, cy - radius * squash, cx + radius, cy + radius * squash)
            ribbonGlow.shader = sweep; ribbonGlow.strokeWidth = width * 0.03f; ribbonGlow.alpha = 150
            canvas.drawOval(oval, ribbonGlow)
            ribbon.shader = sweep; ribbon.strokeWidth = width * 0.012f
            canvas.drawOval(oval, ribbon)
            canvas.restore()
        }
        rim.shader = sweep; rim.strokeWidth = width * 0.02f; rim.alpha = 200
        canvas.drawCircle(cx, cy, radius, rim)
    }
}

/** Layered blue, cyan and green ribbons circling a dark centre. */
class AuroraOrb(context: Context) : OrbView(context) {
    private val path = Path()
    private val line = stroke(0f)
    private val glow = stroke(0f, 8f * density)
    private val layers = arrayOf(
        Color.parseColor("#2F6BFF"), Color.parseColor("#19E3FF"), Color.parseColor("#5CFF6A"))

    override fun render(canvas: Canvas, t: Float) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = width * 0.27f
        for (i in layers.indices) {
            val amp = 0.10f + 0.07f * i + 0.22f * level
            wobble(path, cx, cy, radius * (1f - 0.05f * i),
                intArrayOf(3 + i, 5 + i), floatArrayOf(amp, amp * 0.5f),
                floatArrayOf((1.2f + i * 0.5f) * if (i % 2 == 0) 1f else -1f, 1.9f), t)
            glow.color = layers[i]; glow.alpha = 150; glow.strokeWidth = width * 0.035f
            canvas.drawPath(path, glow)
            line.color = layers[i]; line.strokeWidth = width * 0.012f
            canvas.drawPath(path, line)
        }
    }
}

/** The original gold core with counter-rotating arcs. */
class GoldOrb(context: Context) : OrbView(context) {
    private val gold = Color.parseColor("#D4AF37")
    private val core = fill()
    private val line = stroke(0f)
    private val oval = RectF()

    override fun render(canvas: Canvas, t: Float) {
        val cx = width / 2f
        val cy = height / 2f
        val unit = width / 2f
        val radius = unit * (0.34f + 0.04f * sin(t * 3f) + 0.14f * level)
        core.shader = RadialGradient(cx, cy, radius * 1.6f,
            intArrayOf(Color.WHITE, gold, Color.TRANSPARENT), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, radius * 1.6f, core)
        for (ring in 0..2) {
            val r = unit * (0.64f + ring * 0.13f) + unit * 0.05f * level
            oval.set(cx - r, cy - r, cx + r, cy + r)
            line.color = gold
            line.alpha = 255 - ring * 70
            line.strokeWidth = unit * (0.028f - ring * 0.006f)
            val spin = t * (90f - ring * 25f) * if (ring % 2 == 0) 1f else -1f
            for (part in 0..2) canvas.drawArc(oval, spin + part * 120f, 70f - ring * 10f, false, line)
        }
    }
}


/** The app icon as a living orb: glowing core, two tilted energy rings and a pink spark. */
class CoreOrb(context: Context) : OrbView(context) {
    private val glow = fill()
    private val core = fill()
    private val spot = fill()
    private val spark = fill(3f * density)
    private val ringA = stroke(2.4f * density, 2f * density)
    private val ringB = stroke(2.1f * density, 2f * density)
    private val oval = RectF()

    private fun ring(canvas: Canvas, cx: Float, cy: Float, big: Float, deg: Float, paint: Paint) {
        canvas.save()
        canvas.rotate(deg, cx, cy)
        oval.set(cx - big, cy - big * 0.37f, cx + big, cy + big * 0.37f)
        canvas.drawOval(oval, paint)
        canvas.restore()
    }

    override fun render(canvas: Canvas, t: Float) {
        val cx = width / 2f
        val cy = height / 2f
        val r = width * 0.19f * (1f + 0.12f * level)
        val big = r * 1.55f

        val reach = r * (2.3f + 0.6f * level)
        glow.shader = RadialGradient(cx, cy, reach,
            intArrayOf(Color.argb((110 + 100 * level).toInt().coerceAtMost(220), 124, 92, 255), Color.TRANSPARENT),
            floatArrayOf(0.35f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, reach, glow)

        val degA = -28f + t * 22f
        val degB = 32f - t * 15f
        ringA.color = Color.argb(215, 95, 227, 255)
        ringB.color = Color.argb(190, 192, 123, 255)
        ring(canvas, cx, cy, big, degA, ringA)
        ring(canvas, cx, cy, big, degB, ringB)

        core.shader = RadialGradient(cx - r * 0.25f, cy - r * 0.3f, r * 1.45f,
            intArrayOf(Color.parseColor("#F2FDFF"), Color.parseColor("#3DDCFF"), Color.parseColor("#3D6BFF"), Color.parseColor("#9B3DFF")),
            floatArrayOf(0f, 0.3f, 0.7f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r, core)
        spot.color = Color.argb(110, 255, 255, 255)
        canvas.drawCircle(cx - r * 0.3f, cy - r * 0.32f, r * 0.27f, spot)

        // the spark travels along the first ring
        val a = t * 1.7f
        val ex = big * cos(a)
        val ey = big * 0.37f * sin(a)
        val rad = Math.toRadians(degA.toDouble())
        val px = cx + (ex * cos(rad) - ey * sin(rad)).toFloat()
        val py = cy + (ex * sin(rad) + ey * cos(rad)).toFloat()
        spark.color = Color.parseColor("#FF5FD2")
        canvas.drawCircle(px, py, r * 0.14f, spark)
    }
}
