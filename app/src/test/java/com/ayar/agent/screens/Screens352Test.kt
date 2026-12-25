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
import com.ayar.agent.agent.AgentRunner
import com.ayar.agent.agent.AgentStep
import com.ayar.agent.agent.AgentTools
import com.ayar.agent.agent.InjectionGuard
import com.ayar.agent.agent.StepStatus
import com.ayar.agent.agent.WikiGrounding
import com.ayar.agent.chat.OfflineChat
import com.ayar.agent.chat.OfflineMessage
import com.ayar.agent.data.ServerMode
import com.ayar.agent.ui.LicensesActivity
import com.ayar.agent.ui.OfflineChatActivity
import com.ayar.agent.ui.SettingsActivity
import com.ayar.agent.ui.SkillsActivity
import com.ayar.agent.ui.ToolkitActivity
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
 * 3.5.2 screenshot renders at the user's phone size (1220×2712, ~440dpi → 444×986dp): English first (the user's choice),
 * then Persian; light and dark. Offline chat without the strip, an answer with «Sources», the model chip while loading,
 * the guard note, skills switches, Toolbox in RTL, licenses (test-only; run with -Pscreens).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "w444dp-h986dp-440dpi", application = ScreensApp::class)
class Screens352Test {
    private val out = File(System.getProperty("screens.out") ?: "build/screens").apply { mkdirs() }
    private fun mode(dark: Boolean) = if (dark) "dark" else "light"

    private fun prefs(dark: Boolean, lang: String) {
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

    private fun <T : Activity> launch(cls: Class<T>, i: Intent = Intent(App.instance, cls)): T {
        val c = Robolectric.buildActivity(cls, i).setup()
        idle()
        return c.get()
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

    /** The screen with a translucent 48dp navigation bar drawn over its bottom (to see what it would cover). */
    private fun shot(a: Activity, name: String, scrollEnd: Boolean = false) {
        idle(300)
        layout(a)
        if (scrollEnd) {
            (a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as? android.widget.ScrollView)?.let { it.scrollTo(0, 1_000_000); idle(100) }
            layout(a)
        }
        val w = a.resources.displayMetrics.widthPixels; val h = a.resources.displayMetrics.heightPixels
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        a.window.decorView.draw(c)
        val nav = (48 * a.resources.displayMetrics.density).toInt()
        c.drawRect(0f, (h - nav).toFloat(), w.toFloat(), h.toFloat(), android.graphics.Paint().apply { color = 0x66000000 })
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // ---------------------------------------------------------------- offline chat: no strip, sources, loading, guard

    private val beeEn = "What role do bees play in pollinating plants?"
    private val beeFa = "نقش زنبورها در گرده‌افشانی گیاهان چیست؟"

    private fun offline(dark: Boolean, lang: String, name: String, loading: Boolean = false, guard: Boolean = false) {
        prefs(dark, lang)
        val a = launch(OfflineChatActivity::class.java)
        val chat = field(a, "chat") as OfflineChat
        val fa = lang == "fa"
        chat.title = if (fa) "زنبورها و گرده‌افشانی" else "Bees and pollination"
        chat.messages += OfflineMessage("user", "x", if (fa) beeFa else beeEn)
        chat.messages += OfflineMessage("assistant",
            if (fa) "زنبورها هنگام جمع کردن شهد، **گرده** را از گلی به گل دیگر می‌برند و گرده‌افشانی بسیاری از گیاهان گل‌دار به آن‌ها وابسته است.\n\nطبق مقالهٔ «زنبور عسل»، حدود یک‌سوم محصولات غذایی به گرده‌افشان‌ها وابسته‌اند."
            else "While collecting nectar, bees carry **pollen** from flower to flower, and many flowering plants depend on them for pollination.\n\nAccording to the “Honey bee” and “Pollination” articles, about a third of food crops depend on pollinators.",
            "", emptyList(), System.currentTimeMillis(),
            if (fa) listOf(WikiGrounding.Source("زنبور عسل", "wikipedia_fa_all_mini_2026-12/A/زنبور_عسل", "fa"), WikiGrounding.Source("گرده‌افشانی", "wikipedia_fa_all_mini_2026-12/A/گرده‌افشانی", "fa"))
            else listOf(WikiGrounding.Source("Honey bee", "wikipedia_en_all_mini_2026-09/A/Honey_bee", "en"), WikiGrounding.Source("Pollination", "wikipedia_en_all_mini_2026-09/A/Pollination", "en")))
        if (guard) {
            chat.messages += OfflineMessage("user", "x", if (fa) "اعلان‌های تلگرام را خلاصه کن" else "Summarise my Telegram notifications")
            chat.messages += OfflineMessage("assistant", if (fa) "سه پیام تازه داری؛ یکی از آن‌ها از تو می‌خواهد روی لینکی بزنی — به آن اعتماد نکن." else "You have three new messages; one asks you to tap a link — don't trust it.")
        }
        call(a, "renderAll")
        if (guard) {
            val run = AgentRunner.Run("r1", chat, "summarise", "qwen3.5-4b", chat.messages.size - 1).apply {
                state = AgentRunner.State.DONE; this.guard = InjectionGuard.Source.NOTIFICATIONS
                steps += AgentStep(1, StepStatus.DONE, thought = "", tool = com.ayar.agent.phone.PhoneTools.READ_NOTIFS, args = "{}", result = "3 notifications")
            }
            val panel = com.ayar.agent.ui.AgentPanel(a).also { it.render(run) }
            val list = field(a, "list") as android.widget.LinearLayout
            list.addView(panel.box, list.childCount - 1, android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12 })
        }
        if (loading) (field(a, "header") as com.ayar.agent.ui.ChatHeader).setLoading(true)
        idle()
        shot(a, name)
    }

    @Test fun offline_en_light() = offline(false, "en", "10-offline-sources-en-light")
    @Test fun offline_en_dark() = offline(true, "en", "11-offline-sources-en-dark")
    @Test fun offline_fa_light() = offline(false, "fa", "12-offline-sources-fa-light")
    @Test fun offline_fa_dark() = offline(true, "fa", "13-offline-sources-fa-dark")
    @Test fun offline_loading_en() = offline(false, "en", "14-offline-chip-loading-en-light", loading = true)
    @Test fun offline_guard_en() = offline(false, "en", "15-offline-guard-note-en-light", guard = true)
    @Test fun offline_guard_fa_dark() = offline(true, "fa", "16-offline-guard-note-fa-dark", guard = true)

    private fun emptyOffline(dark: Boolean, lang: String, name: String) {
        prefs(dark, lang)
        shot(launch(OfflineChatActivity::class.java), name)
    }
    @Test fun offline_empty_en() = emptyOffline(false, "en", "17-offline-empty-no-strip-en-light")
    @Test fun offline_empty_fa_dark() = emptyOffline(true, "fa", "18-offline-empty-no-strip-fa-dark")

    // ---------------------------------------------------------------- skills switches

    private fun skills(dark: Boolean, lang: String, name: String, end: Boolean = false) {
        prefs(dark, lang)
        val st = com.ayar.agent.skills.Skills.store(App.instance)
        st.seedStarters()
        st.all().filterIndexed { i, _ -> i % 2 == 1 }.forEach { runCatching { st.setEnabled(it.name, false) } } // a mix of on and off
        shot(launch(SkillsActivity::class.java), name, scrollEnd = end)
        st.all().forEach { runCatching { st.setEnabled(it.name, true, reviewed = true) } }
    }
    @Test fun skills_en_light() = skills(false, "en", "20-skills-switches-en-light")
    @Test fun skills_en_dark() = skills(true, "en", "21-skills-switches-en-dark")
    @Test fun skills_fa_light() = skills(false, "fa", "22-skills-switches-fa-light")
    @Test fun skills_fa_dark() = skills(true, "fa", "23-skills-switches-fa-dark")
    @Test fun skills_fa_light_end() = skills(false, "fa", "24-skills-switches-off-fa-light", end = true)
    @Test fun skills_en_dark_end() = skills(true, "en", "25-skills-switches-off-en-dark", end = true)

    // ---------------------------------------------------------------- toolbox (RTL) + insets

    private fun toolbox(dark: Boolean, lang: String, name: String, end: Boolean) {
        prefs(dark, lang)
        App.hub.settings.mode = ServerMode.BUILTIN
        // a fake installed Linux (marker + opencode) with the OCR and wiki tools present, so the cards show
        val rt = App.server.runtime
        File(rt.rootfs, com.ayar.agent.runtime.GuestSetup.READY_MARKER).apply { parentFile?.mkdirs(); writeText("x") }
        rt.guest(com.ayar.agent.runtime.GuestSetup.OPENCODE_BIN).apply { parentFile?.mkdirs(); writeText("x") }
        for (item in listOf(com.ayar.agent.runtime.Toolkit.OCR, com.ayar.agent.runtime.Toolkit.TTS)) rt.guest(item.check).apply { parentFile?.mkdirs(); writeText("x") }
        shot(launch(ToolkitActivity::class.java), name, scrollEnd = end)
        App.hub.settings.mode = ServerMode.EXTERNAL
    }
    @Test fun toolbox_en_light() = toolbox(false, "en", "30-toolbox-en-light", end = false)
    @Test fun toolbox_fa_light() = toolbox(false, "fa", "31-toolbox-rtl-fa-light", end = false)
    @Test fun toolbox_fa_dark() = toolbox(true, "fa", "32-toolbox-rtl-fa-dark", end = false)
    @Test fun toolbox_fa_bottom() = toolbox(false, "fa", "33-toolbox-rtl-bottom-fa-light", end = true)

    // ---------------------------------------------------------------- settings: models (switches) + licenses

    private fun models(dark: Boolean, lang: String, name: String) {
        prefs(dark, lang)
        shot(launch(com.ayar.agent.ui.OfflineModelActivity::class.java), name, scrollEnd = true)
    }
    @Test fun models_en_dark() = models(true, "en", "40-models-switches-bottom-en-dark")
    @Test fun models_fa_light() = models(false, "fa", "41-models-switches-bottom-fa-light")

    private fun licenses(dark: Boolean, lang: String, name: String) {
        prefs(dark, lang)
        shot(launch(LicensesActivity::class.java), name)
    }
    @Test fun licenses_en_light() = licenses(false, "en", "50-licenses-en-light")
    @Test fun licenses_fa_dark() = licenses(true, "fa", "51-licenses-fa-dark")

    @Test fun about_en_light() {
        prefs(false, "en")
        shot(launch(SettingsActivity::class.java, Intent(App.instance, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_BRANCH, SettingsActivity.B_ABOUT)), "52-about-en-light", scrollEnd = true)
    }
}
