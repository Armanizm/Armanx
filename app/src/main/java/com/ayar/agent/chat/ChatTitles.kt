package com.ayar.agent.chat

/**
 * 3.5.1: what a conversation is called on screen. OpenCode names a new session "New session - 2026-12-24T21:52:58.210Z"
 * until it auto-titles it after the first answer; that raw ISO stamp is never shown. A placeholder title becomes the
 * first words of the first message (when there is one) or the friendly «گفتگوی تازه» / "New chat"; a real title that
 * merely ends in a stamp loses the stamp. Pure Kotlin (ChatTitlesTest).
 */
object ChatTitles {
    // 4.2: also OpenCode 2's "New session - Fri 2026-12-25 1:22 AM (UTC+03:30)" (one-digit hour, AM/PM, weekday, UTC note)
    private val ISO = Regex("""\d{4}-\d{2}-\d{2}[T ]\d{1,2}:\d{2}(:\d{2}(\.\d+)?)?(\s?[AaPp][Mm])?(Z|[+-]\d{2}:?\d{2}|\s*\(UTC[+-]?[\d:]*\))?""")
    private val PLACEHOLDER = Regex("""(?i)^\s*(new session|child session|session|untitled|new chat)?\s*[-–—:·]?\s*((mon|tue|wed|thu|fri|sat|sun)[a-z]*,?\s+)?(${ISO.pattern})?\s*$""")

    /** True for a blank title, OpenCode's "New session - <ISO>" and similar, or a bare timestamp. */
    fun isPlaceholder(t: String?): Boolean = t.isNullOrBlank() || PLACEHOLDER.matches(t)

    /** True when [t] still holds a raw ISO date-time anywhere. */
    fun hasRawStamp(t: String?): Boolean = t != null && ISO.containsMatchIn(t)

    /** Up to [maxWords] words / [maxChars] chars of a first message, on one line. */
    fun firstWords(text: String?, maxWords: Int = 6, maxChars: Int = 40): String? {
        val words = text?.replace(Regex("""\s+"""), " ")?.trim()?.split(' ')?.filter { it.isNotBlank() } ?: return null
        if (words.isEmpty()) return null
        val out = StringBuilder()
        for (w in words.take(maxWords)) {
            val next = if (out.isEmpty()) w else "$out $w"
            if (next.length > maxChars) { if (out.isEmpty()) out.append(w.take(maxChars)); break }
            out.clear(); out.append(next)
        }
        return out.toString().trimEnd('.', '،', ',', ':', '؛', '?', '؟', '!') + if (words.size > maxWords || out.length < words.joinToString(" ").length) "…" else ""
    }

    /** The title to show: [raw] unless it is a placeholder, then the first message's words, then [fallback]. */
    fun display(raw: String?, fallback: String, firstMessage: String? = null): String {
        if (!isPlaceholder(raw)) {
            val cleaned = raw!!.replace(ISO, "").trim().trim('-', '–', '—', ':', '·').trim()
            if (cleaned.isNotEmpty()) return cleaned
        }
        return firstWords(firstMessage) ?: fallback
    }
}
