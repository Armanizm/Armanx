package com.ayar.agent.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import com.ayar.agent.App
import com.ayar.agent.api.Block
import com.ayar.agent.api.HistoryItem
import com.ayar.agent.api.PermissionReq
import com.ayar.agent.api.SessionInfo
import com.ayar.agent.api.ToolStatus
import com.ayar.agent.chat.OfflineChatStore
import com.ayar.agent.data.ServerMode
import com.ayar.agent.goals.Goal
import com.ayar.agent.goals.GoalModel
import com.ayar.agent.goals.GoalState
import com.ayar.agent.goals.PendingAsk
import com.ayar.agent.ui.ChatActivity
import com.ayar.agent.ui.HomeActivity
import com.ayar.agent.ui.SettingsActivity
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

/**
 * 3.5.1 screenshot renders at the user's phone size (Poco X6 Pro: 1220×2712, ~440dpi → 444×986dp), English (LTR, what the
 * user uses) as the main set plus Persian (RTL) for a few screens, light and dark (test-only).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "w444dp-h986dp-440dpi", application = ScreensApp::class)
class Screens351Test {
    private val out = File(System.getProperty("screens.out") ?: "build/screens").apply { mkdirs() }
    private fun mode(dark: Boolean) = if (dark) "dark" else "light"

    private fun prefs(dark: Boolean, lang: String = "en") {
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
            .putString("lang", lang).putString("theme", if (dark) "dark" else "light")
            .putBoolean("auto_connect", false).putBoolean("auto_start_server", false)
            .putBoolean("configured", true).putBoolean("onboarded", true)
            .putBoolean("storage_notice_231", true).putBoolean("storage_migrated_231", true).commit()
        App.hub.settings.mode = ServerMode.EXTERNAL
    }

    private fun idle(ms: Long = 400) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    // 3.6: chat / pending / state moved into the chat ViewModels (field "vm")
    private fun field(o: Any, name: String): Any? = runCatching { o.javaClass.getDeclaredField(name) }.getOrNull()?.apply { isAccessible = true }?.get(o)
        ?: o.javaClass.getDeclaredField("vm").apply { isAccessible = true }.get(o).let { vm -> vm.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(vm) }
    private fun call(o: Any, name: String) = o.javaClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(o)
    private fun setField(o: Any, name: String, v: Any?) = o.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(o, v)

    private fun <T : Activity> launch(cls: Class<T>, i: Intent = Intent(App.instance, cls)): T {
        val c = Robolectric.buildActivity(cls, i).setup()
        idle()
        return c.get()
    }

    private fun tagged(v: View, tag: String, out: MutableList<View> = ArrayList()): List<View> {
        if (v.tag == tag) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) tagged(v.getChildAt(i), tag, out)
        return out
    }

    private fun layout(a: Activity) {
        val decor = a.window.decorView
        val w = a.resources.displayMetrics.widthPixels; val h = a.resources.displayMetrics.heightPixels
        val d = a.resources.displayMetrics.density
        val ins = android.view.WindowInsets.Builder()
            .setInsets(android.view.WindowInsets.Type.statusBars(), android.graphics.Insets.of(0, (28 * d).toInt(), 0, 0))
            .setInsets(android.view.WindowInsets.Type.navigationBars(), android.graphics.Insets.of(0, 0, 0, (48 * d).toInt()))
            .build()
        decor.dispatchApplyWindowInsets(ins)
        repeat(2) {
            decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, w, h)
        }
    }

    private fun shot(a: Activity, name: String) {
        idle(300)
        layout(a)
        val w = a.resources.displayMetrics.widthPixels; val h = a.resources.displayMetrics.heightPixels
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        a.window.decorView.draw(Canvas(bmp))
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The activity under a dim, and a bottom sheet dialog's window drawn at the bottom. */
    private fun shotSheet(a: Activity, d: android.app.Dialog, name: String) {
        idle(300)
        layout(a)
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
    private fun sessions(fa: Boolean) = if (!fa) listOf(
        SessionInfo("s1", "Run the test suite", "/root/projects/oc_app", now - 5 * 60_000),
        SessionInfo("s2", "New session - 2026-12-24T21:52:58.210Z", "/root/projects/oc_app", now - 20_000),
        SessionInfo("s3", "Fix the login bug", "/root/projects/site", now - 2 * 86_400_000L),
    ) + (4..12).map { SessionInfo("s$it", "Refactor module $it", "/root/projects/site", now - it * 86_400_000L) } else listOf(
        SessionInfo("s1", "اجرای آزمون‌ها", "/root/projects/oc_app", now - 5 * 60_000),
        SessionInfo("s2", "New session - 2026-12-24T21:52:58.210Z", "/root/projects/oc_app", now - 20_000),
        SessionInfo("s3", "Fix the login bug", "/root/projects/site", now - 2 * 86_400_000L),
    )
    private fun chats(fa: Boolean) = listOf(
        OfflineChatStore.Brief("c1", if (fa) "سلام" else "Hello", now - 86_400_000L - 3_600_000, 4, if (fa) "سلام! امروز روی چه چیزی کار کنیم؟" else "Hi! What shall we work on today?"),
        OfflineChatStore.Brief("c2", if (fa) "خلاصهٔ PDF قرارداد" else "Contract PDF summary", now - 3 * 86_400_000L, 2, if (fa) "سه بند مهم دارد." else "It has three key clauses."),
    )
    private fun goals(approval: Boolean, fa: Boolean) = listOf(
        Goal("g1", if (fa) "مرتب کردن پوشهٔ دانلود" else "Tidy the Downloads folder", if (fa) "فایل‌ها را بر اساس نوع بچین" else "Sort files by type", GoalModel(false, "qwen3.5-4b"),
            state = if (approval) GoalState.WAITING_APPROVAL else GoalState.DONE, createdAt = now - 4 * 86_400_000L, updatedAt = now - 10 * 60_000,
            pending = if (approval) PendingAsk("move_path", "{\"from\":\"/sdcard/Download/a.pdf\",\"to\":\"/sdcard/Download/PDF/\"}", "outside", "k", now, false) else null),
    )

    private fun home(dark: Boolean, approval: Boolean, lang: String, name: String, bottom: Boolean) {
        prefs(dark, lang)
        HomeActivity.filter = com.ayar.agent.chat.HomeModel.Filter()
        App.hub.pendingPermissions.clear(); App.hub.busySessions.clear()
        if (approval) {
            App.hub.pendingPermissions["p1"] = PermissionReq("p1", "s1", "bash", listOf("npm test"), null)
            App.hub.busySessions.add("s2")
        }
        val a = launch(HomeActivity::class.java)
        a.showForTest(sessions(lang == "fa"), chats(lang == "fa"), goals(approval, lang == "fa"))
        idle()
        if (bottom) { layout(a); idle(); layout(a); (tagged(a.window.decorView, "home-scroll").first() as android.widget.ScrollView).scrollTo(0, 100_000); idle() }
        shot(a, name)
        App.hub.pendingPermissions.clear(); App.hub.busySessions.clear()
    }

    @Test fun home_bottom_en_light() = home(false, false, "en", "10-home-bottom-en-light", bottom = true)
    @Test fun home_bottom_en_dark() = home(true, false, "en", "11-home-bottom-en-dark", bottom = true)
    @Test fun home_approval_en_light() = home(false, true, "en", "12-home-approval-en-light", bottom = false)
    @Test fun home_fa_light() = home(false, true, "fa", "13-home-approval-fa-light", bottom = false)

    // ---------------------------------------------------------------- online chat

    private fun onlineChat(dark: Boolean, lang: String, title: String = "New session - 2026-12-24T21:52:58.210Z"): ChatActivity {
        prefs(dark, lang)
        App.hub.settings.activeDirectory = "/root/projects/demo_app"
        val i = Intent(App.instance, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_SESSION, "ses_351").putExtra(ChatActivity.EXTRA_TITLE, title)
        val a = launch(ChatActivity::class.java, i)
        (field(a, "header") as com.ayar.agent.ui.ChatHeader).setModel("DeepSeek: DeepSeek V3.1 Terminus (free) h 1214 Free", free = true)
        return a
    }

    private fun empty(dark: Boolean, lang: String, name: String) {
        val a = onlineChat(dark, lang)
        runCatching { setField(a, "historyLoaded", true); call(a, "updateEmptyState") }
        idle(800)
        shot(a, name)
        App.hub.settings.activeDirectory = ""
    }

    @Test fun empty_en_light() = empty(false, "en", "20-online-empty-en-light")
    @Test fun empty_en_dark() = empty(true, "en", "21-online-empty-en-dark")
    @Test fun empty_fa_light() = empty(false, "fa", "22-online-empty-fa-light")

    private fun composerLong(dark: Boolean) {
        val a = onlineChat(dark, "en", "Release notes for 3.5.1")
        val state = field(a, "state") as com.ayar.agent.chat.ChatState
        state.loadHistory(listOf(HistoryItem.User("u1", "Write the release notes for 3.5.1"),
            HistoryItem.Assistant("a1", listOf(Block.Text("x0", "Here is a first draft of the **3.5.1** notes: layers and frames, a fitted composer, friendly titles.")), null)))
        call(field(a, "adapter")!!, "refresh")
        setField(a, "historyLoaded", true); call(a, "updateEmptyState")
        (field(a, "header") as com.ayar.agent.ui.ChatHeader).setModel("qwen/qwen3-coder-480b-a35b-instruct-turbo-preview-extended:free", free = true)
        (field(a, "input") as android.widget.EditText).setText("Also add a short section about the new black and white icon")
        setField(a, "serverContext", com.ayar.agent.api.ContextUsage(46_000, 128_000)); call(a, "renderUsage")
        idle(400)
        shot(a, "3" + (if (dark) "1" else "0") + "-composer-long-model-en-" + mode(dark))
        App.hub.settings.activeDirectory = ""
    }
    @Test fun composer_long_light() = composerLong(false)
    @Test fun composer_long_dark() = composerLong(true)

    // ---------------------------------------------------------------- timeline + approval card

    private fun timeline(dark: Boolean, lang: String, name: String, approval: Boolean) {
        val a = onlineChat(dark, lang, if (lang == "fa") "چرا پخش‌کننده روی تلویزیون بسته می‌شود" else "Why the player closes on the TV")
        val state = field(a, "state") as com.ayar.agent.chat.ChatState
        fun tool(id: String, n: String, input: String, ms: Long) = Block.Tool(id, n, ToolStatus.COMPLETED, input, "ok", ms)
        val fa = lang == "fa"
        state.loadHistory(listOf(
            HistoryItem.User("u1", if (fa) "بررسی کن چرا پخش‌کننده روی تلویزیون بسته می‌شود" else "Find out why the player closes on the TV"),
            HistoryItem.Assistant("a1", listOf(
                Block.Text("x0", if (fa) "اول آزمون‌های پخش‌کننده را اجرا می‌کنم." else "First I'll run the player tests to see the error."),
                tool("t1", "bash", "{\"command\":\"npm test -- player\"}", 2400), tool("t2", "grep", "{\"pattern\":\"onError\"}", 2400),
                Block.Text("x1", if (fa) "دو یافته: آزمون پخش‌کننده شکست می‌خورد." else "Two findings: the player test fails and the error handler hides it."),
                tool("t3", "bash", "{\"command\":\"./gradlew assembleDebug\"}", 2400), tool("t4", "bash", "{\"command\":\"adb logcat -d\"}", 2400),
                tool("t6", "edit", "{\"filePath\":\"src/player/Codec.kt\"}", 700), tool("t7", "bash", "{\"command\":\"npm test\"}", 9800),
                Block.Text("x3", if (fa) "درست شد ✓\n\nکدک صوتی پشتیبانی نمی‌شد؛ حالا به **AAC** برمی‌گردد." else "Fixed ✓\n\nThe TV did not support the audio codec; it now falls back to **AAC** and the tests are green."),
            ), null),
        ))
        if (approval) state.apply(com.ayar.agent.api.AgentEvent.PermissionAsked(PermissionReq("p9", "ses_351", "bash", listOf("rm -rf build/"), null)))
        call(field(a, "adapter")!!, "refresh")
        runCatching { setField(a, "historyLoaded", true); call(a, "updateEmptyState") }
        idle(600)
        if (!approval) {
            layout(a)
            tagged(a.window.decorView, "tl-head").firstOrNull()?.performClick(); idle(); layout(a)
            (field(a, "list") as androidx.recyclerview.widget.RecyclerView).scrollToPosition(0); idle(300)
        }
        shot(a, name)
        App.hub.settings.activeDirectory = ""
    }

    @Test fun timeline_en_light() = timeline(false, "en", "40-chat-timeline-en-light", approval = false)
    @Test fun timeline_en_dark() = timeline(true, "en", "41-chat-timeline-en-dark", approval = false)
    @Test fun approval_en_light() = timeline(false, "en", "42-approval-card-en-light", approval = true)
    @Test fun approval_en_dark() = timeline(true, "en", "43-approval-card-en-dark", approval = true)
    @Test fun timeline_fa_light() = timeline(false, "fa", "44-chat-timeline-fa-light", approval = false)

    // ---------------------------------------------------------------- offline chat (composer + ⋮ sheet)

    private fun offline(dark: Boolean, lang: String) {
        prefs(dark, lang)
        val a = launch(com.ayar.agent.ui.OfflineChatActivity::class.java)
        val chat = field(a, "chat") as com.ayar.agent.chat.OfflineChat
        val fa = lang == "fa"
        chat.title = if (fa) "خلاصهٔ PDF قرارداد" else "Contract PDF summary"
        chat.messages += com.ayar.agent.chat.OfflineMessage("user", "x", if (fa) "این قرارداد را خلاصه کن" else "Summarise this contract")
        chat.messages += com.ayar.agent.chat.OfflineMessage("assistant", if (fa) "سه بند مهم دارد: **مدت**، **مبلغ** و **شرایط فسخ**." else "It has three key clauses: **term** (one year), **amount** and **termination** with one month's notice.")
        call(a, "renderAll"); call(a, "renderState")
        idle()
        shot(a, "5" + (if (fa) "2" else if (dark) "1" else "0") + "-offline-chat-$lang-" + mode(dark))
        if (!dark && !fa) (a as com.ayar.agent.ui.BaseActivity).let { b ->
            b.invalidateOptionsMenu(); idle(); shadowOf(b).optionsMenu
            b.showBranchMenu()?.let { d -> shotSheet(a, d, "60-sheet-menu-en-light"); d.dismiss() }
        }
    }
    @Test fun offline_en_light() = offline(false, "en")
    @Test fun offline_en_dark() = offline(true, "en")
    @Test fun offline_fa_light() = offline(false, "fa")

    // ---------------------------------------------------------------- settings

    private fun settings(dark: Boolean, lang: String) {
        prefs(dark, lang)
        shot(launch(SettingsActivity::class.java), "7" + (if (lang == "fa") "4" else if (dark) "1" else "0") + "-settings-root-$lang-" + mode(dark))
        if (lang == "en") {
            val b = launch(SettingsActivity::class.java, Intent(App.instance, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_BRANCH, SettingsActivity.B_LOOK))
            shot(b, "7" + (if (dark) "3" else "2") + "-settings-look-en-" + mode(dark))
        }
    }
    @Test fun settings_en_light() = settings(false, "en")
    @Test fun settings_en_dark() = settings(true, "en")
    @Test fun settings_fa_light() = settings(false, "fa")
}
