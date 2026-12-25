package com.ayar.agent.api

/** One Server-Sent Event as defined by the WHATWG EventSource spec. */
data class SseEvent(val id: String?, val event: String?, val data: String)

/**
 * Incremental SSE parser: feed it lines (without the trailing newline) and it emits complete events.
 * Handles multi-line data, comments (": ping"), `event:` / `id:` fields and a leading space after the colon.
 */
class SseParser(private val onEvent: (SseEvent) -> Unit) {
    private val data = StringBuilder()
    private var hasData = false
    private var event: String? = null
    private var id: String? = null

    fun feedLine(rawLine: String) {
        val line = rawLine.removeSuffix("\r")
        if (line.isEmpty()) {
            dispatch(); return
        }
        if (line.startsWith(":")) return
        val colon = line.indexOf(':')
        val field = if (colon < 0) line else line.substring(0, colon)
        var value = if (colon < 0) "" else line.substring(colon + 1)
        if (value.startsWith(" ")) value = value.substring(1)
        when (field) {
            "data" -> {
                if (hasData) data.append('\n')
                data.append(value); hasData = true
            }
            "event" -> event = value
            "id" -> if (!value.contains('\u0000')) id = value
            else -> Unit // "retry" and unknown fields are ignored
        }
    }

    /** Feeds a whole chunk of text (may contain several lines). */
    fun feed(text: String) {
        text.split('\n').forEach { feedLine(it) }
    }

    private fun dispatch() {
        if (hasData) onEvent(SseEvent(id, event, data.toString()))
        data.setLength(0); hasData = false; event = null
    }
}
