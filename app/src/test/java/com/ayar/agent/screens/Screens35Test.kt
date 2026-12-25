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

/** 3.5 screenshot renders: Home «گفتگوها», approvals, the step timeline, the composer and the settings categories (test-only). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "w392dp-h860dp-xhdpi", application = ScreensApp::class)
class Screens35Test {
    private val out = File(System.getProperty("screens.out") ?: "build/screens").apply { mkdirs() }
    private fun mode(dark: Boolean) = if (dark) "dark" else "light"

    private fun prefs(dark: Boolean) {
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
            .putString("lang", "fa").putString("theme", if (dark) "dark" else "light")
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

    // ---------------------------------------------------------------- Home

    private val now = System.currentTimeMillis()
    private val sessions = listOf(
        SessionInfo("s1", "اجرای آزمون‌ها", "/root/projects/oc_app", now - 5 * 60_000),
        SessionInfo("s2", "توضیح این پروژه", "/root/projects/oc_app", now - 20_000),
        SessionInfo("s3", "Fix the login bug", "/root/projects/site", now - 2 * 86_400_000L),
    )
    private val chats = listOf(
        OfflineChatStore.Brief("c1", "سلام", now - 86_400_000L - 3_600_000, 4, "سلام! امروز روی چه چیزی کار کنیم؟"),
        OfflineChatStore.Brief("c2", "شروع یادداشت‌های انتشار", now - 30 * 3_600_000L, 6, "هر وقت آماده بودید شروع می‌کنیم.", "/root/projects/oc_app"),
        OfflineChatStore.Brief("c3", "خلاصهٔ PDF قرارداد", now - 3 * 86_400_000L, 2, "سه بند مهم دارد: مدت، مبلغ و فسخ."),
    )
    private fun goals(approval: Boolean) = listOf(
        Goal("g1", "مرتب کردن پوشهٔ دانلود", "فایل‌ها را بر اساس نوع در پوشه‌ها بچین", GoalModel(false, "qwen3.5-4b"),
            state = if (approval) GoalState.WAITING_APPROVAL else GoalState.DONE, createdAt = now - 4 * 86_400_000L, updatedAt = now - 10 * 60_000,
            pending = if (approval) PendingAsk("move_path", "{\"from\":\"/sdcard/Download/a.pdf\",\"to\":\"/sdcard/Download/PDF/\"}", "outside", "k", now, false) else null),
    )

    @Test fun home_light() = home(false, approval = false)
    @Test fun home_dark() = home(true, approval = false)
    @Test fun home_approval_light() = home(false, approval = true)
    @Test fun home_approval_dark() = home(true, approval = true)
    private fun home(dark: Boolean, approval: Boolean) {
        prefs(dark)
        HomeActivity.filter = com.ayar.agent.chat.HomeModel.Filter()
        App.hub.pendingPermissions.clear(); App.hub.busySessions.clear()
        if (approval) {
            App.hub.pendingPermissions["p1"] = PermissionReq("p1", "s1", "bash", listOf("npm test"), null)
            App.hub.busySessions.add("s2")
        }
        val a = launch(HomeActivity::class.java)
        a.showForTest(sessions, chats, goals(approval))
        idle()
        shot(a, (if (approval) "91-home-approval-" else "90-home-") + mode(dark))
        if (approval) assertTrue(tagged(a.window.decorView, "allow").size >= 2)
        if (!approval && !dark) {
            // the ＋ sheet and «همهٔ گفتگوها»
            val fab = tagged(a.window.decorView, "home-fab").first(); fab.performClick(); idle()
            org.robolectric.shadows.ShadowDialog.getLatestDialog()?.let { shotSheet(a, it, "92-home-new-sheet-light"); it.dismiss() }
            val all = launch(HomeActivity::class.java, Intent(App.instance, HomeActivity::class.java).putExtra(HomeActivity.EXTRA_ALL, true))
            all.showForTest(sessions, chats, goals(false)); idle()
            shot(all, "93-home-all-light")
        }
        App.hub.pendingPermissions.clear(); App.hub.busySessions.clear()
    }

    // ---------------------------------------------------------------- chat timeline + composer

    @Test fun timeline_light() = timeline(false)
    @Test fun timeline_dark() = timeline(true)
    private fun timeline(dark: Boolean) {
        prefs(dark)
        App.hub.settings.activeDirectory = "/root/projects/demo_app"
        val i = Intent(App.instance, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_SESSION, "ses_tl").putExtra(ChatActivity.EXTRA_TITLE, "چرا پخش‌کننده روی تلویزیون بسته می‌شود")
        val a = launch(ChatActivity::class.java, i)
        val state = field(a, "state") as com.ayar.agent.chat.ChatState
        fun tool(id: String, name: String, input: String, ms: Long) = Block.Tool(id, name, ToolStatus.COMPLETED, input, "ok", ms)
        state.loadHistory(listOf(
            HistoryItem.User("u1", "بررسی کن چرا پخش‌کننده روی تلویزیون بسته می‌شود"),
            HistoryItem.Assistant("a1", listOf(
                Block.Text("x0", "اول آزمون‌های پخش‌کننده را اجرا می‌کنم تا خطا را ببینم."),
                tool("t1", "bash", "{\"command\":\"npm test -- player\"}", 2400), tool("t2", "grep", "{\"pattern\":\"onError\"}", 2400),
                Block.Text("x1", "دو یافته: آزمون پخش‌کننده شکست می‌خورد و کنترل‌کنندهٔ خطا آن را پنهان می‌کند."),
                tool("t3", "bash", "{\"command\":\"./gradlew assembleDebug\"}", 2400), tool("t4", "bash", "{\"command\":\"adb logcat -d\"}", 2400),
                tool("t5", "bash", "{\"command\":\"adb shell am start\"}", 2400),
                Block.Text("x2", "همان فرمان خط خطا را چاپ کرد؛ علت، تنظیم کدک است."),
                tool("t6", "edit", "{\"filePath\":\"src/player/Codec.kt\"}", 700), tool("t7", "bash", "{\"command\":\"npm test\"}", 9800),
                Block.Text("x3", "درست شد ✓\n\nکدک صوتی روی تلویزیون پشتیبانی نمی‌شد؛ حالا اگر پشتیبانی نشود به **AAC** برمی‌گردد و آزمون‌ها سبزند."),
            ), null),
        ))
        call(field(a, "adapter")!!, "refresh")
        runCatching { setField(a, "historyLoaded", true); call(a, "updateEmptyState") }
        idle(600)
        shot(a, "94-chat-timeline-collapsed-" + mode(dark))
        // open the run, then its second group
        layout(a)
        tagged(a.window.decorView, "tl-head").firstOrNull()?.performClick(); idle(); layout(a)
        val tl = tagged(a.window.decorView, "timeline").firstOrNull() as? ViewGroup
        val body = tl?.getChildAt(1) as? ViewGroup
        (0 until (body?.childCount ?: 0)).map { body!!.getChildAt(it) }.filter { it.isClickable }.getOrNull(1)?.performClick()
        idle(600)
        // show the timeline from its top (the list sits at the end by default)
        (field(a, "list") as androidx.recyclerview.widget.RecyclerView).scrollToPosition(0)
        idle(300)
        shot(a, "95-chat-timeline-expanded-" + mode(dark))
        App.hub.settings.activeDirectory = ""
    }

    @Test fun composer_offline_light() = composerOffline(false)
    @Test fun composer_offline_dark() = composerOffline(true)
    private fun composerOffline(dark: Boolean) {
        prefs(dark)
        val a = launch(com.ayar.agent.ui.OfflineChatActivity::class.java)
        val chat = field(a, "chat") as com.ayar.agent.chat.OfflineChat
        chat.title = "خلاصهٔ PDF قرارداد"
        chat.messages += com.ayar.agent.chat.OfflineMessage("user", "x", "این قرارداد را خلاصه کن")
        chat.messages += com.ayar.agent.chat.OfflineMessage("assistant", "سه بند مهم دارد: **مدت** (یک سال)، **مبلغ** و **شرایط فسخ** با یک ماه اطلاع قبلی.")
        call(a, "renderAll"); call(a, "renderState")
        idle()
        shot(a, "96-composer-offline-" + mode(dark))
        // the branched ⋮ menu of this screen
        if (!dark) (a as com.ayar.agent.ui.BaseActivity).let { b ->
            b.invalidateOptionsMenu(); idle()
            shadowOf(b).optionsMenu // created by Robolectric
            b.showBranchMenu()?.let { d -> shotSheet(a, d, "97-menu-branches-light"); d.dismiss() }
        }
    }

    // ---------------------------------------------------------------- settings

    @Test fun settings_light() = settings(false)
    @Test fun settings_dark() = settings(true)
    private fun settings(dark: Boolean) {
        prefs(dark)
        shot(launch(SettingsActivity::class.java), "98-settings-root-" + mode(dark))
        val b = launch(SettingsActivity::class.java, Intent(App.instance, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_BRANCH, SettingsActivity.B_AGENT))
        shot(b, "99-settings-agent-" + mode(dark))
    }
}
