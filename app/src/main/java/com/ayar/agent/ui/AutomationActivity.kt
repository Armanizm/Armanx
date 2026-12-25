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
import java.text.DateFormat
import java.time.DayOfWeek
import java.util.Date

/** «اتوماسیون»: scheduled agent tasks with enable/disable, run now, history, edit, delete. */
class AutomationActivity : BaseActivity() {
    private lateinit var list: LinearLayout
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
        root.addView(mainAction("＋  " + getString(R.string.auto_new)) { startActivity(Intent(this, TaskEditActivity::class.java)) },
            matchWrap().apply { topMargin = dp(12) })
        list = vertical(this)
        root.addView(list, matchWrap())
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onStart() { super.onStart(); ui.post(tick) }
    override fun onStop() { super.onStop(); ui.removeCallbacks(tick) }

    private fun render() {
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
            c.addView(hint(describe(t.schedule)))
            val next = store.next(t.id)
            if (t.enabled && next != null) c.addView(hint(getString(R.string.auto_next, fmt(next))))
            if (t.directory.isNotBlank()) c.addView(ltrText("📁 " + t.directory, 11.5f))
            val last = history.firstOrNull { it.taskId == t.id }
            if (AutomationRunner.isRunning(t.id)) c.addView(textView(getString(R.string.auto_running_now), 13f, R.color.accent))
            else if (last != null) c.addView(hint(getString(R.string.auto_last, statusLabel(last), fmt(last.startedAt))))
            // 2.2: one visible action; the rest under «⋯», and tapping the card edits it
            val row = horizontal(this)
            row.addView(smallButton("▶ " + getString(R.string.auto_run_now)) { runNow(t) })
            row.addView(smallButton("⋯ " + getString(R.string.more)) {
                val acts = listOf<Pair<Int, () -> Unit>>(
                    R.string.auto_edit to { startActivity(Intent(this, TaskEditActivity::class.java).putExtra(TaskEditActivity.EXTRA_ID, t.id)) },
                    R.string.auto_history to { showHistory(t) },
                    R.string.delete to { confirmDelete(t) },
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

    private fun fmt(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms))

    private fun describe(s: Schedule): String = when (s) {
        is Schedule.Once -> getString(R.string.sch_once_at, s.at.toLocalDate().toString() + " " + s.at.toLocalTime().toString())
        is Schedule.Daily -> getString(R.string.sch_daily_at, s.time.toString())
        is Schedule.Interval -> if (s.minutes % 60 == 0) resources.getQuantityString(R.plurals.sch_every_hours, s.minutes / 60, s.minutes / 60) else resources.getQuantityString(R.plurals.sch_every_minutes, s.minutes, s.minutes)
        is Schedule.Weekly -> getString(R.string.sch_weekly_at, s.days.sortedBy { TaskEditActivity.WEEK.indexOf(it) }.joinToString(getString(R.string.list_sep)) { dayName(it) }, s.time.toString())
    }

    private fun dayName(d: DayOfWeek): String = resources.getStringArray(R.array.week_days)[TaskEditActivity.WEEK.indexOf(d)]

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, R.string.auto_new)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == 1) { startActivity(Intent(this, TaskEditActivity::class.java)); return true }
        return super.onOptionsItemSelected(item)
    }
}
