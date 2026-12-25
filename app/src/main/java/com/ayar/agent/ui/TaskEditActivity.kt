package com.ayar.agent.ui

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.auto.AutoScheduler
import com.ayar.agent.auto.AutoStore
import com.ayar.agent.auto.AutoTask
import com.ayar.agent.auto.Conditions
import com.ayar.agent.auto.Schedule
import com.ayar.agent.data.ServerMode
import com.ayar.agent.runtime.GuestSetup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** Create / edit an automation: prompt + project + model + schedule + conditions. */
class TaskEditActivity : BaseActivity() {
    private lateinit var store: AutoStore
    private var editing: AutoTask? = null
    private lateinit var name: EditText
    private lateinit var prompt: EditText
    private lateinit var dirText: EditText
    private lateinit var modelText: TextView
    private var modelKey = ""
    private lateinit var typeGroup: RadioGroup
    private lateinit var timeBtn: TextView
    private lateinit var dateBtn: TextView
    private lateinit var intervalEdit: EditText
    private lateinit var unitHours: RadioButton
    private lateinit var daysBox: LinearLayout
    private val dayChecks = ArrayList<CheckBox>()
    private lateinit var wifi: CheckBox
    private lateinit var charging: CheckBox
    private lateinit var approve: CheckBox
    private lateinit var timeout: EditText
    private var time = LocalTime.of(9, 0)
    private var date = LocalDate.now()
    private val typeIds = IntArray(4) { View.generateViewId() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = AutoStore(this)
        editing = intent.getStringExtra(EXTRA_ID)?.let { store.task(it) }
        title = getString(if (editing == null) R.string.auto_new else R.string.auto_edit)
        val root = vertical(this, 16)

        root.addView(textView(getString(R.string.auto_f_name), 14f), matchWrap())
        name = EditText(this).apply { setSingleLine(); textDirection = View.TEXT_DIRECTION_FIRST_STRONG }
        root.addView(name, matchWrap())
        root.addView(textView(getString(R.string.auto_f_prompt), 14f), matchWrap().apply { topMargin = dp(8) })
        prompt = EditText(this).apply {
            minLines = 4; gravity = android.view.Gravity.TOP or android.view.Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            hint = getString(R.string.auto_f_prompt_hint)
        }
        root.addView(prompt, matchWrap())

        root.addView(textView(getString(R.string.project_dir), 14f), matchWrap().apply { topMargin = dp(8) })
        val dirRow = horizontal(this)
        dirText = EditText(this).apply {
            setSingleLine(); textSize = 13f
            textDirection = View.TEXT_DIRECTION_LTR; layoutDirection = View.LAYOUT_DIRECTION_LTR
            setText(hub.settings.activeDirectory)
        }
        dirRow.addView(dirText, LinearLayout.LayoutParams(0, -2, 1f))
        dirRow.addView(smallButton(getString(R.string.change)) { chooseDir() })
        root.addView(dirRow, matchWrap())

        val modelRow = horizontal(this)
        modelText = textView("", 14f)
        modelRow.addView(modelText, LinearLayout.LayoutParams(0, -2, 1f))
        modelRow.addView(smallButton(getString(R.string.change)) { chooseModel() })
        root.addView(modelRow, matchWrap().apply { topMargin = dp(8) })

        // ---- schedule ----
        root.addView(sectionTitle(getString(R.string.auto_f_schedule)))
        typeGroup = RadioGroup(this)
        listOf(R.string.sch_once, R.string.sch_daily, R.string.sch_interval, R.string.sch_weekly).forEachIndexed { i, l ->
            typeGroup.addView(RadioButton(this).apply { id = typeIds[i]; text = getString(l); setTextColor(color(R.color.text)) })
        }
        root.addView(typeGroup, matchWrap())
        val whenRow = horizontal(this)
        dateBtn = smallButton("") {
            DatePickerDialog(this, { _, y, m, d -> date = LocalDate.of(y, m + 1, d); showWhen() }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }
        timeBtn = smallButton("") {
            TimePickerDialog(this, { _, h, m -> time = LocalTime.of(h, m); showWhen() }, time.hour, time.minute, true).show()
        }
        whenRow.addView(dateBtn); whenRow.addView(timeBtn)
        root.addView(whenRow, matchWrap())
        val intervalRow = horizontal(this)
        intervalEdit = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText("1"); minEms = 3 }
        intervalRow.addView(textView(getString(R.string.sch_every), 14f))
        intervalRow.addView(intervalEdit)
        val unitGroup = RadioGroup(this).apply { orientation = LinearLayout.HORIZONTAL }
        val unitMin = RadioButton(this).apply { id = View.generateViewId(); text = getString(R.string.sch_minutes); setTextColor(color(R.color.text)) }
        unitHours = RadioButton(this).apply { id = View.generateViewId(); text = getString(R.string.sch_hours); setTextColor(color(R.color.text)); isChecked = true }
        unitGroup.addView(unitMin); unitGroup.addView(unitHours)
        intervalRow.addView(unitGroup)
        root.addView(intervalRow, matchWrap())
        root.addView(hint(resources.getQuantityString(R.plurals.sch_min_interval, Schedule.MIN_INTERVAL_MINUTES, Schedule.MIN_INTERVAL_MINUTES)).also { it.tag = "ih" }, matchWrap())
        daysBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val names = resources.getStringArray(R.array.week_days_short)
        WEEK.forEachIndexed { i, _ -> dayChecks += CheckBox(this).apply { text = names[i]; setTextColor(color(R.color.text)) } }
        dayChecks.forEach { daysBox.addView(it) }
        root.addView(android.widget.HorizontalScrollView(this).apply { addView(daysBox) }, matchWrap())
        typeGroup.setOnCheckedChangeListener { _, _ -> showWhen() }

        // ---- conditions ----
        root.addView(sectionTitle(getString(R.string.auto_f_conditions)))
        wifi = CheckBox(this).apply { text = getString(R.string.auto_wifi); setTextColor(color(R.color.text)) }
        charging = CheckBox(this).apply { text = getString(R.string.auto_charging); setTextColor(color(R.color.text)) }
        approve = CheckBox(this).apply { text = getString(R.string.auto_approve); setTextColor(color(R.color.text)); isChecked = true }
        root.addView(wifi); root.addView(charging); root.addView(approve)
        root.addView(hint(getString(R.string.auto_approve_hint)), matchWrap())
        val toRow = horizontal(this)
        toRow.addView(textView(getString(R.string.auto_timeout), 14f))
        timeout = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(DEFAULT_TIMEOUT); minEms = 3 }
        toRow.addView(timeout)
        root.addView(toRow, matchWrap())
        root.addView(primaryButton(getString(R.string.save)) { save() }, matchWrap().apply { topMargin = dp(16) })
        setContentView(ScrollView(this).apply { addView(root) })

        load(editing)
    }

    private fun load(t: AutoTask?) {
        if (t == null) { typeGroup.check(typeIds[1]); showModel(); return }
        name.setText(t.name); prompt.setText(t.prompt); dirText.setText(t.directory); modelKey = t.modelKey
        wifi.isChecked = t.conditions.wifiOnly; charging.isChecked = t.conditions.chargingOnly
        approve.isChecked = t.autoApprove; timeout.setText(t.timeoutMinutes.toString())
        when (val s = t.schedule) {
            is Schedule.Once -> { typeGroup.check(typeIds[0]); date = s.at.toLocalDate(); time = s.at.toLocalTime() }
            is Schedule.Daily -> { typeGroup.check(typeIds[1]); time = s.time }
            is Schedule.Interval -> {
                typeGroup.check(typeIds[2])
                if (s.minutes % 60 == 0) { intervalEdit.setText((s.minutes / 60).toString()); unitHours.isChecked = true }
                else { intervalEdit.setText(s.minutes.toString()); (unitHours.parent as RadioGroup).check((unitHours.parent as RadioGroup).getChildAt(0).id) }
            }
            is Schedule.Weekly -> { typeGroup.check(typeIds[3]); time = s.time; WEEK.forEachIndexed { i, d -> dayChecks[i].isChecked = d in s.days } }
        }
        showModel(); showWhen()
    }

    private fun type(): Int = typeIds.indexOf(typeGroup.checkedRadioButtonId).coerceAtLeast(0)

    private fun showWhen() {
        val t = type()
        dateBtn.text = getString(R.string.te_date_btn, date.toString())
        timeBtn.text = getString(R.string.te_time_btn, time.toString())
        dateBtn.gone(t != 0)
        timeBtn.gone(t == 2)
        (intervalEdit.parent as View).gone(t != 2)
        (daysBox.parent as View).gone(t != 3)
        (typeGroup.parent as LinearLayout).findViewWithTag<View>("ih")?.gone(t != 2)
    }

    private fun showModel() {
        modelText.text = getString(R.string.auto_model, modelKey.ifBlank { getString(R.string.auto_model_default) })
    }

    private fun chooseDir() {
        val dirs = ArrayList<String>()
        if (hub.settings.mode == ServerMode.BUILTIN) {
            dirs += GuestSetup.PROJECTS
            App.server.runtime.guest(GuestSetup.PROJECTS).listFiles()?.filter { it.isDirectory }?.map { GuestSetup.PROJECTS + "/" + it.name }?.sorted()?.let { dirs += it }
        }
        hub.scope.launch {
            try { hub.ensure().projects().forEach { if (it.directory !in dirs && it.directory != "/") dirs += it.directory } } catch (e: CancellationException) { throw e } catch (_: Exception) { }
            if (dirs.isEmpty()) return@launch
            AlertDialog.Builder(this@TaskEditActivity).setTitle(R.string.choose_project)
                .setItems(dirs.toTypedArray()) { _, i -> dirText.setText(dirs[i]) }.show()
        }
    }

    private fun chooseModel() {
        hub.scope.launch {
            val models = try { hub.ensure().models() } catch (e: CancellationException) { throw e } catch (e: Exception) { showError(e); return@launch }
            val sorted = models.sortedWith(compareBy({ !it.free }, { it.providerName }, { it.name }))
            val labels = listOf(getString(R.string.auto_model_default)) + sorted.map { (if (it.free) "★ " else "") + it.providerName + " / " + it.name }
            AlertDialog.Builder(this@TaskEditActivity).setTitle(R.string.models)
                .setItems(labels.toTypedArray()) { _, i ->
                    modelKey = if (i == 0) "" else sorted[i - 1].let { it.providerId + "/" + it.modelId }
                    showModel()
                }.show()
        }
    }

    private fun save() {
        val p = prompt.text.toString().trim()
        if (p.isEmpty()) { prompt.error = getString(R.string.auto_need_prompt); return }
        val schedule: Schedule = when (type()) {
            0 -> Schedule.Once(LocalDateTime.of(date, time))
            1 -> Schedule.Daily(time)
            2 -> {
                val n = intervalEdit.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 1
                val minutes = if (unitHours.isChecked) n * 60 else n
                if (minutes < Schedule.MIN_INTERVAL_MINUTES) { intervalEdit.error = resources.getQuantityString(R.plurals.sch_min_interval, Schedule.MIN_INTERVAL_MINUTES, Schedule.MIN_INTERVAL_MINUTES); return }
                Schedule.Interval(minutes, System.currentTimeMillis())
            }
            else -> {
                val days = WEEK.filterIndexed { i, _ -> dayChecks[i].isChecked }.toSet()
                if (days.isEmpty()) { AlertDialog.Builder(this).setMessage(R.string.sch_pick_day).setPositiveButton(R.string.ok, null).show(); return }
                Schedule.Weekly(days, time)
            }
        }
        if (schedule is Schedule.Once && schedule.next(System.currentTimeMillis(), java.time.ZoneId.systemDefault()) == null) {
            AlertDialog.Builder(this).setMessage(R.string.sch_in_past).setPositiveButton(R.string.ok, null).show(); return
        }
        val old = editing
        val t = AutoTask(
            id = old?.id ?: AutoStore.newId(),
            name = name.text.toString().trim().ifEmpty { p.take(30) },
            prompt = p,
            directory = dirText.text.toString().trim(),
            modelKey = modelKey,
            schedule = schedule,
            conditions = Conditions(wifi.isChecked, charging.isChecked),
            enabled = true,
            autoApprove = approve.isChecked,
            timeoutMinutes = timeout.text.toString().toIntOrNull()?.coerceIn(1, 24 * 60) ?: 60,
            createdAt = old?.createdAt ?: System.currentTimeMillis(),
        )
        store.save(t)
        AutoScheduler.schedule(this, t)
        finish()
    }

    companion object {
        const val EXTRA_ID = "id"
        /** Persian week order: Saturday first. */
        val WEEK = listOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY, DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
    }
}

/** 3.5.3: default step time limit in the task editor (seconds, not translated). */
private const val DEFAULT_TIMEOUT = "60"
