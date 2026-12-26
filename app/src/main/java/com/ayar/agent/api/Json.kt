package com.ayar.agent.api

import org.json.JSONArray
import org.json.JSONObject

/** Small null-safe helpers over org.json (org.json returns the string "null" for JSON null in optString). */
object Json {
    fun obj(s: String?): JSONObject? = try {
        if (s.isNullOrBlank()) null else JSONObject(s)
    } catch (_: Exception) {
        null
    }

    fun arr(s: String?): JSONArray? = try {
        if (s.isNullOrBlank()) null else JSONArray(s)
    } catch (_: Exception) {
        null
    }

    fun JSONObject.str(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val v = opt(key)
        return if (v is String) v else v?.toString()
    }

    fun JSONObject.objOrNull(key: String): JSONObject? = if (has(key) && !isNull(key)) optJSONObject(key) else null
    fun JSONObject.arrOrNull(key: String): JSONArray? = if (has(key) && !isNull(key)) optJSONArray(key) else null
    fun JSONObject.num(key: String): Double? = if (has(key) && !isNull(key)) (opt(key) as? Number)?.toDouble() else null
    fun JSONObject.int(key: String): Int? = num(key)?.toInt()

    fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
    fun JSONArray.strings(): List<String> = (0 until length()).mapNotNull { if (isNull(it)) null else opt(it)?.toString() }

    /** Reads {data:[...]} (v2) or a bare array (v1). */
    fun listPayload(body: String?): List<JSONObject>? {
        val t = body?.trimStart() ?: return null
        return if (t.startsWith("[")) arr(t)?.objects() else obj(t)?.arrOrNull("data")?.objects()
    }

    /** A compact one-line rendering of a tool input object, for the folded tool card. */
    fun compact(o: JSONObject?, max: Int = 400): String? {
        if (o == null || o.length() == 0) return null
        val parts = o.keys().asSequence().map { k ->
            val v = o.opt(k)
            val s = when (v) {
                is String -> v
                JSONObject.NULL -> "null"
                else -> v.toString()
            }
            "$k: $s"
        }.toList()
        val s = parts.joinToString("\n")
        return if (s.length > max) s.take(max) + "…" else s
    }

    /** Pulls a human message out of either API's error body: v2 `{_tag,message}`, v1 `{name,data:{message}}`, or `{error}`. */
    fun errorMessage(body: String?): String? {
        val o = obj(body) ?: return null
        o.str("message")?.let { return it }
        o.objOrNull("data")?.str("message")?.let { return it }
        o.objOrNull("error")?.let { e -> (e.str("message") ?: e.objOrNull("data")?.str("message"))?.let { return it } }
        o.str("error")?.let { return it }
        o.arrOrNull("errors")?.objects()?.firstOrNull()?.str("message")?.let { return it }
        return null
    }

    /** v2 Session.StructuredError `{type,message,status}` or v1 `{name,data:{message,statusCode}}`. */
    fun serverError(o: JSONObject?): ServerError? {
        if (o == null) return null
        val data = o.objOrNull("data")
        val type = o.str("type") ?: o.str("name") ?: o.str("_tag") ?: "Error"
        val msg = o.str("message") ?: data?.str("message") ?: data?.str("responseBody") ?: type
        val status = o.int("status") ?: data?.int("statusCode")
        val headers = data?.objOrNull("responseHeaders")
        val retryAfter = o.num("retryAfterMs")?.toLong()
            ?: headers?.let { h -> h.keys().asSequence().firstOrNull { it.equals("retry-after", true) }?.let { h.str(it) } }
                ?.trim()?.toDoubleOrNull()?.let { (it * 1000).toLong() }
        return ServerError(type, msg, status, retryAfter)
    }

    /** `{input, output, reasoning, cache:{read, write}}` (both versions); null when absent. */
    fun tokens(o: JSONObject?): TokenUsage? {
        if (o == null) return null
        val c = o.objOrNull("cache")
        fun n(x: JSONObject?, k: String) = x?.num(k)?.toLong() ?: 0L
        return TokenUsage(n(o, "input"), n(o, "output"), n(o, "reasoning"), n(c, "read"), n(c, "write"))
    }
}

/** 4.0: per-turn context sent inside the message text (OpenCode 2 has no `system` field); never shown in the history. */
object HiddenContext {
    const val START = "<armanx-context>"
    const val END = "</armanx-context>"

    fun wrap(context: String?, text: String): String =
        if (context.isNullOrBlank()) text else "$START\n" + context.trim() + "\n$END\n\n" + text

    fun strip(text: String): String {
        if (!text.startsWith(START)) return text
        val e = text.indexOf(END)
        return if (e < 0) text else text.substring(e + END.length).trimStart('\n', ' ')
    }
}
