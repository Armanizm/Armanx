package com.ayar.agent.ui

import android.app.AlertDialog
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.files.ReviewStore
import com.ayar.agent.project.GithubSync
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 5.23 «همگام‌سازی با گیت‌هاب»: back this project up to the user's own GitHub repository (the idea of
 * Anvex, MIT; own light implementation: connect + status + push with confirmation). The token is typed
 * here in the app, stored encrypted on the phone, and reaches git only through its environment — never
 * the chat, the code, a remote URL or a log. Every push waits for the user's clear confirmation, and a
 * diverged history is reported instead of overwritten.
 */
class GithubSyncActivity : BaseActivity() {
    private lateinit var dir: String
    private lateinit var repoField: EditText
    private lateinit var tokenField: EditText
    private lateinit var status: TextView
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dir = intent.getStringExtra(PreviewActivity.EXTRA_DIR) ?: run { finish(); return }
        title = getString(R.string.gh_title)
        val s = hub.settings
        val root = vertical(this, 16)
        root.addView(ltrText(dir, 12.5f, R.color.muted), matchWrap())
        root.addView(hint(getString(R.string.gh_hint)), matchWrap())
        repoField = EditText(this).apply {
            setSingleLine(); hint = getString(R.string.gh_repo_hint); tag = "gh-repo"
            textDirection = View.TEXT_DIRECTION_LTR
            setText(s.githubRepoFor(dir))
        }
        root.addView(repoField, matchWrap())
        tokenField = EditText(this).apply {
            setSingleLine(); hint = getString(R.string.gh_token_hint); tag = "gh-token"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            textDirection = View.TEXT_DIRECTION_LTR
            if (s.githubToken.isNotBlank()) setText(s.githubToken)
        }
        root.addView(tokenField, matchWrap())
        root.addView(hint(getString(R.string.gh_token_hint2)), matchWrap())
        val row = horizontal(this)
        row.addView(smallButton(getString(R.string.gh_connect)) { connect() })
        row.addView(smallButton(getString(R.string.gh_status)) { showStatus() })
        root.addView(row, matchWrap())
        root.addView(primaryButton(getString(R.string.gh_push)) { confirmPush() }, matchWrap())
        root.addView(smallButton(getString(R.string.gh_pull)) { confirmPull() }, matchWrap())
        status = textView("", 13.5f).apply { setPadding(0, dp(12), 0, 0) }
        root.addView(status, matchWrap())
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun repo(): String? = GithubSync.parseRepo(repoField.text.toString())

    private fun saveInputs(): Boolean {
        val repo = repo() ?: run {
            Toast.makeText(this, R.string.gh_bad_repo, Toast.LENGTH_LONG).show(); return false
        }
        hub.settings.setGithubRepoFor(dir, repo)
        hub.settings.githubToken = tokenField.text.toString()
        return true
    }

    private suspend fun run(command: String): Pair<Boolean, String> {
        val token = hub.settings.githubToken
        val lines = ArrayList<String>()
        val r = App.server.runtime.run(command, ReviewStore.prefs(),
            extraEnv = if (token.isBlank()) emptyMap() else mapOf(GithubSync.TOKEN_ENV to token)) { lines += it }
        return r.ok to GithubSync.scrub(lines.joinToString("\n").trim(), token)
    }

    private fun connect() {
        if (busy || !saveInputs()) return
        val repo = repo()!!
        busy = true; status.text = getString(R.string.loading)
        hub.scope.launch {
            try {
                val (ok, out) = run(GithubSync.connectCommand(dir, repo))
                status.text = if (ok) getString(R.string.gh_connected, repo)
                    else getString(R.string.gh_failed, out.takeLast(400))
            } finally { busy = false }
        }
    }

    /** Branch, changed files and ahead/behind, in plain words; fetching is read-only. */
    private suspend fun statusText(): String {
        val repo = repo() ?: return getString(R.string.gh_bad_repo)
        run(GithubSync.connectCommand(dir, repo))
        val branch = run(GithubSync.branchCommand(dir)).second.trim().ifBlank { "main" }
        val (_, changed) = run(GithubSync.statusCommand(dir))
        val n = changed.lines().count { it.isNotBlank() }
        val fetched = run(GithubSync.fetchCommand(dir, branch)).first
        val counts = if (fetched) GithubSync.parseCounts(run(GithubSync.countsCommand(dir, branch)).second) else null
        val sb = StringBuilder()
        sb.append(getString(R.string.gh_status_repo, repo, branch)).append('\n')
        sb.append(if (n == 0) getString(R.string.gh_status_clean) else getString(R.string.gh_status_changed, n))
        when {
            counts == null -> sb.append('\n').append(getString(R.string.gh_status_new))
            GithubSync.diverged(counts.first, counts.second) ->
                sb.append('\n').append(getString(R.string.gh_status_behind, counts.second))
            counts.first > 0 -> sb.append('\n').append(getString(R.string.gh_status_ahead, counts.first))
            else -> sb.append('\n').append(getString(R.string.gh_status_synced))
        }
        return sb.toString()
    }

    private fun showStatus() {
        if (busy || !saveInputs()) return
        busy = true; status.text = getString(R.string.loading)
        hub.scope.launch {
            try { status.text = statusText() } finally { busy = false }
        }
    }

    private fun confirmPush() {
        if (busy || !saveInputs()) return
        if (hub.settings.githubToken.isBlank()) {
            Toast.makeText(this, R.string.gh_no_token, Toast.LENGTH_LONG).show(); return
        }
        busy = true; status.text = getString(R.string.loading)
        hub.scope.launch {
            try {
                val summary = statusText()
                status.text = summary
                AlertDialog.Builder(this@GithubSyncActivity)
                    .setTitle(R.string.gh_push_title)
                    .setMessage(summary + "\n\n" + getString(R.string.gh_push_msg))
                    .setNegativeButton(R.string.cancel) { _, _ -> busy = false }
                    .setPositiveButton(R.string.gh_push) { _, _ -> push() }
                    .setOnCancelListener { busy = false }
                    .show()
            } catch (e: Exception) {
                busy = false
                status.text = getString(R.string.gh_failed, e.message ?: "")
            }
        }
    }

    /**
     * 5.24 pull: show the status first and wait for the user's clear confirmation. Uncommitted local
     * changes stop it honestly (nothing is overwritten); a conflict is reported with its files and
     * the user decides — Nova never auto-resolves, forces or rewrites anything.
     */
    private fun confirmPull() {
        if (busy || !saveInputs()) return
        if (hub.settings.githubToken.isBlank()) {
            Toast.makeText(this, R.string.gh_no_token, Toast.LENGTH_LONG).show(); return
        }
        busy = true; status.text = getString(R.string.loading)
        hub.scope.launch {
            try {
                val summary = statusText()
                status.text = summary
                val (_, changed) = run(GithubSync.statusCommand(dir))
                if (changed.lines().any { it.isNotBlank() }) {
                    status.text = summary + "\n\n" + getString(R.string.gh_pull_dirty)
                    busy = false
                    return@launch
                }
                AlertDialog.Builder(this@GithubSyncActivity)
                    .setTitle(R.string.gh_pull_title)
                    .setMessage(summary + "\n\n" + getString(R.string.gh_pull_msg))
                    .setNegativeButton(R.string.cancel) { _, _ -> busy = false }
                    .setPositiveButton(R.string.gh_pull) { _, _ -> pull() }
                    .setOnCancelListener { busy = false }
                    .show()
            } catch (e: Exception) {
                busy = false
                status.text = getString(R.string.gh_failed, e.message ?: "")
            }
        }
    }

    private fun pull() {
        hub.scope.launch {
            try {
                val branch = run(GithubSync.branchCommand(dir)).second.trim().ifBlank { "main" }
                val (ok, out) = run(GithubSync.pullCommand(dir, branch))
                if (ok) {
                    status.text = getString(R.string.gh_pulled, repo() ?: "")
                    return@launch
                }
                val conflicts = GithubSync.parseConflicts(run(GithubSync.conflictsCommand(dir)).second)
                if (conflicts.isNotEmpty() || run(GithubSync.mergeStateCommand(dir)).first) {
                    status.text = getString(R.string.gh_conflict, conflicts.joinToString("\n") { "• " + it })
                    AlertDialog.Builder(this@GithubSyncActivity)
                        .setTitle(R.string.gh_conflict_title)
                        .setMessage(getString(R.string.gh_conflict, conflicts.joinToString("\n") { "• " + it }))
                        .setNegativeButton(R.string.gh_conflict_keep, null)
                        .setPositiveButton(R.string.gh_conflict_abort) { _, _ ->
                            hub.scope.launch {
                                val (aok, aout) = run(GithubSync.abortMergeCommand(dir))
                                status.text = if (aok) getString(R.string.gh_conflict_aborted)
                                    else getString(R.string.gh_failed, aout.takeLast(400))
                            }
                        }
                        .show()
                } else {
                    status.text = getString(R.string.gh_failed, out.takeLast(400))
                }
            } finally { busy = false }
        }
    }

    private fun push() {
        hub.scope.launch {
            try {
                val branch = run(GithubSync.branchCommand(dir)).second.trim().ifBlank { "main" }
                // honest stop: the remote moved on; merging is the user's call, nothing is overwritten
                if (run(GithubSync.fetchCommand(dir, branch)).first) {
                    val counts = GithubSync.parseCounts(run(GithubSync.countsCommand(dir, branch)).second)
                    if (counts != null && GithubSync.diverged(counts.first, counts.second)) {
                        status.text = getString(R.string.gh_status_behind, counts.second)
                        return@launch
                    }
                }
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
                val (ok, out) = run(GithubSync.pushCommand(dir, branch, "Nova backup $stamp"))
                status.text = if (ok) getString(R.string.gh_pushed, repo() ?: "")
                    else getString(R.string.gh_failed, out.takeLast(400))
            } finally { busy = false }
        }
    }
}
