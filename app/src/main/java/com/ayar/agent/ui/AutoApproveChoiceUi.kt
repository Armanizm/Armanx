package com.ayar.agent.ui

import android.app.AlertDialog
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.SecurityDefaults
import kotlinx.coroutines.launch

/**
 * #37: the one-time explicit choice for existing installs after auto-approve stopped defaulting on.
 * Shown from every screen's onResume (like [SharedFolderUi]) until answered; until then
 * [com.ayar.agent.data.Settings.autoApprove] reads as off, so nothing runs unconfirmed meanwhile.
 * Fresh installs and users who already had it off are marked done silently — no dialog.
 */
object AutoApproveChoiceUi {
    private var showing = false

    fun onResume(a: BaseActivity) {
        if (a is OnboardingActivity || a.isFinishing || showing) return
        val s = App.hub.settings
        if (s.autoApproveChoiceDone) return
        val existingUser = s.onboardingDone || s.configured
        if (!SecurityDefaults.needsChoice(existingUser, s.autoApproveChoiceDone, s.autoApproveStored)) {
            s.autoApproveChoiceDone = true // fresh install, or already off: nothing to ask
            return
        }
        showing = true
        AlertDialog.Builder(a)
            .setTitle(R.string.aa_choice_title)
            .setMessage(R.string.aa_choice_body)
            .setCancelable(false) // an explicit choice, exactly once; it stays off until answered
            .setPositiveButton(R.string.aa_choice_keep_on) { _, _ -> choose(true) }
            .setNegativeButton(R.string.aa_choice_turn_off) { _, _ -> choose(false) }
            .setOnDismissListener { showing = false }
            .show()
    }

    private fun choose(on: Boolean) {
        val hub = App.hub
        val s = hub.settings
        s.autoApprove = on // also marks the choice done
        val server = App.server
        if (server.runtime.isInstalled) {
            runCatching { server.installer.writeOpenCodeConfig(on) }
            // a busy chat keeps running: OpenCode picks up the edited config; restart only when idle
            if (server.isRunning && hub.busySessions.isEmpty()) hub.scope.launch { server.restart() }
        }
    }
}
