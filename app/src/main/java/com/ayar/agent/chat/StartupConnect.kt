package com.ayar.agent.chat

import com.ayar.agent.api.FailureKind

/**
 * 5.1: connecting while the built-in OpenCode server is still coming up.
 *
 * On app open the chat asks for history before `entryStart` has started the built-in server, and
 * even after that the port can answer with the web UI / a 404 for a while before the API is
 * ready. [Detector] then reports NOT_OPENCODE (or VERSION_MISMATCH / UNAUTHORIZED from the old
 * process that is being replaced), which used to be treated as fatal: auto-connect stopped and
 * the chat showed the «در این آدرس سرور OpenCode پیدا نشد» dialog on every launch, although the
 * server came up seconds later.
 *
 * For the built-in server those answers are transient during the start grace period: keep
 * retrying quietly (the link pill says «در حال اتصال دوباره…») and only surface the error —
 * non-blocking, in the link pill — once the grace period is over. An external server keeps the
 * old behaviour: a wrong address/port is the user's to fix, so it is reported at once.
 * Pure, unit tested.
 */
object StartupConnect {
    /** How long a built-in start may take before a non-OpenCode answer is believed (server start timeout is 90 s). */
    const val GRACE_MS = 120_000L

    /** Answers that can just mean "the built-in server is not ready yet". */
    fun transient(kind: FailureKind): Boolean =
        kind == FailureKind.UNREACHABLE || kind == FailureKind.NOT_OPENCODE ||
            kind == FailureKind.VERSION_MISMATCH || kind == FailureKind.UNAUTHORIZED

    /** Should auto-connect try again after this failure, [elapsedMs] after it started? */
    fun retry(kind: FailureKind, builtin: Boolean, elapsedMs: Long): Boolean = when {
        kind == FailureKind.UNREACHABLE -> true // the port is simply not listening yet / any more
        builtin && transient(kind) -> elapsedMs < GRACE_MS
        else -> false
    }

    /** Should this failure stay out of a dialog (link pill + automatic retry instead)? */
    fun quiet(kind: FailureKind, builtin: Boolean, historyLoaded: Boolean): Boolean =
        builtin && !historyLoaded && transient(kind)
}
