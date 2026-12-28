package com.ayar.agent.ui

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.agent.ApprovalLevel
import com.ayar.agent.auto.Schedule
import com.ayar.agent.goals.Goal
import com.ayar.agent.goals.GoalBudget
import com.ayar.agent.goals.GoalConditions
import com.ayar.agent.goals.GoalEngine
import com.ayar.agent.goals.GoalModel
import com.ayar.agent.goals.GoalSchedule
import com.ayar.agent.goals.GoalStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** 3.2: create / edit a goal: what, model, approvals, budget, when, conditions. */
class GoalEditActivity : BaseActivity() {
    private var editing: Goal? = null
    private lateinit var titleEdit: EditText
    private lateinit var descEdit: EditText
    private lateinit var modelBox: LinearLayout
    private lateinit var approvalBox: LinearLayout
    private lateinit var whenBox: LinearLayout
    private lateinit var stepsEdit: EditText
    private lateinit var sessionsEdit: EditText
    private lateinit var minutesEdit: EditText
    private lateinit var batteryEdit: EditText

    private var online = false
    private var offlineId = ""
    private var onlineId = ""
    private var level = ApprovalLevel.SENSITIVE
    private var autoConfirmed = false
    /** 0 now, 1 once, 2 daily, 3 weekly, 4 every N hours */
    private var kind = 0
    private var date = LocalDate.now()
    private var time = LocalTime.of(23, 0)
    private val days = LinkedHashSet<DayOfWeek>()
    private var hours = 6
    private var charging = false
    private var wifi = false
    private var battery = false
    private var idle = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        editing = intent.getStringExtra(GoalEngine.EXTRA_GOAL)?.let { GoalEngine.store(this).get(it) }
        title = getString(if (editing == null) R.string.goal_new else R.string.goal_edit)
        load(editing, intent.getIntExtra(EXTRA_EXAMPLE, 0))
        val root = vertical(this, 16)

        root.addView(textView(getString(R.string.goal_f_title), 14.5f).medium(), matchWrap())
        titleEdit = field(getString(R.string.goal_f_title_hint)).apply { setSingleLine(); setText(editing?.title ?: pre.first) }
        root.addView(titleEdit, matchWrap().apply { topMargin = dp(6) })
        root.addView(textView(getString(R.string.goal_f_desc), 14.5f).medium(), matchWrap().apply { topMargin = dp(14) })
        descEdit = field(getString(R.string.goal_f_desc_hint)).apply {
            minLines = 4; gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setText(editing?.description ?: pre.second)
        }
        root.addView(descEdit, matchWrap().apply { topMargin = dp(6) })

        root.addView(sectionTitle(getString(R.string.goal_f_model)), matchWrap())
        modelBox = vertical(this); root.addView(card().apply { addView(modelBox, matchWrap()) }, matchWrap())
        renderModel()

        root.addView(sectionTitle(getString(R.string.goal_f_approvals)), matchWrap())
        approvalBox = vertical(this); root.addView(card().apply { addView(approvalBox, matchWrap()) }, matchWrap())
        renderApproval()

        root.addView(sectionTitle(getString(R.string.goal_f_budget)), matchWrap())
        val b = editing?.budget ?: GoalBudget()
        val budgetCard = card()
        stepsEdit = numberRow(budgetCard, getString(R.string.goal_f_steps), b.maxSteps)
        sessionsEdit = numberRow(budgetCard, getString(R.string.goal_f_sessions), b.maxSessions)
        minutesEdit = numberRow(budgetCard, getString(R.string.goal_f_minutes), b.maxMinutes)
        root.addView(budgetCard, matchWrap())

        root.addView(sectionTitle(getString(R.string.goal_f_schedule)), matchWrap())
        whenBox = vertical(this); root.addView(card().apply { addView(whenBox, matchWrap()) }, matchWrap())
        renderWhen()

        root.addView(sectionTitle(getString(R.string.goal_f_conditions)), matchWrap())
        val cond = card()
        cond.addView(switchRow(getString(R.string.goal_f_charging), null, charging) { charging = it }, matchWrap())
        cond.addView(divider(0), matchWrap())
        cond.addView(switchRow(getString(R.string.goal_f_wifi), null, wifi) { wifi = it }, matchWrap())
        cond.addView(divider(0), matchWrap())
        cond.addView(switchRow(getString(R.string.goal_f_battery), null, battery) { battery = it; batteryEdit.gone(!it) }, matchWrap())
        batteryEdit = field("50").apply {
            inputType = InputType.TYPE_CLASS_NUMBER; setText((editing?.conditions?.minBattery?.takeIf { it > 0 } ?: 50).toString()); gone(!battery)
        }
        cond.addView(batteryEdit, LinearLayout.LayoutParams(dp(110), -2))
        cond.addView(divider(0), matchWrap())
        cond.addView(switchRow(getString(R.string.goal_f_idle), getString(R.string.goal_f_idle_hint), idle) { idle = it }, matchWrap())
        root.addView(cond, matchWrap())
        root.addView(hint(getString(R.string.goal_f_guard_hint)), matchWrap().apply { topMargin = dp(8) })

        root.addView(mainAction(getString(R.string.save)) { save() }, matchWrap().apply { topMargin = dp(18) })
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private var pre: Pair<String, String> = "" to ""

    private fun load(g: Goal?, example: Int) {
        if (g == null) {
            when (example) {
                1 -> { pre = getString(R.string.goal_example_1) to getString(R.string.goal_example_1_desc); kind = 2; time = LocalTime.of(23, 30); charging = true }
                2 -> { pre = getString(R.string.goal_example_2) to getString(R.string.goal_example_2_desc); kind = 2; time = LocalTime.of(8, 0) }
            }
            return
        }
        online = g.model.online; if (online) onlineId = g.model.id else offlineId = g.model.id
        level = g.approval; autoConfirmed = g.autoConfirmed
        charging = g.conditions.chargingOnly; wifi = g.conditions.wifiOnly; battery = g.conditions.minBattery > 0; idle = g.conditions.idleOnly
        when (val s = g.schedule) {
            GoalSchedule.Now -> kind = 0
            is GoalSchedule.At -> when (val x = s.s) {
                is Schedule.Once -> { kind = 1; date = x.at.toLocalDate(); time = x.at.toLocalTime() }
                is Schedule.Daily -> { kind = 2; time = x.time }
                is Schedule.Weekly -> { kind = 3; time = x.time; days += x.days }
                is Schedule.Interval -> { kind = 4; hours = (x.minutes / 60).coerceAtLeast(1) }
            }
        }
    }

    private fun field(hintText: String): EditText = EditText(this).apply {
        hint = hintText; textSize = 15f
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        background = rounded(color(R.color.composer_bg), 18, color(R.color.composer_stroke))
        setPadding(dp(14), dp(12), dp(14), dp(12))
        setTextColor(color(R.color.text)); setHintTextColor(color(R.color.muted))
        Brand.font(this@GoalEditActivity)?.let { typeface = it }
    }

    private fun numberRow(parent: LinearLayout, label: String, v: Int): EditText {
        val row = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4)) }
        row.addView(textView(label, 14.5f), LinearLayout.LayoutParams(0, -2, 1f))
        val e = field("").apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(v.toString()); textAlignment = View.TEXT_ALIGNMENT_CENTER }
        row.addView(e, LinearLayout.LayoutParams(dp(96), -2))
        parent.addView(row, matchWrap())
        return e
    }

    private fun renderModel() {
        modelBox.removeAllViews()
        modelBox.addView(bare(choiceRow("", listOf(getString(R.string.goal_f_model_offline) to false, getString(R.string.goal_f_model_online) to true), online) {
            online = it; renderModel()
        }), matchWrap())
        if (!online) {
            val llm = App.server.llm
            val installed = runCatching { llm.installedModels() }.getOrDefault(emptyList())
            if (installed.size > 1 || (offlineId.isNotBlank() && installed.none { it.id == offlineId })) {
                val opts = listOf(getString(R.string.goal_f_offline_default) to "") + installed.map { it.title to it.id }
                modelBox.addView(bare(choiceRow("", opts, offlineId) { offlineId = it }), matchWrap())
            }
        } else {
            val row = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, 0) }
            row.addView(textView(getString(R.string.goal_f_online_pick, onlineId.ifBlank { getString(R.string.auto_model_default) }), 14f), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(smallButton(getString(R.string.change)) { chooseOnline() })
            modelBox.addView(row, matchWrap())
        }
    }

    private fun chooseOnline() {
        hub.scope.launch {
            val models = try { hub.ensure().models() } catch (e: CancellationException) { throw e } catch (e: Exception) { showError(e); return@launch }
            val sorted = models.sortedWith(compareBy({ !it.free }, { it.providerName }, { it.name }))
            val labels = listOf(getString(R.string.auto_model_default)) + sorted.map { (if (it.free) "★ " else "") + it.providerName + " / " + it.name }
            AlertDialog.Builder(this@GoalEditActivity).setTitle(R.string.models).setItems(labels.toTypedArray()) { _, i ->
                onlineId = if (i == 0) "" else sorted[i - 1].let { it.providerId + "/" + it.modelId }
                renderModel()
            }.show()
        }
    }

    private fun renderApproval() {
        approvalBox.removeAllViews()
        val opts = listOf(getString(R.string.goal_f_level_always) to ApprovalLevel.ALWAYS, getString(R.string.goal_f_level_sensitive) to ApprovalLevel.SENSITIVE,
            getString(R.string.goal_f_level_auto) to ApprovalLevel.AUTO)
        approvalBox.addView(bare(choiceRow("", opts, level) { l ->
            if (l == ApprovalLevel.AUTO && !autoConfirmed) {
                AlertDialog.Builder(this).setTitle(R.string.goal_auto_warn_title).setMessage(R.string.goal_auto_warn)
                    .setPositiveButton(R.string.goal_auto_warn_ok) { _, _ -> level = l; autoConfirmed = true; renderApproval() }
                    .setNegativeButton(R.string.cancel) { _, _ -> renderApproval() }
                    .setOnCancelListener { renderApproval() }.show()
            } else { level = l; if (l != ApprovalLevel.AUTO) autoConfirmed = false }
        }), matchWrap())
        approvalBox.addView(hint(getString(R.string.goal_f_level_hint)), matchWrap().apply { topMargin = dp(4) })
    }

    private fun renderWhen() {
        whenBox.removeAllViews()
        val opts = listOf(R.string.goal_f_now, R.string.goal_f_once, R.string.goal_f_daily, R.string.goal_f_weekly, R.string.goal_f_hours).mapIndexed { i, r -> getString(r) to i }
        whenBox.addView(bare(choiceRow("", opts, kind) { kind = it; renderWhen() }), matchWrap())
        val row = horizontal(this).apply { setPadding(0, dp(8), 0, 0); gravity = Gravity.CENTER_VERTICAL }
        if (kind == 1) row.addView(GoalUi.pill(this, R.drawable.ic_l_clock, date.toString()) {
            DatePickerDialog(this, { _, y, m, d -> date = LocalDate.of(y, m + 1, d); renderWhen() }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }, wrapWrap().apply { marginEnd = dp(8) })
        if (kind in 1..3) row.addView(GoalUi.pill(this, R.drawable.ic_l_clock, time.toString()) {
            TimePickerDialog(this, { _, h, m -> time = LocalTime.of(h, m); renderWhen() }, time.hour, time.minute, true).show()
        }, wrapWrap())
        if (row.childCount > 0) whenBox.addView(row, matchWrap())
        if (kind == 3) {
            val names = resources.getStringArray(R.array.week_days_short)
            val chips = horizontal(this).apply { setPadding(0, dp(8), 0, 0) }
            TaskEditActivity.WEEK.forEachIndexed { i, d ->
                val c = chip(names[i]) {}
                styleChip(c, d in days)
                c.setOnClickListener { if (!days.remove(d)) days += d; styleChip(c, d in days) }
                chips.addView(c, wrapWrap().apply { marginEnd = dp(4) })
            }
            whenBox.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) }, matchWrap())
        }
        if (kind == 4) whenBox.addView(choiceRow(getString(R.string.goal_f_every_hours), listOf(1, 2, 3, 6, 12, 24).map { it.toString() to it }, hours) { hours = it }, matchWrap())
    }

    /** choiceRow without its label (the section title above the card already says it). */
    private fun bare(row: LinearLayout): LinearLayout = row.apply { removeViewAt(0); setPadding(0, 0, 0, 0) }

    private fun num(e: EditText, def: Int) = e.text.toString().trim().toIntOrNull() ?: def

    private fun save() {
        val d = descEdit.text.toString().trim()
        if (d.isEmpty()) { descEdit.error = getString(R.string.goal_f_need_title); return }
        val now = System.currentTimeMillis()
        val schedule: GoalSchedule = when (kind) {
            0 -> GoalSchedule.Now
            1 -> GoalSchedule.At(Schedule.Once(LocalDateTime.of(date, time)))
            2 -> GoalSchedule.At(Schedule.Daily(time))
            3 -> {
                if (days.isEmpty()) { AlertDialog.Builder(this).setMessage(R.string.sch_pick_day).setPositiveButton(R.string.ok, null).show(); return }
                GoalSchedule.At(Schedule.Weekly(days.toSet(), time))
            }
            else -> GoalSchedule.everyHours(hours, now)
        }
        if (schedule is GoalSchedule.At && schedule.s is Schedule.Once && schedule.s.next(now, java.time.ZoneId.systemDefault()) == null) {
            AlertDialog.Builder(this).setMessage(R.string.sch_in_past).setPositiveButton(R.string.ok, null).show(); return
        }
        val old = editing
        val g = Goal(
            id = old?.id ?: GoalStore.newId(),
            title = titleEdit.text.toString().trim().ifEmpty { d.lineSequence().first().take(40) },
            description = d,
            model = GoalModel(online, if (online) onlineId else offlineId),
            approval = level,
            autoConfirmed = level == ApprovalLevel.AUTO && autoConfirmed,
            budget = GoalBudget(num(stepsEdit, 15), num(sessionsEdit, 5), num(minutesEdit, 60)).clamp(),
            schedule = schedule,
            conditions = GoalConditions(charging, wifi, if (battery) num(batteryEdit, 50).coerceIn(5, 95) else 0, idle),
        ).let { n -> old?.let { o -> o.copy(title = n.title, description = n.description, model = n.model, approval = n.approval, autoConfirmed = n.autoConfirmed,
            budget = n.budget, schedule = n.schedule, conditions = n.conditions) } ?: n }
        GoalEngine.saveGoal(this, g)
        Toast.makeText(this, R.string.goal_saved, Toast.LENGTH_SHORT).show()
        finish()
    }

    companion object {
        const val EXTRA_EXAMPLE = "example"
    }
}
