package com.ayar.agent.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import com.ayar.agent.App
import com.ayar.agent.api.Block
import com.ayar.agent.api.HistoryItem
import com.ayar.agent.api.SessionInfo
import com.ayar.agent.api.ToolStatus
import com.ayar.agent.data.ServerMode
import com.ayar.agent.ui.ApkActivity
import com.ayar.agent.ui.AutomationActivity
import com.ayar.agent.ui.Celebrate
import com.ayar.agent.ui.ChatActivity
import com.ayar.agent.ui.OfflineModelActivity
import com.ayar.agent.ui.OnboardingActivity
import com.ayar.agent.ui.ProgressRing
import com.ayar.agent.ui.SettingsActivity
import com.ayar.agent.ui.ToolchainActivity
import com.ayar.agent.ui.TerminalActivity
import com.ayar.agent.ui.FilesActivity
import com.ayar.agent.ui.EditorActivity
import com.ayar.agent.ui.ReviewActivity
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
 * 2.3 / 2.3.1 screenshot renders (not part of the normal build; see app/build.gradle). Draws each key screen's window into a
 * PNG with Robolectric's native graphics. Software rendering: no elevation shadows, no live system bars.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "w392dp-h860dp-xhdpi", application = ScreensApp::class)
class ScreensTest {
    private val out = File(System.getProperty("screens.out") ?: "build/screens").apply { mkdirs() }

    private fun prefs(dark: Boolean, lang: String = "fa") {
        val app = App.instance
        app.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
            .putString("lang", lang).putString("theme", if (dark) "dark" else "light")
            .putBoolean("auto_connect", false).putBoolean("auto_start_server", false)
            .putBoolean("storage_notice_231", true).putBoolean("storage_migrated_231", true).commit()
    }

    private fun idle(ms: Long = 400) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun <T : Activity> launch(cls: Class<T>, intent: Intent? = null): T {
        val i = intent ?: Intent(App.instance, cls)
        val c = Robolectric.buildActivity(cls, i).setup()
        idle()
        return c.get()
    }

    private fun shot(a: Activity, name: String) {
        idle(300)
        val decor = a.window.decorView
        val w = a.resources.displayMetrics.widthPixels
        val h = a.resources.displayMetrics.heightPixels
        if (System.getProperty("screens.insets") != null) {
            val d = a.resources.displayMetrics.density
            val ins = android.view.WindowInsets.Builder()
                .setInsets(android.view.WindowInsets.Type.statusBars(), android.graphics.Insets.of(0, (28 * d).toInt(), 0, 0))
                .setInsets(android.view.WindowInsets.Type.navigationBars(), android.graphics.Insets.of(0, 0, 0, (48 * d).toInt()))
                .build()
            decor.dispatchApplyWindowInsets(ins)
        }
        // twice: the content's top padding is measured from the first layout (as on a phone's next frame)
        repeat(2) {
        decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, w, h)
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        decor.draw(canvas)
        if (System.getProperty("screens.insets") != null) drawSystemBars(a, canvas, w, h)
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Simulated status bar icons (3.1: dark on the light canvas, light in dark mode, as set by Brand) and a transparent 3-button navigation bar. */
    private fun drawSystemBars(a: Activity, c: Canvas, w: Int, h: Int) {
        val d = a.resources.displayMetrics.density
        val night = (a.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = if (night) android.graphics.Color.WHITE else 0xFF1F2937.toInt(); textSize = 13 * d; isFakeBoldText = true
        }
        c.drawText("21:06", 16 * d, 19 * d, p)
        c.drawRoundRect(w - 40 * d, 9 * d, w - 16 * d, 19 * d, 3 * d, 3 * d, p)
        c.drawRect(w - 60 * d, 9 * d, w - 48 * d, 19 * d, p)
        // nav icons: light on dark navy, dark on the light background (as Brand sets APPEARANCE_LIGHT_NAVIGATION_BARS)
        val icon = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = if (night) 0xFFE5E7EB.toInt() else 0xFF374151.toInt(); style = android.graphics.Paint.Style.STROKE; strokeWidth = 2 * d
        }
        val cy = h - 24 * d
        c.drawRect(w * 0.25f - 7 * d, cy - 7 * d, w * 0.25f + 7 * d, cy + 7 * d, icon)
        c.drawCircle(w * 0.5f, cy, 8 * d, icon)
        val path = android.graphics.Path().apply { moveTo(w * 0.75f + 6 * d, cy - 8 * d); lineTo(w * 0.75f - 7 * d, cy); lineTo(w * 0.75f + 6 * d, cy + 8 * d); close() }
        c.drawPath(path, icon)
    }

    // 3.6: chat / pending / state moved into the chat ViewModels (field "vm")
    private fun field(o: Any, name: String): Any? = runCatching { o.javaClass.getDeclaredField(name) }.getOrNull()?.apply { isAccessible = true }?.get(o)
        ?: o.javaClass.getDeclaredField("vm").apply { isAccessible = true }.get(o).let { vm -> vm.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(vm) }
    private fun setField(o: Any, name: String, v: Any?) = o.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(o, v)
    private fun call(o: Any, name: String) = o.javaClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(o)

    @Test fun onboarding_light() = onboarding(false)
    @Test fun onboarding_dark() = onboarding(true)
    private fun onboarding(dark: Boolean) {
        prefs(dark)
        val a = launch(OnboardingActivity::class.java)
        shot(a, "01-onboarding-start-" + mode(dark))
        // step 2 with the progress ring at 62 %
        call(a, "showInstall")
        (field(a, "bar") as ProgressRing).apply { isIndeterminate = false; progress = 620 }
        (field(a, "stepText") as android.widget.TextView).text = "مرحلهٔ ۲ از ۷: دریافت سیستم لینوکس"
        idle(800)
        shot(a, "02-onboarding-install-" + mode(dark))
    }

    @Test fun tools_light() = tools(false)
    @Test fun tools_dark() = tools(true)
    private fun tools(dark: Boolean) {
        prefs(dark); App.hub.settings.mode = ServerMode.BUILTIN
        shot(launch(SettingsActivity::class.java, Intent(App.instance, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_BRANCH, SettingsActivity.B_FILES)), "04-files-linux-" + mode(dark)) // 4.2.1: the old tools screen is gone
    }

    @Test fun chat_light() = chat(false)
    @Test fun chat_dark() = chat(true)
    private fun chat(dark: Boolean) {
        prefs(dark); App.hub.settings.mode = ServerMode.EXTERNAL
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit().putBoolean("configured", true).commit()
        val i = Intent(App.instance, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_SESSION, "ses_demo").putExtra(ChatActivity.EXTRA_TITLE, "اپ یادداشت")
        val a = launch(ChatActivity::class.java, i)
        setField(a, "historyLoaded", true)
        call(a, "updateEmptyState")
        idle(800)
        shot(a, "03-chat-empty-" + mode(dark))
        val state = field(a, "state") as com.ayar.agent.chat.ChatState
        state.loadHistory(listOf(
            HistoryItem.User("u1", "یک اپ یادداشت ساده با دکمهٔ افزودن بساز"),
            HistoryItem.Assistant("a1", listOf(
                Block.Tool("t1", "write", ToolStatus.COMPLETED, "{\"filePath\":\"app/src/main/MainActivity.kt\"}", "ok"),
                Block.Tool("t2", "bash", ToolStatus.COMPLETED, "{\"command\":\"gradle assembleRelease\"}", "BUILD SUCCESSFUL"),
                Block.Text("x1", "ساختم! ✨\n\n- صفحهٔ فهرست یادداشت‌ها\n- دکمهٔ **افزودن**\n\n`app/build/outputs/apk/release/app-release.apk`"),
            ), null),
            HistoryItem.User("u2", "عالیه، رنگ دکمه رو بنفش کن"),
        ))
        call(field(a, "adapter")!!, "refresh")
        call(a, "updateEmptyState")
        idle(800)
        shot(a, "05-chat-conversation-" + mode(dark))
        // 4.2: the old «بیشتر…» dialog is now the «بیشتر ›» branch of the shared ⋮ sheet (Screens42Test renders it)
    }

    /** 3.1: the activity, the platform dim, and the dialog's own window drawn centred on top. */
    private fun shotDialog(a: Activity, d: android.app.Dialog, name: String) {
        idle(300)
        val w = a.resources.displayMetrics.widthPixels
        val h = a.resources.displayMetrics.heightPixels
        val decor = a.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        decor.draw(canvas)
        canvas.drawColor(0x99000000.toInt())
        val dv = d.window!!.decorView
        val dw = (w * 0.9f).toInt()
        dv.measure(View.MeasureSpec.makeMeasureSpec(dw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST))
        dv.layout(0, 0, dw, dv.measuredHeight)
        canvas.save(); canvas.translate((w - dw) / 2f, (h - dv.measuredHeight) / 2f); dv.draw(canvas); canvas.restore()
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun crash_reports_light() { prefs(false); shot(launch(com.ayar.agent.ui.CrashReportsActivity::class.java), "51-crash-reports-light") } // 3.1
    @Test fun crash_reports_dark() { prefs(true); shot(launch(com.ayar.agent.ui.CrashReportsActivity::class.java), "51-crash-reports-dark") }


    @Test fun settings_light() { prefs(false); shot(launch(SettingsActivity::class.java), "07-settings-light") }
    @Test fun settings_dark() { prefs(true); shot(launch(SettingsActivity::class.java), "07-settings-dark") }

    @Test fun offline_model() { prefs(false); App.hub.settings.mode = ServerMode.BUILTIN; shot(launch(OfflineModelActivity::class.java), "08-offline-model-light") }
    @Test fun offline_model_dark() { prefs(true); App.hub.settings.mode = ServerMode.BUILTIN; shot(launch(OfflineModelActivity::class.java), "08-offline-model-dark") }
    @Test fun toolchain() { prefs(false); App.hub.settings.mode = ServerMode.BUILTIN; shot(launch(ToolchainActivity::class.java), "09-apk-tools-light") }
    @Test fun apk_empty() {
        prefs(true); App.hub.settings.mode = ServerMode.BUILTIN
        val a = launch(ApkActivity::class.java)
        idle(1500); Thread.sleep(500); idle(500)
        shot(a, "10-apk-list-loading-shimmer-dark")
    }
    @Test fun schedules_empty() { prefs(false); shot(launch(AutomationActivity::class.java), "11-schedules-empty-light") }

    @Test fun celebration() {
        prefs(false); App.hub.settings.mode = ServerMode.BUILTIN
        val a = launch(SettingsActivity::class.java, Intent(App.instance, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_BRANCH, SettingsActivity.B_FILES))
        Celebrate.burst(a, "done")
        idle(450)
        shot(a, "12-celebration-light")
    }

    @Test fun tools_english_ltr() {
        prefs(false, "en"); App.hub.settings.mode = ServerMode.BUILTIN
        shot(launch(SettingsActivity::class.java, Intent(App.instance, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_BRANCH, SettingsActivity.B_FILES)), "13-files-linux-english-ltr-light")
    }

    // ---- 4.5 voice conversation ----
    private val fakeVoice = object : com.ayar.agent.ui.VoiceHost {
        override val voiceOnline = true
        override fun voiceSend(text: String) = true
        override fun voiceBusy() = false
        override fun voiceLastAnswer(): String? = null
        override fun voiceApproval(): com.ayar.agent.ui.VoiceApproval? = null
        override fun voiceDecide(id: String, allow: Boolean) = Unit
    }

    private fun voice(lang: String, st: com.ayar.agent.voice.VState, name: String, dark: Boolean = false) {
        prefs(dark, lang)
        val a = launch(SettingsActivity::class.java)
        val v = com.ayar.agent.ui.VoiceModeView.show(a, fakeVoice, live = false)
        val fa = lang == "fa"
        v.preview(st,
            if (fa) "فردا هوای تهران چطور است؟" else "What's the weather in Tehran tomorrow?",
            if (st == com.ayar.agent.voice.VState.LISTENING || st == com.ayar.agent.voice.VState.APPROVAL) ""
            else if (fa) "فردا در تهران هوا آفتابی است و دما حدود ۱۲ درجه خواهد بود. صبح کمی سرد است." else "Tomorrow Tehran will be sunny, around 12 °C. The morning will be a little cold.",
            approval = if (st == com.ayar.agent.voice.VState.APPROVAL) "bash  rm -rf build/" else null)
        shot(a, name)
        v.close()
    }

    @Test fun voice_listening_fa() = voice("fa", com.ayar.agent.voice.VState.LISTENING, "60-voice-listening-fa-light")
    @Test fun voice_thinking_fa() = voice("fa", com.ayar.agent.voice.VState.THINKING, "61-voice-thinking-fa-dark", dark = true)
    @Test fun voice_speaking_fa() = voice("fa", com.ayar.agent.voice.VState.SPEAKING, "62-voice-speaking-fa-light")
    @Test fun voice_approval_fa() = voice("fa", com.ayar.agent.voice.VState.APPROVAL, "63-voice-approval-fa-light")
    @Test fun voice_listening_en() = voice("en", com.ayar.agent.voice.VState.LISTENING, "64-voice-listening-en-light")
    @Test fun voice_speaking_en() = voice("en", com.ayar.agent.voice.VState.SPEAKING, "65-voice-speaking-en-dark", dark = true)
    @Test fun voice_approval_en() = voice("en", com.ayar.agent.voice.VState.APPROVAL, "66-voice-approval-en-light")
    @Test fun voice_settings_fa() { prefs(false); shot(launch(SettingsActivity::class.java, Intent(App.instance, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_BRANCH, SettingsActivity.B_VOICE)), "67-voice-settings-fa-light") }
    @Test fun voice_settings_en() { prefs(false, "en"); shot(launch(SettingsActivity::class.java, Intent(App.instance, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_BRANCH, SettingsActivity.B_VOICE)), "68-voice-settings-en-light") }

    @Test fun material_you() {
        prefs(false); App.hub.settings.mode = ServerMode.BUILTIN
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit().putBoolean("dynamic_color", true).commit()
        val i = Intent(App.instance, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_SESSION, "ses_demo")
        val a = launch(ChatActivity::class.java, i)
        setField(a, "historyLoaded", true); call(a, "updateEmptyState"); idle(800)
        shot(a, "14-material-you-chat-light")
    }

    private fun mode(dark: Boolean) = if (dark) "dark" else "light"

    // ---------------------------------------------------------------- 2.4

    /** A built-in Linux that looks installed, with a demo project in /root/projects. */
    private fun fakeLinux(): File {
        App.hub.settings.mode = ServerMode.BUILTIN
        val rt = App.server.runtime
        rt.guest(com.ayar.agent.runtime.GuestSetup.READY_MARKER).apply { parentFile?.mkdirs(); writeText("ok") }
        rt.guest(com.ayar.agent.runtime.GuestSetup.OPENCODE_BIN).apply { parentFile?.mkdirs(); writeText("x") }
        val projects = rt.guest(com.ayar.agent.runtime.GuestSetup.PROJECTS)
        val app = File(projects, "notes-app")
        val now = System.currentTimeMillis()
        fun f(path: String, text: String, agoMin: Long) = File(app, path).apply { parentFile?.mkdirs(); writeText(text); setLastModified(now - agoMin * 60_000) }
        f("app/src/main/java/com/demo/notes/MainActivity.kt", DEMO_KT, 4)
        f("app/build.gradle", "plugins { id 'com.android.application' }\n", 30)
        f("README.md", "# یادداشت‌ها\n\nیک اپ یادداشت ساده.\n", 50)
        f("یادداشت‌های من.md", "- خرید\n- ورزش\n", 120)
        f("build.sh", "#!/bin/sh\ngradle assembleRelease\n", 200)
        File(app, "app-release.apk").apply { writeBytes(ByteArray(2_400_000) { (it % 251).toByte() }); setLastModified(now - 3 * 60_000) }
        File(app, "docs").mkdirs()
        for (n in listOf("weather", "game")) File(projects, n).mkdirs()
        File(projects, "shared").mkdirs()
        return app
    }

    private fun waitIo(rounds: Int = 12) = repeat(rounds) { idle(120); Thread.sleep(60) }

    private fun resetTerminals() {
        val tabs = com.ayar.agent.term.TermManager.tabs
        tabs.all().forEach { tabs.remove(it.item) }
        ShadowTerminalSession.DEMO.clear()
    }

    private fun demo(name: String): ByteArray =
        javaClass.getResourceAsStream("/screens/$name")?.readBytes() ?: "demo $name missing\r\n".toByteArray()

    @Test @Config(shadows = [ShadowTerminalSession::class]) fun terminal_dark() {
        prefs(true); fakeLinux(); resetTerminals()
        val tm = com.ayar.agent.term.TermManager
        ShadowTerminalSession.DEMO += demo("htop.bin")
        ShadowTerminalSession.DEMO += demo("ls.bin")
        fun session() = com.termux.terminal.TerminalSession("/bin/bash", "/", arrayOf("/bin/bash"), arrayOf(), tm.SCROLLBACK, tm.client)
        val ls = session(); val top = session()
        tm.tabs.add(ls); tm.tabs.rename(ls, "~/projects/notes-app")
        tm.tabs.add(top); tm.tabs.rename(top, "htop")
        val a = launch(TerminalActivity::class.java)
        shot(a, "21-terminal-htop-dark")
        File(out, "terminal-size.txt").writeText("${ShadowTerminalSession.lastColumns}x${ShadowTerminalSession.lastRows}\n")
        tm.tabs.select(0)
        call(a, "attachCurrent")
        shot(a, "22-terminal-ls-dark")
        resetTerminals()
    }

    @Test fun files_dark() { files(true) }
    @Test fun files_light() { files(false) }
    private fun files(dark: Boolean) {
        prefs(dark); fakeLinux()
        val i = Intent(App.instance, FilesActivity::class.java).putExtra(FilesActivity.EXTRA_ROOT, "linux").putExtra(FilesActivity.EXTRA_PATH, "notes-app")
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit().putString("files_root", "linux").commit()
        val a = launch(FilesActivity::class.java, i)
        waitIo()
        shot(a, "23-files-" + mode(dark))
    }

    // 2.7: multi-select in the Linux projects, the whole phone storage root, the offline chat with files
    @Test fun files_selection_dark() {
        prefs(true); fakeLinux()
        val i = Intent(App.instance, FilesActivity::class.java).putExtra(FilesActivity.EXTRA_ROOT, "linux").putExtra(FilesActivity.EXTRA_PATH, "notes-app")
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit().putString("files_root", "linux").commit()
        val a = launch(FilesActivity::class.java, i)
        waitIo()
        call(a, "selectAll")
        idle()
        shot(a, "40-files-selection-dark")
    }

    @Test fun files_phone_light() {
        prefs(false)
        val ops = App.instance.getSystemService(android.app.AppOpsManager::class.java)
        shadowOf(ops).setMode("android:manage_external_storage", android.os.Process.myUid(), App.instance.packageName, android.app.AppOpsManager.MODE_ALLOWED)
        val sd = android.os.Environment.getExternalStorageDirectory()
        for (d in listOf("Download/Armanx/Projects", "DCIM/Camera", "Pictures", "Documents", "Music", "Movies", "Android/data", "Android/obb", "Android/media"))
            File(sd, d).mkdirs()
        File(sd, "Documents/گزارش.pdf").writeText("%PDF-1.4")
        File(sd, "notes.txt").writeText("hello")
        val i = Intent(App.instance, FilesActivity::class.java).putExtra(FilesActivity.EXTRA_ROOT, "phone")
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit().putString("files_root", "phone").commit()
        val a = launch(FilesActivity::class.java, i)
        waitIo()
        shot(a, "41-files-phone-light")
        val j = Intent(App.instance, FilesActivity::class.java).putExtra(FilesActivity.EXTRA_ROOT, "phone").putExtra(FilesActivity.EXTRA_PATH, "Android")
        val b = launch(FilesActivity::class.java, j)
        waitIo()
        shot(b, "42-files-android-locked-light")
    }

    @Test fun offline_chat_files_dark() = offlineChatFiles(true)
    @Test fun offline_chat_files_light() = offlineChatFiles(false) // 3.1

    private fun offlineChatFiles(dark: Boolean) {
        prefs(dark)
        val a = launch(com.ayar.agent.ui.OfflineChatActivity::class.java)
        val chat = field(a, "chat") as com.ayar.agent.chat.OfflineChat
        chat.title = "توضیح کد"
        val f = com.ayar.agent.chat.OfflineAttachment("MainActivity.kt", com.ayar.agent.chat.OfflineAttachment.Kind.TEXT, "class MainActivity", 4300)
        chat.messages += com.ayar.agent.chat.OfflineMessage("user", "x", "این کلاس چه کار می‌کند؟", listOf(f))
        chat.messages += com.ayar.agent.chat.OfflineMessage("assistant", "این کلاس **صفحهٔ اصلی** برنامه است و فهرست یادداشت‌ها را نشان می‌دهد:\n\n```kotlin\nclass MainActivity : AppCompatActivity() {\n    override fun onCreate(b: Bundle?) { … }\n}\n```\n\n- `onCreate` صفحه را می‌سازد.")
        @Suppress("UNCHECKED_CAST") val pending = field(a, "pending") as ArrayList<com.ayar.agent.chat.OfflineAttachment>
        pending += com.ayar.agent.chat.OfflineAttachment("گزارش.pdf", com.ayar.agent.chat.OfflineAttachment.Kind.PDF, "…", 812_000)
        pending += com.ayar.agent.chat.OfflineAttachment("build.gradle", com.ayar.agent.chat.OfflineAttachment.Kind.TEXT, "…", 2100)
        call(a, "renderAll"); call(a, "renderChips")
        idle()
        shot(a, "43-offline-chat-files-" + mode(dark))
    }

    // 2.5 «قالب آماده»: the template picker (Android selected, name typed → package derived; then a clashing name)
    @Test fun new_project_dark() {
        prefs(true); fakeLinux()
        val i = Intent(App.instance, com.ayar.agent.ui.NewProjectActivity::class.java)
            .putExtra(com.ayar.agent.ui.NewProjectActivity.EXTRA_TEMPLATE, "android")
        val a = launch(com.ayar.agent.ui.NewProjectActivity::class.java, i)
        (field(a, "nameIn") as android.widget.EditText).apply { setText("my-notes"); setSelection(text.length) }
        idle(300)
        shot(a, "30-new-project-android-dark") // first frame settles the field's scroll (as on a phone's next frame)
        shot(a, "30-new-project-android-dark")
        a.javaClass.getDeclaredMethod("select", com.ayar.agent.runtime.ProjectTemplate::class.java).apply { isAccessible = true }
            .invoke(a, com.ayar.agent.runtime.ProjectTemplate.WEB)
        (field(a, "nameIn") as android.widget.EditText).apply { setText("notes-app"); setSelection(text.length) }
        idle(300)
        shot(a, "31-new-project-web-name-taken-dark")
    }

    // 2.6: the picker with eight templates in sections (Android / Web / Python / from scratch); notes app selected
    @Test fun new_project_picker_dark() {
        prefs(true); fakeLinux()
        val i = Intent(App.instance, com.ayar.agent.ui.NewProjectActivity::class.java)
            .putExtra(com.ayar.agent.ui.NewProjectActivity.EXTRA_TEMPLATE, "android-notes")
        val a = launch(com.ayar.agent.ui.NewProjectActivity::class.java, i)
        shot(a, "32-new-project-picker-dark")
    }

    // 2.6.1 «پروژه‌های من»: template icons from markers, newest first, the active project marked
    @Test fun my_projects_dark() {
        prefs(true); val app = fakeLinux()
        val projects = app.parentFile!!
        val now = System.currentTimeMillis()
        File(app, com.ayar.agent.runtime.ProjectTemplates.MARKER).writeText("android-notes")
        File(projects, "game/" + com.ayar.agent.runtime.ProjectTemplates.MARKER).writeText("web-game")
        File(projects, "game/index.html").writeText("<!doctype html>")
        File(projects, "weather/main.py").writeText("print('hi')")
        File(projects, "کتابخانه").mkdirs()
        listOf("game" to 12L, "weather" to 60L * 26, "کتابخانه" to 60L * 24 * 5).forEach { (n, ago) ->
            File(projects, n).listFiles()?.forEach { it.setLastModified(now - ago * 60_000) }
            File(projects, n).setLastModified(now - ago * 60_000)
        }
        app.listFiles()?.filter { it.name.startsWith(".") }?.forEach { it.setLastModified(now - 3 * 60_000) }
        app.setLastModified(now - 3 * 60_000)
        App.hub.settings.activeDirectory = app.absolutePath.let { com.ayar.agent.runtime.GuestSetup.PROJECTS + "/" + app.name }
        val a = launch(com.ayar.agent.ui.ProjectsActivity::class.java)
        waitIo()
        shot(a, "33-my-projects-dark")
    }

    @Test fun editor_dark() { editor(true) }
    @Test fun editor_light() { editor(false) }
    private fun editor(dark: Boolean) {
        prefs(dark)
        val app = fakeLinux()
        val f = File(app, "app/src/main/java/com/demo/notes/MainActivity.kt")
        val a = launch(EditorActivity::class.java, Intent(App.instance, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_FILE, f.absolutePath))
        waitIo()
        idle(600)
        shot(a, "24-editor-" + mode(dark))
    }

    @Test fun review_dark() {
        prefs(true)
        val app = fakeLinux()
        com.ayar.agent.files.ReviewStore.snapshots.drop(app)
        com.ayar.agent.files.ReviewStore.snapshots.take(app)
        Thread.sleep(30)
        val kt = File(app, "app/src/main/java/com/demo/notes/MainActivity.kt")
        kt.writeText(kt.readText().replace("Color(0xFF6366F1)", "Color(0xFF8B5CF6) // بنفش").replace("        notes.add(text)\n", "        if (text.isBlank()) return\n        notes.add(text.trim())\n"))
        File(app, "app/src/main/res/values/colors.xml").apply { parentFile?.mkdirs(); writeText("<resources>\n    <color name=\"accent\">#8B5CF6</color>\n</resources>\n") }
        File(app, "build.sh").delete()
        val a = launch(ReviewActivity::class.java, Intent(App.instance, ReviewActivity::class.java).putExtra(ReviewActivity.EXTRA_DIR, "/root/projects/notes-app"))
        waitIo()
        @Suppress("UNCHECKED_CAST") (field(a, "expanded") as HashSet<String>).add("app/src/main/java/com/demo/notes/MainActivity.kt")
        (field(a, "adapter") as androidx.recyclerview.widget.RecyclerView.Adapter<*>).notifyDataSetChanged()
        idle(500)
        shot(a, "25-review-diff-dark")
    }

    @Test fun diff_screen_dark() {
        // the 2.3 «فایل‌های تغییرکرده» screen with the 2.4 review button (no server: the list shows its error/empty line)
        prefs(true); fakeLinux()
        val a = launch(com.ayar.agent.ui.DiffActivity::class.java, Intent(App.instance, com.ayar.agent.ui.DiffActivity::class.java).putExtra(ChatActivity.EXTRA_SESSION, "ses_demo"))
        idle(500)
        shot(a, "26-changes-with-review-button-dark")
    }

    companion object {
        val DEMO_KT = """package com.demo.notes

import androidx.compose.ui.graphics.Color

/** صفحهٔ اصلی: فهرست یادداشت‌ها و دکمهٔ افزودن */
class MainActivity : ComponentActivity() {
    private val notes = mutableListOf<String>()
    private val accent = Color(0xFF6366F1)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val title = "یادداشت‌های من"
        setContent { NotesScreen(title, notes, accent) }
    }

    fun add(text: String) {
        notes.add(text)
        save(notes.size) // 42 notes max
    }
}
"""
    }
}

/** Robolectric gives no native library dir; point it at a fake arm64 one so the built-in Linux paths look real. */
class ScreensApp : App() {
    override fun onCreate() {
        val dir = File(System.getProperty("java.io.tmpdir"), "armanx-screens/lib/arm64").apply { mkdirs() }
        for (n in listOf("libproot.so", "libproot-loader.so")) File(dir, n).apply { if (!exists()) writeText("x") }
        applicationInfo.nativeLibraryDir = dir.absolutePath
        super.onCreate()
    }
}
