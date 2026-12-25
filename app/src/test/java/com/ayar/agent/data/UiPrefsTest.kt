package com.ayar.agent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiPrefsTest {
    @Test fun theme_modes() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.from(null))
        assertEquals(ThemeMode.DARK, ThemeMode.from("dark"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.from("purple"))
        assertTrue(ThemeMode.SYSTEM.isNight(true)); assertFalse(ThemeMode.SYSTEM.isNight(false))
        assertTrue(ThemeMode.DARK.isNight(false)); assertFalse(ThemeMode.LIGHT.isNight(true))
    }

    @Test fun font_sizes_and_voice() {
        assertEquals(FontSize.MEDIUM, FontSize.from("huge"))
        assertEquals(15f, FontSize.MEDIUM.sp(15f), 0.001f)
        assertTrue(FontSize.SMALL.sp(15f) < 15f && FontSize.LARGE.sp(15f) > 15f)
        assertEquals(VoiceLang.FA, VoiceLang.from(null))
        assertEquals("fa-IR", VoiceLang.FA.tag)
        assertEquals(VoiceLang.EN, VoiceLang.FA.other()); assertEquals(VoiceLang.FA, VoiceLang.from("en-US").other())
    }
}
