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

    @Test fun mainOfflineChatUsesOwlMenuAndBackReturnsToChat() {
        val a = mainOffline(false, "fa")
        val decor = a.window.decorView
        assertNull("the Nova brand label is removed", decor.findViewWithTag<View>("header-brand"))
        val info = decor.findViewWithTag<View>("header-row")
        val header = decor.findViewWithTag<View>("main-chat-header")
        val chatMenu = decor.findViewWithTag<View>("chat-options-menu")
        val nova = decor.findViewWithTag<View>("header-nova-menu")
        assertNull("chat-info card is removed", info)
        assertNotNull("split chat header is present", header)
        assertNotNull("left chat-options button is present", chatMenu)
        assertNotNull("centered Nova owl is present", nova)
        val settings = decor.findViewWithTag<View>("header-settings")
        assertNotNull("right Settings gear is present", settings)
        assertTrue("chat-options button is clickable", chatMenu.isClickable)
        assertTrue("Nova owl menu is clickable", nova.isClickable)
        assertTrue("Settings gear is clickable", settings.isClickable)
        val density = decor.resources.displayMetrics.density
        assertEquals("owl avatar is 48dp", (48 * density).toInt(), nova.layoutParams.width)
        val content = header as android.view.ViewGroup
        val owlSlot = content.findViewWithTag<View>("centered-nova-slot")
        assertNotNull("centered owl slot is present", owlSlot)
        assertTrue("chat options are physically left of centered owl slot", content.indexOfChild(chatMenu) < content.indexOfChild(owlSlot))
        assertTrue("centered owl slot is physically left of Settings gear", content.indexOfChild(owlSlot) < content.indexOfChild(settings))
        assertEquals("menu settings label is localized as Settings", "تنظیمات", a.getString(com.ayar.agent.R.string.app_settings))
        assertFalse("main chat action bar is hidden", a.actionBar?.isShowing ?: true)
        val mainTabs = priv<MainTabs>(a, "tabs")
        assertTrue("Projects menu item is handled", mainTabs.handleMainMenuSelection(MainTabs.MENU_PROJECTS))
        idle()
        assertEquals(View.VISIBLE, decor.findViewWithTag<View>("tab-projects-panel").visibility)
        settings.performClick()
        assertEquals(com.ayar.agent.ui.SettingsActivity::class.java.name, shadowOf(a).nextStartedActivity.component?.className)
        assertFalse("unknown menu item is ignored", mainTabs.handleMainMenuSelection(-1))
        mainTabs.select(com.ayar.agent.chat.TabNav.Tab.CHAT); idle()
        assertEquals("the main thread is remembered", priv<OfflineChatViewModel>(a, "vm").chat.id, App.hub.settings.mainOfflineChatId)
        val frame = decor.findViewWithTag<android.widget.FrameLayout>("main-frame")
        val chat = frame.getChildAt(0)
        assertEquals(View.VISIBLE, chat.visibility)

        assertNull("4.1: no Tools tab", decor.findViewWithTag<View>("tab-tools"))
        mainTabs.select(com.ayar.agent.chat.TabNav.Tab.PROJECTS); idle()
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
        MainTabs.switchMode(a); idle()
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
        assertNotNull("split chat header", a.window.decorView.findViewWithTag<View>("main-chat-header"))
        assertNotNull("left chat options button", a.window.decorView.findViewWithTag<View>("chat-options-menu"))
        assertNotNull("centered Nova owl", a.window.decorView.findViewWithTag<View>("header-nova-menu"))
        assertNotNull("right Settings gear", a.window.decorView.findViewWithTag<View>("header-settings"))
        val vm = priv<Any>(a, "vm")
        assertEquals("ses_main_40", vm.javaClass.getMethod("getSessionId").invoke(vm))
        shot(a, "05-main-online-en-light")
    }

    @Test fun plainChatsUseTheSharedHeaderWithoutMainTabs() {
        prefs(false, "en")
        val i = Intent(App.instance, OfflineChatActivity::class.java)
        val a = Robolectric.buildActivity(OfflineChatActivity::class.java, i).setup().get(); idle()
        val decor = a.window.decorView
        assertEquals(null, decor.findViewWithTag<View>("main-tabs"))
        assertNotNull("historical chat has the shared three-control header", decor.findViewWithTag<View>("main-chat-header"))
        assertNotNull("historical chat has the left chat menu", decor.findViewWithTag<View>("chat-options-menu"))
        val nova = decor.findViewWithTag<View>("header-nova-menu")
        assertNotNull("historical chat keeps Nova centered in the shared header", nova)
        assertNotNull("historical chat has the right Settings gear", decor.findViewWithTag<View>("header-settings"))
        assertEquals("shared header Nova slot is 48dp", (48 * a.resources.displayMetrics.density).toInt(), nova.layoutParams.width)
    }
}
