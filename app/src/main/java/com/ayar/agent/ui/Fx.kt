package com.ayar.agent.ui

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.ayar.agent.R
import com.ayar.agent.data.Look
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * 2.3 motion, without Lottie: everything here is drawn on a Canvas, honours "remove animations"
 * ([Motion.enabled]) and stops drawing frames as soon as it is off screen.
 */

/**
 * Soft "aurora": three large blurred colour blobs that drift very slowly behind the empty chat and onboarding.
 * ~20 fps, and only while attached, shown and animations are on; otherwise one still frame.
 */
class AuroraView(ctx: Context) : View(ctx) {
    private val paints = Array(3) { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val colors = intArrayOf(ctx.color(R.color.aurora_1), ctx.color(R.color.aurora_2), ctx.color(R.color.aurora_3))
    private val alpha = if (Brand.isNight(ctx)) 0x55 else 0x48
    private val m = Matrix()
    private var running = false
    private val start = SystemClock.uptimeMillis() - Random.nextLong(20_000)
    private val frame = Runnable { if (running) { invalidate(); scheduleNext() } }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val r = maxOf(w, h) * 0.55f
        for (i in 0..2) paints[i].shader = RadialGradient(0f, 0f, r,
            intArrayOf(Brand.withAlpha(colors[i], alpha), Brand.withAlpha(colors[i], alpha / 3), Brand.withAlpha(colors[i], 0)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    }

    /** 3.5.1: the glow fades out at the top and bottom edges, so it never ends in a hard line under the header or above the composer. */
    private val edgeFade = Paint().apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN) }

    override fun onDraw(canvas: Canvas) {
        val t = if (Motion.enabled()) (SystemClock.uptimeMillis() - start) / 1000.0 else 0.0
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = maxOf(w, h) * 0.55f
        val layer = canvas.saveLayer(0f, 0f, w, h, null)
        for (i in 0..2) {
            val (fx, fy) = Look.auroraCenter(i, t)
            val sh = paints[i].shader ?: continue
            m.setTranslate((fx * w).toFloat(), (fy * h).toFloat())
            sh.setLocalMatrix(m)
            canvas.drawCircle((fx * w).toFloat(), (fy * h).toFloat(), r, paints[i])
        }
        if (fadeH != h) {
            fadeH = h
            edgeFade.shader = android.graphics.LinearGradient(0f, 0f, 0f, h, intArrayOf(0, -0x1000000, -0x1000000, 0),
                floatArrayOf(0f, 0.22f, 0.8f, 1f), Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, w, h, edgeFade)
        canvas.restoreToCount(layer)
    }
    private var fadeH = -1f

    private fun scheduleNext(): Boolean = postDelayed(frame, 50)

    private fun update() {
        val want = isAttachedToWindow && isShown && Motion.enabled() && windowVisibility == VISIBLE
        if (want == running) return
        running = want
        removeCallbacks(frame)
        if (want) scheduleNext()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); update() }
    override fun onDetachedFromWindow() { running = false; removeCallbacks(frame); super.onDetachedFromWindow() }
    override fun onVisibilityAggregated(isVisible: Boolean) { super.onVisibilityAggregated(isVisible); post { update() } }
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); update() }
}

/** Skeleton rows with a light sweeping across, shown while a list loads (static when animations are off). */
class ShimmerView(ctx: Context, private val rows: Int = 5) : View(ctx) {
    private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ctx.color(R.color.shimmer_base) }
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shineColor = ctx.color(R.color.shimmer_shine)
    private val shineMatrix = Matrix()
    private val path = Path()
    private val rect = RectF()
    private val rowH = ctx.dp(72)
    private val tick = Runnable { if (isShown && Motion.enabled()) { invalidate(); schedule() } }

    init {
        contentDescription = ctx.getString(R.string.loading)
    }

    private fun schedule(): Boolean = postDelayed(tick, 40)

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(wSpec), resolveSize(rowH * rows + context.dp(16), hSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val band = w * 0.45f
        shine.shader = LinearGradient(-band / 2, 0f, band / 2, 0f,
            intArrayOf(Brand.withAlpha(shineColor, 0), shineColor, Brand.withAlpha(shineColor, 0)), null, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val pad = context.dp(16).toFloat()
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        path.reset()
        for (i in 0 until rows) {
            val top = context.dp(8) + i * rowH.toFloat()
            val cy = top + rowH / 2f
            val av = context.dp(20).toFloat()
            val cx = if (rtl) w - pad - av else pad + av
            path.addCircle(cx, cy, av, Path.Direction.CW)
            val x0 = if (rtl) pad + w * 0.18f else cx + av + context.dp(14)
            val x1 = if (rtl) cx - av - context.dp(14) else w - pad - w * 0.18f
            val lineW = (x1 - x0)
            rect.set(if (rtl) x1 - lineW * (0.95f - 0.1f * (i % 3)) else x0, cy - context.dp(14), if (rtl) x1 else x0 + lineW * (0.95f - 0.1f * (i % 3)), cy - context.dp(3))
            path.addRoundRect(rect, rect.height() / 2, rect.height() / 2, Path.Direction.CW)
            rect.set(if (rtl) x1 - lineW * 0.55f else x0, cy + context.dp(4), if (rtl) x1 else x0 + lineW * 0.55f, cy + context.dp(13))
            path.addRoundRect(rect, rect.height() / 2, rect.height() / 2, Path.Direction.CW)
        }
        canvas.drawPath(path, base)
        if (!Motion.enabled()) return
        val phase = (SystemClock.uptimeMillis() % 1400L) / 1400f
        val band = w * 0.45f
        val x = -band + (w + 2 * band) * phase
        shineMatrix.setTranslate(x, 0f)
        shine.shader?.setLocalMatrix(shineMatrix)
        canvas.drawPath(path, shine)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        removeCallbacks(tick)
        if (isVisible) schedule()
    }

    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }
}

/**
 * Download/install progress ring with a gradient sweep and the percentage in the middle. Same knobs as the old
 * horizontal ProgressBar (max, progress, isIndeterminate), so screens swap one for the other.
 */
class ProgressRing(ctx: Context, private val sizeDp: Int = 112) : View(ctx) {
    var max = 1000
    var progress = 0
        set(v) { field = v; animateTo(Look.ringFraction(v, max)) }
    var isIndeterminate = false
        set(v) { if (field != v) { field = v; invalidate(); if (v) spin() } }
    /** Optional label under the percentage (e.g. "۲/۵"). */
    var caption: String? = null
        set(v) { field = v; invalidate() }

    private var shown = 0f
    private var target = 0f
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = ctx.color(R.color.ring_track) }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ctx.color(R.color.text); textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create(Brand.font(ctx) ?: android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ctx.color(R.color.muted); textAlign = Paint.Align.CENTER; typeface = Brand.font(ctx) }
    private val oval = RectF()
    private val fa = ctx.resources.configuration.locales[0].language == "fa"
    private val frame = Runnable { stepFrame() }
    private var lastFrame = 0L

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val s = context.dp(sizeDp)
        setMeasuredDimension(resolveSize(s, wSpec), resolveSize(s, hSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val s = min(w, h).toFloat()
        val stroke = s * 0.085f
        track.strokeWidth = stroke; arc.strokeWidth = stroke
        val cx = w / 2f; val cy = h / 2f; val r = s / 2f - stroke
        oval.set(cx - r, cy - r, cx + r, cy + r)
        arc.shader = SweepGradient(cx, cy, context.brandColors() + context.color(R.color.grad_start), null).also {
            val m = Matrix(); m.setRotate(-90f, cx, cy); it.setLocalMatrix(m)
        }
        text.textSize = s * 0.2f; small.textSize = s * 0.1f
    }

    private fun animateTo(f: Float) {
        target = f
        if (!Motion.enabled()) { shown = f; invalidate(); return }
        stepFrame()
    }

    private fun spin() { removeCallbacks(frame); postOnAnimation(frame) }

    private fun stepFrame() {
        removeCallbacks(frame)
        if (isIndeterminate) {
            invalidate()
            if (isShown && Motion.enabled()) postOnAnimationDelayed(frame, 16)
            return
        }
        shown += (target - shown) * 0.18f
        if (kotlin.math.abs(target - shown) < 0.002f) shown = target
        invalidate()
        if (shown != target && isShown) postOnAnimationDelayed(frame, 16)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawArc(oval, 0f, 360f, false, track)
        val cx = width / 2f; val cy = height / 2f
        if (isIndeterminate) {
            val t = if (Motion.enabled()) (SystemClock.uptimeMillis() % 1200L) / 1200f else 0f
            canvas.save(); canvas.rotate(360f * t, cx, cy)
            canvas.drawArc(oval, -90f, 100f, false, arc)
            canvas.restore()
        } else {
            if (shown > 0f) canvas.drawArc(oval, -90f, 360f * shown, false, arc)
            val pct = (target * 100).toInt()
            val label = if (fa) toFaDigits(pct.toString()) + "٪" else "$pct%"
            val y = cy - (text.descent() + text.ascent()) / 2 - if (caption != null) small.textSize * 0.45f else 0f
            canvas.drawText(label, cx, y, text)
            caption?.let { canvas.drawText(it, cx, y + small.textSize * 1.6f, small) }
            contentDescription = label
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible && isIndeterminate) spin() else if (!isVisible) removeCallbacks(frame)
    }

    override fun onDetachedFromWindow() { removeCallbacks(frame); super.onDetachedFromWindow() }

    companion object {
        fun toFaDigits(s: String): String = buildString { for (c in s) append(if (c in '0'..'9') '۰' + (c - '0') else c) }
    }
}

/**
 * Small celebration when something long finishes: a check that pops in and a short burst of confetti, over the
 * whole screen, never blocking touches. With animations off: just the haptic and the spoken announcement.
 */
object Celebrate {
    fun burst(a: Activity, message: CharSequence) {
        if (a.isFinishing || a.isDestroyed) return
        val content = a.findViewById<ViewGroup>(android.R.id.content) ?: return
        Motion.haptic(content, done = true)
        content.announceForAccessibility(message)
        if (!Motion.enabled()) return
        if (content.findViewWithTag<View>(TAG) != null) return
        val v = ConfettiView(a).apply { tag = TAG }
        content.addView(v, FrameLayout.LayoutParams(-1, -1))
    }

    private const val TAG = "armanx_confetti"

    private class ConfettiView(ctx: Context) : View(ctx) {
        private val start = SystemClock.uptimeMillis()
        private val dur = 1700L
        private val rnd = Random(SystemClock.uptimeMillis())
        private val palette = intArrayOf(ctx.color(R.color.aurora_1), ctx.color(R.color.aurora_2), ctx.color(R.color.aurora_3),
            0xFFFBBF24.toInt(), ctx.color(R.color.grad_start))
        private class Bit(var x: Float, var y: Float, val vx: Float, var vy: Float, val rot: Float, val vr: Float, val c: Int, val w: Float, val h: Float)
        private var bits: List<Bit> = emptyList()
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG)
        private val check = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = 0xFFFFFFFF.toInt()
        }
        private val checkPath = Path()
        private val measure = android.graphics.PathMeasure()
        private val seg = Path()

        init {
            isClickable = false; isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            val d = context.resources.displayMetrics.density
            bits = List(70) {
                val ang = rnd.nextDouble(-PI * 0.95, -PI * 0.05)
                val speed = (rnd.nextFloat() * 900 + 500) * d / 1000f
                Bit(w / 2f, h * 0.42f, (cos(ang) * speed).toFloat(), (sin(ang) * speed).toFloat(), rnd.nextFloat() * 360, rnd.nextFloat() * 0.6f - 0.3f,
                    palette[it % palette.size], (6 + rnd.nextFloat() * 5) * d, (3 + rnd.nextFloat() * 3) * d)
            }
            val r = min(w, h) * 0.11f
            val cx = w / 2f; val cy = h * 0.42f
            checkPath.reset()
            checkPath.moveTo(cx - r * 0.45f, cy + r * 0.02f)
            checkPath.lineTo(cx - r * 0.1f, cy + r * 0.36f)
            checkPath.lineTo(cx + r * 0.5f, cy - r * 0.3f)
            measure.setPath(checkPath, false)
            check.strokeWidth = r * 0.17f
            ring.shader = LinearGradient(cx - r, cy - r, cx + r, cy + r, context.brandColors(), null, Shader.TileMode.CLAMP)
        }

        override fun onDraw(canvas: Canvas) {
            val t = SystemClock.uptimeMillis() - start
            if (t > dur) { (parent as? ViewGroup)?.post { (parent as? ViewGroup)?.removeView(this) }; return }
            val g = 0.0022f * resources.displayMetrics.density
            val fade = if (t > dur - 400) (dur - t) / 400f else 1f
            for (b in bits) {
                val x = b.x + b.vx * t
                val y = b.y + b.vy * t + 0.5f * g * t * t
                p.color = b.c; p.alpha = (255 * fade).toInt()
                canvas.save(); canvas.rotate(b.rot + b.vr * t, x, y)
                canvas.drawRect(x - b.w / 2, y - b.h / 2, x + b.w / 2, y + b.h / 2, p)
                canvas.restore()
            }
            // check badge: pops in (0–350 ms, overshoot), draws its tick (250–650 ms), fades with the confetti
            val cx = width / 2f; val cy = height * 0.42f
            val r = min(width, height) * 0.11f
            val pop = (t / 350f).coerceIn(0f, 1f)
            val s = overshoot(pop)
            ring.alpha = (255 * fade).toInt(); check.alpha = ring.alpha
            canvas.drawCircle(cx, cy, r * s, ring)
            val draw = ((t - 250) / 400f).coerceIn(0f, 1f)
            if (draw > 0f) {
                seg.reset(); measure.getSegment(0f, measure.length * draw, seg, true)
                canvas.drawPath(seg, check)
            }
            postInvalidateOnAnimation()
        }

        private fun overshoot(x: Float): Float { val k = 2.2f; val y = x - 1; return y * y * ((k + 1) * y + k) + 1 }

    }
}
