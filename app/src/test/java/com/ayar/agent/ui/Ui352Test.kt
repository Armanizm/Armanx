package com.ayar.agent.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import android.widget.TextView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.ServerMode
import com.ayar.agent.skills.Skills
import com.ayar.agent.text.Bidi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.time.Duration

/**
 * 5.8 UI: the offline chat without the status strip / intro paragraph (help in ⋮, model selection in Nova), skills
 * switches that match the saved state and look clearly on/off in light and dark, lists that end above the navigation
 * bar (+16dp), the Toolbox's apt mirror line isolated LTR in Persian, and the licenses screen.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi", application = com.ayar.agent.screens.ScreensApp::class)
class Ui352Test {
    private fun idle(ms: Long = 200) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun prefs(lang: String, dark: Boolean = false) {
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
            .putString("lang", lang).putString("theme", if (dark) "dark" else "light")
            .putBoolean("auto_connect", false).putBoolean("auto_start_server", false)
            .putBoolean("configured", true).putBoolean("onboarded", true)
            .putBoolean("storage_notice_231", true).putBoolean("storage_migrated_231", true).commit()
        App.hub.settings.mode = ServerMode.EXTERNAL
    }

    private fun <T : Activity> launch(cls: Class<T>, i: Intent = Intent(App.instance, cls)): T =
        Robolectric.buildActivity(cls, i).setup().get().also { idle() }

    private fun all(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out)
        return out
    }

    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }

    private fun insets(a: Activity, navDp: Int = 48) {
        val d = a.resources.displayMetrics.density
        val ins = android.view.WindowInsets.Builder()
            .setInsets(android.view.WindowInsets.Type.statusBars(), android.graphics.Insets.of(0, (28 * d).toInt(), 0, 0))
            .setInsets(android.view.WindowInsets.Type.navigationBars(), android.graphics.Insets.of(0, 0, 0, (navDp * d).toInt()))
            .build()
        a.window.decorView.dispatchApplyWindowInsets(ins)
        val w = a.resources.displayMetrics.widthPixels; val h = a.resources.displayMetrics.heightPixels
        a.window.decorView.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        a.window.decorView.layout(0, 0, w, h)
    }

    // ---------------------------------------------------------------- 1. offline chat clutter

    @Test fun offline_chat_has_no_status_strip_and_no_intro_paragraph() {
        for (lang in listOf("en", "fa")) {
            prefs(lang)
            val a = launch(OfflineChatActivity::class.java)
            val shown = texts(a.window.decorView)
            val intro = a.getString(R.string.llm_chat_intro)
            assertFalse(lang, shown.any { it == intro })
            val off = a.getString(R.string.llm_chat_state_off, "§").substringAfter("§")
            assertFalse("$lang: status strip «$off»", shown.any { it.contains(off) })
            assertFalse(shown.any { it.contains("🧠") || it.contains("🖼") })
            // Model selection moved out of the composer and is exposed by Nova's owl menu.
            assertEquals(null, a.window.decorView.findViewWithTag<View>("chip-text"))
            val composerRow = a.window.decorView.findViewWithTag<ViewGroup>("composer-row")
            assertNotNull("unified composer row", composerRow)
            assertEquals("attachment, dictation, prompt field, and send/stop", 4, composerRow.childCount)
            assertNotNull("inline dictation control", a.window.decorView.findViewWithTag<View>("composer-mic"))
            assertEquals("dictation follows attachment", "composer-mic", composerRow.getChildAt(1).tag)
            // «راهنما» / Help is in the ⋮ menu
            val menu = org.robolectric.fakes.RoboMenu(a)
            a.onCreateOptionsMenu(menu)
            val help = com.ayar.agent.ui.ChatMenu.id(com.ayar.agent.chat.ChatChrome.Entry.HELP) // 4.2: shared ⋮ ids
            assertNotNull(menu.findItem(help))
            assertEquals(a.getString(R.string.ochat_help), menu.findItem(help).title.toString())
        }
        prefs("fa")
    }

    @Test fun loading_shows_only_in_the_model_chip() {
        prefs("en")
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val h = ChatHeader(a) {}
        h.setSubtitle("my-project")
        h.setModel("Qwen3.5 4B")
        assertEquals("my-project", h.subtitle.text.toString())
        val spin = h.chip.findViewWithTag<View>("chip-loading")
        val text = h.chip.findViewWithTag<TextView>("chip-text")
        assertEquals(View.GONE, spin.visibility)
        assertEquals("Qwen3.5 4B", text.text.toString())
        h.setLoading(true)
        assertEquals(View.VISIBLE, spin.visibility)
        assertTrue(text.text.toString(), text.text.startsWith("Qwen3.5 4B") && text.text.length > "Qwen3.5 4B".length)
        assertTrue(h.chip.contentDescription.toString().contains(a.getString(R.string.chip_loading_desc)))
        h.setLoading(false)
        assertEquals(View.GONE, spin.visibility)
        assertEquals("Qwen3.5 4B", text.text.toString())
    }

    // ---------------------------------------------------------------- 3. switches

    @Test fun skills_switches_match_the_saved_state() {
        prefs("fa")
        val store = Skills.store(App.instance)
        store.seedStarters()
        val a = launch(SkillsActivity::class.java)
        val skills = store.all()
        assertTrue(skills.isNotEmpty())
        for (s in skills) {
            val sw = a.window.decorView.findViewWithTag<Switch>("skill-switch:" + s.name)
            assertEquals(s.name, s.enabled, sw.isChecked)
            val chip = a.window.decorView.findViewWithTag<TextView>("skill-state:" + s.name)
            if (s.reviewed) assertTrue(chip.text.toString(), chip.text.contains(a.getString(if (s.enabled) R.string.sk_st_on else R.string.sk_st_off)))
        }
        // the count line agrees with the switches
        val on = skills.count { it.enabled }
        assertTrue(texts(a.window.decorView).contains(a.getString(R.string.sk_count, skills.size, on)))
        // turning one off through its switch: store, switch and chip agree afterwards
        val first = skills.firstOrNull { it.enabled } ?: return
        a.window.decorView.findViewWithTag<Switch>("skill-switch:" + first.name).performClick(); idle()
        assertFalse(store.all().first { it.name == first.name }.enabled)
        assertFalse(a.window.decorView.findViewWithTag<Switch>("skill-switch:" + first.name).isChecked)
        assertTrue(a.window.decorView.findViewWithTag<TextView>("skill-state:" + first.name).text.contains(a.getString(R.string.sk_st_off)))
        runCatching { store.setEnabled(first.name, true, reviewed = true) }
    }

    private fun dist(a: Int, b: Int): Double {
        val dr = Color.red(a) - Color.red(b); val dg = Color.green(a) - Color.green(b); val db = Color.blue(a) - Color.blue(b)
        return Math.sqrt((dr * dr + dg * dg + db * db).toDouble())
    }

    @Test fun switches_look_clearly_on_or_off_in_light_and_dark() {
        for (dark in listOf(false, true)) {
            prefs("fa", dark)
            val a = launch(SkillsActivity::class.java)
            val sw = all(a.window.decorView).filterIsInstance<Switch>().first()
            val on = intArrayOf(android.R.attr.state_checked, android.R.attr.state_enabled)
            val off = intArrayOf(android.R.attr.state_enabled)
            val thumbOn = sw.thumbTintList!!.getColorForState(on, 0); val thumbOff = sw.thumbTintList!!.getColorForState(off, 0)
            val trackOn = sw.trackTintList!!.getColorForState(on, 0); val trackOff = sw.trackTintList!!.getColorForState(off, 0)
            assertTrue("dark=$dark thumb ${Integer.toHexString(thumbOn)} vs ${Integer.toHexString(thumbOff)}", dist(thumbOn, thumbOff) > 90)
            assertTrue("dark=$dark track ${Integer.toHexString(trackOn)} vs ${Integer.toHexString(trackOff)}", dist(trackOn, trackOff) > 60)
            assertEquals(a.color(R.color.accent) or 0xFF000000.toInt(), thumbOn)
        }
        prefs("fa")
    }

    // ---------------------------------------------------------------- 6. insets

    @Test fun scrolling_screens_end_16dp_above_the_navigation_bar() {
        prefs("fa")
        for (cls in listOf(ToolkitActivity::class.java, SkillsActivity::class.java, SettingsActivity::class.java,
            PhoneAbilitiesActivity::class.java, OfflineModelActivity::class.java, GoalsActivity::class.java, LicensesActivity::class.java)) {
            val a = launch(cls)
            insets(a, 48)
            val content = (a.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)
            assertTrue(cls.simpleName, InsetMath.isScrollingList(content))
            assertFalse(cls.simpleName, (content as ViewGroup).clipToPadding)
            assertTrue("${cls.simpleName}: bottom ${content.paddingBottom} < ${a.dp(48 + 16)}", content.paddingBottom >= a.dp(48 + 16))
        }
        assertEquals(64 + 10, InsetMath.listBottomPadding(64, 0, 0, 10))
        assertEquals(300 + 10, InsetMath.listBottomPadding(64, 300, 0, 10))
    }

    // ---------------------------------------------------------------- 4. bidi in the Toolbox (RTL)

    @Test fun toolbox_apt_mirror_line_is_isolated_in_persian() {
        prefs("fa")
        val a = launch(ToolkitActivity::class.java)
        val line = texts(a.window.decorView).first { it.contains("ubuntu-ports") }
        assertTrue(line, line.contains(Bidi.LRI + "https://ports.ubuntu.com/ubuntu-ports/" + Bidi.PDI))
    }

    // ---------------------------------------------------------------- 11. licenses

    @Test fun licenses_list_proot_talloc_and_model_notices() {
        prefs("en")
        val a = launch(LicensesActivity::class.java)
        val t = texts(a.window.decorView).joinToString("\n")
        for (s in listOf("PRoot", "GPL-2.0", "talloc", "LGPL-3.0", "github.com/termux/proot", "samba.org/ftp/talloc", "Qwen", "Apache-2.0",
            "Gemma Terms of Use", "CC BY-SA 4.0", "Piper")) assertTrue(s, t.contains(s))
        prefs("fa")
    }
}
