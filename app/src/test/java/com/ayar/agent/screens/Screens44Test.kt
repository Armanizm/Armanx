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
import com.ayar.agent.ui.ShareActivity
import com.ayar.agent.ui.ChatActivity
import com.ayar.agent.ui.OfflineChatActivity
import com.ayar.agent.chat.ChatMode
import android.widget.RadioButton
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

/** 4.4: the share sheet («Send to Armanx») and the «Armanx tools for online model» switch, in both languages. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi", application = ScreensApp::class)
class Screens44Test {
    private val out = File(System.getProperty("screens.out") ?: "build/screens").apply { mkdirs() }

    private fun prefs(lang: String) {
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
            .putString("lang", lang).putString("theme", "light")
            .putBoolean("auto_connect", false).putBoolean("auto_start_server", false)
            .putBoolean("configured", true).putBoolean("onboarded", true)
            .putBoolean("storage_notice_231", true).putBoolean("storage_migrated_231", true)
            .remove("fb_order").remove("fb_chain").remove("private_mode").remove("armanx_tools").commit()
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

    private fun share(text: String): ShareActivity =
        Robolectric.buildActivity(ShareActivity::class.java, Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text)).setup().get().also { idle() }

    private fun checkShare(lang: String) {
        prefs(lang)
        App.hub.settings.chatMode = ChatMode.ONLINE
        val a = share("https://example.com/article")
        val all = texts(a.window.decorView)
        for (r in listOf(R.string.share_title, R.string.share_online, R.string.share_offline, R.string.share_open))
            assertTrue(a.getString(r) + " in " + all, all.contains(a.getString(r)))
        assertTrue(all.contains("https://example.com/article"))
        val online = a.window.decorView.findViewWithTag<RadioButton>("share-online")
        assertTrue("default: last used (online)", online.isChecked)
        englishOnly(lang, all.filter { !it.startsWith("https://") })
        shot(a, "44-01-share-$lang")
        a.window.decorView.findViewWithTag<View>("share-open").performClick()
        val next = shadowOf(a).nextStartedActivity
        assertEquals(ChatActivity::class.java.name, next.component?.className)
        assertEquals("https://example.com/article", next.getStringExtra(ChatActivity.EXTRA_DRAFT))
        assertTrue("finished, nothing sent", a.isFinishing)
    }

    @Test fun shareSheetFa() = checkShare("fa")
    @Test fun shareSheetEn() = checkShare("en")

    @Test fun shareToOfflineOpensANewOfflineChat() {
        prefs("en")
        App.hub.settings.chatMode = ChatMode.OFFLINE
        val a = share("hello")
        assertTrue(a.window.decorView.findViewWithTag<RadioButton>("share-offline").isChecked)
        a.window.decorView.findViewWithTag<View>("share-open").performClick()
        val next = shadowOf(a).nextStartedActivity
        assertEquals(OfflineChatActivity::class.java.name, next.component?.className)
        assertEquals("hello", next.getStringExtra(OfflineChatActivity.EXTRA_DRAFT))
        assertTrue(next.getBooleanExtra(OfflineChatActivity.EXTRA_NEW_CHAT, false))
    }

    @Test fun shareWithNothingFinishes() {
        prefs("en")
        val a = Robolectric.buildActivity(ShareActivity::class.java, Intent(Intent.ACTION_SEND).setType("text/plain")).setup().get()
        assertTrue(a.isFinishing)
    }

    private fun checkToolsSwitch(lang: String) {
        prefs(lang)
        val a = settings(SettingsActivity.B_ADVANCED)
        val all = texts(a.window.decorView)
        assertEquals(1, all.count { it == a.getString(R.string.mcp_title) })
        assertTrue(a.window.decorView.findViewWithTag<View>("armanx-tools-switch") != null)
        assertTrue("on by default", App.hub.settings.armanxTools)
        assertEquals("no row twice: $all", all.size, all.distinct().size)
        englishOnly(lang, all)
        shot(a, "44-02-advanced-$lang")
    }

    @Test fun toolsSwitchFa() = checkToolsSwitch("fa")
    @Test fun toolsSwitchEn() = checkToolsSwitch("en")
}
