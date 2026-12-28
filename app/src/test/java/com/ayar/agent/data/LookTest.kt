package com.ayar.agent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 2.3 look: WCAG AA on the real palette files, Material You gating, celebrations, aurora and ring maths. */
class LookTest {
    private fun palette(dir: String): Map<String, Int> {
        val f = listOf(File("src/main/res/$dir/colors.xml"), File("app/src/main/res/$dir/colors.xml")).first { it.exists() }
        return Regex("""<color name="(\w+)">#(\w+)</color>""").findAll(f.readText()).associate { m ->
            m.groupValues[1] to java.lang.Long.parseLong(m.groupValues[2], 16).toInt()
        }
    }

    private fun rgb(c: Int) = c and 0xFFFFFF
    private val white = 0xFFFFFF

    private fun checkAA(dir: String) {
        val c = palette(dir)
        fun aa(fg: String, bg: String) {
            val r = Look.contrast(rgb(c.getValue(fg)), rgb(c.getValue(bg)))
            assertTrue("$dir: $fg on $bg = $r", r >= 4.5)
        }
        for (bg in listOf("bg", "surface", "bubble_agent")) { aa("text", bg); aa("muted", bg); aa("accent", bg) }
        aa("text", "user_bubble"); aa("accent", "user_bubble"); aa("text", "warn_bg"); aa("error_text", "error_bg")
        aa("snack_text", "snack_bg"); aa("snack_action", "snack_bg"); aa("code_text", "code_bg")
        aa("bubble_user_text", "bubble_user")
        for (g in listOf("grad_start", "grad_mid", "grad_end")) {
            val r = Look.contrast(white, rgb(c.getValue(g)))
            assertTrue("$dir: white on $g = $r", r >= 4.5)
        }
        val glassOverBg = Look.over(c.getValue("glass"), rgb(c.getValue("bg")))
        assertTrue("$dir: muted on glass", Look.contrast(rgb(c.getValue("muted")), glassOverBg) >= 4.5)
    }

    @Test fun light_palette_meets_wcag_aa() = checkAA("values")
    @Test fun dark_palette_meets_wcag_aa() = checkAA("values-night")

    @Test fun dark_mode_is_true_black_with_nova_teal() {
        val c = palette("values-night")
        for (k in listOf("bg", "bg_top", "bg_bottom", "splash_bg")) assertEquals("$k must be true black", 0, rgb(c.getValue(k)))
        // Nova teal/cyan accents: green and blue lead red, and none of them is purple (red+blue over green)
        for (k in listOf("accent", "grad_start", "grad_mid", "grad_end", "aurora_1", "aurora_2", "aurora_3", "avatar_bg")) {
            val v = rgb(c.getValue(k)); val r = v shr 16 and 0xFF; val g = v shr 8 and 0xFF; val b = v and 0xFF
            assertTrue("$k is teal/cyan", g > r && b > r)
            assertFalse("$k is not purple", r > g + 30 && b > g + 30)
        }
    }

    @Test fun contrast_math() {
        assertEquals(21.0, Look.contrast(0x000000, 0xFFFFFF), 0.01)
        assertEquals(1.0, Look.contrast(0x777777, 0x777777), 0.0001)
        assertEquals(0x808080, Look.over(0x80FFFFFF.toInt(), 0x000000))
    }

    @Test fun material_you_needs_android_12() {
        assertFalse(Look.dynamicActive(true, 30))
        assertTrue(Look.dynamicActive(true, 31))
        assertFalse(Look.dynamicActive(false, 35))
    }

    @Test fun celebrations_only_for_long_clean_runs() {
        assertFalse(Look.celebrateRun(5_000, false))
        assertTrue(Look.celebrateRun(Look.CELEBRATE_AFTER_MS, false))
        assertFalse(Look.celebrateRun(600_000, true))
        assertTrue(Look.celebrateEdge(true, false, true))
        assertFalse(Look.celebrateEdge(false, false, true)) // opening the screen after it finished: no confetti
        assertFalse(Look.celebrateEdge(true, false, false)) // failed or cancelled
        assertFalse(Look.celebrateEdge(true, true, true))
    }

    @Test fun new_apk_celebrates_once_and_only_when_fresh() {
        val now = 10_000_000_000L
        assertTrue(Look.celebrateApk(now - 60_000, now - 3_600_000, now))
        assertFalse(Look.celebrateApk(now - 60_000, now - 60_000, now)) // already seen
        assertFalse(Look.celebrateApk(now - 3_600_000, 0, now)) // old build on first open
    }

    @Test fun aurora_drifts_gently_inside_the_view() {
        for (i in 0..2) for (t in 0..120) {
            val (x, y) = Look.auroraCenter(i, t.toDouble())
            assertTrue(x in 0.0..1.0 && y in 0.0..1.0)
            val (x2, y2) = Look.auroraCenter(i, t + 0.05) // one frame at 20 fps
            assertTrue("moves slowly", Math.abs(x2 - x) < 0.01 && Math.abs(y2 - y) < 0.01)
        }
    }

    @Test fun ring_fraction_is_clamped() {
        assertEquals(0.5f, Look.ringFraction(500, 1000), 0.0001f)
        assertEquals(1f, Look.ringFraction(1500, 1000), 0.0001f)
        assertEquals(0f, Look.ringFraction(5, 0), 0.0001f)
    }

    @Test fun chat_initials_are_stable_and_readable() {
        assertTrue(Look.avatarGradient("ses_1").contentEquals(Look.avatarGradient("ses_1")))
        for (g in Look.AVATARS) for (c in g) assertTrue(Look.contrast(white, rgb(c)) >= 4.5)
    }
}
