package com.ayar.agent.chat

/**
 * Decides when the "server is not reachable" helper card should appear: only after the link has been down
 * continuously for [thresholdMs] (short drops while OpenCode restarts stay silent). Pure, unit tested.
 */
class Reachability(private val thresholdMs: Long = 10_000L) {
    var downSince: Long? = null
        private set

    /** Link went up (connected) or down (connecting / reconnecting / unreachable). */
    fun onLink(up: Boolean, now: Long) {
        if (up) downSince = null else if (downSince == null) downSince = now
    }

    /** A failure that is not about reachability (wrong password, not OpenCode): the helper does not apply. */
    fun reset() {
        downSince = null
    }

    fun shouldShowHelp(now: Long): Boolean = downSince?.let { now - it >= thresholdMs } ?: false

    /** Milliseconds until the helper is due (0 = now), null while the link is up. */
    fun msUntilHelp(now: Long): Long? = downSince?.let { (thresholdMs - (now - it)).coerceAtLeast(0L) }
}
