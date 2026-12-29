package com.ayar.agent.runtime

import org.json.JSONArray
import org.json.JSONObject

/**
 * 5.8 «مرکز ارائه‌دهنده‌های رایگان»: Google Gemini, Groq, Cloudflare Workers AI, Z.ai, NVIDIA NIM, Cohere, SambaNova, Kilo Gateway, FreeModel and Requesty as OpenAI-compatible
 * OpenCode providers, beside OpenRouter, Tars and OpenCode's own free models. Keys live encrypted in Settings and
 * reach OpenCode only through the server environment (`{env:…}` in opencode.json, never the key itself) — the same
 * pattern as Tars/OpenRouter. Model ids checked 2026-12-28; each provider also accepts one user-typed extra model
 * id, because free catalogues rotate. Pure except [testConnection]; unit-tested in FreeProvidersTest.
 */
object FreeProviders {
    data class Model(val id: String, val name: String, val context: Long, val output: Long = 32_000L)

    enum class Provider(
        val id: String,
        val displayName: String,
        val env: String,
        val baseUrl: String,
        val keysUrl: String,
        val models: List<Model>,
        val needsAccountId: Boolean = false,
        val keyOptional: Boolean = false,
    ) {
        GEMINI(
            "gemini-free", "Google Gemini", "GEMINI_API_KEY",
            "https://generativelanguage.googleapis.com/v1beta/openai",
            "https://aistudio.google.com/apikey",
            listOf(
                Model("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite (Free)", 1_000_000),
                Model("gemini-3.8-flash", "Gemini 3.8 Flash (Free)", 1_000_000),
                Model("gemini-4-hydrogen", "Gemini 4 Hydrogen (Free)", 1_000_000),
                Model("gemma-4-31b-it", "Gemma 4 31B (Free)", 256_000),
            ),
        ),
        GROQ(
            "groq-free", "Groq", "GROQ_API_KEY",
            "https://api.groq.com/openai/v1",
            "https://console.groq.com/keys",
            listOf(
                Model("openai/gpt-oss-120b", "GPT-OSS 120B (Free)", 131_072, 32_000),
                Model("openai/gpt-oss-20b", "GPT-OSS 20B (Free)", 131_072, 32_000),
                Model("qwen/qwen3.8-27b", "Qwen 3.8 27B (Free)", 131_072, 16_384),
            ),
        ),
        CLOUDFLARE(
            "cloudflare-free", "Cloudflare Workers AI", "CLOUDFLARE_API_TOKEN",
            "https://api.cloudflare.com/client/v4/accounts/{account}/ai/v1",
            "https://dash.cloudflare.com/?to=/:account/ai/workers-ai",
            listOf(
                Model("@cf/openai/gpt-oss-20b", "GPT-OSS 20B (Free)", 128_000, 32_000),
                Model("@cf/openai/gpt-oss-120b", "GPT-OSS 120B (Free)", 128_000, 32_000),
                Model("@cf/google/gemma-4-26b-a4b-it", "Gemma 4 26B (Free)", 256_000, 32_000),
                Model("@cf/qwen/qwen3.8-27b", "Qwen 3.8 27B (Free)", 262_144, 32_000),
            ),
            needsAccountId = true,
        ),
        ZAI(
            "zai-free", "Z.ai", "ZAI_API_KEY",
            "https://api.z.ai/api/paas/v4",
            "https://z.ai/manage-apikey/apikey-list",
            listOf(
                Model("glm-4.7-flash", "GLM-4.7-Flash (Free)", 200_000),
                Model("glm-4.5-flash", "GLM-4.5-Flash (Free)", 128_000),
                Model("glm-4.6v-flash", "GLM-4.6V-Flash (Free)", 128_000),
            ),
        ),
        NVIDIA(
            "nvidia-free", "NVIDIA NIM", "NVIDIA_NIM_API_KEY",
            "https://integrate.api.nvidia.com/v1",
            "https://build.nvidia.com",
            listOf(
                Model("deepseek-ai/deepseek-v4.1-flash", "DeepSeek V4.1 Flash (Free)", 200_000),
                Model("z-ai/glm-5.3-flash", "GLM-5.3-Flash (Free)", 200_000),
                Model("nvidia/nemotron-3.5-lightning-30b-a3b", "Nemotron 3.5 Lightning (Free)", 128_000),
                Model("google/gemma-4-31b-it", "Gemma 4 31B (Free)", 256_000),
                Model("openai/gpt-oss-20b", "GPT-OSS 20B (Free)", 128_000),
            ),
        ),
        COHERE(
            "cohere-free", "Cohere", "COHERE_API_KEY",
            "https://api.cohere.ai/compatibility/v1",
            "https://dashboard.cohere.com/api-keys",
            listOf(
                Model("command-a-plus-05-2026", "Command A+ (Free trial)", 128_000),
                Model("command-r7b-12-2024", "Command R7B (Free trial)", 128_000, 4_096),
            ),
        ),
        SAMBANOVA(
            "sambanova-free", "SambaNova Cloud", "SAMBANOVA_API_KEY",
            "https://api.sambanova.ai/v1",
            "https://cloud.sambanova.ai/apis",
            listOf(
                Model("gpt-oss-120b", "GPT-OSS 120B (Free)", 128_000),
                Model("gemma-4-31B-it", "Gemma 4 31B (Free)", 128_000),
            ),
        ),
        KILO(
            "kilo-free", "Kilo Gateway", "KILO_API_KEY",
            "https://ai-gateway.kilo.ai/api/v1",
            "https://kilo.ai",
            listOf(
                Model("kilo-auto/free", "Kilo Auto (Free)", 256_000),
                Model("nvidia/nemotron-3.5-lightning:free", "Nemotron 3.5 Lightning (Free)", 1_000_000),
                Model("nvidia/nemotron-3-ultra-550b-a55b:free", "Nemotron 3 Ultra (Free)", 1_000_000),
                Model("recursive/flint-v1.1:free", "Flint 1.1 (Free)", 262_144),
                Model("upstage/solar-mini-4-5-free", "Solar Mini 4.5 (Free)", 524_288),
            ),
            keyOptional = true,
        ),
        FREEMODEL(
            "freemodel-free", "FreeModel", "FREEMODEL_API_KEY",
            "https://freemodel.in/v1",
            "https://freemodel.in/register",
            listOf(
                // 5.26: GLM first — the probe uses the first model and DeepSeek is slow on FreeModel
                // (about 15 s to first token, 503 when busy) while GLM answers in about 3 s
                Model("glm-5.3-flash", "GLM-5.3 Flash (Free)", 1_000_000),
                Model("deepseek-v4.1-flash-1017", "DeepSeek V4.1 Flash (Free)", 1_000_000),
                Model("gpt-6-luna", "GPT-6 Luna (Free)", 1_000_000),
                Model("grok-4.7", "Grok 4.7 (Free)", 128_000),
                Model("gpt-6.2-astra", "GPT-6.2 Astra (Free)", 128_000),
            ),
        ),
        REQUESTY(
            "requesty-free", "Requesty", "REQUESTY_API_KEY",
            "https://router.requesty.ai/v1",
            "https://app.requesty.ai",
            listOf(
                Model("google/gemma-4-31b-it", "Gemma 4 31B (Free)", 262_144),
                Model("nvidia/nemotron-3-ultra-550b-a55b", "Nemotron 3 Ultra (Free)", 1_000_000),
                Model("nvidia/nemotron-3.5-lightning-30b-a3b", "Nemotron 3.5 Lightning (Free)", 262_144),
                Model("nvidia/nemotron-3-nano-omni-30b-a3b-reasoning", "Nemotron 3 Nano Omni (Free)", 131_072),
            ),
        );

        fun baseUrl(accountId: String): String = baseUrl.replace("{account}", accountId.trim())
        fun modelsWith(custom: String?): List<Model> {
            val c = custom?.trim().orEmpty()
            if (c.isEmpty() || models.any { it.id == c }) return models
            return models + Model(c, "$c (Free)", 128_000)
        }
    }

    /** One provider's saved state: key present, Cloudflare account id, optional extra model id. */
    data class Saved(val hasKey: Boolean, val accountId: String = "", val customModel: String = "") {
        fun active(p: Provider): Boolean = (hasKey || p.keyOptional) && (!p.needsAccountId || accountId.isNotBlank())
    }

    fun byId(id: String?): Provider? = Provider.entries.firstOrNull { it.id == id }

    /**
     * Writes/removes the free providers in opencode.json. Only active providers (key saved; Cloudflare also needs
     * its account id) are present. The key itself never enters the file: `{env:…}` only. A provider dropped from
     * the catalogue (5.11) leaves an existing config too: app-managed ids end in "-free", so any such id that is
     * no longer in [Provider] is pruned instead of being carried over with its saved key reference.
     */
    fun applyToConfig(o: JSONObject, saved: Map<Provider, Saved>) {
        val providers = o.optJSONObject("provider") ?: JSONObject()
        val known = Provider.entries.map { it.id }.toSet()
        providers.keys().asSequence().filter { it.endsWith("-free") && it !in known }.toList()
            .forEach { providers.remove(it) }
        for (p in Provider.entries) {
            val s = saved[p]
            if (s == null || !s.active(p)) { providers.remove(p.id); continue }
            val m = JSONObject()
            for (x in p.modelsWith(s.customModel)) m.put(x.id, JSONObject().put("name", x.name)
                .put("limit", JSONObject().put("context", x.context).put("output", x.output)))
            val options = JSONObject().put("baseURL", p.baseUrl(s.accountId))
            if (s.hasKey) options.put("apiKey", "{env:${p.env}}")
            providers.put(p.id, JSONObject()
                .put("npm", "@ai-sdk/openai-compatible")
                .put("name", p.displayName)
                .put("options", options)
                .put("models", m))
        }
        if (providers.length() > 0) o.put("provider", providers) else o.remove("provider")
    }

    sealed class Test {
        object Ok : Test()
        object BadKey : Test()
        object Quota : Test()
        /** 5.26: HTTP 503 — the provider is busy right now; the key is not broken, try again later. */
        object Busy : Test()
        data class Failed(val why: String) : Test()
    }

    /** The light probe body: one token from the provider's first (or custom) model. */
    fun probeBody(p: Provider, customModel: String?): String {
        val model = p.modelsWith(customModel).first().id
        return JSONObject().put("model", model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "ping")))
            .put("max_tokens", 1).toString()
    }

    fun classify(status: Int): Test = when (status) {
        in 200..299 -> Test.Ok
        401, 403 -> Test.BadKey
        402, 429 -> Test.Quota
        503 -> Test.Busy
        else -> Test.Failed("HTTP $status")
    }

    /** A probe's verdict and how long the provider took to answer (5.14 health check). */
    data class Probe(val test: Test, val latencyMs: Long)

    /**
     * «آزمایش اتصال»: one 1-token chat completion. Blocking; call off the main thread. The key never appears in
     * what this returns or in any log.
     */
    fun testConnection(p: Provider, key: String, accountId: String = "", customModel: String? = null, timeoutMs: Int = 15_000): Test =
        probe(p, key, accountId, customModel, timeoutMs).test

    /** [testConnection] with the response time measured, for the 5.14 health check. */
    fun probe(p: Provider, key: String, accountId: String = "", customModel: String? = null, timeoutMs: Int = 15_000): Probe {
        val started = System.nanoTime()
        val test = probeOnce(p, key, accountId, customModel, timeoutMs)
        return Probe(test, (System.nanoTime() - started) / 1_000_000L)
    }

    private fun probeOnce(p: Provider, key: String, accountId: String, customModel: String?, timeoutMs: Int): Test {
        if (key.isBlank() && !p.keyOptional) return Test.BadKey
        if (p.needsAccountId && accountId.isBlank()) return Test.Failed("account id missing")
        return try {
            val c = java.net.URL(p.baseUrl(accountId) + "/chat/completions").openConnection() as java.net.HttpURLConnection
            c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs
            c.requestMethod = "POST"
            if (key.isNotBlank()) c.setRequestProperty("Authorization", "Bearer " + key.trim())
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept", "application/json")
            c.doOutput = true
            try {
                c.outputStream.use { it.write(probeBody(p, customModel).toByteArray(Charsets.UTF_8)) }
                val code = c.responseCode
                runCatching { (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } }
                classify(code)
            } finally { c.disconnect() }
        } catch (e: Exception) {
            Test.Failed(e.javaClass.simpleName)
        }
    }
}
