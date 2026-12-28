package com.ayar.agent.crash

/** 4.8: per-place rate limit for [CrashReporter.nonFatal] (pure, unit-tested). */
class NonFatalGate(private val windowMs: Long = 60_000L, private val maxPlaces: Int = 64) {
    private val last = HashMap<String, Long>()

    @Synchronized
    fun allow(where: String, now: Long): Boolean {
        val t = last[where]
        if (t != null && now - t in 0 until windowMs) return false
        if (t == null && last.size >= maxPlaces) last.entries.removeAll { now - it.value >= windowMs }
        if (t == null && last.size >= maxPlaces) return false
        last[where] = now
        return true
    }

    companion object {
        /** The events-log line: exception class and the first 160 chars of its message, secrets masked. */
        fun line(where: String, e: Throwable, known: Collection<String> = emptyList()): String =
            Redactor.redact("non-fatal in $where: " + e.javaClass.simpleName + ": " + (e.message ?: "").take(160), known)
    }
}
