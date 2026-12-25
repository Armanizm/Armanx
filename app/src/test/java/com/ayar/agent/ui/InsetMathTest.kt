package com.ayar.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InsetMathTest {
    // Poco X6 Pro-like numbers at 2.75x: status 40dp = 110px, action bar 56dp = 154px, 3-button nav 48dp = 132px
    private val status = 110; private val bar = 154; private val nav = 132

    @Test fun edgeToEdgeContentAtTopGetsFullHeader() {
        // the 2.3 bug: content frame at y=0 under status bar + action bar
        val header = InsetMath.headerBottom(status, 0, status + bar)
        assertEquals(264, header)
        assertEquals(264, InsetMath.topPadding(header, contentTop = 0))
    }

    @Test fun noDoublePaddingWhenSystemAlreadyPlacedContent() {
        val header = InsetMath.headerBottom(status, 0, status + bar)
        assertEquals(0, InsetMath.topPadding(header, contentTop = status + bar))
        assertEquals(0, InsetMath.topPadding(header, contentTop = status + bar + 10))
        // content below the status bar only (bar overlaid): just the bar
        assertEquals(bar, InsetMath.topPadding(header, contentTop = status))
    }

    @Test fun noActionBarOnlyStatusOrCutout() {
        assertEquals(110, InsetMath.headerBottom(status, 0, null))
        assertEquals(130, InsetMath.headerBottom(status, 130, null))
        assertEquals(110, InsetMath.headerBottom(status, 0, 0))
        assertEquals(0, InsetMath.topPadding(InsetMath.headerBottom(0, 0, null), 0))
    }

    @Test fun bottomIsNavOrKeyboardNeverBoth() {
        assertEquals(nav, InsetMath.bottomPadding(nav, 0))          // 3-button
        assertEquals(48, InsetMath.bottomPadding(48, 0))            // gesture pill
        assertEquals(900, InsetMath.bottomPadding(nav, 900))        // keyboard open (already includes the nav bar)
        assertEquals(nav, InsetMath.bottomPadding(0, 0, nav))       // only the legacy inset reported
        assertEquals(0, InsetMath.bottomPadding(-1, 0))
        assertEquals(40, InsetMath.sidePadding(40, 12))
    }

    @Test fun iconColours() {
        assertTrue(InsetMath.lightNavigationIcons(night = false)) // dark icons on the light background
        assertFalse(InsetMath.lightNavigationIcons(night = true)) // light icons on dark navy
        assertTrue(InsetMath.LIGHT_STATUS_ICONS)
    }
}
