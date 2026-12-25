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
 * 3.5.1 layers & frames: the composer's children (＋, shield, model chip, mic, round send) all fit inside the composer
 * card at 360dp and 411dp, in LTR and RTL, with long model names (the phone showed the send button cut in half); raw
 * "New session - <ISO>" titles never reach the screen (chat header, Home rows); Home's list ends above its floating bar.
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

    private fun composer(a: Activity, model: String, rtl: Boolean): Pair<LinearLayout, ChatHeader> {
        val header = ChatHeader(a) {}
        header.setModel(model, free = model.contains("free", true))
        val send = android.widget.ImageView(a).apply { setImageResource(R.drawable.ic_l_arrow_up); background = a.gradientOval() }
        val card = Composer35.card(a, EditText(a), a.iconButton(R.drawable.ic_l_plus, "+") {}, Composer35.Shield(a, online = true).view,
            header.chip, a.iconButton(R.drawable.ic_l_mic, "mic") {}, send)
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
        return card to header
    }

    private fun checkFits(widthDp: Int) {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertEquals(widthDp, (a.resources.displayMetrics.widthPixels / a.resources.displayMetrics.density + 0.5f).toInt())
        for (rtl in listOf(false, true)) for (name in longNames) {
            val (card, _) = composer(a, name, rtl)
            val what = "${widthDp}dp rtl=$rtl «$name»"
            for (v in descendants(card)) {
                val (x, y) = offsetIn(v, card)
                assertTrue("$what: ${v.javaClass.simpleName} tag=${v.tag} x=$x w=${v.width} card=${card.width}",
                    x >= 0 && x + v.width <= card.width && y >= 0 && y + v.height <= card.height)
                assertTrue("$what: ${v.javaClass.simpleName} tag=${v.tag} squeezed to ${v.width}", v.width > 0 || v is EditText)
            }
            // the round send / stop button is whole: 48dp, inside the card padding
            val row = card.findViewWithTag<ViewGroup>("composer-row")
            val send = row.getChildAt(row.childCount - 1)
            assertEquals(what, a.dp(Tok.SEND), send.width)
            val (sx, _) = offsetIn(send, card)
            if (!rtl) assertTrue("$what: send ends at ${sx + send.width}, card inner edge ${card.width - card.paddingRight}", sx + send.width <= card.width - card.paddingRight)
            else assertTrue("$what: send starts at $sx, card inner edge ${card.paddingLeft}", sx >= card.paddingLeft)
            // the mic keeps its full size too
            assertEquals(what, a.dp(Tok.ICON_BTN), row.getChildAt(row.childCount - 2).width)
            // the chip's name ends in at most one ellipsis
            val chipText = card.findViewWithTag<TextView>("chip-text")
            assertFalse(what, chipText.text.contains("……") || chipText.text.toString().count { it == '…' } > 1)
            assertFalse(what, chipText.text.contains("Free", true))
        }
    }

    @Config(qualifiers = "w360dp-h740dp-xhdpi") @Test fun composer_fits_at_360dp() = checkFits(360)
    @Config(qualifiers = "w411dp-h914dp-xxhdpi") @Test fun composer_fits_at_411dp() = checkFits(411)

    @Config(qualifiers = "w411dp-h914dp-xxhdpi")
    @Test fun free_tag_and_short_name_on_the_chip() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val (card, _) = composer(a, "DeepSeek: DeepSeek V3.1 Terminus (free) h 1214 Free", rtl = false)
        val t = card.findViewWithTag<TextView>("chip-text").text.toString()
        assertTrue(t, t.startsWith("DeepSeek V3"))
        assertEquals(View.VISIBLE, card.findViewWithTag<View>("chip-free").visibility)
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

    @Config(qualifiers = "w411dp-h914dp-xxhdpi")
    @Test fun home_rows_have_no_iso_titles_and_end_above_the_bar() {
        for (lang in listOf("en", "fa")) {
            prefs(lang)
            val now = System.currentTimeMillis()
            val sessions = (1..14).map { SessionInfo("s$it", if (it % 2 == 0) "New session - 2026-12-24T21:52:58.210Z" else "Chat $it", "/root/projects/app", now - it * 600_000L) }
            val chats = listOf(OfflineChatStore.Brief("c1", "", now - 86_400_000L, 2, "hi"))
            val home = Robolectric.buildActivity(HomeActivity::class.java).setup().get()
            home.showForTest(sessions, chats, emptyList())
            idle(300)
            val decor = home.window.decorView
            val w = home.resources.displayMetrics.widthPixels; val hgt = home.resources.displayMetrics.heightPixels
            repeat(3) {
                decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(hgt, View.MeasureSpec.EXACTLY))
                decor.layout(0, 0, w, hgt); idle(50)
            }
            val all = texts(decor)
            assertTrue(all.none { com.ayar.agent.chat.ChatTitles.hasRawStamp(it) })
            assertTrue(lang, all.contains(home.getString(R.string.new_chat_title)))
            val bar = decor.findViewWithTag<View>("home-bar")
            val content = (decor.findViewWithTag<ViewGroup>("home-scroll")).getChildAt(0)
            assertTrue("$lang: list bottom padding ${content.paddingBottom} < bar ${bar.height}", content.paddingBottom >= bar.height)
        }
        prefs("fa")
    }
}
