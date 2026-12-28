package com.ayar.agent.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.view.Menu
import android.view.MenuItem
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import com.ayar.agent.AgentService
import com.ayar.agent.R
import com.ayar.agent.auto.AutoScheduler
import com.ayar.agent.auto.AutoStore
import com.ayar.agent.auto.AutoTask
import com.ayar.agent.auto.AutomationRunner
import com.ayar.agent.auto.RunRecord
import com.ayar.agent.auto.RunStatus
import com.ayar.agent.auto.Schedule
import com.ayar.agent.auto.SchedulePhrase
import com.ayar.agent.auto.JobInbox
import java.text.DateFormat
import java.time.DayOfWeek
import java.util.Date

/**
 * «کارهای زمان‌بندی‌شده / Scheduled jobs» (2.x automations, 4.6): requests from the chat and one-tap templates as
 * confirmation cards, then every job with its schedule in plain words, next run, last result, enable/disable, run now,
 * delete.
 */
class AutomationActivity : BaseActivity() {
    private lateinit var list: LinearLayout
    private lateinit var top: LinearLayout
    /** A template card the user opened (not saved until Confirm). */
    private var draft: com.ayar.agent.auto.JobDraft? = null
    private var pendingKey = "\u0000" // forces the first renderTop()
    private lateinit var store: AutoStore
    private val ui = Handler(Looper.getMainLooper())
    private val tick = object : Runnable { override fun run() { render(); ui.postDelayed(this, 3000) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.auto_title)
        store = AutoStore(this)
        val root = vertical(this, 16)
        root.addView(hint(getString(R.string.auto_intro)), matchWrap())
        if (!AutoScheduler.canExact(this) && android.os.Build.VERSION.SDK_INT >= 31) {
            root.addView(card().apply {
                addView(hint(getString(R.string.auto_exact_off)))
                addView(smallButton(getString(R.string.auto_exact_allow)) {
                    runCatching { startActivity(Intent(AndroidSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:$packageName"))) }
                })
            }, matchWrap().apply { topMargin = dp(8) })
        }
        // 4.6: battery optimisation can delay jobs on some phones (optional)
        val pm = getSystemService(android.os.PowerManager::class.java)
        if (pm != null && !pm.isIgnoringBatteryOptimizations(packageName)) {
            root.addView(card().apply {
                addView(hint(getString(R.string.job_battery_hint)))
                addView(smallButton(getString(R.string.job_battery_btn)) {
                    runCatching { startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                })
            }, matchWrap().apply { topMargin = dp(8) })
        }
        top = vertical(this)
        root.addView(top, matchWrap())
        root.addView(mainAction("＋  " + getString(R.string.auto_new)) { startActivity(Intent(this, TaskEditActivity::class.java)) },
            matchWrap().apply { topMargin = dp(12) })
        root.addView(sectionTitle(getString(R.string.job_templates)), matchWrap().apply { topMargin = dp(12) })
        val fa = com.ayar.agent.ui.JobConfirmUi.fa(this)
        com.ayar.agent.auto.JobTemplates.ALL.forEach { t ->
            root.addView(chip("＋ " + (if (fa) t.titleFa else t.titleEn) + " · " + com.ayar.agent.auto.SchedulePhrase.describe(t.schedule, fa)) {
                draft = com.ayar.agent.auto.JobTemplates.draft(t, fa); pendingKey = ""; renderTop()
            }, matchWrap().apply { topMargin = dp(6) })
        }
        intent.getIntExtra(EXTRA_TEMPLATE, -1).takeIf { it in com.ayar.agent.auto.JobTemplates.ALL.indices }?.let {
            draft = com.ayar.agent.auto.JobTemplates.draft(com.ayar.agent.auto.JobTemplates.ALL[it], fa)
        }
        root.addView(sectionTitle(getString(R.string.job_list_title)), matchWrap().apply { topMargin = dp(12) })
        list = vertical(this)
        root.addView(list, matchWrap())
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onStart() { super.onStart(); ui.post(tick) }
    override fun onStop() { super.onStop(); ui.removeCallbacks(tick) }

    /** Confirmation cards: a template the user opened, then requests the chat model sent (MCP tool). */
    private fun renderTop() {
        top.removeAllViews()
        draft?.let { d ->
            top.addView(JobConfirmUi.draftCard(this, d, {
                JobInbox.save(this, d); JobConfirmUi.toastSaved(this); draft = null; renderTop(); render()
            } to { draft = null; renderTop() }), matchWrap().apply { topMargin = dp(10) })
        }
        for (p in runCatching { JobInbox.pending() }.getOrDefault(emptyList())) {
            JobConfirmUi.requestCard(this, p) { renderTop(); render() }?.let { top.addView(it, matchWrap().apply { topMargin = dp(10) }) }
        }
    }

    private fun render() {
        val key = runCatching { JobInbox.pendingDir()?.list()?.sorted()?.joinToString() }.getOrNull().orEmpty()
        if (key != pendingKey) { pendingKey = key; renderTop() }
        list.removeAllViews()
        val tasks = store.tasks()
        if (tasks.isEmpty()) {
            list.addView(emptyState(R.drawable.ill_schedule_empty, getString(R.string.auto_empty)), matchWrap().apply { topMargin = dp(12) })
            return
        }
        val history = store.history()
        for (t in tasks) {
            val c = card()
            val head = horizontal(this)
            head.addView(textView(t.name.ifBlank { t.prompt.take(40) }, 16f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(styleSwitch(Switch(this)).apply {
                isChecked = t.enabled
                contentDescription = getString(R.string.auto_enabled)
                setOnCheckedChangeListener { _, on ->
                    val n = t.copy(enabled = on)
                    store.save(n); AutoScheduler.schedule(this@AutomationActivity, n)
                }
            })
            c.addView(head, matchWrap())
            c.addView(textView("🗓 " + SchedulePhrase.describe(t.schedule, JobConfirmUi.fa(this)), 13.5f))
            c.addView(hint(getString(if (t.offline) R.string.job_mode_offline else R.string.job_mode_online) + " · " +
                getString(R.string.job_allowed, JobConfirmUi.permsText(this, t.allow))))
            val next = store.next(t.id)
            if (t.enabled && next != null) c.addView(hint(getString(R.string.auto_next, fmt(next))))
            if (t.directory.isNotBlank()) c.addView(ltrText("📁 " + t.directory, 11.5f))
            val last = history.firstOrNull { it.taskId == t.id }
            if (AutomationRunner.isRunning(t.id)) c.addView(textView(getString(R.string.auto_running_now), 13f, R.color.accent))
            else if (last != null) {
                c.addView(hint(getString(R.string.auto_last, statusLabel(last), fmt(last.startedAt))))
                if (last.summary.isNotBlank()) c.addView(textView(resultText(last.summary).take(200), 13f).apply { textDirection = android.view.View.TEXT_DIRECTION_FIRST_STRONG })
            }
            // 2.2: one visible action; the rest under «⋯», and tapping the card edits it
            val row = horizontal(this)
            row.addView(smallButton("▶ " + getString(R.string.auto_run_now)) { runNow(t) })
            row.addView(smallButton("🗑 " + getString(R.string.delete)) { confirmDelete(t) })
            row.addView(smallButton("⋯ " + getString(R.string.more)) {
                val acts = listOf<Pair<Int, () -> Unit>>(
                    R.string.auto_edit to { startActivity(Intent(this, TaskEditActivity::class.java).putExtra(TaskEditActivity.EXTRA_ID, t.id)) },
                    R.string.auto_history to { showHistory(t) },
                )
                AlertDialog.Builder(this).setItems(acts.map { getString(it.first) }.toTypedArray()) { _, i -> acts[i].second() }.show()
            })
            c.addView(row, matchWrap())
            c.isClickable = true
            c.setOnClickListener { startActivity(Intent(this, TaskEditActivity::class.java).putExtra(TaskEditActivity.EXTRA_ID, t.id)) }
            list.addView(c, matchWrap().apply { topMargin = dp(10) })
        }
    }

    private fun runNow(t: AutoTask) {
        if (!AgentService.runTask(this, t.id, manual = true)) AutomationRunner.launch(applicationContext, t.id, manual = true)
        render()
    }

    private fun confirmDelete(t: AutoTask) {
        AlertDialog.Builder(this).setTitle(R.string.delete).setMessage(getString(R.string.auto_delete_q, t.name))
            .setPositiveButton(R.string.delete) { _, _ -> AutoScheduler.cancel(this, t.id); store.delete(t.id); render() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun showHistory(t: AutoTask) {
        val runs = store.history(t.id)
        if (runs.isEmpty()) { AlertDialog.Builder(this).setMessage(R.string.auto_no_history).setPositiveButton(R.string.ok, null).show(); return }
        val labels = runs.map { r ->
            val dur = if (r.durationMs > 0) " · " + getString(R.string.auto_duration, (r.durationMs / 1000).toInt()) else ""
            "${statusLabel(r)} · ${fmt(r.startedAt)}$dur" + (if (r.summary.isNotBlank()) "\n" + r.summary.take(160) else "")
        }
        AlertDialog.Builder(this).setTitle(getString(R.string.auto_history) + " — " + t.name)
            .setItems(labels.toTypedArray()) { _, i ->
                val r = runs[i]
                if (r.sessionId != null) {
                    val intent = Intent(this, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_SESSION, r.sessionId)
                        .putExtra(ChatActivity.EXTRA_TITLE, t.name)
                    if (t.directory.isNotBlank()) intent.putExtra(ChatActivity.EXTRA_DIRECTORY, t.directory)
                    startActivity(intent)
                }
            }
            .setPositiveButton(R.string.ok, null).show()
    }

    private fun statusLabel(r: RunRecord): String = getString(when (r.status) {
        RunStatus.RUNNING -> R.string.auto_st_running
        RunStatus.SUCCESS -> R.string.auto_st_ok
        RunStatus.FAILED -> R.string.auto_st_failed
        RunStatus.SKIPPED -> R.string.auto_st_skipped
        RunStatus.TIMEOUT -> R.string.auto_st_timeout
    })

    /** Machine reasons recorded by the runner, in words. */
    private fun resultText(summary: String): String {
        val map = mapOf("daily-cap" to R.string.job_r_cap, "approval-timeout" to R.string.job_r_approval, "max-runtime" to R.string.job_r_runtime,
            "offline-model-missing" to R.string.job_r_offline, "background-start-blocked" to R.string.job_r_bg)
        val head = summary.substringBefore(" · ")
        return map[head]?.let { getString(it) + summary.removePrefix(head).let { r -> if (r.isBlank()) "" else r } } ?: summary
    }

    private fun fmt(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms))

    companion object { const val EXTRA_TEMPLATE = "template" }

    private fun describe(s: Schedule): String = when (s) {
        is Schedule.Once -> getString(R.string.sch_once_at, s.at.toLocalDate().toString() + " " + s.at.toLocalTime().toString())
        is Schedule.Daily -> getString(R.string.sch_daily_at, s.time.toString())
        is Schedule.Interval -> if (s.minutes % 60 == 0) resources.getQuantityString(R.plurals.sch_every_hours, s.minutes / 60, s.minutes / 60) else resources.getQuantityString(R.plurals.sch_every_minutes, s.minutes, s.minutes)
        is Schedule.Weekly -> getString(R.string.sch_weekly_at, s.days.sortedBy { TaskEditActivity.WEEK.indexOf(it) }.joinToString(getString(R.string.list_sep)) { dayName(it) }, s.time.toString())
    }

    private fun dayName(d: DayOfWeek): String = resources.getStringArray(R.array.week_days)[TaskEditActivity.WEEK.indexOf(d)]

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, R.string.auto_new)
        menu.add(0, 2, 0, R.string.job_cap_title)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == 1) { startActivity(Intent(this, TaskEditActivity::class.java)); return true }
        if (item.itemId == 2) {
            val choices = com.ayar.agent.auto.JobCaps.DAILY_CAP_CHOICES
            AlertDialog.Builder(this).setTitle(R.string.job_cap_title)
                .setSingleChoiceItems(choices.map { getString(R.string.job_cap_item, it) }.toTypedArray(), choices.indexOf(hub.settings.jobsDailyCap)) { d, i ->
                    hub.settings.jobsDailyCap = choices[i]; d.dismiss()
                }.show()
            return true
        }
        return super.onOptionsItemSelected(item)
    }
}
