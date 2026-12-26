package com.ayar.agent.runtime

import org.json.JSONArray
import org.json.JSONObject

/**
 * 4.2 «تارس» (tars.chat, a paid Iranian reseller): an OpenAI-compatible provider for OpenCode. The key is kept
 * encrypted in the app (like the OpenRouter key) and reaches OpenCode only as `TARS_API_KEY` in the server's
 * environment; opencode.json holds `{env:TARS_API_KEY}`, never the key. The model list comes from GET /v1/models (free,
 * only the models the key's plan allows) and the last good list is kept when a refresh fails. Keys expire after 30
 * days: a 401 from a Tars model is shown as «کلید تارس منقضی شده». Pure except [fetchModels]; unit tested in TarsTest.
 */
object Tars {
    const val PROVIDER_ID = "tars"
    const val NAME = "Tars"
    const val BASE_URL = "https://api.tars.chat/v1"
    const val ENV = "TARS_API_KEY"
    const val KEYS_URL = "https://tars.chat"

    data class Model(val id: String, val name: String, val context: Long = 0L)

    /** OpenAI-style `{"data":[{"id":…}]}` (or a bare array) → models, each id once, sorted by id. */
    fun parseModels(body: String): List<Model> {
        val t = body.trim()
        val arr: JSONArray = when {
            t.startsWith("[") -> JSONArray(t)
            else -> JSONObject(t).let { o -> o.optJSONArray("data") ?: o.optJSONArray("models") ?: JSONArray() }
        }
        val out = LinkedHashMap<String, Model>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            if (id.isEmpty() || id in out) continue
            val type = o.optString("type").lowercase()
            if (type.isNotEmpty() && type != "chat" && type != "model" && type != "text") continue // embeddings, images, audio
            val name = o.optString("name").trim().ifEmpty { id }
            val ctx = listOf("context_length", "context_window", "max_context_length").firstNotNullOfOrNull { k -> o.optLong(k, 0L).takeIf { it > 0 } } ?: 0L
            out[id] = Model(id, name, ctx)
        }
        return out.values.sortedBy { it.id.lowercase() }
    }

    /** The cached list as stored in Settings (JSON), and back. */
    fun encode(models: List<Model>): String = JSONArray().apply {
        models.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("context", it.context)) }
    }.toString()

    fun decode(s: String?): List<Model> = runCatching {
        val a = JSONArray(s ?: return emptyList())
        (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { o -> o.optString("id").takeIf { it.isNotBlank() }?.let { Model(it, o.optString("name", it), o.optLong("context", 0L)) } } }
    }.getOrDefault(emptyList())

    /**
     * The `tars` provider in opencode.json: npm `@ai-sdk/openai-compatible`, the base URL, the key from the
     * environment, and the models. No key or no models = the provider is removed.
     */
    fun applyToConfig(o: JSONObject, hasKey: Boolean, models: List<Model>) {
        val providers = o.optJSONObject("provider") ?: JSONObject()
        if (!hasKey || models.isEmpty()) providers.remove(PROVIDER_ID)
        else {
            val m = JSONObject()
            for (x in models) m.put(x.id, JSONObject().put("name", x.name).apply {
                if (x.context > 0) put("limit", JSONObject().put("context", x.context).put("output", minOf(x.context / 4, 32_000L)))
            })
            providers.put(PROVIDER_ID, JSONObject()
                .put("npm", "@ai-sdk/openai-compatible")
                .put("name", NAME)
                .put("options", JSONObject().put("baseURL", BASE_URL).put("apiKey", "{env:$ENV}"))
                .put("models", m))
        }
        if (providers.length() > 0) o.put("provider", providers) else o.remove("provider")
    }

    /** A failure of a Tars model that means the key is wrong or expired (Tars keys last 30 days). */
    fun isKeyError(providerId: String?, status: Int?, message: String?): Boolean {
        if (providerId != PROVIDER_ID) return false
        if (status == 401 || status == 403) return true
        val m = message?.lowercase() ?: return false
        return Regex("""\b401\b|unauthori[sz]ed|could not authenticate|authentication (failed|error)|check your api key|invalid[ _-]?api[ _-]?key|incorrect api key|api key.*(expired|invalid)|token.*expired|key.*expired""").containsMatchIn(m)
    }

    sealed class Fetch {
        data class Ok(val models: List<Model>) : Fetch()
        /** 401/403: the key is wrong or expired. */
        object BadKey : Fetch()
        data class Failed(val why: String) : Fetch()
    }

    /** GET /v1/models with the key (blocking; call off the main thread). The key never appears in what this returns. */
    fun fetchModels(key: String, timeoutMs: Int = 15_000): Fetch = try {
        val c = java.net.URL("$BASE_URL/models").openConnection() as java.net.HttpURLConnection
        c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs
        c.setRequestProperty("Authorization", "Bearer " + key.trim())
        c.setRequestProperty("Accept", "application/json")
        try {
            when (val code = c.responseCode) {
                401, 403 -> Fetch.BadKey
                in 200..299 -> {
                    val list = parseModels(c.inputStream.bufferedReader().use { it.readText() })
                    if (list.isEmpty()) Fetch.Failed("no models") else Fetch.Ok(list)
                }
                else -> Fetch.Failed("HTTP $code")
            }
        } finally { c.disconnect() }
    } catch (e: Exception) {
        Fetch.Failed(e.javaClass.simpleName)
    }
}
