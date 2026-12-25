package com.ayar.agent.screens

import android.Manifest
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
import com.ayar.agent.agent.Approval
import com.ayar.agent.agent.Decision
import com.ayar.agent.agent.StepStatus
import com.ayar.agent.agent.ToolCall
import com.ayar.agent.chat.OfflineChat
import com.ayar.agent.phone.Ability
import com.ayar.agent.phone.PhoneBridge
import com.ayar.agent.phone.PhoneSettings
import com.ayar.agent.phone.PhoneTools
import com.ayar.agent.ui.AgentPanel
import com.ayar.agent.ui.PhoneAbilitiesActivity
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

/** 3.3 screenshot renders of «توانایی‌های گوشی» and the agent's approval card for phone tools, light and dark (test-only). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "w392dp-h860dp-xhdpi", application = ScreensApp::class)
class PhoneScreensTest {
    private val out = File(System.getProperty("screens.out") ?: "build/screens").apply { mkdirs() }
    private fun mode(dark: Boolean) = if (dark) "dark" else "light"

    private fun prefs(dark: Boolean) {
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
            .putString("lang", "fa").putString("theme", if (dark) "dark" else "light")
            .putBoolean("auto_connect", false).putBoolean("auto_start_server", false)
            .putBoolean("storage_notice_231", true).putBoolean("storage_migrated_231", true).commit()
    }

    private fun idle(ms: Long = 400) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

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
        val canvas = Canvas(bmp)
        decor.draw(canvas)
        bars(a, canvas, w, h)
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun bars(a: Activity, c: Canvas, w: Int, h: Int) {
        val d = a.resources.displayMetrics.density
        val night = (a.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = if (night) android.graphics.Color.WHITE else 0xFF1F2937.toInt(); textSize = 13 * d; isFakeBoldText = true }
        c.drawText("22:14", 16 * d, 19 * d, p)
        c.drawRoundRect(w - 40 * d, 9 * d, w - 16 * d, 19 * d, 3 * d, 3 * d, p)
        val icon = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = if (night) 0xFFE5E7EB.toInt() else 0xFF374151.toInt(); style = android.graphics.Paint.Style.STROKE; strokeWidth = 2 * d
        }
        val cy = h - 24 * d
        c.drawRect(w * 0.25f - 7 * d, cy - 7 * d, w * 0.25f + 7 * d, cy + 7 * d, icon)
        c.drawCircle(w * 0.5f, cy, 8 * d, icon)
    }

    /** A realistic mix: some abilities ready, one waiting for its permission, the rest off; one online approval waiting. */
    private fun seed() {
        val ps = PhoneSettings(App.instance)
        ps.enabled = setOf(Ability.NOTIFY, Ability.ALARMS, Ability.CALENDAR, Ability.DEVICE, Ability.COMMS, Ability.LOCATION, Ability.NOTIF_READ)
        ps.notifApps = setOf("org.telegram.messenger", "com.whatsapp")
        ps.allowOnline = false; ps.redactLogs = true
        shadowOf(App.instance).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        PhoneBridge.pending.clear()
    }

    @Test fun abilities_light() = abilities(false)
    @Test fun abilities_dark() = abilities(true)
    private fun abilities(dark: Boolean) {
        prefs(dark); seed()
        val call = ToolCall("b1", PhoneTools.CAL_ADD, JSONObject().put("title", "دندان‌پزشکی").put("start", "2026-12-28 10:00").put("end", "2026-12-28 11:00"))
        PhoneBridge.pending[40001] = PhoneBridge.Ask(40001, call, Approval.classify(call, { true }, { false }), CompletableDeferred())
        val a = launch(PhoneAbilitiesActivity::class.java)
        shot(a, "70-phone-abilities-" + mode(dark))
        shot(a, "71-phone-abilities-mid-" + mode(dark), scrollTo = 0.45f)
        shot(a, "72-phone-abilities-end-" + mode(dark), scrollTo = 1f)
        PhoneBridge.pending.clear()
    }

    @Test fun approval_sms_light() = approval(false, sms = true)
    @Test fun approval_sms_dark() = approval(true, sms = true)
    @Test fun approval_calendar_light() = approval(false, sms = false)
    @Test fun approval_calendar_dark() = approval(true, sms = false)
    private fun approval(dark: Boolean, sms: Boolean) {
        prefs(dark); seed()
        val a = launch(PhoneAbilitiesActivity::class.java)
        a.title = "گفتگوی آفلاین"
        val chat = OfflineChat("c1", "گفتگو", System.currentTimeMillis(), System.currentTimeMillis())
        val run = AgentRunner.Run("run-1", chat, "به سارا پیامک بده که دیر می‌رسم", "qwen3.5-4b", 0)
        val s1 = AgentStep(1, StepStatus.DONE, "شمارهٔ سارا را در مخاطبان پیدا می‌کنم.", PhoneTools.FIND_CONTACT, "{\n \"name\": \"سارا\"\n}", "- سارا احمدی: 0912 345 6789", durationMs = 1400)
        val call = if (sms) ToolCall("c2", PhoneTools.SMS, JSONObject().put("to", "0912 345 6789").put("text", "سلام سارا، حدود بیست دقیقه دیر می‌رسم."))
            else ToolCall("c2", PhoneTools.CAL_ADD, JSONObject().put("title", "جلسه با سارا").put("start", "2026-12-28 10:00").put("end", "2026-12-28 11:00").put("location", "دفتر"))
        val risk = Approval.classify(call, { true }, { false })
        val s2 = AgentStep(2, StepStatus.WAITING, if (sms) "متن پیامک را آماده می‌کنم؛ ارسال با خود کاربر است." else "رویداد را در تقویم اصلی می‌سازم.", call.name,
            com.ayar.agent.agent.AgentLoop.argsText(call), risk = risk.reason)
        synchronized(run.steps) { run.steps += s1; run.steps += s2 }
        run.pending = AgentRunner.Pending(s2, call, risk, CompletableDeferred<Decision>())
        val panel = AgentPanel(a)
        panel.render(run)
        val root = vertical(a, 16)
        root.addView(a.hint("✦ حالت ایجنت · Qwen3.5 4B"), matchWrap())
        root.addView(panel.box, matchWrap().apply { topMargin = a.dp(10) })
        a.setContentView(ScrollView(a).apply { addView(root) })
        shot(a, (if (sms) "73-approval-sms-" else "74-approval-calendar-") + mode(dark))
    }
}
