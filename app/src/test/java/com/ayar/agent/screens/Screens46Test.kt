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
import com.ayar.agent.auto.AutoStore
import com.ayar.agent.auto.JobDraft
import com.ayar.agent.auto.JobInbox
import com.ayar.agent.auto.JobPerms
import com.ayar.agent.auto.RunRecord
import com.ayar.agent.auto.RunStatus
import com.ayar.agent.auto.Schedule
import com.ayar.agent.data.ServerMode
import com.ayar.agent.ui.AutomationActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.time.LocalTime

/** 4.6: the Scheduled jobs screen (list + confirmation cards), in both languages. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi", application = ScreensApp::class)
class Screens46Test {
    private val out = File(System.getProperty("screens.out") ?: "build/screens").apply { mkdirs() }

    private fun prefs(lang: String) {
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
            .putString("lang", lang).putString("theme", "light")
            .putBoolean("auto_connect", false).putBoolean("auto_start_server", false)
            .putBoolean("configured", true).putBoolean("onboarded", true)
            .putBoolean("storage_notice_231", true).putBoolean("storage_migrated_231", true).commit()
        App.instance.getSharedPreferences("ayar_auto", Context.MODE_PRIVATE).edit().clear().commit()
        App.hub.settings.mode = ServerMode.BUILTIN
    }

    private fun idle(ms: Long = 400) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun texts(v: View, out: MutableList<String> = ArrayList()): List<String> {
        if (v is TextView && v.visibility == View.VISIBLE && v !is EditText) out += v.text.toString()
        if (v is ViewGroup && v.visibility == View.VISIBLE) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private fun find(v: View, text: String): TextView? {
        if (v is TextView && v.text.toString() == text) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), text)?.let { return it }
        return null
    }

    private fun shot(a: Activity, name: String) {
        idle(300)
        val decor = a.window.decorView
        val w = a.resources.displayMetrics.widthPixels; val h = a.resources.displayMetrics.heightPixels
        repeat(2) {
            decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, w, h)
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun jobs(template: Int = -1): AutomationActivity =
        Robolectric.buildActivity(AutomationActivity::class.java, Intent(App.instance, AutomationActivity::class.java)
            .putExtra(AutomationActivity.EXTRA_TEMPLATE, template)).setup().get().also { idle(3500) }

    private fun seed(title: String) {
        val store = AutoStore(App.instance)
        val t = JobDraft(title, "df -h", Schedule.Daily(LocalTime.of(23, 0)), allow = setOf(JobPerms.BASH)).toTask("j1", 1_000L)
        store.save(t)
        store.addRun(RunRecord("j1", System.currentTimeMillis() - 3600_000L, 4000, RunStatus.SUCCESS, null, "Free: 41 GB of 128 GB (32%)"))
    }

    private val persian = Regex("[\u0600-\u06FF]")

    @Test fun jobsListFa() {
        prefs("fa"); seed("گزارش شبانهٔ فضا")
        val a = jobs()
        val t = texts(a.window.decorView)
        assertTrue(t.toString(), t.any { it.contains("هر شب ساعت ۲۳:۰۰") })
        assertTrue(t.any { it.contains("کارهای من") })
        assertTrue(t.any { it.contains("Free: 41 GB") })
        assertTrue(t.any { it.contains("آنلاین") && it.contains("اجرای دستور") })
        shot(a, "46-jobs-list-fa")
    }

    @Test fun jobsListEn() {
        prefs("en"); seed("Nightly storage")
        val a = jobs()
        val t = texts(a.window.decorView)
        assertTrue(t.toString(), t.any { it.contains("Every day at 23:00") })
        assertTrue(t.any { it.contains("My jobs") })
        assertTrue(t.any { it.contains("Allowed without asking: run commands") })
        assertFalse(t.filter { persian.containsMatchIn(it) }.toString(), t.any { persian.containsMatchIn(it) })
        shot(a, "46-jobs-list-en")
    }

    @Test fun confirmationCardFaSavesOnlyOnConfirm() {
        prefs("fa")
        val a = jobs(template = 0)
        val t = texts(a.window.decorView)
        assertTrue(t.toString(), t.any { it.contains("تأیید کنید") })
        assertTrue(t.any { it == "گزارش شبانهٔ فضای گوشی" })
        assertTrue(t.any { it.contains("هر شب ساعت ۲۳:۰۰") })
        assertTrue(t.any { it.contains("حذف فایل همیشه رد می‌شود") })
        shot(a, "46-confirm-card-fa")
        assertEquals(0, AutoStore(App.instance).tasks().size) // shown, not saved
        find(a.window.decorView, "✓ تأیید و ذخیره")!!.performClick(); idle()
        val saved = AutoStore(App.instance).tasks()
        assertEquals(1, saved.size)
        assertEquals(setOf(JobPerms.BASH, JobPerms.READ), saved[0].allow)
        assertEquals(10, saved[0].timeoutMinutes)
        assertFalse(saved[0].autoApprove)
    }

    @Test fun confirmationCardEnAndCancel() {
        prefs("en")
        val a = jobs(template = 2)
        val t = texts(a.window.decorView)
        assertTrue(t.toString(), t.any { it.contains("please confirm") })
        assertTrue(t.any { it == "Morning summary of notes and to-dos" })
        assertTrue(t.any { it.contains("Every day at 08:00") })
        assertFalse(t.filter { persian.containsMatchIn(it) }.toString(), t.any { persian.containsMatchIn(it) })
        shot(a, "46-confirm-card-en")
        find(a.window.decorView, "Cancel")!!.performClick(); idle()
        assertEquals(0, AutoStore(App.instance).tasks().size)
        assertFalse(texts(a.window.decorView).any { it.contains("please confirm") })
    }

    @Test fun requestFromTheChatShowsACard() {
        prefs("en")
        val dir = JobInbox.pendingDir() ?: return
        dir.mkdirs()
        File(dir, "r1.json").writeText("""{"op":"create","request":"r1","title":"Storage check","prompt":"df -h","schedule":{"type":"every_hours","hours":6},"permissions":["bash"]}""")
        val a = jobs()
        val t = texts(a.window.decorView)
        assertTrue(t.toString(), t.any { it == "Storage check" })
        assertTrue(t.any { it.contains("Every 6 hours") })
        assertEquals(0, AutoStore(App.instance).tasks().size)
        find(a.window.decorView, "✓ Confirm and save")!!.performClick(); idle()
        assertEquals(1, AutoStore(App.instance).tasks().size)
        assertFalse(File(dir, "r1.json").exists())
        shot(a, "46-chat-request-confirmed-en")
    }
}
