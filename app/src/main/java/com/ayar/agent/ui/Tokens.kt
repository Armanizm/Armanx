package com.ayar.agent.ui

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import com.ayar.agent.R

/**
 * 3.5.1 design tokens: one layer system, one corner scale, one stroke colour, one padding grid. Every shared helper
 * (cards, group cards, pills, composer, header, sheets) takes its values from here, so screens stay consistent.
 * Documented in docs/3.5.1-notes.md («نشانه‌های طراحی»).
 *
 * Layers (back to front): canvas gradient (Brand.SoftCanvas) → surface cards (translucent, flat, hairline outline)
 * → raised elements (composer, bottom bar: opaque, 2dp shadow) → floating elements (FAB, jump pill: 6dp).
 */
object Tok {
    // corner radius scale (dp)
    const val R_S = 12     // small: code blocks, inner tags, menu rows
    const val R_M = 16     // medium: list rows, tool cards, bubbles' inner parts
    const val R_L = 24     // large: cards, header card, composer, sheets
    const val PILL = 999   // chips, pills, round buttons

    /**
     * Any radius asked for by older code lands on the scale: ≤4 stays (hairline bars), 5–13 → 12, 14–19 → 16,
     * 20–30 → 24, more → pill. One place, so no screen can drift off the scale again.
     */
    fun snapRadius(r: Int): Int = when {
        r <= 4 -> r
        r < 14 -> R_S
        r < 20 -> R_M
        r <= 30 -> R_L
        else -> PILL
    }

    // spacing (8dp grid; 4 for hairline nudges only)
    const val PAD = 16     // card inner padding
    const val GAP = 8      // gap between siblings
    const val GAP_L = 16   // gap between groups / screen side margin

    // elevation (dp)
    const val ELEV_SURFACE = 0
    const val ELEV_RAISED = 2
    const val ELEV_FLOAT = 6

    // composer
    const val SEND = 48    // round send / stop
    const val ICON_BTN = 44 // ＋, mic
    const val SHIELD = 40
}

/**
 * 3.5.2 switches: checked = the accent thumb on an accent track (60%), unchecked = a neutral thumb on a grey track, in
 * light and dark (the platform default left the dark-theme «on» and «off» nearly the same lavender-grey, so the Skills
 * screen said «روشن» next to switches that looked off). States: checked / unchecked; disabled keeps 40% alpha.
 */
object SwitchTints {
    data class Tints(val thumbOn: Int, val thumbOff: Int, val trackOn: Int, val trackOff: Int)

    fun of(accent: Int, thumbOff: Int, trackOff: Int): Tints =
        Tints(accent or 0xFF000000.toInt(), thumbOff, (accent and 0x00FFFFFF) or 0x99000000.toInt(), trackOff)

    private val CHECKED = intArrayOf(android.R.attr.state_checked)
    private val EMPTY = intArrayOf()
    fun thumb(t: Tints) = android.content.res.ColorStateList(arrayOf(CHECKED, EMPTY), intArrayOf(t.thumbOn, t.thumbOff))
    fun track(t: Tints) = android.content.res.ColorStateList(arrayOf(CHECKED, EMPTY), intArrayOf(t.trackOn, t.trackOff))
}

/** The one switch look (see [SwitchTints]); every Switch in the app goes through this. */
fun Context.styleSwitch(sw: android.widget.Switch): android.widget.Switch = sw.apply {
    val t = SwitchTints.of(color(R.color.accent), color(R.color.switch_thumb_off), color(R.color.switch_track_off))
    thumbTintList = SwitchTints.thumb(t)
    trackTintList = SwitchTints.track(t)
    trackTintMode = android.graphics.PorterDuff.Mode.SRC_IN
    thumbTintMode = android.graphics.PorterDuff.Mode.SRC_IN
}

/** «۴۲٪» in Persian, "42%" in English (3.5.1: no Persian percent sign on English screens). */
fun Context.percentText(p: Int): String =
    if (resources.configuration.locales[0].language == "fa") com.ayar.agent.text.Bidi.toPersianDigits(p.toString()) + "٪" else "$p%"

/** The one hairline colour (light and dark; follows Material You on Android 12+). */
fun Context.outline(): Int = color(R.color.outline)

/** Surface card: translucent fill over the canvas, hairline outline, [radius] from the scale. Flat (no shadow). */
fun Context.surfaceCard(radius: Int = Tok.R_L): GradientDrawable = rounded(color(R.color.home_card), radius, outline())

/** Raised element (composer, bottom bar pill): opaque surface + outline; give the view [raise]. */
fun Context.raisedSurface(radius: Int = Tok.R_L): GradientDrawable = rounded(color(R.color.composer_bg), radius, outline())

/** Soft neutral shadow of the raised / floating layers (no coloured glow on surfaces). */
fun View.raise(dp: Int = Tok.ELEV_RAISED) {
    elevation = context.dp(dp).toFloat()
    if (Build.VERSION.SDK_INT >= 28) { outlineSpotShadowColor = 0x29000000; outlineAmbientShadowColor = 0x14000000 }
}
