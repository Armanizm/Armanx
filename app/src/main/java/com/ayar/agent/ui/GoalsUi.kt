package com.ayar.agent.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.agent.AgentPaths
import com.ayar.agent.agent.AgentRunner
import com.ayar.agent.auto.Schedule
import com.ayar.agent.goals.Goal
import com.ayar.agent.goals.GoalConditions
import com.ayar.agent.goals.GoalEngine
import com.ayar.agent.goals.GoalEvent
import com.ayar.agent.goals.GoalGuards
import com.ayar.agent.goals.GoalMachine
import com.ayar.agent.goals.GoalNote
import com.ayar.agent.goals.GoalQueue
import com.ayar.agent.goals.GoalRunner
import com.ayar.agent.goals.GoalSchedule
import com.ayar.agent.goals.GoalState
import java.io.File

/** 3.2: pieces shared by «اهداف», the goal editor and «نتایج» (3.1 look: frosted cards, pills, Lucide line icons). */
object GoalUi {
    fun stateLabel(ctx: Context, s: GoalState): String = ctx.getString(when (s) {
        GoalState.PENDING -> R.string.goal_st_pending
        GoalState.RUNNING -> R.string.goal_st_running
        GoalState.WAITING_APPROVAL -> R.string.goal_st_approval
        GoalState.PAUSED -> R.string.goal_st_paused
        GoalState.DONE -> R.string.goal_st_done
        GoalState.FAILED -> R.string.goal_st_failed
    })

    fun chipColors(s: GoalState): Pair<Int, Int> = when (s) {
        GoalState.PENDING -> R.color.goal_pending_bg to R.color.goal_pending_text
        GoalState.RUNNING -> R.color.goal_running_bg to R.color.goal_running_text
        GoalState.WAITING_APPROVAL -> R.color.goal_approval_bg to R.color.goal_approval_text
        GoalState.PAUSED -> R.color.goal_paused_bg to R.color.goal_paused_text
        GoalState.DONE -> R.color.goal_done_bg to R.color.goal_done_text
        GoalState.FAILED -> R.color.goal_failed_bg to R.color.goal_failed_text
    }

    /** Small tinted pill with a dot: the goal's state. */
    fun statusChip(ctx: Context, s: GoalState): TextView {
        val (bg, fg) = chipColors(s)
        return ctx.textView("●  " + stateLabel(ctx, s), 12.5f, fg).apply {
            background = ctx.rounded(ctx.color(bg), 999)
            setPadding(ctx.dp(10), ctx.dp(4), ctx.dp(12), ctx.dp(4))
            maxLines = 1
            contentDescription = stateLabel(ctx, s)
        }
    }

    /** A pill action with a Lucide icon at its start (tinted like the text). */
    fun pill(ctx: Context, icon: Int, label: CharSequence, primary: Boolean = false, onClick: () -> Unit): TextView =
        ctx.chip(label) { onClick() }.apply {
            val tint = ctx.color(if (primary) R.color.pill_on_text else R.color.text)
            if (primary) ctx.styleChip(this, true)
            setTextColor(tint)
            ctx.getDrawable(icon)?.mutate()?.let { d ->
                d.setTint(tint); d.setBounds(0, 0, ctx.dp(16), ctx.dp(16))
                setCompoundDrawablesRelative(d, null, null, null); compoundDrawablePadding = ctx.dp(6)
            }
            gravity = Gravity.CENTER_VERTICAL
            minHeight = ctx.dp(40)
            setOnClickListener { onClick() }
            (this as View).pressable()
        }

    fun time(ctx: Context, ms: Long): String = android.text.format.DateUtils.formatDateTime(ctx, ms,
        android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_ABBREV_MONTH)

    private fun dayName(ctx: Context, d: java.time.DayOfWeek): String = ctx.resources.getStringArray(R.array.week_days)[TaskEditActivity.WEEK.indexOf(d)]

    fun scheduleText(ctx: Context, s: GoalSchedule): String = when (s) {
        GoalSchedule.Now -> ctx.getString(R.string.goal_now)
        is GoalSchedule.At -> when (val x = s.s) {
            is Schedule.Once -> ctx.getString(R.string.sch_once_at, time(ctx, x.at.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()))
            is Schedule.Daily -> ctx.getString(R.string.sch_daily_at, x.time.toString())
            is Schedule.Interval -> if (x.minutes % 60 == 0) ctx.resources.getQuantityString(R.plurals.sch_every_hours, x.minutes / 60, x.minutes / 60) else ctx.resources.getQuantityString(R.plurals.sch_every_minutes, x.minutes, x.minutes)
            is Schedule.Weekly -> ctx.getString(R.string.sch_weekly_at, x.days.sortedBy { TaskEditActivity.WEEK.indexOf(it) }.joinToString(ctx.getString(R.string.list_sep)) { dayName(ctx, it) }, x.time.toString())
        }
    }

    fun modelText(ctx: Context, g: Goal): String = when {
        g.model.online && g.model.id.isBlank() -> ctx.getString(R.string.goal_model_online_default)
        g.model.online -> ctx.getString(R.string.goal_model_online, g.model.id.substringAfter('/'))
        g.model.id.isNotBlank() -> ctx.getString(R.string.goal_model_offline_named, com.ayar.agent.runtime.LocalLlm.model(g.model.id)?.title ?: g.model.id)
        else -> ctx.getString(R.string.goal_model_offline)
    }

    fun condText(ctx: Context, codes: String, g: Goal): String = codes.split(',').filter { it.isNotBlank() }.joinToString(ctx.getString(R.string.list_sep)) {
        when (it) {
            GoalConditions.CHARGING -> ctx.getString(R.string.goal_cond_charging)
            GoalConditions.WIFI -> ctx.getString(R.string.goal_cond_wifi)
            GoalConditions.BATTERY -> ctx.getString(R.string.goal_cond_battery, g.conditions.minBattery)
            GoalConditions.IDLE -> ctx.getString(R.string.goal_cond_idle)
            GoalConditions.NETWORK -> ctx.getString(R.string.goal_cond_network)
            else -> it
        }
    }

    /** The one line under the title that says what the goal is doing / waiting for. */
    fun statusLine(ctx: Context, g: Goal, all: List<Goal>, now: Long = System.currentTimeMillis()): String? {
        val code = GoalNote.code(g.note); val detail = GoalNote.detail(g.note)
        return when (g.state) {
            GoalState.RUNNING -> {
                val run = AgentRunner.current?.takeIf { it.goalId == g.id }
                ctx.getString(R.string.goal_live_steps, g.sessions + 1, run?.steps?.size ?: 0)
            }
            GoalState.WAITING_APPROVAL -> g.pending?.let { ctx.getString(R.string.goal_ask_title, it.tool) }
            GoalState.PENDING -> when (code) {
                GoalNote.WAIT_CONDITIONS -> ctx.getString(R.string.goal_note_conditions, condText(ctx, detail, g))
                GoalNote.WAIT_GUARD -> ctx.getString(if (detail == GoalGuards.HOT) R.string.goal_note_guard_thermal else R.string.goal_note_guard_battery)
                GoalNote.WAIT_BUSY -> ctx.getString(R.string.goal_note_busy)
                GoalNote.WAIT_TAP -> ctx.getString(R.string.goal_note_tap)
                GoalNote.WAIT_QUEUE -> GoalQueue.position(all, now, g.id).takeIf { it > 0 }?.let { ctx.getString(R.string.goal_queue_pos, it) } ?: ctx.getString(R.string.goal_note_queue)
                GoalNote.NEXT_SESSION -> ctx.getString(R.string.goal_note_next)
                else -> when {
                    g.nextAt != null && g.nextAt > now -> ctx.getString(R.string.goal_next, time(ctx, g.nextAt))
                    g.lastResult == GoalState.DONE.key && g.lastRunAt > 0 -> ctx.getString(R.string.goal_last_done, time(ctx, g.lastRunAt))
                    g.lastResult == GoalState.FAILED.key && g.lastRunAt > 0 -> ctx.getString(R.string.goal_last_failed, time(ctx, g.lastRunAt))
                    else -> null
                }
            }.let { s ->
                // a repeating goal back to waiting: also say how the last run went
                if (s != null && code != GoalNote.WAIT_QUEUE && g.repeating && g.lastResult.isNotBlank() && g.nextAt != null && g.nextAt > now && code.isBlank())
                    s + " · " + ctx.getString(if (g.lastResult == GoalState.DONE.key) R.string.goal_st_done else R.string.goal_st_failed)
                else s
            }
            GoalState.PAUSED -> when (code) {
                GoalNote.BLOCKED -> ctx.getString(R.string.goal_note_blocked, detail)
                GoalNote.CANCELLED -> ctx.getString(R.string.goal_note_cancelled)
                else -> ctx.getString(R.string.goal_note_paused)
            }
            GoalState.DONE -> g.lastRunAt.takeIf { it > 0 }?.let { ctx.getString(R.string.goal_last_done, time(ctx, it)) }
            GoalState.FAILED -> when (code) {
                GoalNote.BUDGET -> ctx.getString(R.string.goal_note_budget)
                GoalNote.ERRORS -> ctx.getString(R.string.goal_note_errors) + (if (detail.isNotBlank()) ": " + detail.take(120) else "")
                else -> g.lastRunAt.takeIf { it > 0 }?.let { ctx.getString(R.string.goal_last_failed, time(ctx, it)) }
            }
        }
    }

    /** Host file for an agent path: phone storage (/sdcard/…), SD cards, or inside the built-in Linux. */
    fun hostFile(path: String): File {
        val p = AgentPaths.resolve(path)
        AgentPaths.storageRel(p)?.let { return File(App.server.runtime.storageRoot(), it) }
        if (p.startsWith("/storage/")) return File(p)
        return App.server.runtime.guest(p)
    }

    /** The card a goal waiting for «اجازه»/«رد» shows (list and results screen). */
    fun approvalCard(a: Activity, g: Goal, onDone: () -> Unit): View {
        val p = g.pending ?: return View(a)
        val c = vertical(a).apply {
            background = a.rounded(a.color(R.color.goal_approval_bg), 22, a.color(R.color.border))
            setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12))
        }
        c.addView(a.textView(a.getString(R.string.goal_notif_ask, g.title), 14.5f, R.color.goal_approval_text, bold = true).medium(), matchWrap())
        // 3.3: a phone tool says in Persian what it will do on the phone
        if (com.ayar.agent.phone.PhoneTools.isPhone(p.tool)) runCatching {
            val call = com.ayar.agent.agent.ToolCall("pending", p.tool, com.ayar.agent.agent.JsonRepair.parseObject(p.args) ?: org.json.JSONObject())
            c.addView(a.textView(com.ayar.agent.phone.PhoneUiText.describe(a, call), 14f, R.color.text).medium(), matchWrap().apply { topMargin = a.dp(4) })
        }
        c.addView(a.textView(p.tool + (if (p.risk.isNotBlank()) "  ·  " + p.risk else ""), 13f, R.color.text), matchWrap().apply { topMargin = a.dp(4) })
        if (p.args.isNotBlank()) c.addView(a.ltrText(p.args.take(600), 12f).apply {
            background = a.rounded(a.color(R.color.code_bg), 14); setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(8)); setTextIsSelectable(true)
        }, matchWrap().apply { topMargin = a.dp(6) })
        if (!p.live) c.addView(a.hint(a.getString(R.string.goal_ask_late)), matchWrap().apply { topMargin = a.dp(6) })
        val row = horizontal(a).apply { setPadding(0, a.dp(10), 0, 0) }
        row.addView(pill(a, R.drawable.ic_l_circle_check, a.getString(R.string.agent_allow), primary = true) { GoalEngine.answer(a, g.id, true); onDone() }, wrapWrap().apply { marginEnd = a.dp(8) })
        row.addView(pill(a, R.drawable.ic_l_x, a.getString(R.string.agent_deny)) { GoalEngine.answer(a, g.id, false); onDone() }, wrapWrap())
        c.addView(row, matchWrap())
        return c
    }
}

/** 3.2 «اهداف»: the goals with their state, controls, approvals waiting, and an empty state with examples. */
class GoalsActivity : BaseActivity() {
    private lateinit var list: LinearLayout
    private lateinit var bgCard: View
    private val ui = Handler(Looper.getMainLooper())
    private val onChange: () -> Unit = { render() }
    private val tick = object : Runnable { override fun run() { render(); ui.postDelayed(this, 3000) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.goals_title)
        val root = vertical(this, 16)
        root.addView(hint(getString(R.string.goals_intro)), matchWrap())
        bgCard = card().apply {
            addView(textView(getString(R.string.goal_bg_card), 13.5f), matchWrap())
            addView(GoalUi.pill(this@GoalsActivity, R.drawable.ic_l_battery_charging, getString(R.string.goal_bg_allow)) { askBatteryExemption(force = true) },
                wrapWrap().apply { topMargin = dp(8) })
        }
        root.addView(bgCard, matchWrap().apply { topMargin = dp(10) })
        root.addView(mainAction("＋  " + getString(R.string.goal_new)) { startActivity(Intent(this, GoalEditActivity::class.java)) },
            matchWrap().apply { topMargin = dp(14) })
        list = vertical(this)
        root.addView(list, matchWrap())
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onStart() {
        super.onStart()
        GoalEngine.addListener(onChange); AgentRunner.addListener(onChange)
        ui.post(tick)
        // opened from «برای شروع بزنید» (or any time): the app is in front, so a queued goal may start now
        runCatching { GoalEngine.kick(this) }
    }

    override fun onStop() { super.onStop(); GoalEngine.removeListener(onChange); AgentRunner.removeListener(onChange); ui.removeCallbacks(tick) }

    private fun render() {
        if (isFinishing) return
        bgCard.gone(isBatteryExempt())
        list.removeAllViews()
        val goals = GoalEngine.store(this).all().filterNot { com.ayar.agent.selftest.SelfTestChecks.hiddenGoal(it.id) } // 3.4: the self-test goal is hidden
        for (g in goals.filter { it.state == GoalState.WAITING_APPROVAL && it.pending != null })
            list.addView(GoalUi.approvalCard(this, g) { render() }, matchWrap().apply { topMargin = dp(12) })
        if (goals.isEmpty()) { renderEmpty(); return }
        for (g in goals) list.addView(goalCard(g, goals), matchWrap().apply { topMargin = dp(12) })
    }

    private fun renderEmpty() {
        list.addView(emptyState(R.drawable.ill_schedule_empty, getString(R.string.goal_empty_title), getString(R.string.goal_empty_sub)), matchWrap().apply { topMargin = dp(8) })
        list.addView(sectionTitle(getString(R.string.goal_examples)), matchWrap())
        for ((t, d, ex) in listOf(Triple(R.string.goal_example_1, R.string.goal_example_1_desc, 1), Triple(R.string.goal_example_2, R.string.goal_example_2_desc, 2))) {
            val c = card().apply {
                isClickable = true; isFocusable = true
                val row = horizontal(this@GoalsActivity).apply { gravity = Gravity.CENTER_VERTICAL }
                row.addView(glyphBadge(R.drawable.ic_l_target, brandColors(), 40).apply { imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE) },
                    LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
                val texts = vertical(this@GoalsActivity)
                texts.addView(textView(getString(t), 15f).medium())
                texts.addView(hint(getString(d)).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
                row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
                addView(row, matchWrap())
                setOnClickListener { startActivity(Intent(this@GoalsActivity, GoalEditActivity::class.java).putExtra(GoalEditActivity.EXTRA_EXAMPLE, ex)) }
            }
            list.addView(c, matchWrap().apply { topMargin = dp(10) })
        }
    }

    private fun goalCard(g: Goal, all: List<Goal>): View {
        val c = card()
        val head = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(textView(g.title.ifBlank { g.description.take(40) }, 16f).medium().apply { maxLines = 2 }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(GoalUi.statusChip(this, g.state), wrapWrap().apply { marginStart = dp(8) })
        c.addView(head, matchWrap())
        c.addView(hint(GoalUi.scheduleText(this, g.schedule) + "  ·  " + GoalUi.modelText(this, g)), matchWrap().apply { topMargin = dp(4) })
        GoalUi.statusLine(this, g, all)?.let { c.addView(textView(it, 13.5f, if (g.state == GoalState.FAILED) R.color.error_text else R.color.text), matchWrap().apply { topMargin = dp(6) }) }
        val ck = if (g.state != GoalState.DONE) GoalEngine.store(this).checkpoint(g.id) else null
        if (ck != null && ck.progress.isNotBlank() && g.state != GoalState.RUNNING) c.addView(hint(ck.progress).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END },
            matchWrap().apply { topMargin = dp(4) })
        if (g.sessions > 0 || g.state.live) c.addView(hint(getString(R.string.goal_budget_line, (g.sessions + if (g.state.live) 1 else 0).coerceAtMost(g.budget.maxSessions).coerceAtLeast(1),
            g.budget.maxSessions, (g.usedMs / 60_000).toInt(), g.budget.maxMinutes)), matchWrap().apply { topMargin = dp(2) })
        val row = horizontal(this).apply { setPadding(0, dp(10), 0, 0); gravity = Gravity.CENTER_VERTICAL }
        fun add(v: View) = row.addView(v, wrapWrap().apply { marginEnd = dp(8) })
        when (g.state) {
            GoalState.RUNNING, GoalState.WAITING_APPROVAL -> add(GoalUi.pill(this, R.drawable.ic_l_pause, getString(R.string.goal_pause), true) { GoalEngine.pause(this, g.id) })
            GoalState.PAUSED -> add(GoalUi.pill(this, R.drawable.ic_l_play, getString(R.string.goal_resume), true) { GoalEngine.resume(this, g.id) })
            GoalState.PENDING -> add(GoalUi.pill(this, R.drawable.ic_l_play, getString(R.string.goal_start_now), true) { GoalEngine.startNow(this, g.id) })
            GoalState.DONE, GoalState.FAILED -> add(GoalUi.pill(this, R.drawable.ic_l_refresh_cw, getString(R.string.goal_run_again), true) { GoalEngine.startNow(this, g.id) })
        }
        add(GoalUi.pill(this, R.drawable.ic_l_inbox, getString(R.string.goal_results)) { openResults(g) })
        row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(iconButton(R.drawable.ic_l_ellipsis_vertical, getString(R.string.more)) { more(g) }, LinearLayout.LayoutParams(dp(40), dp(40)))
        c.addView(row, matchWrap())
        c.isClickable = true
        c.setOnClickListener { openResults(g) }
        return c
    }

    private fun openResults(g: Goal) = startActivity(Intent(this, GoalResultsActivity::class.java).putExtra(GoalEngine.EXTRA_GOAL, g.id))

    private fun more(g: Goal) {
        val acts = ArrayList<Pair<String, () -> Unit>>()
        if (GoalMachine.can(g.state, GoalEvent.START_NOW) && g.state != GoalState.PENDING && g.state != GoalState.DONE && g.state != GoalState.FAILED)
            acts += getString(R.string.goal_start_now) to { GoalEngine.startNow(this, g.id) }
        if (g.state == GoalState.PENDING) acts += getString(R.string.goal_pause) to { GoalEngine.pause(this, g.id) }
        acts += getString(R.string.goal_edit) to {
            if (g.state.live) Toast.makeText(this, R.string.goal_pause_first, Toast.LENGTH_LONG).show()
            else startActivity(Intent(this, GoalEditActivity::class.java).putExtra(GoalEngine.EXTRA_GOAL, g.id))
        }
        acts += getString(R.string.goal_duplicate) to { GoalEngine.duplicate(this, g.id, getString(R.string.goal_copy_title, g.title)); render() }
        if (GoalMachine.can(g.state, GoalEvent.CANCEL) && g.note != GoalNote.CANCELLED) acts += getString(R.string.goal_cancel) to {
            AlertDialog.Builder(this).setMessage(getString(R.string.goal_cancel_q, g.title))
                .setPositiveButton(R.string.goal_cancel) { _, _ -> GoalEngine.cancel(this, g.id); render() }.setNegativeButton(R.string.cancel, null).show()
        }
        acts += getString(R.string.delete) to {
            AlertDialog.Builder(this).setTitle(R.string.delete).setMessage(getString(R.string.goal_delete_q, g.title))
                .setPositiveButton(R.string.delete) { _, _ -> GoalEngine.delete(this, g.id); render() }.setNegativeButton(R.string.cancel, null).show()
        }
        AlertDialog.Builder(this).setTitle(g.title).setItems(acts.map { it.first }.toTypedArray()) { _, i -> acts[i].second() }.show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean { menu.add(0, 1, 0, R.string.goal_new); return true }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == 1) { startActivity(Intent(this, GoalEditActivity::class.java)); return true }
        return super.onOptionsItemSelected(item)
    }
}
