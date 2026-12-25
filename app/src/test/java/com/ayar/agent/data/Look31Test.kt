package com.ayar.agent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 3.1 (Hark-like look): WCAG AA on the new pairs in both themes — text over every stop of the gradient canvas,
 * over the frosted (translucent) bubbles/cards and the frosted header composited on that canvas, the solid pill tab,
 * the composer — plus the bundled resources (Lucide line icons, Vazirmatn 400/500/700 with its licence).
 */
class Look31Test {
    private fun res(path: String): File = listOf(File("src/main/res/$path"), File("app/src/main/res/$path")).first { it.exists() }
    private fun palette(dir: String): Map<String, Int> =
        Regex("""<color name="(\w+)">#(\w+)</color>""").findAll(res("$dir/colors.xml").readText()).associate { m ->
            val hex = m.groupValues[2]
            m.groupValues[1] to java.lang.Long.parseLong(if (hex.length == 6) "FF$hex" else hex, 16).toInt()
        }

    private fun rgb(c: Int) = c and 0xFFFFFF

    private fun check(dir: String) {
        val c = palette(dir)
        val canvas = listOf("bg_top", "bg", "bg_bottom").map { rgb(c.getValue(it)) }
        fun aa(fg: String, bgRgb: Int, what: String, min: Double = 4.5) {
            val r = Look.contrast(rgb(c.getValue(fg)), bgRgb)
            assertTrue("$dir: $fg on $what = $r", r >= min)
        }
        for ((i, stop) in canvas.withIndex()) {
            val n = "canvas#$i"
            aa("text", stop, n); aa("muted", stop, n); aa("accent", stop, n)
            aa("icon", stop, n) // line icons are read like text: hold them to 4.5 too
            for (layer in listOf("bubble_agent", "glass", "header_bg", "fab_bg")) {
                val over = Look.over(c.getValue(layer), stop)
                aa("text", over, "$layer/$n"); aa("muted", over, "$layer/$n"); aa("icon", over, "$layer/$n")
                if (layer == "bubble_agent") aa("accent", over, "$layer/$n")
            }
            aa("text", Look.over(c.getValue("accent_soft"), Look.over(c.getValue("glass"), stop)), "pressed chip/$n")
        }
        aa("pill_on_text", rgb(c.getValue("pill_on_bg")), "pill_on_bg")
        aa("bubble_user_text", rgb(c.getValue("bubble_user")), "bubble_user")
        for (fg in listOf("text", "muted", "icon")) aa(fg, rgb(c.getValue("composer_bg")), "composer_bg")
        // white send/stop glyphs: gradient stops are checked by LookTest; the red stop button gets the same 4.5:1
        assertTrue("$dir: white on stop_bg", Look.contrast(0xFFFFFF, rgb(c.getValue("stop_bg"))) >= 4.5)
    }

    @Test fun light_3_1_pairs_meet_wcag_aa() = check("values")
    @Test fun dark_3_1_pairs_meet_wcag_aa() = check("values-night")

    @Test fun light_canvas_is_light_and_dark_canvas_is_dark() {
        fun lum(c: Int) = ((c shr 16 and 0xFF) + (c shr 8 and 0xFF) + (c and 0xFF)) / 3
        for (k in listOf("bg_top", "bg", "bg_bottom")) {
            assertTrue(lum(palette("values").getValue(k)) > 220)
            assertTrue(lum(palette("values-night").getValue(k)) < 50)
        }
    }

    @Test fun line_icons_are_lucide_and_tinted_by_theme() {
        val dir = res("drawable")
        val icons = dir.listFiles()!!.filter { it.name.startsWith("ic_l_") }
        assertTrue(icons.size >= 15)
        for (f in icons) {
            val t = f.readText()
            assertTrue(f.name, "Lucide" in t && "@color/icon" in t && "android:strokeLineCap=\"round\"" in t)
            for (m in Regex("""pathData="([^"]*)"""").findAll(t)) // only SVG path commands and numbers
                assertTrue(f.name + ": " + m.groupValues[1], m.groupValues[1].matches(Regex("""[0-9.,\- MmLlHhVvCcSsQqTtAaZze]+""")))
        }
        assertTrue("back arrow mirrors in RTL", "autoMirrored=\"true\"" in File(dir, "ic_l_arrow_left.xml").readText())
        val lic = listOf(File("../docs/licenses/Lucide-ISC.txt"), File("docs/licenses/Lucide-ISC.txt")).first { it.exists() }
        assertTrue(lic.readText().startsWith("ISC License"))
    }

    @Test fun vazirmatn_has_regular_medium_bold() {
        val fam = res("font/vazirmatn.xml").readText()
        val weights = Regex("""fontWeight="(\d+)" android:font="@font/(\w+)"""").findAll(fam).associate { it.groupValues[1] to it.groupValues[2] }
        assertEquals(setOf("400", "500", "700"), weights.keys)
        for (f in weights.values) assertTrue(f, res("font/$f.ttf").length() in 20_000..200_000)
        val ofl = listOf(File("../docs/fonts/OFL-Vazirmatn.txt"), File("docs/fonts/OFL-Vazirmatn.txt")).first { it.exists() }
        assertTrue("SIL Open Font License" in ofl.readText() || "SIL OPEN FONT LICENSE" in ofl.readText())
    }

    @Test fun both_themes_define_the_3_1_chrome() {
        for (dir in listOf("values", "values-night")) {
            val t = res("$dir/themes.xml").readText()
            for (k in listOf("AppBar", "AppDialog", "AppPopupMenu", "OverflowButton", "ic_l_arrow_left", "header_bg"))
                assertTrue("$dir lacks $k", k in t)
        }
    }
}
