package com.ayar.agent.runtime

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 5.16 «شمارندهٔ سهمیه»: how much of each free provider was used today — requests and (approximate) tokens —
 * kept on the phone and shown beside the provider's card in Settings, with what is left of a daily cap only
 * where that cap is really known and shared across the provider's models (today: Requesty's 200 requests/day).
 * Hourly/monthly/per-model caps are not turned into a made-up "remaining"; the card hint already states them.
 *
 * Counting rides on what already exists: chat/automation/goal usage events (one event = one model step = one
 * request; v1's repeated per-message totals are delta-counted so nothing double-counts), plus the 5.14 health
 * probe and the single connection test (one request, a few tokens, marked approximate). Token numbers are the
 * server-reported input+output+reasoning; how each provider bills cache differs, so the card labels them
 * approximate. Only provider id + two counters + the local date are stored: never a key, never an error body.
 * Pure except the small in-memory session/message bookkeeping; unit-tested in QuotaCrash516Test.
 */
object ProviderQuota {
    data class Entry(val requests: Long = 0L, val tokens: Long = 0L, val approx: Boolean = false)

    data class Cap(val requestsPerDay: Long? = null, val tokensPerDay: Long? = null)

    /** Daily caps that are known and shared across the provider (see the card hints in strings, checked 5.8). */
    val CAPS: Map<String, Cap> = mapOf(
        "requesty-free" to Cap(requestsPerDay = 200L),
    )

    private val KNOWN: Set<String> get() = FreeProviders.Provider.entries.map { it.id }.toSet()

    fun known(providerId: String?): Boolean = providerId != null && providerId in KNOWN

    /** The local calendar day the counters belong to; a new day resets them. */
    fun dayKey(now: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now))

    /** Adds one use to [map] (already today's, or empty after a reset). Unknown ids and negatives are ignored. */
    fun record(map: Map<String, Entry>, providerId: String, requests: Long, tokens: Long, approx: Boolean): Map<String, Entry> {
        if (!known(providerId)) return map
        val r = requests.coerceAtLeast(0L)
        val t = tokens.coerceAtLeast(0L)
        if (r == 0L && t == 0L) return map
        val old = map[providerId] ?: Entry()
        return map + (providerId to Entry(old.requests + r, old.tokens + t, old.approx || approx))
    }

    /** What is left of a known daily cap; null when no such cap is known (show usage only). Never negative. */
    fun remainingRequests(providerId: String, entry: Entry?): Long? =
        CAPS[providerId]?.requestsPerDay?.let { (it - (entry?.requests ?: 0L)).coerceAtLeast(0L) }

    fun remainingTokens(providerId: String, entry: Entry?): Long? =
        CAPS[providerId]?.tokensPerDay?.let { (it - (entry?.tokens ?: 0L)).coerceAtLeast(0L) }

    /** Cache shape: the local date plus known ids with two counters — nothing that could carry a key. */
    fun encode(day: String, map: Map<String, Entry>): String {
        val providers = JSONObject()
        for ((id, e) in map) {
            if (id !in KNOWN) continue
            providers.put(id, JSONObject()
                .put("requests", e.requests.coerceAtLeast(0L))
                .put("tokens", e.tokens.coerceAtLeast(0L))
                .put("approx", e.approx))
        }
        return JSONObject().put("schema", 1).put("day", day).put("providers", providers).toString()
    }

    /**
     * Strict-ish parse for [today]: a cache from another day (or a malformed one) reads as empty, which is the
     * daily reset — yesterday's numbers never leak into today.
     */
    fun decode(json: String, today: String): Map<String, Entry> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyMap()
        if (root.optInt("schema", -1) != 1) return emptyMap()
        if (root.optString("day") != today) return emptyMap()
        val providers = root.optJSONObject("providers") ?: return emptyMap()
        val out = LinkedHashMap<String, Entry>()
        for (id in providers.keys()) {
            if (id !in KNOWN) continue
            val e = providers.optJSONObject(id) ?: continue
            out[id] = Entry(
                e.optLong("requests", 0L).coerceAtLeast(0L),
                e.optLong("tokens", 0L).coerceAtLeast(0L),
                e.optBoolean("approx", false),
            )
        }
        return out
    }

    // ---- live bookkeeping: which provider a session is talking to, and v1 per-message totals ----

    private val sessionProviders = HashMap<String, String>()
    private val messageTotals = LinkedHashMap<String, Long>()

    /** Remembered when a prompt is sent, so usage events without a provider id (OpenCode 2) still land right. */
    @Synchronized
    fun noteSession(sessionId: String, providerId: String?) {
        if (sessionId.isBlank()) return
        if (known(providerId)) {
            if (sessionProviders.size > 200) sessionProviders.clear()
            sessionProviders[sessionId] = providerId!!
        }
    }

    @Synchronized
    fun sessionProvider(sessionId: String?): String? = sessionId?.let { sessionProviders[it] }

    /**
     * One usage event → (requests, tokens) to add. [accumulate] (v2 step ended): the event itself is one
     * request with its own tokens. Otherwise (v1 message.updated) the event carries the message's running
     * total: the request counts once, when the message is first seen, and only the token growth is added.
     */
    @Synchronized
    fun usageDelta(messageId: String, tokens: Long, accumulate: Boolean): Pair<Long, Long> {
        val t = tokens.coerceAtLeast(0L)
        if (accumulate || messageId.isBlank()) return 1L to t
        val prev = messageTotals[messageId]
        if (messageTotals.size > 500) messageTotals.clear()
        messageTotals[messageId] = maxOf(prev ?: 0L, t)
        return if (prev == null) 1L to t else 0L to (t - prev).coerceAtLeast(0L)
    }
}
