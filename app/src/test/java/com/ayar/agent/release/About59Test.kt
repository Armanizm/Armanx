package com.ayar.agent.release

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 5.9: About shows the creator instead of the old 3.5 look credit, the update
 *  dialog no longer carries release notes, and the updater points at Nova_AI. */
class About59Test {
    private fun main(path: String): File =
        listOf(File("src/main/$path"), File("app/src/main/$path")).first { it.exists() }

    @Test fun oldCreditLineIsGoneAndCreatorIsShown() {
        for (path in listOf("res/values/strings.xml", "res/values-en/strings.xml")) {
            val t = main(path).readText()
            assertFalse(path, "set_credits" in t)
            assertFalse(path, "opencode-mobile-next" in t)
            assertTrue(path, "Arman Zamani" in t)
            assertTrue(path, "arman.zamani68@gmail.com" in t)
            assertTrue(path, "github.com/Armanizm" in t)
        }
        val settings = main("java/com/ayar/agent/ui/SettingsActivity.kt").readText()
        assertTrue("mailto:arman.zamani68@gmail.com" in settings)
        assertTrue("https://github.com/Armanizm" in settings)
        // the licenses & notices card stays
        assertTrue("LicensesActivity" in settings)
    }

    @Test fun updateDialogShowsNoReleaseNotes() {
        val updater = main("java/com/ayar/agent/update/AppUpdater.kt").readText()
        assertTrue(".setMessage(a.getString(R.string.upd_body))" in updater)
        assertFalse("info.notes.ifBlank" in updater)
    }

    @Test fun updaterAndJobsPointAtNovaAi() {
        val updater = main("java/com/ayar/agent/update/AppUpdater.kt").readText()
        assertTrue("raw.githubusercontent.com/Armanizm/Nova_AI/main/version.json" in updater)
        assertFalse("Armanizm/Armanx" in updater)
        val jobs = main("java/com/ayar/agent/auto/Jobs.kt").readText()
        assertTrue("raw.githubusercontent.com/Armanizm/Nova_AI/main/version.json" in jobs)
        assertFalse("Armanizm/Armanx" in jobs)
    }
}
