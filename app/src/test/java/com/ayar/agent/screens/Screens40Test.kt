package com.ayar.agent.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import com.ayar.agent.App
import com.ayar.agent.chat.ChatMode
import com.ayar.agent.chat.OfflineMessage
import com.ayar.agent.data.ServerMode
import com.ayar.agent.ui.ChatActivity
import com.ayar.agent.ui.MainTabs
import com.ayar.agent.ui.OfflineChatActivity
import com.ayar.agent.ui.OfflineChatViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

/** 4.0: the main chat with the top tabs «چت · پروژه‌ها» (4.1: no Tools tab), the online/offline chip, Back between tabs. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "w444dp-h986dp-440dpi", application = ScreensApp::class)
class Screens40Test {
    private val out = File(System.getProperty("screens.out") ?: "build/screens").apply { mkdirs() }

    private fun prefs(dark: Boolean, lang: String) {
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
            .putString("lang", lang).putString("theme", if (dark) "dark" else "light")
            .putBoolean("auto_connect", false).putBoolean("auto_start_server", false)
            .putBoolean("configured", true).putBoolean("onboarded", true)
            .putBoolean("storage_notice_231", true).putBoolean("storage_migrated_231", true).commit()
        App.hub.settings.mode = ServerMode.EXTERNAL
    }

    private fun idle(ms: Long = 400) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    @Suppress("UNCHECKED_CAST")
    private fun <T> priv(o: Any, name: String): T = o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o) as T

    private fun shot(a: Activity, name: String) {
        idle(300)
        val decor = a.window.decorView
        val w = a.resources.displayMetrics.widthPixels; val h = a.resources.displayMetrics.heightPixels
        val d = a.resources.displayMetrics.density
        decor.dispatchApplyWindowInsets(android.view.WindowInsets.Builder()
            .setInsets(android.view.WindowInsets.Type.statusBars(), android.graphics.Insets.of(0, (28 * d).toInt(), 0, 0))
            .setInsets(android.view.WindowInsets.Type.navigationBars(), android.graphics.Insets.of(0, 0, 0, (48 * d).toInt())).build())
        repeat(2) {
            decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, w, h)
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun mainOffline(dark: Boolean, lang: String): Activity {
        prefs(dark, lang)
        App.hub.settings.chatMode = ChatMode.OFFLINE
        val i = Intent(App.instance, OfflineChatActivity::class.java).putExtra(MainTabs.EXTRA_MAIN, true)
        val a = Robolectric.buildActivity(OfflineChatActivity::class.java, i).setup().get(); idle()
        val vm = priv<OfflineChatViewModel>(a, "vm")
        val fa = lang == "fa"
        vm.chat.messages += OfflineMessage("user", if (fa) "سلام! امروز چه کار کنیم؟" else "Hi! What shall we do today?")
        vm.chat.messages += OfflineMessage("assistant", if (fa) "سلام آرمان 👋 می‌توانیم ادامهٔ پروژهٔ دیروز را برویم." else "Hi Arman 👋 we can pick up yesterday's project.")
        runCatching { a.javaClass.getDeclaredMethod("renderAll").apply { isAccessible = true }.invoke(a) }
        idle()
        return a
    }

    @Test fun mainOfflineChatHasTabsAndBackReturnsToChat() {
        val a = mainOffline(false, "fa")
        val decor = a.window.decorView
        assertNotNull("tabs in the bar", decor.findViewWithTag<View>("main-tabs"))
        assertNotNull("online/offline chip", decor.findViewWithTag<View>("mode-chip"))
        assertNotNull("5.1: Nova at the top centre, between the tabs", decor.findViewWithTag<View>("header-nova"))
        // 5.7: Nova's frame is 96dp, overlaid on the exact centre of the symmetric bar
        val nova = decor.findViewWithTag<View>("header-nova")
        val density = decor.resources.displayMetrics.density
        assertTrue("5.7: header Nova at least 92dp, was ${nova.layoutParams.width / density}dp",
            nova.layoutParams.width >= (92 * density).toInt())
        assertEquals("nova gap matches her size", nova.layoutParams.width,
            decor.findViewWithTag<View>("nova-gap").layoutParams.width)
        val novaGravity = (nova.layoutParams as android.widget.FrameLayout.LayoutParams).gravity
        assertEquals("Nova centred on the whole bar", android.view.Gravity.CENTER, novaGravity)
        val gearGravity = (decor.findViewWithTag<View>("tab-settings").layoutParams as android.widget.FrameLayout.LayoutParams).gravity
        val menuGravity = (decor.findViewWithTag<View>("tab-menu").layoutParams as android.widget.FrameLayout.LayoutParams).gravity
        assertTrue("settings at the start edge", gearGravity and android.view.Gravity.START != 0)
        assertTrue("ellipsis at the end edge", menuGravity and android.view.Gravity.END != 0)
        assertEquals("the main thread is remembered", priv<OfflineChatViewModel>(a, "vm").chat.id, App.hub.settings.mainOfflineChatId)
        val frame = decor.findViewWithTag<android.widget.FrameLayout>("main-frame")
        val chat = frame.getChildAt(0)
        assertEquals(View.VISIBLE, chat.visibility)

        assertNull("4.1: no Tools tab", decor.findViewWithTag<View>("tab-tools"))
        decor.findViewWithTag<View>("tab-projects").performClick(); idle()
        assertEquals(View.VISIBLE, decor.findViewWithTag<View>("tab-projects-panel").visibility)
        assertEquals(View.GONE, chat.visibility)
        assertNotNull("4.2: one history list (empty state or rows)", decor.findViewWithTag<View>("history-more"))
        shot(a, "02-main-projects-fa-light")

        (a as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed(); idle()
        assertEquals("Back on Projects returns to Chat", View.VISIBLE, chat.visibility)
        assertFalse(a.isFinishing)
        shot(a, "03-main-chat-fa-light")

        a.onBackPressedDispatcher.onBackPressed(); idle()
        assertTrue("Back on Chat leaves", a.isFinishing)
    }

    @Test fun mainOfflineChatEnglishDark() {
        shot(mainOffline(true, "en"), "04-main-chat-en-dark")
    }

    @Test fun modeChipSwitchesToTheOtherMainChat() {
        val a = mainOffline(false, "en")
        a.window.decorView.findViewWithTag<View>("mode-chip").performClick(); idle()
        assertEquals(ChatMode.ONLINE, App.hub.settings.chatMode)
        val next = shadowOf(a).nextStartedActivity
        assertEquals(ChatActivity::class.java.name, next.component?.className)
        assertTrue(next.getBooleanExtra(MainTabs.EXTRA_MAIN, false))
        assertTrue(a.isFinishing)
    }

    @Test fun mainOnlineChatOpensTheRememberedThread() {
        prefs(false, "en")
        App.hub.settings.chatMode = ChatMode.ONLINE
        App.hub.settings.mainSessionId = "ses_main_40"
        val i = Intent(App.instance, ChatActivity::class.java).putExtra(MainTabs.EXTRA_MAIN, true)
        val a = Robolectric.buildActivity(ChatActivity::class.java, i).setup().get(); idle()
        assertFalse(a.isFinishing)
        assertNotNull(a.window.decorView.findViewWithTag<View>("main-tabs"))
        assertNotNull("5.1: Nova at the top centre, between the tabs", a.window.decorView.findViewWithTag<View>("header-nova"))
        val vm = priv<Any>(a, "vm")
        assertEquals("ses_main_40", vm.javaClass.getMethod("getSessionId").invoke(vm))
        shot(a, "05-main-online-en-light")
    }

    @Test fun plainChatsHaveNoTabs() {
        prefs(false, "en")
        val i = Intent(App.instance, OfflineChatActivity::class.java)
        val a = Robolectric.buildActivity(OfflineChatActivity::class.java, i).setup().get(); idle()
        assertEquals(null, a.window.decorView.findViewWithTag<View>("main-tabs"))
    }
}
