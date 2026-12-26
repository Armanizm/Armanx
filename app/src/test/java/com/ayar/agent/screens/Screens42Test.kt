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
import com.ayar.agent.api.SessionInfo
import com.ayar.agent.chat.ChatMode
import com.ayar.agent.chat.OfflineChatStore
import com.ayar.agent.data.ServerMode
import com.ayar.agent.ui.BaseActivity
import com.ayar.agent.ui.ChatActivity
import com.ayar.agent.ui.HistoryList
import com.ayar.agent.ui.HomeActivity
import com.ayar.agent.ui.MainTabs
import com.ayar.agent.ui.OfflineChatActivity
import com.ayar.agent.ui.SettingsActivity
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.time.Duration

/**
 * 4.2: the unified history in «پروژه‌ها» (one list, mode icons, project badges, search, «بیشتر», long-press), the
 * shared ⋮ menu of both chats, HomeActivity as a router only, and the tidied Settings → «پیشرفته».
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi", application = ScreensApp::class)
class Screens42Test {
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
    private fun <T> priv(o: Any, name: String): T {
        var c: Class<*>? = o.javaClass
        while (c != null) {
            runCatching { return c!!.getDeclaredField(name).apply { isAccessible = true }.get(o) as T }
            c = c.superclass
        }
        error("no field $name")
    }

    private fun tagged(v: View, tag: String, out: MutableList<View> = ArrayList()): List<View> {
        if (v.tag == tag) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) tagged(v.getChildAt(i), tag, out)
        return out
    }

    private fun texts(v: View, out: MutableList<String> = ArrayList()): List<String> {
        if (v is TextView && v.visibility == View.VISIBLE && v !is EditText) out += v.text.toString()
        if (v is ViewGroup && v.visibility == View.VISIBLE) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private fun layout(a: Activity) {
        val decor = a.window.decorView
        val w = a.resources.displayMetrics.widthPixels; val h = a.resources.displayMetrics.heightPixels
        repeat(2) {
            decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, w, h)
        }
    }

    private fun shot(a: Activity, name: String) {
        idle(300); layout(a)
        val w = a.resources.displayMetrics.widthPixels; val h = a.resources.displayMetrics.heightPixels
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        a.window.decorView.draw(Canvas(bmp))
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shotDialog(a: Activity, d: android.app.Dialog, name: String) {
        idle(300); layout(a)
        val w = a.resources.displayMetrics.widthPixels; val h = a.resources.displayMetrics.heightPixels
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        a.window.decorView.draw(canvas)
        canvas.drawColor(0x99000000.toInt())
        val dv = d.window!!.decorView
        dv.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST))
        dv.layout(0, 0, w, dv.measuredHeight)
        canvas.save(); canvas.translate(0f, (h - dv.measuredHeight).toFloat()); dv.draw(canvas); canvas.restore()
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val now = System.currentTimeMillis()
    private fun sessions(fa: Boolean) = listOf(
        SessionInfo("s1", if (fa) "گفتگوی اصلی" else "Main chat", "/root/projects", now - 2 * 60_000),
        SessionInfo("s2", if (fa) "رفع خطای ورود" else "Fix the login bug", "/root/projects/site", now - 40 * 60_000),
        SessionInfo("s3", "New session - Fri 2026-12-25 1:22 AM (UTC+03:30)", "/root/projects/oc_app", now - 5 * 3_600_000L),
    ) + (1..20).map { SessionInfo("old$it", (if (fa) "گفتگوی قدیمی " else "Old chat ") + it, "/root/projects", now - (3 + it) * 86_400_000L) }
    private fun chats(fa: Boolean) = listOf(
        OfflineChatStore.Brief("c1", if (fa) "سلام" else "Hello", now - 20 * 60_000, 4, if (fa) "سلام! امروز روی چه کار کنیم؟" else "Hi! What shall we work on?"),
        OfflineChatStore.Brief("c2", if (fa) "یادداشت‌های انتشار" else "Release notes", now - 3 * 3_600_000L, 6, if (fa) "آماده‌ام." else "Ready.", "/root/projects/notes"),
    )

    /** The main chat of [mode] on the «پروژه‌ها» tab, with the history filled from the samples. */
    private fun projectsTab(dark: Boolean, lang: String, mode: ChatMode = ChatMode.OFFLINE): Pair<Activity, HistoryList> {
        prefs(dark, lang)
        App.hub.settings.chatMode = mode
        App.hub.settings.mainSessionId = "s1"
        val cls = if (mode == ChatMode.OFFLINE) OfflineChatActivity::class.java else ChatActivity::class.java
        val a = Robolectric.buildActivity(cls, Intent(App.instance, cls).putExtra(MainTabs.EXTRA_MAIN, true)).setup().get(); idle()
        a.window.decorView.findViewWithTag<View>("tab-projects").performClick(); idle()
        val tabs = priv<MainTabs>(a, "tabs")
        val h = priv<HistoryList>(tabs, "history")
        h.showForTest(sessions(lang == "fa"), chats(lang == "fa")); idle()
        return a to h
    }

    @Test fun unifiedHistoryMixesModesNewestFirstWithBadgesAndPaging() {
        val (a, _) = projectsTab(false, "fa")
        val decor = a.window.decorView
        val online = tagged(decor, "conv-online"); val offline = tagged(decor, "conv-offline")
        assertEquals("one page of 15", 15, online.size + offline.size)
        assertEquals("both offline chats are among the newest", 2, offline.size)
        assertTrue("project badges", tagged(decor, "proj-badge").size >= 3)
        assertTrue("no raw ISO titles", texts(decor).none { com.ayar.agent.chat.ChatTitles.hasRawStamp(it) })
        val more = decor.findViewWithTag<View>("history-more")
        assertEquals(View.VISIBLE, more.visibility)
        shot(a, "42-01-history-fa-light")
        more.performClick(); idle()
        assertEquals(25, tagged(decor, "conv-online").size + tagged(decor, "conv-offline").size)
        assertEquals(View.GONE, more.visibility)
    }

    @Test fun searchFiltersAndShowsAPersianEmptyState() {
        val (a, _) = projectsTab(false, "fa")
        val decor = a.window.decorView
        val search = decor.findViewWithTag<EditText>("history-search")
        search.setText("ورود"); idle()
        assertEquals(1, tagged(decor, "conv-online").size + tagged(decor, "conv-offline").size)
        search.setText("notes"); idle()
        assertEquals("project name matches", 1, tagged(decor, "conv-offline").size)
        search.setText("هیچ‌چیز چنین"); idle()
        val empty = decor.findViewWithTag<TextView>("history-empty")
        assertEquals(a.getString(R.string.history_no_match), empty.text.toString())
        assertTrue(Regex("[\u0600-\u06FF]").containsMatchIn(empty.text))
        shot(a, "42-02-history-search-empty-fa-light")
    }

    @Test fun englishHistoryIsAllEnglishDark() {
        val (a, _) = projectsTab(true, "en")
        val all = texts(a.window.decorView)
        val persian = all.filter { Regex("[\u0600-\u06FF]").containsMatchIn(it) }
        assertTrue("Persian text in the English Projects tab: $persian", persian.isEmpty())
        shot(a, "42-03-history-en-dark")
    }

    @Test fun longPressOffersOpenContinueAndDeleteWithConfirm() {
        val (a, _) = projectsTab(false, "en")
        val decor = a.window.decorView
        // a plain online chat (not main, not a project): open · continue in main chat · delete
        val plain = tagged(decor, "conv-online").first { texts(it).any { t -> t.startsWith("Old chat") } }
        plain.performLongClick(); idle()
        val sheet = ShadowDialog.getLatestDialog()
        val labels = texts(sheet.window!!.decorView)
        assertTrue(labels.toString(), labels.contains(a.getString(R.string.h_open)))
        assertTrue(labels.toString(), labels.contains(a.getString(R.string.tab_continue_main)))
        assertTrue(labels.toString(), labels.contains(a.getString(R.string.delete)))
        shotDialog(a, sheet, "42-04-history-longpress-en-light")
        sheet.dismiss()
        // a project chat: no «continue in main chat»
        val proj = tagged(decor, "conv-offline").first { texts(it).any { t -> t == "Release notes" } }
        proj.performLongClick(); idle()
        val labels2 = texts(ShadowDialog.getLatestDialog().window!!.decorView)
        assertFalse(labels2.contains(a.getString(R.string.tab_continue_main)))
        ShadowDialog.getLatestDialog().dismiss()
    }

    @Test fun tappingRowsOpensTheRightChat() {
        val (a, _) = projectsTab(false, "en")
        val decor = a.window.decorView
        // a project's offline chat → that project's own chat screen
        tagged(decor, "conv-offline").first { texts(it).contains("Release notes") }.performClick(); idle()
        val next = shadowOf(a).nextStartedActivity
        assertEquals(OfflineChatActivity::class.java.name, next.component?.className)
        assertEquals("/root/projects/notes", next.getStringExtra(com.ayar.agent.ui.ProjectChat.EXTRA_PROJECT))
        // a project's online chat → ChatPageActivity in that folder
        tagged(decor, "conv-online").first { texts(it).contains("Fix the login bug") }.performClick(); idle()
        val n2 = shadowOf(a).nextStartedActivity
        assertEquals(com.ayar.agent.ui.ChatPageActivity::class.java.name, n2.component?.className)
        assertEquals("s2", n2.getStringExtra(ChatActivity.EXTRA_SESSION))
        // the online main thread from the offline main chat → switch mode to the online main chat
        tagged(decor, "conv-online").first { texts(it).contains("Main chat") }.performClick(); idle()
        assertEquals(ChatMode.ONLINE, App.hub.settings.chatMode)
        val n3 = shadowOf(a).nextStartedActivity
        assertEquals(ChatActivity::class.java.name, n3.component?.className)
        assertTrue(n3.getBooleanExtra(MainTabs.EXTRA_MAIN, false))
    }

    @Test fun chatMenusAreShortAndTheSameInBothModes() {
        fun topLabels(mode: ChatMode, name: String): List<String> {
            val (a, _) = projectsTab(false, "en", mode)
            a.window.decorView.findViewWithTag<View>("tab-chat").performClick(); idle()
            val b = a as BaseActivity
            b.invalidateOptionsMenu(); idle(); shadowOf(b).optionsMenu
            val d = b.showBranchMenu()!!
            val labels = tagged(d.window!!.decorView, "title").map { (it as TextView).text.toString() }
            shotDialog(a, d, name)
            d.dismiss()
            return labels
        }
        val off = topLabels(ChatMode.OFFLINE, "42-05-menu-offline-en-light")
        val on = topLabels(ChatMode.ONLINE, "42-06-menu-online-en-light")
        assertTrue(off.toString(), off.size in 4..6)
        assertEquals("same top-level labels (model name aside)", on.map { it.substringBefore(':') }, off.map { it.substringBefore(':') })
        assertFalse(on.contains("Chats"))
    }

    @Test fun homeActivityOnlyRoutes() {
        prefs(false, "fa")
        App.hub.settings.chatMode = ChatMode.OFFLINE
        val c = Robolectric.buildActivity(HomeActivity::class.java, Intent(App.instance, HomeActivity::class.java)).setup(); idle()
        val next = shadowOf(c.get()).nextStartedActivity
        assertEquals(OfflineChatActivity::class.java.name, next.component?.className)
        assertTrue(next.getBooleanExtra(MainTabs.EXTRA_MAIN, false))
        assertTrue(c.get().isFinishing)
    }

    @Test fun advancedSettingsAreGroupedWithoutTheToolsList() {
        prefs(false, "en")
        val a = Robolectric.buildActivity(SettingsActivity::class.java, Intent(App.instance, SettingsActivity::class.java)
            .putExtra(SettingsActivity.EXTRA_BRANCH, SettingsActivity.B_ADVANCED)).setup().get(); idle()
        val all = texts(a.window.decorView)
        assertFalse("«Tools» list is gone from Advanced", all.contains(a.getString(R.string.tools_title)))
        assertTrue(all.contains(a.getString(R.string.st_title)))
        assertTrue(all.contains(a.getString(R.string.crash_reports)))
        assertTrue("English only: " + all.filter { Regex("[\u0600-\u06FF]").containsMatchIn(it) }, all.none { Regex("[\u0600-\u06FF]").containsMatchIn(it) })
        shot(a, "42-07-settings-advanced-en-light")
        val about = Robolectric.buildActivity(SettingsActivity::class.java, Intent(App.instance, SettingsActivity::class.java)
            .putExtra(SettingsActivity.EXTRA_BRANCH, SettingsActivity.B_ABOUT)).setup().get(); idle()
        assertNotNull(about.window.decorView.findViewWithTag<View>("about-opencode"))
        shot(about, "42-08-settings-about-en-light")
    }
}
