package com.ayar.agent.ui

/**
 * 2.3.1: pure inset arithmetic for the edge-to-edge window (unit-tested in InsetMathTest).
 *
 * The window is laid out edge-to-edge (forced by Android 15+ for targetSdk ≥ 35, and opted into on Android 11–14 so
 * every phone behaves the same). The platform action bar then sits below the status bar, but the content frame
 * still starts at the very top of the window: the framework only passes the bar's height on as an inset, which
 * 2.3 ignored — so the first row of every screen hid under the gradient header (status bar + bar).
 *
 * Instead of trusting what each Android version / OEM skin does with that inset, the content is measured: it gets
 * exactly as much top padding as the header overlaps it (header bottom − content top), which is 0 where the system
 * already placed the content below the header — so there is never double padding.
 */
object InsetMath {
    /**
     * Bottom of the header in window coordinates: the action bar's bottom when it is showing and laid out, otherwise
     * the status bar (+ a top display cutout, whichever is taller).
     */
    fun headerBottom(statusTop: Int, cutoutTop: Int, actionBarBottom: Int?): Int {
        val bars = maxOf(statusTop, cutoutTop, 0)
        return if (actionBarBottom != null && actionBarBottom > 0) maxOf(actionBarBottom, bars) else bars
    }

    /** Extra top padding so the content starts just below the header; never negative. */
    fun topPadding(headerBottom: Int, contentTop: Int): Int = maxOf(0, headerBottom - contentTop)

    /**
     * Bottom padding: above the navigation bar (3-button ≈ 48 dp, gesture pill ≈ 16–24 dp) and above the keyboard
     * when it is open. The keyboard inset already includes the navigation bar, so the larger one wins (never the sum).
     */
    fun bottomPadding(navBottom: Int, imeBottom: Int, legacyBottom: Int = 0): Int = maxOf(navBottom, imeBottom, legacyBottom, 0)

    /** 3.5.2: extra space under the last item of a scrolling screen, above the navigation bar. */
    const val LIST_EXTRA_DP = 16

    /** 3.5.2: bottom padding of a scrolling list: the bar (or keyboard) inset + [extraPx] (16dp). */
    fun listBottomPadding(navBottom: Int, imeBottom: Int, legacyBottom: Int = 0, extraPx: Int = 0): Int =
        bottomPadding(navBottom, imeBottom, legacyBottom) + maxOf(0, extraPx)

    /** 3.5.2: content views that scroll (they get [listBottomPadding] and clipToPadding=false). */
    fun isScrollingList(v: android.view.View): Boolean = v is android.widget.ScrollView || v is androidx.recyclerview.widget.RecyclerView ||
        v is android.widget.AbsListView

    /** Side padding in landscape (3-button bar or a cutout on the side). */
    fun sidePadding(nav: Int, cutout: Int): Int = maxOf(nav, cutout, 0)

    /** Dark icons on a light navigation bar (light theme), light icons on the dark navy one. */
    fun lightNavigationIcons(night: Boolean): Boolean = !night

    /** Status bar icons sit on the gradient header in both themes: always light (white). */
    const val LIGHT_STATUS_ICONS = true
}
