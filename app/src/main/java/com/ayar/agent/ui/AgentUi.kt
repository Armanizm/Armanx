package com.ayar.agent.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.agent.AgentConfig
import com.ayar.agent.agent.AgentLoop
import com.ayar.agent.agent.AgentRunner
import com.ayar.agent.agent.AgentStep
import com.ayar.agent.agent.ApprovalLevel
import com.ayar.agent.agent.Decision
import com.ayar.agent.agent.JsonRepair
import com.ayar.agent.agent.StepStatus
import com.ayar.agent.agent.ToolCall
import com.ayar.agent.chat.fromAgentSteps
import java.io.File

/**
 * 3.0 «حالت عامل»: the run's step cards (collapsible: thought summary, tool, arguments, result, duration), the approval
 * card («اجازه» / «رد» / «ویرایش»), the run status with a stop button, the agent settings and the run logs.
 */
class AgentPanel(private val a: Activity) {
    private val expanded = HashSet<Int>()
    val box: LinearLayout = vertical(a).apply {
        background = a.rounded(a.color(R.color.bubble_agent), 22, a.color(R.color.bubble_agent_border)) /* 3.1 frosted */
        setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(8))
    }
    private var statusLine: TextView? = null

    fun render(run: AgentRunner.Run) {
        box.removeAllViews()
        val head = horizontal(a).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        statusLine = a.textView(status(run), 13.5f, R.color.text, bold = true)
        head.addView(statusLine, LinearLayout.LayoutParams(0, -2, 1f))
        if (run.state == AgentRunner.State.RUNNING) head.addView(a.smallButton("■ " + a.getString(R.string.agent_stop)) { AgentRunner.stop() })
        else {
            head.addView(a.smallButton("📜 " + a.getString(R.string.agent_log)) { showReport(a, AgentRunner.logJson(run)) })
            // 3.2: long work goes to «اهداف» (background, in sessions)
            head.addView(a.smallButton("🎯 " + a.getString(R.string.goals_title)) { a.startActivity(Intent(a, GoalsActivity::class.java)) })
            // 3.3 «توانایی‌های گوشی»
            head.addView(a.smallButton("📱 " + a.getString(R.string.ph_open_from_agent)) { a.startActivity(Intent(a, PhoneAbilitiesActivity::class.java)) })
        }
        box.addView(head, matchWrap())
        // 3.5.2: untrusted text was read → this run asks before every action (small note, not a banner)
        run.guard?.let { g -> box.addView(guardNote(g), matchWrap().apply { topMargin = a.dp(4) }) }
        // 3.4 «مهارت‌ها»: a finished chat run can become a skill (prefilled editor; the user decides what to keep)
        if (run.state == AgentRunner.State.DONE && run.goalId == null && run.steps.any { it.tool != null }) {
            box.addView(GoalUi.pill(a, R.drawable.ic_l_book_open_check, a.getString(R.string.sk_save_from_run)) {
                val taken = com.ayar.agent.skills.Skills.store(a).all().map { it.name }.toSet()
                SkillEditActivity.draft = com.ayar.agent.skills.SkillDraft.fromRun(run.task, synchronized(run.steps) { run.steps.toList() }, run.answer, taken)
                a.startActivity(Intent(a, SkillEditActivity::class.java))
            }, wrapWrap().apply { topMargin = a.dp(6) })
        }
        val steps = synchronized(run.steps) { run.steps.toList() }
        // 3.5: the steps as one folding timeline (thoughts are the narration dots); a tapped step shows its details
        lastRun = run
        val pieces = com.ayar.agent.chat.StepTimeline.fromAgentSteps(steps)
        if (pieces.isNotEmpty()) box.addView(TimelineUi.build(a, "run", com.ayar.agent.chat.StepTimeline.build(pieces), { it in tlOpen }, { k ->
            if (!tlOpen.add(k)) tlOpen.remove(k)
            lastRun?.let { render(it) }
        }) { st -> steps.firstOrNull { "s" + it.index == st.key }?.let { stepDetail(it) } }, matchWrap().apply { topMargin = a.dp(6) })
        run.pending?.let { p -> box.addView(approvalCard(p), matchWrap().apply { topMargin = a.dp(8) }) }
        // 3.0.1: phone storage needed but "All files access" missing → say so and offer the system switch
        if (run.storageDenied && !App.server.runtime.sharedFolderAllowed()) box.addView(storageCard(), matchWrap().apply { topMargin = a.dp(8) })
    }

    private fun guardNote(g: com.ayar.agent.agent.InjectionGuard.Source): View = a.textView(
        a.getString(R.string.guard_note, a.getString(guardLabel(g))), 12.5f, R.color.tag_amber).apply {
        tag = "guard-note"
        textDirection = View.TEXT_DIRECTION_LOCALE
        setCompoundDrawablesRelativeWithIntrinsicBounds(a.getDrawable(R.drawable.ic_l_shield_check)?.mutate()?.apply {
            setTint(a.color(R.color.tag_amber)); setBounds(0, 0, a.dp(14), a.dp(14)) }, null, null, null)
        compoundDrawablePadding = a.dp(6)
    }

    private fun guardLabel(g: com.ayar.agent.agent.InjectionGuard.Source) = when (g) {
        com.ayar.agent.agent.InjectionGuard.Source.NOTIFICATIONS -> R.string.guard_src_notifs
        com.ayar.agent.agent.InjectionGuard.Source.WEB -> R.string.guard_src_web
        com.ayar.agent.agent.InjectionGuard.Source.SCREEN -> R.string.guard_src_screen
        com.ayar.agent.agent.InjectionGuard.Source.CLIPBOARD -> R.string.guard_src_clip
        com.ayar.agent.agent.InjectionGuard.Source.FILE -> R.string.guard_src_file
        com.ayar.agent.agent.InjectionGuard.Source.IMAGE_TEXT -> R.string.guard_src_image
        com.ayar.agent.agent.InjectionGuard.Source.ATTACHMENT -> R.string.guard_src_attach
        com.ayar.agent.agent.InjectionGuard.Source.PHONE_BRIDGE -> R.string.guard_src_bridge
    }

    private fun storageCard(): View {
        val card = vertical(a).apply {
            background = a.rounded(a.color(R.color.bubble_agent), 18, a.color(R.color.error_text))
            setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10))
        }
        card.addView(a.textView("📂 " + a.getString(R.string.agent_storage_missing), 13.5f, R.color.text), matchWrap())
        card.addView(a.smallButton(a.getString(R.string.agent_storage_grant)) {
            (a as? BaseActivity)?.requestAllFiles()
        }, wrapWrap())
        return card
    }

    /** Only the status line (every second while running). */
    fun tick(run: AgentRunner.Run) { statusLine?.text = status(run) }

    // 3.5.2: a number stays on the same line as its unit ("0 s" never breaks as "0" / "s" next to the action links)
    private fun status(run: AgentRunner.Run): String = statusRaw(run).replace(Regex("(\\d) "), "$1\u00A0")

    private fun statusRaw(run: AgentRunner.Run): String {
        val secs = (((if (run.ended > 0) run.ended else System.currentTimeMillis()) - run.started) / 1000).toInt()
        val max = AgentConfig.steps(App.hub.settings.agentMaxSteps)
        return when (run.state) {
            AgentRunner.State.RUNNING -> when {
                run.phase == "start" -> a.getString(R.string.agent_phase_start)
                run.phase == "memory" -> a.getString(R.string.agent_phase_memory)
                run.pending != null -> a.getString(R.string.agent_waiting)
                else -> a.getString(R.string.agent_running, run.steps.size.coerceAtLeast(1), max, secs)
            }
            AgentRunner.State.DONE -> a.resources.getQuantityString(R.plurals.agent_finished, run.steps.size, run.steps.size, secs)
            AgentRunner.State.STOPPED -> a.getString(R.string.agent_stopped)
            AgentRunner.State.FAILED -> a.resources.getQuantityString(R.plurals.agent_ended, run.steps.size, run.steps.size, secs)
        }
    }

    private fun icon(s: AgentStep) = when (s.status) {
        StepStatus.THINKING -> "💭"; StepStatus.WAITING -> "✋"; StepStatus.RUNNING -> "⏳"; StepStatus.DONE -> "✅"
        StepStatus.FAILED -> "⚠️"; StepStatus.DENIED -> "⛔"; StepStatus.SKIPPED -> "↩️"
    }

    private val tlOpen = HashSet<String>()
    private var lastRun: AgentRunner.Run? = null

    /** 3.5: an opened timeline step: thought, risk, arguments and result (the old card's open state). */
    private fun stepDetail(s: AgentStep): View {
        val card = vertical(a).apply {
            background = a.rounded(a.color(R.color.code_bg), 12)
            setPadding(a.dp(10), a.dp(6), a.dp(10), a.dp(8))
        }
        if (s.thought.isNotBlank()) card.addView(a.textView(s.thought, 13f, R.color.muted), matchWrap())
        if (s.risk.isNotBlank()) card.addView(a.textView("⚠️ " + a.getString(R.string.agent_risk, s.risk), 12.5f, R.color.error_text), matchWrap())
        if (s.args.isNotBlank()) card.addView(a.ltrText(s.args.take(4000), 12f).apply { setTextIsSelectable(true) }, matchWrap().apply { topMargin = a.dp(4) })
        if (s.result.isNotBlank()) {
            card.addView(a.hint(a.getString(R.string.agent_result)), matchWrap().apply { topMargin = a.dp(4) })
            card.addView(a.ltrText(s.result.take(6000), 12f).apply { setTextIsSelectable(true) }, matchWrap())
        }
        return card
    }

    @Suppress("unused") // 3.4 card, kept for reference; 3.5 draws the timeline instead
    private fun stepCard(s: AgentStep): View {
        val card = vertical(a).apply {
            background = a.rounded(a.color(R.color.code_bg), 12)
            setPadding(a.dp(10), a.dp(6), a.dp(10), a.dp(6))
        }
        val dur = if (s.durationMs > 0) " · " + String.format(java.util.Locale.US, "%.1f", s.durationMs / 1000.0) + a.getString(R.string.agent_sec) else ""
        val title = "${icon(s)} ${s.index} · " + (s.tool ?: a.getString(R.string.agent_thinking)) + dur
        val open = s.index in expanded
        card.addView(a.textView((if (open) "▾ " else "▸ ") + title, 13.5f, R.color.text, bold = true), matchWrap())
        if (!open && s.thought.isNotBlank()) card.addView(a.textView(s.thought.take(120), 12.5f, R.color.muted).apply { maxLines = 2 }, matchWrap())
        if (open) {
            if (s.thought.isNotBlank()) card.addView(a.textView(s.thought, 13f, R.color.muted), matchWrap())
            if (s.risk.isNotBlank()) card.addView(a.textView("⚠️ " + a.getString(R.string.agent_risk, s.risk), 12.5f, R.color.error_text), matchWrap())
            if (s.args.isNotBlank()) card.addView(a.ltrText(s.args.take(4000), 12f).apply { setTextIsSelectable(true) }, matchWrap().apply { topMargin = a.dp(4) })
            if (s.result.isNotBlank()) {
                card.addView(a.hint(a.getString(R.string.agent_result)), matchWrap().apply { topMargin = a.dp(4) })
                card.addView(a.ltrText(s.result.take(6000), 12f).apply { setTextIsSelectable(true) }, matchWrap())
            }
        }
        card.isClickable = true
        card.setOnClickListener { if (!expanded.add(s.index)) expanded.remove(s.index); AgentRunner.current?.let { render(it) } }
        return card
    }

    private fun approvalCard(p: AgentRunner.Pending): View {
        val card = vertical(a).apply {
            background = a.rounded(a.color(R.color.bubble_agent), 18, a.color(R.color.error_text))
            setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10))
        }
        card.addView(a.textView("✋ " + a.getString(R.string.agent_ask_title), 14.5f, R.color.text, bold = true), matchWrap())
        // 3.3: phone tools say in Persian what will happen on the phone, with «حساس» / «همیشه اجازه می‌خواهد»
        com.ayar.agent.phone.PhoneTools.get(p.call.name)?.let { t -> card.addView(phoneHead(t, p.call), matchWrap().apply { topMargin = a.dp(6) }) }
        // 3.4: saving / changing a skill shows what will be saved (or the diff) in Persian, with «همیشه اجازه می‌خواهد»
        if (p.call.name == com.ayar.agent.skills.SkillTools.SAVE || p.call.name == com.ayar.agent.skills.SkillTools.UPDATE) {
            card.addView(skillHead(a, p.call), matchWrap().apply { topMargin = a.dp(6) })
            val row = horizontal(a)
            row.addView(a.smallButton("✔ " + a.getString(R.string.agent_allow)) { AgentRunner.decide(Decision(true)) })
            row.addView(a.smallButton("✖ " + a.getString(R.string.agent_deny)) { AgentRunner.decide(Decision(false)) })
            row.addView(a.smallButton("✎ " + a.getString(R.string.agent_edit)) { edit(p.call) })
            card.addView(row, matchWrap())
            return card
        }
        // 3.4 «حالت پروژه»: a code edit shows its diff (+/−, «قابل بازگرداندن»); ✎ still edits the arguments
        if (ProjectUi.isEdit(p.call)) {
            card.addView(ProjectUi.diffHead(a, p.call, p.preview), matchWrap().apply { topMargin = a.dp(6) })
            val row = horizontal(a)
            row.addView(a.smallButton("✔ " + a.getString(R.string.agent_allow)) { AgentRunner.decide(Decision(true)) })
            row.addView(a.smallButton("✖ " + a.getString(R.string.agent_deny)) { AgentRunner.decide(Decision(false)) })
            row.addView(a.smallButton("✎ " + a.getString(R.string.agent_edit)) { edit(p.call) })
            card.addView(row, matchWrap())
            return card
        }
        if (p.risk.reason.isNotBlank() && !com.ayar.agent.phone.PhoneTools.isPhone(p.call.name)) // 3.3: phone tools already say it in Persian
            card.addView(a.textView(a.getString(R.string.agent_risk, p.risk.reason), 13f, R.color.error_text), matchWrap())
        card.addView(a.ltrText(p.call.name + "\n" + AgentLoop.argsText(p.call).take(3000), 12.5f).apply { setTextIsSelectable(true) }, matchWrap().apply { topMargin = a.dp(6) })
        val row = horizontal(a)
        row.addView(a.smallButton("✔ " + a.getString(R.string.agent_allow)) { AgentRunner.decide(Decision(true)) })
        row.addView(a.smallButton("✖ " + a.getString(R.string.agent_deny)) { AgentRunner.decide(Decision(false)) })
        row.addView(a.smallButton("✎ " + a.getString(R.string.agent_edit)) { edit(p.call) })
        card.addView(row, matchWrap())
        return card
    }

    private fun phoneHead(t: com.ayar.agent.phone.PhoneTool, call: ToolCall): View {
        val box = vertical(a)
        val row = horizontal(a).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        row.addView(a.glyphBadge(com.ayar.agent.phone.PhoneUiText.icon(t.ability), a.brandColors(), 30).apply {
            imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE) }, LinearLayout.LayoutParams(a.dp(30), a.dp(30)).apply { marginEnd = a.dp(8) })
        row.addView(a.textView(com.ayar.agent.phone.PhoneUiText.describe(a, call), 14f, R.color.text).medium(), LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(row, matchWrap())
        // two short rows so the pills never squeeze on a narrow phone
        val row1 = horizontal(a).apply { setPadding(0, a.dp(8), 0, 0); isBaselineAligned = false }
        val row2 = horizontal(a).apply { setPadding(0, a.dp(6), 0, a.dp(2)); isBaselineAligned = false }
        fun chip(into: LinearLayout, text: String, bg: Int, fg: Int) = into.addView(a.textView(text, 12f, fg).apply {
            background = a.rounded(a.color(bg), 999); setPadding(a.dp(9), a.dp(3), a.dp(9), a.dp(3)); maxLines = 1; isSingleLine = true
        }, wrapWrap().apply { marginEnd = a.dp(6) })
        chip(row1, a.getString(R.string.ph_approval_phone) + " · " + a.getString(com.ayar.agent.phone.PhoneUiText.title(t.ability)), R.color.goal_running_bg, R.color.goal_running_text)
        if (t.sensitive) chip(row2, a.getString(R.string.ph_sensitive), R.color.goal_approval_bg, R.color.goal_approval_text)
        if (t.alwaysAsk) chip(row2, "✋ " + a.getString(R.string.ph_always_asks), R.color.goal_failed_bg, R.color.goal_failed_text)
        box.addView(row1, matchWrap())
        if (row2.childCount > 0) box.addView(row2, matchWrap())
        return box
    }

    private fun edit(call: ToolCall) {
        val input = EditText(a).apply {
            setText(call.args.toString(2)); typeface = android.graphics.Typeface.MONOSPACE
            textDirection = View.TEXT_DIRECTION_LTR; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4
        }
        AlertDialog.Builder(a).setTitle(a.getString(R.string.agent_edit_title, call.name)).setView(input)
            .setPositiveButton(R.string.agent_allow) { _, _ ->
                val o = JsonRepair.parseObject(input.text.toString())
                if (o == null) Toast.makeText(a, R.string.agent_edit_bad, Toast.LENGTH_LONG).show()
                else AgentRunner.decide(Decision(true, call.copy(args = o)))
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    companion object {
        /** 3.4: the approval card's body for skill_save / skill_update: badge, chips and the preview (or line diff). */
        fun skillHead(a: Activity, call: ToolCall): View {
            val box = vertical(a)
            val save = call.name == com.ayar.agent.skills.SkillTools.SAVE
            val row = horizontal(a).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
            row.addView(a.glyphBadge(R.drawable.ic_l_book_open_check, a.brandColors(), 30).apply {
                imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE) }, LinearLayout.LayoutParams(a.dp(30), a.dp(30)).apply { marginEnd = a.dp(8) })
            row.addView(a.textView(a.getString(if (save) R.string.sk_approval_save else R.string.sk_approval_update) + " · " + call.str("title").ifBlank { call.str("name") }, 14f, R.color.text).medium(),
                LinearLayout.LayoutParams(0, -2, 1f))
            box.addView(row, matchWrap())
            box.addView(a.textView("✋ " + a.getString(R.string.sk_approval_chip), 12f, R.color.goal_failed_text).apply {
                background = a.rounded(a.color(R.color.goal_failed_bg), 999); setPadding(a.dp(9), a.dp(3), a.dp(9), a.dp(3)); maxLines = 1; isSingleLine = true
            }, wrapWrap().apply { topMargin = a.dp(8) })
            val existing = runCatching { com.ayar.agent.skills.Skills.store(a).get(call.str("name").trim()) }.getOrNull()
            box.addView(a.ltrText(com.ayar.agent.skills.SkillTools.preview(call, existing), 12.5f).apply {
                setTextIsSelectable(true); textDirection = View.TEXT_DIRECTION_FIRST_STRONG
                background = a.rounded(a.color(R.color.code_bg), 14); setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(8))
            }, matchWrap().apply { topMargin = a.dp(8) })
            box.addView(a.hint(a.getString(R.string.sk_safety)), matchWrap().apply { topMargin = a.dp(6) })
            return box
        }

        /** «تنظیمات عامل»: approval level, max steps, step timeout, internet. */
        fun settingsDialog(a: Activity, onDone: () -> Unit = {}) {
            val s = App.hub.settings
            val root = vertical(a, 16)
            root.addView(a.sectionTitle(a.getString(R.string.agent_approvals)), matchWrap())
            val group = RadioGroup(a)
            val levels = listOf(ApprovalLevel.ALWAYS to R.string.agent_level_always, ApprovalLevel.SENSITIVE to R.string.agent_level_sensitive, ApprovalLevel.AUTO to R.string.agent_level_auto)
            levels.forEachIndexed { i, (lv, label) ->
                group.addView(RadioButton(a).apply { id = 100 + i; text = a.getString(label); isChecked = ApprovalLevel.from(s.agentApproval) == lv })
            }
            root.addView(group, matchWrap())
            root.addView(a.hint(a.getString(R.string.agent_level_hint)), matchWrap())
            fun num(label: Int, v: Int): EditText {
                root.addView(a.textView(a.getString(label), 14f), matchWrap().apply { topMargin = a.dp(10) })
                return EditText(a).apply { setText(v.toString()); inputType = InputType.TYPE_CLASS_NUMBER }.also { root.addView(it, matchWrap()) }
            }
            val steps = num(R.string.agent_max_steps_label, s.agentMaxSteps)
            val timeout = num(R.string.agent_step_timeout_label, s.agentStepTimeout)
            var net = s.agentNetwork
            root.addView(a.switchRow(a.getString(R.string.agent_net), a.getString(R.string.agent_net_hint), net) { net = it }, matchWrap())
            root.addView(a.listRow(a.getString(R.string.ph_title), a.getString(R.string.ph_sub), "›") { // 3.3
                a.startActivity(Intent(a, PhoneAbilitiesActivity::class.java)) }, matchWrap())
            root.addView(a.listRow(a.getString(R.string.sk_title), a.getString(R.string.sk_sub), "›") { // 3.4
                a.startActivity(Intent(a, SkillsActivity::class.java)) }, matchWrap())
            AlertDialog.Builder(a).setTitle(R.string.agent_settings).setView(ScrollView(a).apply { addView(root) })
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    s.agentApproval = levels.getOrNull(group.checkedRadioButtonId - 100)?.first?.key ?: s.agentApproval
                    s.agentMaxSteps = AgentConfig.steps(steps.text.toString().toIntOrNull() ?: 15)
                    s.agentStepTimeout = (timeout.text.toString().toIntOrNull() ?: 240).coerceIn(60, 1200)
                    s.agentNetwork = net
                    onDone()
                }
                .setNegativeButton(android.R.string.cancel, null).show()
        }

        /** «گزارش‌های عامل»: the saved runs of a chat. */
        fun runsDialog(a: Activity, chatId: String) {
            val runs = AgentRunner.savedRuns(a, chatId)
            if (runs.isEmpty()) { Toast.makeText(a, R.string.agent_no_runs, Toast.LENGTH_SHORT).show(); return }
            val labels = runs.map { o ->
                val t = android.text.format.DateUtils.formatDateTime(a, o.optLong("started"), android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_SHOW_DATE)
                "$t · " + o.optString("task").take(50)
            }.toTypedArray()
            AlertDialog.Builder(a).setTitle(R.string.agent_runs).setItems(labels) { _, i -> showReport(a, runs[i]) }.show()
        }

        fun showReport(a: Activity, o: org.json.JSONObject) {
            val text = AgentRunner.report(o)
            val tv = a.ltrText(text, 12f).apply { setTextIsSelectable(true); setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10)) }
            AlertDialog.Builder(a).setTitle(R.string.agent_log).setView(ScrollView(a).apply { addView(tv) })
                .setPositiveButton(R.string.agent_export) { _, _ -> export(a, o.optString("id"), text) }
                .setNeutralButton(R.string.copy) { _, _ -> a.copyToClipboard(text) }
                .setNegativeButton(android.R.string.cancel, null).show()
        }

        private fun export(a: Activity, id: String, text: String) {
            runCatching {
                val dir = File(a.cacheDir, "agent").apply { mkdirs() }
                val f = File(dir, "armanx-agent-$id.txt").apply { writeText(text) }
                val uri = FileProvider.getUriForFile(a, a.packageName + ".files", f)
                a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), a.getString(R.string.agent_export)))
            }.onFailure { Toast.makeText(a, it.message ?: "error", Toast.LENGTH_LONG).show() }
        }
    }
}
