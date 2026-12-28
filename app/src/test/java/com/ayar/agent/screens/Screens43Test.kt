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
import com.ayar.agent.chat.ModelFallback
import com.ayar.agent.data.ServerMode
import com.ayar.agent.ui.SettingsActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/** 4.3: the new Settings pages (Privacy with private mode, Model fallback chain, Storage) in both languages. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi", application = ScreensApp::class)
class Screens43Test {
    private val out = File(System.getProperty("screens.out") ?: "build/screens").apply { mkdirs() }

    private fun prefs(lang: String) {
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
            .putString("lang", lang).putString("theme", "light")
            .putBoolean("auto_connect", false).putBoolean("auto_start_server", false)
            .putBoolean("configured", true).putBoolean("onboarded", true)
            .putBoolean("storage_notice_231", true).putBoolean("storage_migrated_231", true)
            .remove("fb_order").remove("fb_chain").remove("private_mode").commit()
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

    private val persian = Regex("[\u0600-\u06FF]")

    private fun englishOnly(lang: String, all: List<String>) {
        if (lang == "en") assertTrue("English only: $all", all.none { persian.containsMatchIn(it) })
    }

    private fun checkAdvanced(lang: String) {
        prefs(lang)
        val a = settings(SettingsActivity.B_ADVANCED)
        val all = texts(a.window.decorView)
        for (r in listOf(R.string.set_privacy, R.string.fb_title, R.string.st_storage_title))
            assertEquals(a.getString(r), 1, all.count { it == a.getString(r) })
        assertEquals("no row twice: $all", all.size, all.distinct().size)
        englishOnly(lang, all)
    }

    @Test fun advancedHasTheNewRowsFa() = checkAdvanced("fa")
    @Test fun advancedHasTheNewRowsEn() = checkAdvanced("en")

    private fun checkPrivacy(lang: String) {
        prefs(lang)
        val a = settings(SettingsActivity.B_PRIVACY)
        val all = texts(a.window.decorView)
        assertTrue(all.contains(a.getString(R.string.privacy_note)))
        assertTrue(all.contains(a.getString(R.string.pm_title)))
        val sw = a.window.decorView.findViewWithTag<View>("private-mode-switch")
        assertTrue(sw != null)
        assertFalse("off by default", App.hub.settings.privateMode)
        englishOnly(lang, all)
        shot(a, "43-01-privacy-$lang")
    }

    @Test fun privacyPageFa() = checkPrivacy("fa")
    @Test fun privacyPageEn() = checkPrivacy("en")

    private fun checkFallback(lang: String) {
        prefs(lang)
        val a = settings(SettingsActivity.B_FALLBACK)
        val all = texts(a.window.decorView)
        assertTrue("on by default", App.hub.settings.fallbackChain)
        val order = listOf(R.string.fb_g_zen, R.string.fb_g_kilo, R.string.fb_g_gemini, R.string.fb_g_zai, R.string.fb_g_nvidia, R.string.fb_g_groq, R.string.fb_g_cloudflare, R.string.fb_g_requesty, R.string.fb_g_cohere, R.string.fb_g_sambanova, R.string.fb_g_llm7, R.string.fb_g_openrouter, R.string.fb_g_tars, R.string.fb_g_offline).map { a.getString(it) }
        val shown = all.filter { t -> order.any { t.endsWith(it) } }
        assertEquals("the default order: $shown", order, shown.map { t -> order.first { t.endsWith(it) } })
        englishOnly(lang, all)
        shot(a, "43-02-fallback-$lang")
        // «down» on the first group moves it below the second
        val row = a.window.decorView.findViewWithTag<ViewGroup>("fb-zen")
        fun buttons(v: View, out: MutableList<android.widget.ImageButton> = ArrayList()): List<android.widget.ImageButton> {
            if (v is android.widget.ImageButton) out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) buttons(v.getChildAt(i), out)
            return out
        }
        val down = buttons(row).first { it.contentDescription == a.getString(R.string.fb_down) }
        down.performClick(); idle()
        assertEquals(listOf(ModelFallback.Group.KILO, ModelFallback.Group.ZEN) + ModelFallback.DEFAULT_ORDER.drop(2),
            ModelFallback.parseOrder(App.hub.settings.fallbackOrder))
        val sw = a.window.decorView.findViewWithTag<View>("fb-switch")
        assertTrue(sw != null)
    }

    @Test fun fallbackPageFa() = checkFallback("fa")
    @Test fun fallbackPageEn() = checkFallback("en")

    private fun checkStorage(lang: String) {
        prefs(lang)
        val a = settings(SettingsActivity.B_STORAGE)
        idle(1500)
        val all = texts(a.window.decorView)
        assertTrue(all.contains(a.getString(R.string.st_wiki)))
        assertTrue(all.contains(a.getString(R.string.st_clear_caches)))
        englishOnly(lang, all)
        shot(a, "43-03-storage-$lang")
    }

    @Test fun storagePageFa() = checkStorage("fa")
    @Test fun storagePageEn() = checkStorage("en")
}
