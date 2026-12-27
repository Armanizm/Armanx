package com.ayar.agent.ui

import android.app.Activity
import android.app.AlertDialog
import android.widget.Toast
import com.ayar.agent.App
import com.ayar.agent.R
import kotlinx.coroutines.launch

/**
 * 4.3 «حالت خصوصی»: one switch for every online chat (OpenCode's permission rules are global), reached from the chat's
 * ⋮ › «این گفتگو» and from Settings › «حریم خصوصی». The rules themselves are [com.ayar.agent.runtime.PrivateMode].
 */
object PrivateModeUi {
    /** Turns private mode [on] or off: rewrites OpenCode's config (2.6.7 reads edits live) and restarts an idle server. */
    fun set(a: Activity, on: Boolean, after: () -> Unit = {}) {
        val hub = App.hub
        val s = hub.settings
        s.privateMode = on
        val server = App.server
        if (server.runtime.isInstalled) {
            runCatching { server.installer.writeOpenCodeConfig(s.autoApprove) }
            // a busy chat keeps running: OpenCode 2 picks up the edited config by itself; restart only when idle
            if (server.isRunning && hub.busySessions.isEmpty()) hub.scope.launch { server.restart() }
        }
        Toast.makeText(a, if (on) R.string.pm_on_toast else R.string.pm_off_toast, Toast.LENGTH_LONG).show()
        after()
    }

    /** From the ⋮ menu: turning on explains first; turning off is immediate. */
    fun toggle(a: Activity, on: Boolean, after: () -> Unit = {}) {
        if (!on) { set(a, false, after); return }
        AlertDialog.Builder(a).setTitle(R.string.pm_title).setMessage(R.string.pm_explain)
            .setPositiveButton(R.string.pm_turn_on) { _, _ -> set(a, true, after) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    /** Tap on the header's «🔒» pill: what it does, with a way to turn it off. */
    fun explain(a: Activity, after: () -> Unit = {}) {
        AlertDialog.Builder(a).setTitle(R.string.pm_title).setMessage(R.string.pm_explain)
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.pm_turn_off) { _, _ -> set(a, false, after) }.show()
    }
}
