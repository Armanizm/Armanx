package com.ayar.agent.runtime

import com.ayar.agent.api.ModelInfo
import com.ayar.agent.data.Settings
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * 5.13 «فهرست ارائه‌دهنده‌ها از راه دور»: providers.json on the repo, beside version.json, so a provider that
 * dies or turns paid (the LLM7 story) can be hidden without a new release.
 *
 * Security boundary: the remote file can only mark an EXISTING free provider `degraded` or `hidden` and carry
 * a short fa/en reason. It cannot inject an address, a model, a key or a new provider: unknown ids and every
 * extra field are ignored, a malformed file changes nothing, and the user's saved key/settings are never
 * touched — a hidden provider that comes back finds everything where it was.
 *
 * Read at most once a day, cached on the phone; offline or on any error the cache (or the built-in catalogue)
 * is used and chat never waits on this file. Pure except [maybeRefresh]; unit-tested in ProviderStatus513Test.
 */
object ProviderStatus {
    const val URL = "https://raw.githubusercontent.com/Armanizm/Nova_AI/main/providers.json"
    const val DAY_MS = 86_400_000L
    private const val MAX_BYTES = 64 * 1024
    private const val MAX_REASON = 200

    enum class Status { OK, DEGRADED, HIDDEN }

    data class Entry(val status: Status, val reasonFa: String = "", val reasonEn: String = "") {
        fun reason(fa: Boolean): String = (if (fa) reasonFa else reasonEn).ifBlank { if (fa) reasonEn else reasonFa }
    }

    private val KNOWN: Set<String> get() = FreeProviders.Provider.entries.map { it.id }.toSet()

    /**
     * Strict parse. Null = malformed file (bad JSON, wrong schema, no providers object): the caller keeps
     * whatever it already had. Unknown provider ids are dropped; inside an entry only status/reason_fa/
     * reason_en are read, so an injected baseURL/model/key field is ignored, never applied. An entry whose
     * status is not ok/degraded/hidden is dropped. Reasons are trimmed, control characters stripped and
     * capped, because they are shown to the user as plain text.
     */
    fun parse(json: String): Map<String, Entry>? {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        if (root.optInt("schema", -1) != 1) return null
        val providers = root.optJSONObject("providers") ?: return null
        val out = LinkedHashMap<String, Entry>()
        for (id in providers.keys()) {
            if (id !in KNOWN) continue // unknown id: ignored, never a new provider
            val e = providers.optJSONObject(id) ?: continue
            val status = when (e.optString("status").trim().lowercase()) {
                "ok" -> Status.OK
                "degraded" -> Status.DEGRADED
                "hidden" -> Status.HIDDEN
                else -> continue
            }
            out[id] = Entry(status, clean(e.optString("reason_fa")), clean(e.optString("reason_en")))
        }
        return out
    }

    private fun clean(s: String): String =
        s.filter { !it.isISOControl() }.trim().take(MAX_REASON)

    /** Serialises a parsed map back to the cache shape (only known ids, only the three fields). */
    fun encode(map: Map<String, Entry>): String {
        val providers = JSONObject()
        for ((id, e) in map) {
            if (id !in KNOWN) continue
            providers.put(id, JSONObject()
                .put("status", e.status.name.lowercase())
                .put("reason_fa", e.reasonFa)
                .put("reason_en", e.reasonEn))
        }
        return JSONObject().put("schema", 1).put("providers", providers).toString()
    }

    fun hiddenIds(map: Map<String, Entry>): Set<String> =
        map.filterValues { it.status == Status.HIDDEN }.keys

    fun degradedIds(map: Map<String, Entry>): Set<String> =
        map.filterValues { it.status == Status.DEGRADED }.keys

    /** At most one read a day; a clock that went backwards also waits. */
    fun shouldFetch(lastCheckedAt: Long, now: Long): Boolean =
        lastCheckedAt <= 0L || now - lastCheckedAt >= DAY_MS

    /** Hidden providers leave the picker; everything else (including degraded) stays visible. */
    fun visibleModels(models: List<ModelInfo>, map: Map<String, Entry>): List<ModelInfo> {
        val hidden = hiddenIds(map)
        if (hidden.isEmpty()) return models
        return models.filter { it.providerId !in hidden }
    }

    /** Hidden providers leave the fallback chain; degraded ones stay in it. */
    fun activeIds(active: Set<String>, map: Map<String, Entry>): Set<String> = active - hiddenIds(map)

    /**
     * Saved providers for config writing, minus the hidden ones. This only filters the map handed to
     * opencode.json; the saved key/custom model in Settings are untouched, so a returning provider works
     * again with no re-entry.
     */
    fun forConfig(
        saved: Map<FreeProviders.Provider, FreeProviders.Saved>,
        map: Map<String, Entry>,
    ): Map<FreeProviders.Provider, FreeProviders.Saved> {
        val hidden = hiddenIds(map)
        if (hidden.isEmpty()) return saved
        return saved.filterKeys { it.id !in hidden }
    }

    /** The cached map, or empty (= built-in catalogue, everything as shipped) when there is none / it is broken. */
    fun cached(settings: Settings): Map<String, Entry> =
        settings.providersStatusCache.takeIf { it.isNotBlank() }?.let { parse(it) } ?: emptyMap()

    /**
     * Daily background refresh, called at app entry beside the update check. Fire-and-forget: any failure
     * keeps the cache, and the attempt itself is stamped so a dead network is not retried all day.
     */
    fun maybeRefresh(settings: Settings, now: Long = System.currentTimeMillis()) {
        if (!shouldFetch(settings.providersStatusCheckedAt, now)) return
        settings.providersStatusCheckedAt = now
        thread(name = "nova-providers", isDaemon = true) {
            val text = runCatching { fetch() }.getOrNull() ?: return@thread
            val parsed = parse(text) ?: return@thread // malformed remote file: cache stands
            settings.providersStatusCache = encode(parsed)
        }
    }

    private fun fetch(): String {
        val c = (URL(URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000; useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            if (c.responseCode !in 200..299) throw IllegalStateException("HTTP ${c.responseCode}")
            val bytes = c.inputStream.use { it.readBytes() }
            if (bytes.size > MAX_BYTES) throw IllegalStateException("too big")
            return String(bytes, Charsets.UTF_8)
        } finally { c.disconnect() }
    }
}
