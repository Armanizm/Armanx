package com.ayar.agent.runtime

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.2: Tars (tars.chat) as an OpenCode provider: model list parsing, config shape, key in env only, 401 detection. */
class TarsTest {
    private val body = """{"object":"list","data":[
        {"id":"gpt-5-mini","object":"model","owned_by":"openai"},
        {"id":"claude-sonnet-4.5","object":"model","name":"Claude Sonnet 4.5","context_length":200000},
        {"id":"text-embedding-3-small","object":"model","type":"embedding"},
        {"id":"gpt-5-mini","object":"model"}]}"""

    @Test fun parses_openai_model_lists() {
        val l = Tars.parseModels(body)
        assertEquals(listOf("claude-sonnet-4.5", "gpt-5-mini"), l.map { it.id })
        assertEquals("Claude Sonnet 4.5", l[0].name)
        assertEquals(200_000L, l[0].context)
        assertEquals("gpt-5-mini", l[1].name)
        assertEquals(1, Tars.parseModels("""[{"id":"a"}]""").size)
        assertTrue(Tars.parseModels("""{"data":[]}""").isEmpty())
    }

    @Test fun cache_round_trips_and_survives_garbage() {
        val l = Tars.parseModels(body)
        assertEquals(l, Tars.decode(Tars.encode(l)))
        assertTrue(Tars.decode("not json").isEmpty())
        assertTrue(Tars.decode(null).isEmpty())
    }

    @Test fun config_has_the_provider_with_the_key_from_env_only() {
        val cfg = JSONObject(GuestSetup.opencodeConfig(false, null, null, Tars.parseModels(body), tarsKey = true))
        val p = cfg.getJSONObject("provider").getJSONObject("tars")
        assertEquals("@ai-sdk/openai-compatible", p.getString("npm"))
        assertEquals("Tars", p.getString("name"))
        assertEquals("https://api.tars.chat/v1", p.getJSONObject("options").getString("baseURL"))
        assertEquals("{env:TARS_API_KEY}", p.getJSONObject("options").getString("apiKey"))
        assertTrue(p.getJSONObject("models").has("gpt-5-mini"))
        assertEquals(200_000, p.getJSONObject("models").getJSONObject("claude-sonnet-4.5").getJSONObject("limit").getInt("context"))
    }

    @Test fun no_key_or_no_models_removes_the_provider_and_keeps_others() {
        val withTars = GuestSetup.opencodeConfig(false, null, null, Tars.parseModels(body), tarsKey = true)
        val off = JSONObject(GuestSetup.opencodeConfig(false, withTars, null, Tars.parseModels(body), tarsKey = false))
        assertNull(off.optJSONObject("provider")?.optJSONObject("tars"))
        val other = JSONObject().put("provider", JSONObject().put("mine", JSONObject().put("name", "x"))).toString()
        val kept = JSONObject(GuestSetup.opencodeConfig(false, other, null, emptyList(), tarsKey = true))
        assertTrue(kept.getJSONObject("provider").has("mine"))
        assertFalse(kept.getJSONObject("provider").has("tars"))
    }

    @Test fun key_goes_to_the_server_environment_and_is_redacted() {
        val env = GuestSetup.serveEnv("pw", "", "tk-secret-123")
        assertEquals("tk-secret-123", env["TARS_API_KEY"])
        assertFalse(GuestSetup.serveEnv("pw").containsKey("TARS_API_KEY"))
        val shown = ProotCommand.redact(listOf("env", "TARS_API_KEY=tk-secret-123", "opencode"))
        assertFalse(shown, shown.contains("tk-secret-123"))
    }

    @Test fun expired_key_errors_are_recognised_only_for_tars() {
        assertTrue(Tars.isKeyError("tars", 401, "whatever"))
        // the exact text OpenCode 2.6.7 gave for a dummy key against api.tars.chat (sandbox, 2026-12-27)
        assertTrue(Tars.isKeyError("tars", null, "Tars could not authenticate this request. Check your API key or sign in again."))
        assertTrue(Tars.isKeyError("tars", null, "Incorrect API key provided"))
        assertTrue(Tars.isKeyError("tars", null, "AI_APICallError: Unauthorized"))
        assertTrue(Tars.isKeyError("tars", 400, "Your API key has expired"))
        assertFalse(Tars.isKeyError("tars", 429, "rate limit"))
        assertFalse(Tars.isKeyError("openrouter", 401, "Unauthorized"))
        assertFalse(Tars.isKeyError(null, 401, null))
    }
}
