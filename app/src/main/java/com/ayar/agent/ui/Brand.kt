package com.ayar.agent.ui

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.Look

/**
 * 2.3 visual identity (3.1: Hark-like light/dark canvas, frosted surfaces, line icons): the Nova teal/cyan gradient in dark theme (true-black canvas), Material You (optional, Android 12+), the bundled
 * Vazirmatn font, glassy surfaces and soft coloured shadows. Every colour in the app goes through [color], so the
 * dynamic palette reaches every screen without touching them one by one.
 */
object Brand {
    /** Material You on (setting on and Android 12+). Refreshed by every screen as it is created. */
    @Volatile var dynamic = false
        private set

    fun refresh() {
        dynamic = Look.dynamicActive(runCatching { App.hub.settings.dynamicColor }.getOrDefault(false), Build.VERSION.SDK_INT)
    }

    fun isNight(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    fun color(ctx: Context, id: Int): Int {
        // 5.6: dark theme is always Nova black + teal; Material You dynamic colours apply to the light theme only,
        // so a system purple palette can never bring back the old navy/purple dark look.
        if (dynamic && Build.VERSION.SDK_INT >= 31 && !isNight(ctx)) {
            // 3.1: the canvas, header and composer follow the dynamic neutrals too
            if (id == R.color.header_bg) return withAlpha(dynamicColor(ctx, R.color.bg) ?: ContextCompat.getColor(ctx, id), 0xF2)
            if (id == R.color.accent_soft) return withAlpha(dynamicColor(ctx, R.color.accent) ?: 0, if (isNight(ctx)) 0x33 else 0x26)
            dynamicColor(ctx, id)?.let { return it }
        }
        return ContextCompat.getColor(ctx, id)
    }

    private fun dynamicColor(ctx: Context, id: Int): Int? {
        if (Build.VERSION.SDK_INT < 31) return null
        val res = dynamicRes(id, isNight(ctx)) ?: return null
        return runCatching { ctx.getColor(res) }.getOrNull()
    }

    @RequiresApi(31)
    private fun dynamicRes(id: Int, night: Boolean): Int? = when (id) {
        R.color.accent -> if (night) android.R.color.system_accent1_200 else android.R.color.system_accent1_600
        R.color.grad_start, R.color.avatar_bg -> if (night) android.R.color.system_accent1_700 else android.R.color.system_accent1_600
        R.color.grad_mid -> if (night) android.R.color.system_accent3_700 else android.R.color.system_accent3_600
        R.color.grad_end -> if (night) android.R.color.system_accent2_700 else android.R.color.system_accent2_600
        R.color.user_bubble, R.color.bubble_user -> if (night) android.R.color.system_accent1_800 else android.R.color.system_accent1_100
        R.color.bg, R.color.splash_bg, R.color.bg_top, R.color.bg_bottom -> if (night) android.R.color.system_neutral1_900 else android.R.color.system_neutral1_50
        R.color.surface, R.color.bubble_agent, R.color.composer_bg -> if (night) android.R.color.system_neutral1_800 else android.R.color.system_neutral1_10
        R.color.border, R.color.bubble_agent_border, R.color.ring_track, R.color.outline, R.color.composer_stroke, R.color.glass_stroke ->
            if (night) android.R.color.system_neutral2_700 else android.R.color.system_neutral2_100
        R.color.aurora_1 -> if (night) android.R.color.system_accent1_600 else android.R.color.system_accent1_300
        R.color.aurora_2 -> if (night) android.R.color.system_accent3_600 else android.R.color.system_accent3_300
        R.color.aurora_3 -> if (night) android.R.color.system_accent2_600 else android.R.color.system_accent2_300
        else -> null
    }

    fun withAlpha(c: Int, a: Int): Int = (c and 0x00FFFFFF) or (a shl 24)

    // ---- font ----
    private var font: Typeface? = null
    private var fontTried = false

    /** Vazirmatn (Persian + Latin), loaded once; null if the font cannot be read (then the system font is used). */
    fun font(ctx: Context): Typeface? {
        if (!fontTried) { fontTried = true; font = runCatching { ctx.resources.getFont(R.font.vazirmatn) }.getOrNull() }
        return font
    }

    // ---- window: 3.1 soft gradient canvas, frosted header, calm system bars ----
    fun decorate(a: Activity) {
        val w = a.window
        val night = isNight(a)
        // 5.6: dark canvas is true black (all stops #000000) with only a faint teal glow; light keeps its soft gradient
        // near the top; the header is the same colour as the top of the canvas, so title and content read as one sheet.
        w.setBackgroundDrawable(SoftCanvas(a.color(R.color.bg_top), a.color(R.color.bg), a.color(R.color.bg_bottom),
            a.color(R.color.bg_glow), a.isRtl()))
        a.actionBar?.let { ab ->
            ab.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(a.color(R.color.header_bg)))
            ab.elevation = 0f
        }
        // 2.3.1: edge-to-edge on Android 11+ (Android 15+ forces it anyway): transparent bars over the window
        // background, no grey "contrast" scrim behind 3-button navigation, and the content padded by the real insets
        // in BaseActivity. 3.1: up to Android 14 the status bar gets the frosted header colour, so a list scrolled
        // under it stays legible; Android 15+ ignores the colour and shows the canvas (same as 3.0.1).
        @Suppress("DEPRECATION")
        w.statusBarColor = if (Build.VERSION.SDK_INT >= 30) a.color(R.color.header_bg) else a.color(R.color.bg_top)
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false)
            @Suppress("DEPRECATION")
            w.navigationBarColor = Color.TRANSPARENT
        } else {
            @Suppress("DEPRECATION")
            w.navigationBarColor = a.color(R.color.bg_bottom)
        }
        if (Build.VERSION.SDK_INT >= 29) {
            w.isNavigationBarContrastEnforced = false
            w.isStatusBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= 30) {
            val apply = {
                val c = w.insetsController
                c?.setSystemBarsAppearance(
                    if (InsetMath.lightNavigationIcons(night)) WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS else 0,
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
                // 3.1: dark status icons on the light canvas, light ones in dark mode (the header is no longer a gradient)
                c?.setSystemBarsAppearance(if (night) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
            }
            apply()
            w.decorView.post { apply() } // some skins reset it once the window is attached
        } else if (!night) {
            @Suppress("DEPRECATION")
            w.decorView.systemUiVisibility = w.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR or
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
    }

    /** 2.3.1 hook kept for BaseActivity's inset listener; 3.1's canvas needs no status-bar band any more. */
    @Suppress("UNUSED_PARAMETER")
    fun updateBand(a: Activity, seenTop: Int = 0) = Unit

    /**
     * 3.1 window background: vertical gradient top → middle → bottom plus one soft radial glow near the top on the
     * text side. Opaque, cheap (shaders rebuilt only on size change), nothing animates.
     */
    class SoftCanvas(private val top: Int, private val mid: Int, private val bottom: Int, private val glow: Int,
                     private val rtl: Boolean) : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val g = Paint(Paint.ANTI_ALIAS_FLAG)
        private var sw = -1; private var sh = -1

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return
            if (sw != b.width() || sh != b.height()) {
                sw = b.width(); sh = b.height()
                p.shader = LinearGradient(0f, b.top.toFloat(), 0f, b.bottom.toFloat(), intArrayOf(top, mid, mid, bottom),
                    floatArrayOf(0f, 0.38f, 0.7f, 1f), Shader.TileMode.CLAMP)
                val cx = if (rtl) b.right - b.width() * 0.2f else b.left + b.width() * 0.2f
                val r = maxOf(b.width(), 1) * 0.9f
                g.shader = android.graphics.RadialGradient(cx, b.top + b.height() * 0.08f, r, glow, glow and 0x00FFFFFF, Shader.TileMode.CLAMP)
            }
            canvas.drawRect(b, p)
            canvas.drawRect(b, g)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }
}

fun Context.isRtl(): Boolean = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL

/** The three gradient stops (brand, or Material You when on). */
fun Context.brandColors(): IntArray = intArrayOf(color(R.color.grad_start), color(R.color.grad_mid), color(R.color.grad_end))

/** Gradient starts on the text side, so titles always sit on the deepest colour. */
fun Context.gradientOrientation(): GradientDrawable.Orientation =
    if (isRtl()) GradientDrawable.Orientation.RIGHT_LEFT else GradientDrawable.Orientation.LEFT_RIGHT

fun Context.gradient(radiusDp: Int, orientation: GradientDrawable.Orientation = GradientDrawable.Orientation.TL_BR,
                     colors: IntArray = brandColors()): GradientDrawable =
    GradientDrawable(orientation, colors).apply { cornerRadius = if (radiusDp >= 999) 10_000f else dp(Tok.snapRadius(radiusDp)).toFloat() }

fun Context.gradientOval(colors: IntArray = brandColors()): GradientDrawable =
    GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply { shape = GradientDrawable.OVAL }

/** Ripple on a gradient pill: the primary-action look (main buttons, send). */
fun Context.gradientRipple(radiusDp: Int, orientation: GradientDrawable.Orientation = gradientOrientation()): RippleDrawable =
    RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), gradient(radiusDp, orientation), null)

/**
 * Frosted surface: translucent fill + hairline light edge. Views cannot blur what is behind them, so this is the
 * translucent fallback everywhere (it sits over the soft aurora, which is already blurred by construction).
 */
fun Context.glass(radiusDp: Int = 22): GradientDrawable = GradientDrawable().apply {
    setColor(color(R.color.glass))
    cornerRadius = dp(Tok.snapRadius(radiusDp)).toFloat()
    setStroke(dp(1).coerceAtLeast(1), color(R.color.glass_stroke))
}

/** Soft coloured shadow (Android 9+ tints it; older phones get a neutral one). */
fun View.glow(colorRes: Int = R.color.grad_mid, elevationDp: Int = 6) {
    elevation = context.dp(elevationDp).toFloat()
    if (Build.VERSION.SDK_INT >= 28) {
        val c = context.color(colorRes)
        outlineSpotShadowColor = c
        outlineAmbientShadowColor = c
    }
}
