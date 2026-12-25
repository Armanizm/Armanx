package com.ayar.agent.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.ScrollView
import com.ayar.agent.App
import com.ayar.agent.agent.AgentRunner
import com.ayar.agent.agent.AgentStep
import com.ayar.agent.agent.AgentTools
import com.ayar.agent.agent.Approval
import com.ayar.agent.agent.Decision
import com.ayar.agent.agent.StepStatus
import com.ayar.agent.agent.ToolCall
import com.ayar.agent.chat.OfflineAttachment
import com.ayar.agent.chat.OfflineChat
import com.ayar.agent.chat.OfflineMessage
import com.ayar.agent.data.ServerMode
import com.ayar.agent.selftest.CheckResult
import com.ayar.agent.selftest.CheckStatus
import com.ayar.agent.selftest.SelfTestReport
import com.ayar.agent.selftest.SelfTestRun
import com.ayar.agent.selftest.TestLevel
import com.ayar.agent.ui.AgentPanel
import com.ayar.agent.ui.SelfTestActivity
import com.ayar.agent.ui.SkillsActivity
import com.ayar.agent.ui.dp
import com.ayar.agent.ui.hint
import com.ayar.agent.ui.matchWrap
import com.ayar.agent.ui.vertical
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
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

/** 3.4 screenshot renders: «خودآزمایی», «مهارت‌ها», the zip chip, project mode and the diff approval card; light and dark (test-only). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "w392dp-h860dp-xhdpi", application = ScreensApp::class)
class Screens34Test {
    private val out = File(System.getProperty("screens.out") ?: "build/screens").apply { mkdirs() }
    private fun mode(dark: Boolean) = if (dark) "dark" else "light"

    private fun prefs(dark: Boolean) {
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
            .putString("lang", "fa").putString("theme", if (dark) "dark" else "light")
            .putBoolean("auto_connect", false).putBoolean("auto_start_server", false)
            .putBoolean("storage_notice_231", true).putBoolean("storage_migrated_231", true).commit()
    }

    private fun idle(ms: Long = 400) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    // 3.6: chat / pending / state moved into the chat ViewModels (field "vm")
    private fun field(o: Any, name: String): Any? = runCatching { o.javaClass.getDeclaredField(name) }.getOrNull()?.apply { isAccessible = true }?.get(o)
        ?: o.javaClass.getDeclaredField("vm").apply { isAccessible = true }.get(o).let { vm -> vm.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(vm) }
    private fun call(o: Any, name: String) = o.javaClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(o)
    private fun static(cls: Class<*>, name: String, v: Any?) = cls.getDeclaredField(name).apply { isAccessible = true }.set(null, v)

    private fun <T : Activity> launch(cls: Class<T>): T {
        val c = Robolectric.buildActivity(cls, Intent(App.instance, cls)).setup()
        idle()
        return c.get()
    }

    private fun shot(a: Activity, name: String, scrollTo: Float = 0f) {
        idle(300)
        val decor = a.window.decorView
        val w = a.resources.displayMetrics.widthPixels
        val h = a.resources.displayMetrics.heightPixels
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
        if (scrollTo > 0f) {
            val sv = a.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as? ScrollView
            if (sv != null) {
                val range = (sv.getChildAt(0).height + sv.paddingTop + sv.paddingBottom - sv.height).coerceAtLeast(0)
                sv.scrollTo(0, (range * scrollTo).toInt())
            }
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // ---------------------------------------------------------------- «خودآزمایی»

    @Test fun selftest_light() = selftest(false)
    @Test fun selftest_dark() = selftest(true)
    private fun selftest(dark: Boolean) {
        prefs(dark)
        val now = System.currentTimeMillis()
        fun r(id: String, fa: String, s: CheckStatus, d: String, ms: Long, lv: TestLevel = TestLevel.QUICK) = CheckResult(id, fa, id, s, d, ms, level = lv)
        val res = listOf(
            r("device", "اطلاعات برنامه و دستگاه", CheckStatus.PASS, "POCO 2311DRK48G · Android 16 (API 36)", 40),
            r("permissions", "وضعیت اجازه‌ها", CheckStatus.WARN, "✗ exact alarms", 30),
            r("linux", "راه‌اندازی لینوکس (proot)", CheckStatus.PASS, "Ubuntu 24.04 aarch64", 2400),
            r("files", "ابزارهای فایل (Download/Armanx/selftest)", CheckStatus.PASS, "write/read/move/delete ok", 310),
            r("android16", "قواعد اندروید ۱۵/۱۶ (سرویس، لبه‌تالبه، برگشت)", CheckStatus.PASS, "specialUse", 12),
            r("zip.project", "زیپ و حالت پروژه (باز کردن، ویرایش، بازگرداندن، خروجی)", CheckStatus.PASS, "ok", 180),
            r("ui.chat", "آزمون فشار گفتگو (۱۰ ثانیه)", CheckStatus.PASS, "1200 updates, 0 recoveries", 10_100),
            r("llm.load", "بارگذاری مدل آفلاین (llama-server)", CheckStatus.SKIP, "only in the full test", 0, TestLevel.FULL),
            r("opencode", "سرور OpenCode", CheckStatus.FAIL, "timeout after 150 s", 150_000),
        )
        static(SelfTestRun::class.java, "results", res)
        static(SelfTestRun::class.java, "report", SelfTestReport(TestLevel.QUICK, now - 170_000, now, res, listOf("app" to "3.4 (23)"), listOf("✓ delete selftest")))
        static(SelfTestRun::class.java, "state", SelfTestRun.State.DONE)
        val a = launch(SelfTestActivity::class.java)
        shot(a, "80-selftest-" + mode(dark))
        shot(a, "81-selftest-results-" + mode(dark), scrollTo = 1f)
        static(SelfTestRun::class.java, "results", emptyList<CheckResult>())
        static(SelfTestRun::class.java, "report", null)
        static(SelfTestRun::class.java, "state", SelfTestRun.State.IDLE)
    }

    // ---------------------------------------------------------------- «مهارت‌ها»

    @Test fun skills_light() = skills(false)
    @Test fun skills_dark() = skills(true)
    private fun skills(dark: Boolean) {
        prefs(dark)
        com.ayar.agent.skills.Skills.store(App.instance).seedStarters()
        val a = launch(SkillsActivity::class.java)
        shot(a, "82-skills-" + mode(dark))
    }

    // ---------------------------------------------------------------- zip chip + project mode

    private fun fakeProject(): String {
        App.hub.settings.mode = ServerMode.BUILTIN
        val rt = App.server.runtime
        rt.guest(com.ayar.agent.runtime.GuestSetup.READY_MARKER).apply { parentFile?.mkdirs(); writeText("ok") }
        rt.guest(com.ayar.agent.runtime.GuestSetup.OPENCODE_BIN).apply { parentFile?.mkdirs(); writeText("x") }
        val root = rt.guest("/root/projects/notes-app")
        fun f(p: String, t: String) = File(root, p).apply { parentFile?.mkdirs(); writeText(t) }
        f("README.md", "# Notes\n"); f("app/build.gradle", "plugins {}\n")
        val main = f("app/src/main/java/com/demo/notes/MainActivity.kt", "class MainActivity {\n    val title = \"Notes\"\n}\n")
        f("app/src/main/java/com/demo/notes/Store.kt", "object Store\n")
        val h = com.ayar.agent.project.ProjectHistory(root)
        listOf("edit_file app/src/main/java/com/demo/notes/MainActivity.kt", "edit_file app/build.gradle").forEach { l ->
            val n = h.begin(l); h.record(n, l.substringAfter(' ')) }
        main.writeText(main.readText().replace("\"Notes\"", "\"یادداشت‌ها\""))
        return "/root/projects/notes-app"
    }

    @Test fun zip_chip_light() = zipChip(false)
    @Test fun zip_chip_dark() = zipChip(true)
    private fun zipChip(dark: Boolean) {
        prefs(dark)
        val a = launch(com.ayar.agent.ui.OfflineChatActivity::class.java)
        val chat = field(a, "chat") as OfflineChat
        chat.title = "تحلیل سورس"
        val z = OfflineAttachment("notes-app.zip", OfflineAttachment.Kind.ZIP, "📦 ZIP notes-app.zip — 48 files", 1_830_000, true, zip = "/x/notes.zip", zipFiles = 48)
        chat.messages += OfflineMessage("user", "x", "این برنامه چه کار می‌کند؟ ساختارش را توضیح بده.", listOf(z))
        chat.messages += OfflineMessage("assistant", "این یک **برنامهٔ یادداشت اندروید** است (Kotlin، ۴۸ فایل):\n\n- `MainActivity.kt` صفحهٔ اصلی و فهرست یادداشت‌ها\n- `Store.kt` ذخیرهٔ یادداشت‌ها در فایل JSON\n- `build.gradle` با minSdk 26\n\nبرای تغییر کد، «باز کردن به‌عنوان پروژه» را بزنید.")
        @Suppress("UNCHECKED_CAST") val pending = field(a, "pending") as ArrayList<OfflineAttachment>
        pending += OfflineAttachment("weather-app.zip", OfflineAttachment.Kind.ZIP, "…", 920_000, false, zip = "/x/w.zip", zipFiles = 12)
        pending += OfflineAttachment("طرح.pdf", OfflineAttachment.Kind.PDF, "…", 412_000)
        call(a, "renderAll"); call(a, "renderChips")
        idle()
        shot(a, "83-zip-chip-" + mode(dark))
    }

    @Test fun project_mode_light() = projectMode(false)
    @Test fun project_mode_dark() = projectMode(true)
    private fun projectMode(dark: Boolean) {
        prefs(dark)
        val g = fakeProject()
        App.hub.settings.agentMode = true
        val a = launch(com.ayar.agent.ui.OfflineChatActivity::class.java)
        val chat = field(a, "chat") as OfflineChat
        chat.title = "notes-app"
        chat.project = g
        chat.messages += OfflineMessage("user", "x", "عنوان صفحهٔ اصلی را فارسی کن")
        chat.messages += OfflineMessage("assistant", "عنوان در `MainActivity.kt` (خط ۲) از «Notes» به «یادداشت‌ها» تغییر کرد. با «بازگرداندن» می‌توانید این گام را برگردانید و با «خروجی زیپ» پروژه را با پچ بگیرید.")
        call(a, "renderAll")
        repeat(12) { idle(100); Thread.sleep(60) } // the bar's counts are read off the main thread
        shot(a, "84-project-mode-" + mode(dark))
        App.hub.settings.agentMode = false
    }

    // ---------------------------------------------------------------- diff approval card

    @Test fun diff_approval_light() = diffApproval(false)
    @Test fun diff_approval_dark() = diffApproval(true)
    private fun diffApproval(dark: Boolean) {
        prefs(dark)
        val a = launch(SkillsActivity::class.java)
        a.title = "گفتگوی آفلاین"
        val chat = OfflineChat("c1", "notes-app", System.currentTimeMillis(), System.currentTimeMillis())
        val run = AgentRunner.Run("run-1", chat, "عنوان صفحهٔ اصلی را فارسی کن", "qwen3.5-4b", 0)
        val s1 = AgentStep(1, StepStatus.DONE, "جای عنوان را پیدا می‌کنم.", AgentTools.SEARCH_CODE, "{\n \"query\": \"title\"\n}",
            "app/src/main/java/com/demo/notes/MainActivity.kt:2: val title = \"Notes\"", durationMs = 300)
        val old = "class MainActivity {\n    val title = \"Notes\"\n    fun show() = println(title)\n}\n"
        val call = ToolCall("c2", AgentTools.EDIT_FILE, JSONObject().put("path", "app/src/main/java/com/demo/notes/MainActivity.kt")
            .put("find", "val title = \"Notes\"").put("replace", "val title = \"یادداشت‌ها\""))
        val preview = com.ayar.agent.project.CodeEdit.replace(old, call.str("find"), call.str("replace"), path = "app/src/main/java/com/demo/notes/MainActivity.kt").diff
        val risk = Approval.classify(call, { true }, { true })
        val s2 = AgentStep(2, StepStatus.WAITING, "عنوان را با edit_file عوض می‌کنم.", call.name, com.ayar.agent.agent.AgentLoop.argsText(call), risk = risk.reason)
        synchronized(run.steps) { run.steps += s1; run.steps += s2 }
        run.pending = AgentRunner.Pending(s2, call, risk, CompletableDeferred<Decision>(), preview)
        val panel = AgentPanel(a)
        panel.render(run)
        val root = vertical(a, 16)
        root.addView(a.hint("✦ حالت عامل · پروژه notes-app · Qwen3.5 4B"), matchWrap())
        root.addView(panel.box, matchWrap().apply { topMargin = a.dp(10) })
        a.setContentView(ScrollView(a).apply { addView(root) })
        shot(a, "85-diff-approval-" + mode(dark))
    }
}
