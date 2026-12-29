package com.ayar.agent.runtime

import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 5.14 «چک سلامت ارائه‌دهنده‌ها»: one light 1-token probe per active free provider, shown green/yellow/red
 * with its response time in Settings and beside the provider in the model picker.
 *
 * A fresh red is skipped by the fallback chain for [RED_SKIP_MS] and tried again after that (or after a new
 * check); the user's manual pick is never blocked — a red provider's models stay in the picker. A provider
 * hidden from afar (5.13 providers.json) is never probed. Only the level, a reason code, the latency and the
 * time are stored on the phone: never a key, never a raw error body. Pure except [checkAll]'s threads;
 * unit-tested in ProviderHealth514Test.
 */
object ProviderHealth {
    /** Slower than this (but answering) is yellow, not green. */
    const val SLOW_MS = 8_000L
    /** Per-provider probe deadline; the lightest request, so this is generous. */
    const val TIMEOUT_MS = 15_000
    /** At most this many probes at once, so a health check never floods the free quotas. */
    const val CONCURRENCY = 3
    /** A fresh red leaves the fallback chain for this long, then is tried again. */
    const val RED_SKIP_MS = 30 * 60_000L
    /** Older than this, a stored result is stale and no longer shown. */
    const val DISPLAY_MS = 24 * 3_600_000L

    enum class Level { GREEN, YELLOW, RED }

    enum class Reason { OK, SLOW, QUOTA, BUSY, BAD_KEY, SERVER, NETWORK, TIMEOUT, FAILED }

    data class Entry(
        val providerId: String,
        val level: Level,
        val reason: Reason,
        val latencyMs: Long,
        val checkedAt: Long,
    )

    private val KNOWN: Set<String> get() = FreeProviders.Provider.entries.map { it.id }.toSet()

    /**
     * Green: answered in time. Yellow: answered slowly, or the free quota / a temporary limit (429).
     * Red: key refused, server error, no connection, timeout. The raw failure text is only read here to
     * pick a reason code; it is never stored or shown, so no key or error body can leak through it.
     */
    fun classify(providerId: String, test: FreeProviders.Test, latencyMs: Long, now: Long): Entry {
        val latency = latencyMs.coerceAtLeast(0L)
        val (level, reason) = when (test) {
            FreeProviders.Test.Ok ->
                if (latency > SLOW_MS) Level.YELLOW to Reason.SLOW else Level.GREEN to Reason.OK
            FreeProviders.Test.Quota -> Level.YELLOW to Reason.QUOTA
            // 5.26: a 503 is a busy provider, not a broken key: yellow, «شلوغ، بعداً دوباره»
            FreeProviders.Test.Busy -> Level.YELLOW to Reason.BUSY
            FreeProviders.Test.BadKey -> Level.RED to Reason.BAD_KEY
            is FreeProviders.Test.Failed -> Level.RED to when {
                test.why.startsWith("HTTP 5") -> Reason.SERVER
                test.why.contains("Timeout", ignoreCase = true) -> Reason.TIMEOUT
                test.why.contains("UnknownHost", ignoreCase = true) ||
                    test.why.contains("Connect", ignoreCase = true) ||
                    test.why.contains("NoRoute", ignoreCase = true) -> Reason.NETWORK
                else -> Reason.FAILED
            }
        }
        return Entry(providerId, level, reason, latency, now)
    }

    /**
     * Who gets probed: active providers only (a saved key, or keyless like Kilo; Cloudflare also needs its
     * account id), minus the ones hidden from afar. Catalogue order, so the cards light up top to bottom.
     */
    fun checkable(
        saved: Map<FreeProviders.Provider, FreeProviders.Saved>,
        remote: Map<String, ProviderStatus.Entry>,
    ): List<FreeProviders.Provider> {
        val hidden = ProviderStatus.hiddenIds(remote)
        return FreeProviders.Provider.entries.filter { p ->
            p.id !in hidden && saved[p]?.active(p) == true
        }
    }

    /** Fresh reds: checked within [RED_SKIP_MS] (a clock that went backwards still counts as fresh). */
    fun redSkipIds(map: Map<String, Entry>, now: Long): Set<String> =
        map.values.filter { it.level == Level.RED && now - it.checkedAt < RED_SKIP_MS }
            .map { it.providerId }.toSet()

    /**
     * The fallback chain's view: active providers minus fresh reds. This only narrows the chain's targets;
     * the picker and a manual pick are untouched, and after [RED_SKIP_MS] (or a new check) the provider is
     * tried again by itself.
     */
    fun fallbackIds(active: Set<String>, map: Map<String, Entry>, now: Long): Set<String> =
        active - redSkipIds(map, now)

    /** Shown in Settings and the picker only while reasonably fresh. */
    fun displayable(entry: Entry?, now: Long): Boolean =
        entry != null && now - entry.checkedAt < DISPLAY_MS

    /**
     * Runs [probe] for every id with at most [concurrency] in flight and waits for all of them. A probe
     * that throws becomes a red FAILED entry instead of sinking the whole check. Blocking; call off the
     * main thread.
     */
    fun checkAll(ids: List<String>, concurrency: Int = CONCURRENCY, probe: (String) -> Entry): Map<String, Entry> {
        if (ids.isEmpty()) return emptyMap()
        val pool = Executors.newFixedThreadPool(concurrency.coerceIn(1, ids.size))
        try {
            val futures = ids.map { id ->
                pool.submit<Entry> {
                    runCatching { probe(id) }.getOrElse {
                        Entry(id, Level.RED, Reason.FAILED, 0L, System.currentTimeMillis())
                    }
                }
            }
            return futures.map { it.get(TIMEOUT_MS * 3L, TimeUnit.MILLISECONDS) }
                .associateBy { it.providerId }
        } finally {
            pool.shutdownNow()
        }
    }

    /** Cache shape: only known ids, only level/reason/latency/time — nothing that could carry a key. */
    fun encode(map: Map<String, Entry>): String {
        val providers = JSONObject()
        for ((id, e) in map) {
            if (id !in KNOWN) continue
            providers.put(id, JSONObject()
                .put("level", e.level.name.lowercase())
                .put("reason", e.reason.name.lowercase())
                .put("latencyMs", e.latencyMs.coerceAtLeast(0L))
                .put("checkedAt", e.checkedAt))
        }
        return JSONObject().put("schema", 1).put("providers", providers).toString()
    }

    /** Strict-ish parse: malformed cache = empty map (no health shown, nothing skipped), never a crash. */
    fun decode(json: String): Map<String, Entry> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyMap()
        if (root.optInt("schema", -1) != 1) return emptyMap()
        val providers = root.optJSONObject("providers") ?: return emptyMap()
        val out = LinkedHashMap<String, Entry>()
        for (id in providers.keys()) {
            if (id !in KNOWN) continue
            val e = providers.optJSONObject(id) ?: continue
            val level = Level.entries.firstOrNull { it.name.equals(e.optString("level"), true) } ?: continue
            val reason = Reason.entries.firstOrNull { it.name.equals(e.optString("reason"), true) } ?: continue
            val checkedAt = e.optLong("checkedAt", 0L)
            if (checkedAt <= 0L) continue
            out[id] = Entry(id, level, reason, e.optLong("latencyMs", 0L).coerceAtLeast(0L), checkedAt)
        }
        return out
    }
}
