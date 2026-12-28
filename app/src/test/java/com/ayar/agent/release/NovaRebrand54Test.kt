package com.ayar.agent.release

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 5.4 Nova rebrand: user-visible name and owl icon changed; identifiers that keep
 *  in-place updates and data intact must not move. */
class NovaRebrand54Test {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
    // absolute first: with the app module as working dir, File("src/main").parentFile.parentFile is null
    private val appDir = main.absoluteFile.parentFile.parentFile

    private fun read(path: String) = File(main, path).readText()

    @Test fun appNameIsNovaInBothLanguages() {
        assertTrue(read("res/values/strings.xml").contains("<string name=\"app_name\">Nova</string>"))
        assertTrue(read("res/values-en/strings.xml").contains("<string name=\"app_name\">Nova</string>"))
        assertTrue(read("res/values/strings.xml").contains("<string name=\"share_target_label\">نوا</string>"))
        assertTrue(read("res/values-en/strings.xml").contains("<string name=\"share_target_label\">Nova</string>"))
        assertTrue(read("res/values/strings.xml").contains("از نوا بپرس"))
        assertTrue(read("res/values-en/strings.xml").contains("Ask Nova"))
    }

    @Test fun noOldBrandInDisplayStrings() {
        // The only Armanx left in strings is the on-disk Download/Armanx folder
        // path and the deliberate historical line in set_whatsnew_text
        // («پیش‌تر Armanx و در آغاز Ayar» / "formerly Armanx, originally Ayar").
        for (path in listOf("res/values/strings.xml", "res/values-en/strings.xml")) {
            val text = read(path)
                .replace("Download/Armanx", "")
                .replace("/sdcard/Armanx", "")
                .replace("پیش‌تر Armanx و در آغاز Ayar", "")
                .replace("formerly Armanx, originally Ayar", "")
            assertFalse(path, text.contains("Armanx"))
            assertFalse(path, text.contains("آرمانکس"))
        }
    }

    @Test fun launcherIconIsTheNovaOwl() {
        assertTrue(read("res/drawable/ic_launcher_fg.xml").contains("@drawable/nova_idle"))
        assertTrue(File(main, "res/drawable-nodpi/nova_idle.webp").isFile)
        assertTrue(read("res/mipmap-anydpi-v26/ic_launcher.xml").contains("ic_launcher_fg"))
    }

    @Test fun updateIdentifiersStayPut() {
        val gradle = File(appDir, "build.gradle").readText()
        assertTrue(gradle.contains("applicationId 'com.ayar.agent'"))
        assertTrue(gradle.contains("namespace 'com.ayar.agent'"))
        val updater = read("java/com/ayar/agent/update/AppUpdater.kt")
        assertTrue(updater.contains("raw.githubusercontent.com/Armanizm/Armanx/main/version.json"))
    }
}
