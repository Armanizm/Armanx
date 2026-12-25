package com.ayar.agent.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.EditText
import com.ayar.agent.App
import com.ayar.agent.api.Block
import com.ayar.agent.api.HistoryItem
import com.ayar.agent.chat.OfflineChatStore
import com.ayar.agent.chat.OfflineMessage
import com.ayar.agent.data.ServerMode
import com.ayar.agent.ui.ChatActivity
import com.ayar.agent.ui.ChatViewModel
import com.ayar.agent.ui.LiveRuns
import com.ayar.agent.ui.OfflineChatActivity
import com.ayar.agent.ui.OfflineChatViewModel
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

/** 3.6 screenshot renders: the answer cut by process death with «ادامه» / «تلاش دوباره», offline and online, en light + fa dark. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "w444dp-h986dp-440dpi", application = ScreensApp::class)
class Screens36Test {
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
        val c = Canvas(bmp)
        decor.draw(c)
        val nav = (48 * d).toInt()
        c.drawRect(0f, (h - nav).toFloat(), w.toFloat(), h.toFloat(), android.graphics.Paint().apply { color = 0x66000000 })
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun offline(dark: Boolean, lang: String, name: String) {
        prefs(dark, lang)
        val fa = lang == "fa"
        val i = Intent(App.instance, OfflineChatActivity::class.java)
        val c = Robolectric.buildActivity(OfflineChatActivity::class.java, i).setup(); idle()
        val vm = priv<OfflineChatViewModel>(c.get(), "vm")
        val q = if (fa) "چرا آسمان آبی است؟" else "Why is the sky blue?"
        vm.chat.title = if (fa) "آبی آسمان" else "Blue sky"
        vm.chat.messages += OfflineMessage("user", q, q)
        OfflineChatStore.save(File(c.get().filesDir, OfflineChatActivity.CHATS_DIR), vm.chat)
        vm.beginRun(vm.chat.id, q)
        vm.progress(if (fa) "نور خورشید در هوا پراکنده می‌شود و **نور آبی** چون طول موج کوتاه‌تری دارد بیشتر از رنگ‌های دیگر پراکنده می‌شود؛ برای همین"
                    else "Sunlight is scattered by the molecules in the air, and **blue light** is scattered much more than red because its wavelength is shorter, so")
        val b = Bundle(); c.pause().stop().saveInstanceState(b).destroy()
        LiveRuns.clear()
        val a = Robolectric.buildActivity(OfflineChatActivity::class.java, i).setup(b).get(); idle(600)
        shot(a, name)
    }

    private fun online(dark: Boolean, lang: String, name: String) {
        prefs(dark, lang)
        val fa = lang == "fa"
        val i = Intent(App.instance, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_SESSION, "ses_36_$lang")
            .putExtra(ChatActivity.EXTRA_TITLE, if (fa) "بازنویسی تجزیه‌گر" else "Refactor the parser")
        val c = Robolectric.buildActivity(ChatActivity::class.java, i).setup(); idle()
        val q = if (fa) "تجزیه‌گر را به توابع کوچک‌تر بشکن و تست‌ها را اجرا کن" else "Split the parser into smaller functions and run the tests"
        priv<ChatViewModel>(c.get(), "vm").beginRun("ses_36_$lang", q)
        val b = Bundle(); c.pause().stop().saveInstanceState(b).destroy()
        LiveRuns.clear(); App.hub.busySessions.clear()
        val a = Robolectric.buildActivity(ChatActivity::class.java, i).setup(b).get(); idle()
        val state = priv<com.ayar.agent.chat.ChatState>(a, "state")
        state.loadHistory(listOf(HistoryItem.User("u1", q), HistoryItem.Assistant("a1", listOf(Block.Text("x0",
            if (fa) "پرونده `parser.kt` را خواندم و تابع `parseLine` را به سه تابع کوچک‌تر شکستم. حالا تست‌ها را اجرا می‌کنم…"
            else "I read `parser.kt` and split `parseLine` into three smaller functions. Now running the tests…")), null)))
        runCatching { a.javaClass.getDeclaredField("historyLoaded").apply { isAccessible = true }.set(a, true) }
        (priv<Any>(a, "adapter")).javaClass.getMethod("refresh").invoke(priv<Any>(a, "adapter"))
        runCatching { a.javaClass.getDeclaredMethod("updateEmptyState").apply { isAccessible = true }.invoke(a) }
        idle(800)
        shot(a, name)
    }

    @Test fun offline_interrupted_en_light() = offline(false, "en", "01-offline-interrupted-en-light")
    @Test fun offline_interrupted_fa_dark() = offline(true, "fa", "02-offline-interrupted-fa-dark")
    @Test fun online_interrupted_en_light() = online(false, "en", "03-online-interrupted-en-light")
    @Test fun online_interrupted_fa_dark() = online(true, "fa", "04-online-interrupted-fa-dark")
}
