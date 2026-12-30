package com.ayar.agent.data

/**
 * #37 security defaults, as pure decisions so they are unit-tested without Android.
 *
 * Before this fix `autoApprove` defaulted ON: the online model had shell access without confirmation,
 * the whole phone storage was bound into the guest Linux, and private mode defaulted off. A prompt
 * injection in a page or file the model read could run commands and send files out without asking.
 */
object SecurityDefaults {
    /**
     * The effective auto-approve value. A stored `true` only counts once the user has made the explicit
     * choice ([choiceDone]); before that — fresh install (nothing stored) or an existing install that
     * inherited the old on-by-default — it reads as OFF, so no online bash command runs unconfirmed.
     */
    fun effectiveAutoApprove(stored: Boolean?, choiceDone: Boolean): Boolean = stored == true && choiceDone

    /**
     * Whether the one-time explicit-choice dialog must be shown after the update: an existing user who
     * has not answered yet and whose stored value is not already off (absent = the old default-on was in
     * effect; stored true = possibly conscious, possibly inherited — we cannot tell, so we ask).
     * Fresh installs never see it: they start off and can opt in from Settings.
     */
    fun needsChoice(existingUser: Boolean, choiceDone: Boolean, stored: Boolean?): Boolean =
        existingUser && !choiceDone && stored != false

    /** Private mode: an explicit stored choice always wins; otherwise ON when full file access is granted. */
    fun privateModeDefault(stored: Boolean?, allFilesAccess: Boolean): Boolean = stored ?: allFilesAccess
}
