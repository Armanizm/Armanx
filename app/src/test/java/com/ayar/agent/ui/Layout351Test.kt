package com.ayar.agent.ui

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.ServerMode
import org.junit.Assert.assertEquals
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
 * Composer layout: one compact attachment / optional dictation / prompt / send row fits at 360dp and 411dp in LTR and RTL.
 * Shared prompt typography, hint and direction stay identical online and offline; raw ISO session titles stay hidden.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = com.ayar.agent.screens.ScreensApp::class)
class Layout351Test {
    private fun idle(ms: Long = 50) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** Position of [v] inside [ancestor] (layout positions, no window needed). */
    private fun offsetIn(v: View, ancestor: View): Pair<Int, Int> {
        var x = 0; var y = 0; var cur: View? = v
        while (cur != null && cur !== ancestor) { x += cur.left; y += cur.top; cur = cur.parent as? View }
        return x to y
    }

    private fun descendants(v: View, out: MutableList<View> = ArrayList()): List<View> {
        if (v is ViewGroup) for (i in 0 until v.childCount) { val c = v.getChildAt(i); if (c.visibility == View.VISIBLE) { out += c; descendants(c, out) } }
        return out
    }

    private fun composer(a: Activity, rtl: Boolean, withMic: Boolean = false): LinearLayout {
        val send = android.widget.ImageView(a).apply { setImageResource(R.drawable.ic_l_arrow_up); background = a.gradientOval() }
        val input = EditText(a)
        val attach = a.iconButton(R.drawable.ic_l_plus, "+") {}
        val mic = if (withMic) a.iconButton(R.drawable.ic_l_mic, a.getString(R.string.voice_input)) {}.apply { tag = "composer-mic" } else null
        val shield = Composer35.Shield(a, online = true)
        val card = Composer35.card(a, input, attach, shield.view, send, mic)
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(a.dp(10), 0, a.dp(10), 0)
            layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            addView(card, matchWrap())
        }
        a.setContentView(root)
        val w = a.resources.displayMetrics.widthPixels
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        root.layout(0, 0, w, root.measuredHeight)
        return card
    }

    private fun checkFits(widthDp: Int, withMic: Boolean = false) {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertEquals(widthDp, (a.resources.displayMetrics.widthPixels / a.resources.displayMetrics.density + 0.5f).toInt())
        for (rtl in listOf(false, true)) {
            val card = composer(a, rtl, withMic)
            val what = "${widthDp}dp rtl=$rtl"
            for (v in descendants(card)) {
                val (x, y) = offsetIn(v, card)
                assertTrue("$what: ${v.javaClass.simpleName} tag=${v.tag} x=$x w=${v.width} card=${card.width}",
                    x >= 0 && x + v.width <= card.width && y >= 0 && y + v.height <= card.height)
                assertTrue("$what: ${v.javaClass.simpleName} tag=${v.tag} squeezed to ${v.width}", v.width > 0 || v is EditText)
            }
            val row = card.findViewWithTag<ViewGroup>("composer-row")
            val attach = row.getChildAt(0)
            val mic = if (withMic) row.getChildAt(1) else null
            val promptIndex = if (withMic) 2 else 1
            val promptView = row.getChildAt(promptIndex)
            val prompt = promptView as EditText
            val send = row.getChildAt(promptIndex + 1)
            assertEquals("all composer controls share one row", if (withMic) 4 else 3, row.childCount)
            if (withMic) assertEquals("dictation follows attachment", "composer-mic", mic?.tag)
            assertTrue("prompt is between the action controls", promptView is EditText)
            assertEquals("Ask Nova hint", a.getString(R.string.cp_hint), prompt.hint.toString())
            assertEquals("multiline prompt cap", 6, prompt.maxLines)
            assertEquals("first-strong text direction", View.TEXT_DIRECTION_FIRST_STRONG, prompt.textDirection)
            assertEquals("attachment target size", a.dp(Tok.ICON_BTN), attach.width)
            assertEquals("send/stop target size", a.dp(Tok.ICON_BTN), send.width)
            assertEquals("both icon buttons have equal target dimensions", attach.width, send.width)
            assertTrue("prompt expands to available width", prompt.width > a.dp(100))
            val (sx, _) = offsetIn(send, card)
            if (!rtl) assertTrue("$what: send stays inside card", sx + send.width <= card.width - card.paddingRight + a.dp(6))
            else assertTrue("$what: send stays inside card", sx >= card.paddingLeft - a.dp(6))
            assertEquals("model chip is removed", null, card.findViewWithTag<View>("model-slot"))
            assertEquals("approval control stays hidden", View.GONE, card.findViewWithTag<View>("shield")?.visibility ?: View.GONE)
        }
    }

    @Config(qualifiers = "w360dp-h740dp-xhdpi") @Test fun composer_fits_at_360dp() = checkFits(360)
    @Config(qualifiers = "w411dp-h914dp-xxhdpi") @Test fun composer_fits_at_411dp() = checkFits(411)

    @Config(qualifiers = "w360dp-h740dp-xhdpi") @Test fun composer_with_inline_dictation_fits_at_360dp() = checkFits(360, withMic = true)
    @Config(qualifiers = "w411dp-h914dp-xxhdpi") @Test fun composer_with_inline_dictation_fits_at_411dp() = checkFits(411, withMic = true)

    @Config(qualifiers = "w411dp-h914dp-xxhdpi")
    @Test fun composer_is_a_single_compact_row() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val card = composer(a, rtl = false)
        val row = card.findViewWithTag<ViewGroup>("composer-row")
        assertEquals(3, row.childCount)
        assertTrue(row.getChildAt(1) is EditText)
        assertEquals(a.dp(Tok.ICON_BTN), row.getChildAt(0).width)
        assertEquals(a.dp(Tok.ICON_BTN), row.getChildAt(2).width)
    }

    @Config(qualifiers = "w411dp-h914dp-xxhdpi")
    @Test fun header_never_shows_a_raw_iso_title() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val h = ChatHeader(a) {}
        h.setTitle("New session - 2026-12-24T21:52:58.210Z")
        assertEquals(a.getString(R.string.new_chat_title), h.title.text.toString())
        h.setFirstMessage("Build me a small weather app with a widget and dark mode please")
        assertEquals("Build me a small weather app…", h.title.text.toString())
        h.setTitle("Weather app plan")
        assertEquals("Weather app plan", h.title.text.toString())
    }

    private fun prefs(lang: String) {
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
            .putString("lang", lang).putString("theme", "light")
            .putBoolean("auto_connect", false).putBoolean("auto_start_server", false)
            .putBoolean("configured", true).putBoolean("onboarded", true)
            .putBoolean("storage_notice_231", true).putBoolean("storage_migrated_231", true).commit()
        App.hub.settings.mode = ServerMode.EXTERNAL
    }

    private fun texts(v: View, out: MutableList<String> = ArrayList()): List<String> {
        if (v is TextView) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

}
