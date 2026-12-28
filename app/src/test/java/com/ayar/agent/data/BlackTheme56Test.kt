package com.ayar.agent.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 5.6: true-black dark theme, no purple in the dark palette/art, and separated settings. */
class BlackTheme56Test {
    private fun res(path: String): File =
        listOf(File("src/main/res/$path"), File("app/src/main/res/$path")).first { it.exists() }

    private fun src(path: String): File =
        listOf(File("src/main/java/$path"), File("app/src/main/java/$path")).first { it.exists() }

    @Test fun night_illustrations_have_no_purple() {
        val purples = listOf("8B5CF6", "7C3AED", "4F46E5", "6366F1", "4338CA", "6D28D9", "9B59D0", "C4B5FD", "A5B4FC")
        val dir = res("drawable-night")
        val files = dir.listFiles()!!.filter { it.name.startsWith("ill_") }
        assertTrue("night illustration variants exist", files.size >= 9)
        for (f in files) {
            val t = f.readText().uppercase()
            for (p in purples) assertFalse("${f.name} still has purple $p", p in t)
        }
        // the empty-projects bubble itself is Nova teal now
        assertTrue("0F766E" in File(dir, "ill_chat_empty.xml").readText().uppercase())
    }

    @Test fun settings_are_separated_into_cards_with_dividers() {
        val settings = src("com/ayar/agent/ui/SettingsActivity.kt").readText()
        assertTrue("settings regrouped into cards", "separateSettings(root)" in settings && "settings-card" in settings)
        assertTrue("hairline dividers between controls", "needsDivider" in settings && "divider(0)" in settings)
        assertTrue("shared switch rows are tagged", "setting-switch" in src("com/ayar/agent/ui/Ui2.kt").readText())
        assertTrue("group cards are tagged", "group-card" in src("com/ayar/agent/ui/Kit35.kt").readText())
    }

    @Test fun dark_palette_has_no_purple_accents() {
        val t = res("values-night/colors.xml").readText().uppercase()
        for (p in listOf("#A5B4FC", "#4338CA", "#4F46E5", "#6D28D9", "#7C3AED", "#9B59D0", "#2C2A63", "#2E2B66"))
            assertFalse("dark palette still has purple $p", p in t)
        assertTrue("true black canvas", "<COLOR NAME=\"BG\">#000000</COLOR>" in t)
        assertTrue("Nova teal accent", "#2DD4BF" in t)
    }
}
