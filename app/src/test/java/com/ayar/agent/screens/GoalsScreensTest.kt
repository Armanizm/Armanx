package com.ayar.agent.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import com.ayar.agent.App
import com.ayar.agent.agent.ApprovalLevel
import com.ayar.agent.auto.Schedule
import com.ayar.agent.goals.Checkpoint
import com.ayar.agent.goals.CheckpointStatus
import com.ayar.agent.goals.Goal
import com.ayar.agent.goals.GoalBudget
import com.ayar.agent.goals.GoalConditions
import com.ayar.agent.goals.GoalEngine
import com.ayar.agent.goals.GoalModel
import com.ayar.agent.goals.GoalResult
import com.ayar.agent.goals.GoalSchedule
import com.ayar.agent.goals.GoalState
import com.ayar.agent.goals.PendingAsk
import com.ayar.agent.ui.GoalEditActivity
import com.ayar.agent.ui.GoalResultsActivity
import com.ayar.agent.ui.GoalsActivity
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

/** 3.2 screenshot renders of «اهداف» (list + empty state), the goal editor and «نتایج», light and dark (test-only). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "w392dp-h860dp-xhdpi", application = ScreensApp::class)
class GoalsScreensTest {
    private val out = File(System.getProperty("screens.out") ?: "build/screens").apply { mkdirs() }
    private fun mode(dark: Boolean) = if (dark) "dark" else "light"

    private fun prefs(dark: Boolean) {
        App.instance.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
            .putString("lang", "fa").putString("theme", if (dark) "dark" else "light")
            .putBoolean("auto_connect", false).putBoolean("auto_start_server", false)
            .putBoolean("storage_notice_231", true).putBoolean("storage_migrated_231", true).commit()
    }

    private fun idle(ms: Long = 400) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun <T : Activity> launch(cls: Class<T>, intent: Intent? = null): T {
        val c = Robolectric.buildActivity(cls, intent ?: Intent(App.instance, cls)).setup()
        idle()
        return c.get()
    }

    private fun shot(a: Activity, name: String, scrollToEnd: Boolean = false) {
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
        if (scrollToEnd) {
            val sv = a.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as? android.widget.ScrollView
            sv?.scrollTo(0, (sv.getChildAt(0).height - sv.height).coerceAtLeast(0))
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

    private val now get() = System.currentTimeMillis()

    /** Six goals, one per state (the waiting-for-approval one also shows its card at the top). */
    private fun seed() {
        val st = GoalEngine.store(App.instance)
        st.root.deleteRecursively(); st.root.mkdirs()
        val h = 3600_000L
        st.save(Goal("g1", "مرتب کردن دانلودها", "هر شب فایل‌های Download را بر اساس نوع در زیرپوشه‌ها مرتب کن و گزارش بده.",
            schedule = GoalSchedule.At(Schedule.Daily(LocalTime.of(23, 30))), state = GoalState.WAITING_APPROVAL, createdAt = now - 6 * h, nextAt = null,
            cycle = 3, sessions = 1, usedMs = 9 * 60_000L, budget = GoalBudget(15, 4, 45), conditions = GoalConditions(chargingOnly = true),
            pending = PendingAsk("move_path", "{\n \"src\": \"/sdcard/Download/setup-v2.apk\",\n \"dest\": \"/sdcard/Download/APK/setup-v2.apk\"\n}", "move from outside workspace", "k", now, live = true)))
        st.saveCheckpoint(Checkpoint("g1", 3, 1, CheckpointStatus.CONTINUE, "۴۲ عکس به Images و ۱۱ PDF به Documents رفت.", listOf("APKها"), updated = now))
        st.save(Goal("g2", "خلاصهٔ فایل‌های تازه", "هر صبح خلاصهٔ فایل‌های جدید را در حافظه ذخیره کن.",
            schedule = GoalSchedule.At(Schedule.Daily(LocalTime.of(8, 0))), state = GoalState.PENDING, createdAt = now - 5 * h, nextAt = now + 9 * h,
            cycle = 4, lastResult = "done", lastRunAt = now - 15 * h))
        st.save(Goal("g3", "ترجمهٔ یادداشت‌ها", "یادداشت‌های پوشهٔ Documents/notes را به انگلیسی ترجمه کن و کنار هر کدام ذخیره کن.",
            model = GoalModel(true, "deepseek/deepseek-chat"), state = GoalState.RUNNING, createdAt = now - 4 * h, cycle = 1, sessions = 1, usedMs = 6 * 60_000L,
            budget = GoalBudget(20, 6, 90)))
        st.save(Goal("g4", "پشتیبان عکس‌ها", "عکس‌های DCIM را در یک فایل zip در پوشهٔ ایجنت بگذار.", state = GoalState.PAUSED, createdAt = now - 3 * h,
            note = "blocked:فضای خالی کافی نیست (۳۰۰ مگابایت لازم است)", cycle = 1, sessions = 2, usedMs = 14 * 60_000L,
            conditions = GoalConditions(chargingOnly = true, wifiOnly = true, minBattery = 40, idleOnly = true)))
        st.save(Goal("g5", "فهرست کتاب‌ها", "از PDFهای Download فهرست کتاب‌ها با نویسنده بساز.", state = GoalState.DONE, createdAt = now - 2 * h,
            cycle = 1, lastResult = "done", lastRunAt = now - 40 * 60_000L))
        st.save(Goal("g6", "پاک‌سازی تکراری‌ها", "فایل‌های تکراری Download را پیدا کن.", approval = ApprovalLevel.AUTO, autoConfirmed = true,
            state = GoalState.FAILED, createdAt = now - h, cycle = 1, note = "budget", lastResult = "failed", lastRunAt = now - 2 * h))
        st.addResult("g1", GoalResult(2, now - 26 * h, now - 25 * h, GoalState.DONE,
            "۸۷ فایل مرتب شد: ۵۲ عکس → Images، ۱۹ سند → Documents، ۹ APK → APK، ۷ فایل فشرده → Archives. چیزی پاک نشد.",
            listOf("/sdcard/Download/Images", "/root/armanx-agent/goals/g1/report-2026-12-22.md"), listOf("run-1"), 2))
        st.addResult("g1", GoalResult(1, now - 50 * h, now - 49 * h, GoalState.FAILED, "باتری کم بود و بودجهٔ زمان تمام شد؛ ۲۰ فایل منتقل شد.",
            emptyList(), emptyList(), 3))
    }

    @Test fun goals_light() = goals(false)
    @Test fun goals_dark() = goals(true)
    private fun goals(dark: Boolean) {
        prefs(dark); seed()
        val a = launch(GoalsActivity::class.java)
        shot(a, "60-goals-list-" + mode(dark))
        shot(a, "61-goals-list-end-" + mode(dark), scrollToEnd = true)
    }

    @Test fun goals_empty_light() = empty(false)
    @Test fun goals_empty_dark() = empty(true)
    private fun empty(dark: Boolean) {
        prefs(dark)
        GoalEngine.store(App.instance).root.deleteRecursively()
        shot(launch(GoalsActivity::class.java), "62-goals-empty-" + mode(dark))
    }

    @Test fun editor_light() = editor(false)
    @Test fun editor_dark() = editor(true)
    private fun editor(dark: Boolean) {
        prefs(dark)
        val a = launch(GoalEditActivity::class.java, Intent(App.instance, GoalEditActivity::class.java).putExtra(GoalEditActivity.EXTRA_EXAMPLE, 1))
        shot(a, "63-goal-editor-" + mode(dark))
        shot(a, "64-goal-editor-end-" + mode(dark), scrollToEnd = true)
    }

    @Test fun results_light() = results(false)
    @Test fun results_dark() = results(true)
    private fun results(dark: Boolean) {
        prefs(dark); seed()
        val a = launch(GoalResultsActivity::class.java, Intent(App.instance, GoalResultsActivity::class.java).putExtra(GoalEngine.EXTRA_GOAL, "g1"))
        shot(a, "65-goal-results-" + mode(dark))
        shot(a, "66-goal-results-end-" + mode(dark), scrollToEnd = true)
    }
}
