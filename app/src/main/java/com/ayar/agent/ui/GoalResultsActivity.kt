package com.ayar.agent.ui

import android.app.AlertDialog
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import com.ayar.agent.R
import com.ayar.agent.agent.AgentRunner
import com.ayar.agent.goals.GoalEngine
import com.ayar.agent.goals.GoalResult
import com.ayar.agent.goals.GoalState

/** 3.2 «نتایج»: one goal's current progress (checkpoint), what waits for approval, and each finished run: summary, files, logs. */
class GoalResultsActivity : BaseActivity() {
    private lateinit var box: LinearLayout
    private lateinit var goalId: String
    private val onChange: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        goalId = intent.getStringExtra(GoalEngine.EXTRA_GOAL) ?: run { finish(); return }
        title = getString(R.string.goal_res_title)
        box = vertical(this, 16)
        setContentView(ScrollView(this).apply { addView(box) })
    }

    override fun onStart() { super.onStart(); GoalEngine.addListener(onChange); render() }
    override fun onStop() { super.onStop(); GoalEngine.removeListener(onChange) }

    private fun render() {
        if (isFinishing) return
        box.removeAllViews()
        val st = GoalEngine.store(this)
        val g = st.get(goalId) ?: run { finish(); return }
        // head
        val head = card()
        val row = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(textView(g.title, 17f).medium(), LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(GoalUi.statusChip(this, g.state), wrapWrap())
        head.addView(row, matchWrap())
        head.addView(hint(g.description).apply { maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END }, matchWrap().apply { topMargin = dp(6) })
        head.addView(hint(GoalUi.scheduleText(this, g.schedule) + "  ·  " + GoalUi.modelText(this, g)), matchWrap().apply { topMargin = dp(4) })
        GoalUi.statusLine(this, g, st.all())?.let { head.addView(textView(it, 13.5f), matchWrap().apply { topMargin = dp(6) }) }
        box.addView(head, matchWrap())
        if (g.state == GoalState.WAITING_APPROVAL && g.pending != null) box.addView(GoalUi.approvalCard(this, g) { render() }, matchWrap().apply { topMargin = dp(12) })
        // current checkpoint
        st.checkpoint(goalId)?.takeIf { it.progress.isNotBlank() || it.next.isNotEmpty() || it.files.isNotEmpty() }?.let { ck ->
            box.addView(sectionTitle(getString(R.string.goal_res_current)), matchWrap())
            val c = card()
            if (ck.progress.isNotBlank()) c.addView(textView(ck.progress, 14.5f).apply { setTextIsSelectable(true) }, matchWrap())
            if (ck.next.isNotEmpty()) {
                c.addView(textView(getString(R.string.goal_res_next), 13.5f, R.color.muted, bold = true), matchWrap().apply { topMargin = dp(10) })
                ck.next.take(8).forEach { c.addView(textView("•  $it", 14f), matchWrap().apply { topMargin = dp(2) }) }
            }
            if (ck.files.isNotEmpty()) files(c, ck.files)
            if (ck.runs.isNotEmpty()) c.addView(GoalUi.pill(this, R.drawable.ic_l_file_text, getString(R.string.goal_res_logs)) { logs(ck.runs) }, wrapWrap().apply { topMargin = dp(10) })
            box.addView(c, matchWrap())
        }
        // finished runs
        box.addView(sectionTitle(getString(R.string.goal_res_title)), matchWrap())
        val results = st.results(goalId)
        if (results.isEmpty()) { box.addView(emptyState(R.drawable.ill_schedule_empty, getString(R.string.goal_res_none), heightDp = 110), matchWrap()); return }
        for (r in results) box.addView(resultCard(r), matchWrap().apply { topMargin = dp(10) })
    }

    private fun resultCard(r: GoalResult): View {
        val c = card()
        val row = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(textView(GoalUi.time(this, r.ended), 14.5f).medium(), LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(GoalUi.statusChip(this, r.state), wrapWrap())
        c.addView(row, matchWrap())
        val dur = ((r.ended - r.started).coerceAtLeast(0) / 60_000).toInt()
        c.addView(hint(resources.getQuantityString(R.plurals.goal_res_sessions, r.sessions, r.sessions) + " · " + getString(R.string.goal_res_minutes, dur)), matchWrap().apply { topMargin = dp(2) })
        if (r.summary.isNotBlank()) c.addView(textView(r.summary, 14.5f).apply { setTextIsSelectable(true) }, matchWrap().apply { topMargin = dp(8) })
        if (r.files.isNotEmpty()) files(c, r.files)
        if (r.runs.isNotEmpty()) c.addView(GoalUi.pill(this, R.drawable.ic_l_file_text, getString(R.string.goal_res_logs)) { logs(r.runs) }, wrapWrap().apply { topMargin = dp(10) })
        return c
    }

    private fun files(c: LinearLayout, files: List<String>) {
        c.addView(textView(getString(R.string.goal_res_files), 13.5f, R.color.muted, bold = true), matchWrap().apply { topMargin = dp(10) })
        for (p in files.take(30)) {
            val row = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(2), 0, dp(2)) }
            row.addView(android.widget.ImageView(this).apply { setImageResource(R.drawable.ic_l_file_text); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
                LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(8) })
            row.addView(ltrText(p, 12f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.START }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(iconButton(R.drawable.ic_l_external_link, getString(R.string.goal_res_open)) { withFile(p) { FileActions.openWith(this, it) } }, LinearLayout.LayoutParams(dp(40), dp(40)))
            row.addView(iconButton(R.drawable.ic_l_share_2, getString(R.string.goal_res_share)) { withFile(p) { FileActions.share(this, it) } }, LinearLayout.LayoutParams(dp(40), dp(40)))
            c.addView(row, matchWrap())
        }
    }

    private fun withFile(path: String, f: (java.io.File) -> Unit) {
        val file = runCatching { GoalUi.hostFile(path) }.getOrNull()
        if (file == null || !file.exists()) { Toast.makeText(this, R.string.goal_res_missing, Toast.LENGTH_SHORT).show(); return }
        f(file)
    }

    private fun logs(ids: List<String>) {
        val runs = AgentRunner.savedRuns(this, "goal-$goalId").filter { it.optString("id") in ids }
        if (runs.isEmpty()) { Toast.makeText(this, R.string.goal_res_no_logs, Toast.LENGTH_SHORT).show(); return }
        if (runs.size == 1) { AgentPanel.showReport(this, runs[0]); return }
        val labels = runs.map { GoalUi.time(this, it.optLong("started")) + " · " + it.optString("state") }.toTypedArray()
        AlertDialog.Builder(this).setTitle(R.string.goal_res_logs).setItems(labels) { _, i -> AgentPanel.showReport(this, runs[i]) }.show()
    }
}
