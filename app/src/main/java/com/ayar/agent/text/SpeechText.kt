package com.ayar.agent.text

/** Inserts recognized speech into the composer at the cursor with sensible spacing (pure, unit tested). */
object SpeechText {
    data class Result(val text: String, val cursor: Int)

    fun insert(existing: String, selStart: Int, selEnd: Int, spoken: String): Result {
        val words = spoken.trim()
        val a = selStart.coerceIn(0, existing.length)
        val b = selEnd.coerceIn(a, existing.length)
        if (words.isEmpty()) return Result(existing, b)
        val before = existing.substring(0, a)
        val after = existing.substring(b)
        val lead = if (before.isNotEmpty() && !before.last().isWhitespace()) " " else ""
        val trail = if (after.isNotEmpty() && !after.first().isWhitespace() && after.first() !in ".,!?،؛؟:") " " else ""
        val inserted = lead + words + trail
        return Result(before + inserted + after, a + lead.length + words.length)
    }
}
