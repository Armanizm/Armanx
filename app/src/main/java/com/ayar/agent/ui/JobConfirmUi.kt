package com.ayar.agent.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import com.ayar.agent.R
import com.ayar.agent.auto.JobDraft
import com.ayar.agent.auto.JobInbox
import com.ayar.agent.auto.JobPerms
import com.ayar.agent.auto.JobRequest
import com.ayar.agent.auto.SchedulePhrase
import com.ayar.agent.auto.AutoStore
import java.lang.ref.WeakReference

/**
 * 4.6: the confirmation card of a scheduled job (title, schedule in plain words, what it runs, online/offline, what it
 * may do without asking). Used inline in the Jobs screen and as a dialog over the online chat when the model asked
 * for a job through the MCP tool. The job is saved only from the Confirm button.
 */
object JobConfirmUi {
    fun fa(a: Activity) = a.resources.configuration.locales[0].language == "fa"

    fun permsText(a: Activity, allow: Set<String>): String {
        val names = JobPerms.KINDS.filter { it in allow || JobPerms.ALL in allow }.map { a.getString(permLabel(it)) }
        return if (names.isEmpty()) a.getString(R.string.job_perm_none) else names.joinToString(a.getString(R.string.list_sep))
    }

    fun permLabel(k: String): Int = when (k) {
        JobPerms.READ -> R.string.job_perm_read
        JobPerms.EDIT -> R.string.job_perm_edit
        JobPerms.BASH -> R.string.job_perm_bash
        JobPerms.WEB -> R.string.job_perm_web
        else -> R.string.job_perm_tools
    }

    /** The card body for a new job ([d]); [buttons] = Confirm / Cancel inside the card (null in a dialog). */
    fun draftCard(a: Activity, d: JobDraft, buttons: Pair<() -> Unit, () -> Unit>?): LinearLayout = a.card().apply {
        addView(a.textView("⏰ " + a.getString(R.string.job_confirm_title), 13f, R.color.muted, bold = true), matchWrap())
        addView(a.textView(d.title, 17f, bold = true), matchWrap().apply { topMargin = a.dp(4) })
        addView(a.textView("🗓 " + SchedulePhrase.describe(d.schedule, fa(a)), 14.5f), matchWrap().apply { topMargin = a.dp(6) })
        addView(a.hint(a.getString(R.string.job_runs)), matchWrap().apply { topMargin = a.dp(8) })
        addView(a.textView(d.prompt.take(600), 13.5f).apply { textDirection = View.TEXT_DIRECTION_FIRST_STRONG }, matchWrap())
        addView(a.textView(a.getString(if (d.offline) R.string.job_mode_offline else R.string.job_mode_online), 13.5f), matchWrap().apply { topMargin = a.dp(8) })
        addView(a.hint(a.getString(R.string.job_allowed, permsText(a, d.allow))), matchWrap().apply { topMargin = a.dp(4) })
        addView(a.hint(a.getString(R.string.job_safety, d.maxMinutes)), matchWrap().apply { topMargin = a.dp(4) })
        if (buttons != null) addView(horizontal(a).apply {
            addView(a.mainAction("✓ " + a.getString(R.string.job_confirm)) { buttons.first() })
            addView(a.smallButton(a.getString(R.string.cancel)) { buttons.second() })
        }, matchWrap().apply { topMargin = a.dp(10) })
    }

    fun deleteCard(a: Activity, jobId: String, buttons: Pair<() -> Unit, () -> Unit>?): LinearLayout = a.card().apply {
        val name = AutoStore(a).task(jobId)?.name ?: jobId
        addView(a.textView("🗑 " + a.getString(R.string.job_delete_q_title), 13f, R.color.muted, bold = true), matchWrap())
        addView(a.textView(name, 17f, bold = true), matchWrap().apply { topMargin = a.dp(4) })
        if (buttons != null) addView(horizontal(a).apply {
            addView(a.mainAction(a.getString(R.string.delete)) { buttons.first() })
            addView(a.smallButton(a.getString(R.string.cancel)) { buttons.second() })
        }, matchWrap().apply { topMargin = a.dp(10) })
    }

    fun requestCard(a: Activity, p: JobInbox.Pending, done: () -> Unit): View? = when (val r = p.request) {
        is JobRequest.Create -> draftCard(a, r.draft, { JobInbox.confirm(a, p); toastSaved(a); done() } to { JobInbox.decline(p); done() })
        is JobRequest.Delete -> deleteCard(a, r.jobId, { JobInbox.confirm(a, p); done() } to { JobInbox.decline(p); done() })
        is JobRequest.Invalid -> null
    }

    fun toastSaved(a: Activity) = android.widget.Toast.makeText(a, R.string.job_saved, android.widget.Toast.LENGTH_SHORT).show()

    // ---- over the online chat: check the inbox every few seconds while the chat is visible ----
    private val ui = Handler(Looper.getMainLooper())
    private var watched: WeakReference<Activity>? = null
    private var showing: AlertDialog? = null
    private val tick = object : Runnable {
        override fun run() {
            val a = watched?.get() ?: return
            if (showing?.isShowing != true) showNext(a)
            ui.postDelayed(this, 3000)
        }
    }

    fun watch(a: Activity) { watched = WeakReference(a); ui.removeCallbacks(tick); ui.postDelayed(tick, 1000) }
    fun unwatch(a: Activity) { if (watched?.get() === a) { watched = null; ui.removeCallbacks(tick) } }

    private fun showNext(a: Activity) {
        if (a.isFinishing) return
        val p = runCatching { JobInbox.pending().firstOrNull() }.getOrNull() ?: return
        val view = when (val r = p.request) {
            is JobRequest.Create -> draftCard(a, r.draft, null)
            is JobRequest.Delete -> deleteCard(a, r.jobId, null)
            is JobRequest.Invalid -> return
        }
        showing = AlertDialog.Builder(a).setView(android.widget.ScrollView(a).apply { addView(view) })
            .setPositiveButton(if (p.request is JobRequest.Delete) R.string.delete else R.string.job_confirm) { _, _ ->
                JobInbox.confirm(a, p); if (p.request is JobRequest.Create) toastSaved(a)
            }
            .setNegativeButton(R.string.cancel) { _, _ -> JobInbox.decline(p) }
            .setCancelable(false).show()
    }
}
