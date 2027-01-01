package com.ayar.agent.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.api.SessionInfo
import com.ayar.agent.chat.OfflineChatStore
import com.ayar.agent.data.ServerMode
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
import java.time.Duration

/**
 * Composer layout: attachment and send controls fit inside the unified composer at 360dp and 411dp in LTR and RTL.
 * Model selection and voice input are absent; the approval shield remains hidden in the row; raw ISO session titles stay hidden.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = com.ayar.agent.screens.ScreensApp::class)
class Layout351Test {
    private fun idle(ms: Long = 50) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private val longNames = listOf(
        "DeepSeek: DeepSeek V3.1 Terminus (free) h 1214 Free",
        "qwen/qwen3-coder-480b-a35b-instruct-turbo-preview:free",
        "Supercalifragilisticexpialidocious-ultra-long-single-word-model-name-2026-12-24",
        "anthropic/claude-sonnet-4.5-20250929",
        "Qwen3.5-4B-Instruct-Q4_K_M.gguf · آفلاین",
    )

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

    private fun composer(a: Activity, rtl: Boolean): LinearLayout {
        val send = android.widget.ImageView(a).apply { setImageResource(R.drawable.ic_l_arrow_up); background = a.gradientOval() }
        val card = Composer35.card(a, EditText(a), a.iconButton(R.drawable.ic_l_plus, "+") {}, Composer35.Shield(a, online = true).view, send)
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

    private fun checkFits(widthDp: Int) {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertEquals(widthDp, (a.resources.displayMetrics.widthPixels / a.resources.displayMetrics.density + 0.5f).toInt())
        for (rtl in listOf(false, true)) {
            val card = composer(a, rtl)
            val what = "${widthDp}dp rtl=$rtl"
            for (v in descendants(card)) {
                val (x, y) = offsetIn(v, card)
                assertTrue("$what: ${v.javaClass.simpleName} tag=${v.tag} x=$x w=${v.width} card=${card.width}",
                    x >= 0 && x + v.width <= card.width && y >= 0 && y + v.height <= card.height)
                assertTrue("$what: ${v.javaClass.simpleName} tag=${v.tag} squeezed to ${v.width}", v.width > 0 || v is EditText)
            }
            // send / stop matches the attachment control size, inside the card padding
            val row = card.findViewWithTag<ViewGroup>("composer-row")
            val send = row.getChildAt(row.childCount - 1)
            assertEquals(what, a.dp(Tok.ICON_BTN), send.width)
            val (sx, _) = offsetIn(send, card)
            if (!rtl) assertTrue("$what: send ends at ${sx + send.width}, card inner edge ${card.width - card.paddingRight}", sx + send.width <= card.width - card.paddingRight)
            else assertTrue("$what: send starts at $sx, card inner edge ${card.paddingLeft}", sx >= card.paddingLeft)
            assertEquals("attachment, hidden shield, spacer and send remain in the composer row", 4, row.childCount)
            assertEquals("model chip is removed", null, card.findViewWithTag<View>("model-slot"))
            assertEquals("mic is removed", null, card.findViewWithTag<View>("mic"))
        }
    }

    @Config(qualifiers = "w360dp-h740dp-xhdpi") @Test fun composer_fits_at_360dp() = checkFits(360)
    @Config(qualifiers = "w411dp-h914dp-xxhdpi") @Test fun composer_fits_at_411dp() = checkFits(411)

    @Config(qualifiers = "w411dp-h914dp-xxhdpi")
    @Test fun composer_has_no_model_or_microphone_controls() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val card = composer(a, rtl = false)
        assertEquals(null, card.findViewWithTag<View>("model-slot"))
        assertEquals(null, card.findViewWithTag<View>("mic"))
        assertEquals(4, card.findViewWithTag<ViewGroup>("composer-row").childCount)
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
