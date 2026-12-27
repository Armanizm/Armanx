package com.ayar.agent.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.ServerMode
import com.ayar.agent.ui.AppLinks
import com.ayar.agent.ui.SettingsActivity
import com.ayar.agent.ui.TerminalActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/** 4.2.1: no duplicate rows in Settings (Advanced → one «Files & Linux» row) and armanx:// links open screens directly. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi", application = ScreensApp::class)
class Screens421Test {
    private val out = File(System.getProperty("screens.out") ?: "build/screens").apply { mkdirs() }

    private fun prefs(lang: String) {
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
            .putString("lang", lang).putString("theme", "light")
            .putBoolean("auto_connect", false).putBoolean("auto_start_server", false)
            .putBoolean("configured", true).putBoolean("onboarded", true)
            .putBoolean("storage_notice_231", true).putBoolean("storage_migrated_231", true).commit()
        App.hub.settings.mode = ServerMode.BUILTIN
    }

    private fun idle(ms: Long = 400) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun texts(v: View, out: MutableList<String> = ArrayList()): List<String> {
        if (v is TextView && v.visibility == View.VISIBLE && v !is EditText) out += v.text.toString()
        if (v is ViewGroup && v.visibility == View.VISIBLE) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private fun shot(a: Activity, name: String) {
        idle(300)
        val decor = a.window.decorView
        val w = a.resources.displayMetrics.widthPixels; val h = a.resources.displayMetrics.heightPixels
        repeat(2) {
            decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, w, h)
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun settings(branch: String): SettingsActivity =
        Robolectric.buildActivity(SettingsActivity::class.java, Intent(App.instance, SettingsActivity::class.java)
            .putExtra(SettingsActivity.EXTRA_BRANCH, branch)).setup().get().also { idle() }

    private fun checkAdvanced(lang: String) {
        prefs(lang)
        val a = settings(SettingsActivity.B_ADVANCED)
        val all = texts(a.window.decorView)
        assertEquals("one «Files & Linux» row", 1, all.count { it == a.getString(R.string.set_files) })
        for (gone in listOf(R.string.srv_title, R.string.term_title, R.string.tc_open, R.string.apk_title, R.string.tk_title))
            assertFalse("${a.getString(gone)} lives on the Files & Linux page", all.contains(a.getString(gone)))
        assertTrue(all.contains(a.getString(R.string.adv_linux)))
        assertEquals("no row twice: $all", all.size, all.distinct().size)
        shot(a, "421-01-settings-advanced-$lang")
    }

    @Test fun advancedHasOneLinuxRowFa() = checkAdvanced("fa")
    @Test fun advancedHasOneLinuxRowEn() = checkAdvanced("en")

    private fun checkFiles(lang: String) {
        prefs(lang)
        val a = settings(SettingsActivity.B_FILES)
        val all = texts(a.window.decorView)
        assertFalse("«My projects» is the Projects tab", all.contains(a.getString(R.string.my_projects)))
        assertNotEquals("section header differs from the row", a.getString(R.string.set_linux), a.getString(R.string.srv_title))
        assertTrue(all.contains(a.getString(R.string.set_linux)))
        for (here in listOf(R.string.srv_title, R.string.term_title, R.string.tc_open, R.string.apk_title, R.string.tk_title, R.string.files_title))
            assertEquals(a.getString(here), 1, all.count { it == a.getString(here) })
        if (lang == "en") assertTrue("English only: $all", all.none { Regex("[\u0600-\u06FF]").containsMatchIn(it) })
        shot(a, "421-02-files-linux-$lang")
    }

    @Test fun filesPageFa() = checkFiles("fa")
    @Test fun filesPageEn() = checkFiles("en")

    @Test fun linkTargetsAreDirect() {
        prefs("fa")
        val host = settings(SettingsActivity.B_ADVANCED)
        assertTrue(AppLinks.open(host, "armanx://open/tools"))
        val tools = shadowOf(host).nextStartedActivity
        assertEquals(SettingsActivity::class.java.name, tools.component?.className)
        assertEquals(SettingsActivity.B_FILES, tools.getStringExtra(SettingsActivity.EXTRA_BRANCH))
        assertTrue(AppLinks.open(host, "armanx://open/terminal"))
        assertEquals(TerminalActivity::class.java.name, shadowOf(host).nextStartedActivity.component?.className)
        assertTrue(AppLinks.open(host, "armanx://open/linux"))
        assertEquals(com.ayar.agent.ui.RuntimeActivity::class.java.name, shadowOf(host).nextStartedActivity.component?.className)
    }
}
