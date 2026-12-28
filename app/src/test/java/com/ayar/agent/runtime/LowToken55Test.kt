package com.ayar.agent.runtime

import com.ayar.agent.api.ApiException
import com.ayar.agent.api.ErrorClassifier
import com.ayar.agent.api.FailureKind
import com.ayar.agent.chat.FastMode
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 5.5 «کم‌مصرف» core: config caps, lean main agent, slim MCP output. */
class LowToken55Test {
    @Test fun configCapsToolOutputAndCompaction() {
        val o = JSONObject(GuestSetup.opencodeConfig(true))
        val toolOutput = o.getJSONObject("tool_output")
        assertEquals(8192, toolOutput.getInt("max_bytes"))
        assertEquals(400, toolOutput.getInt("max_lines"))
        val compaction = o.getJSONObject("compaction")
        assertEquals(5000, compaction.getJSONObject("keep").getInt("tokens"))
        assertEquals(false, compaction.getBoolean("background"))
        // titles go to the fast free model; the compaction model is not overridden
        assertEquals(GuestSetup.TITLE_MODEL, o.getString("small_model"))
        assertFalse(o.has("agents"))
    }

    @Test fun leanMainAgentHidesRareToolsOnly() {
        val o = JSONObject(GuestSetup.opencodeConfig(true))
        val main = o.getJSONObject("agent").getJSONObject(FastMode.MAIN_AGENT_ID)
        assertEquals("primary", main.getString("mode"))
        assertTrue(main.getBoolean("hidden"))
        val tools = main.getJSONObject("tools")
        for (t in listOf("task", "todowrite", "todoread", "lsp", "codesearch", "skill",
            "armanx_ocr_image", "armanx_transcribe_audio", "armanx_speak_text",
            "armanx_schedule_create", "armanx_schedule_list", "armanx_schedule_delete"))
            assertEquals(t, false, tools.getBoolean(t))
        // core work tools and wiki/memory stay
        for (t in listOf("bash", "read", "edit", "websearch", "armanx_wiki_search", "armanx_memory_search"))
            assertFalse(t, tools.has(t))
        // the fast agent is untouched
        assertTrue(o.getJSONObject("agent").has(FastMode.AGENT_ID))
    }

    @Test fun scheduleAndMediaRequestsNeedFullTools() {
        assertTrue(FastMode.needsFullTools("هر روز صبح ساعت ۸ یادآوری بذار"))
        assertTrue(FastMode.needsFullTools("متن عکس رو بخون"))
        assertTrue(FastMode.needsFullTools("transcribe this audio file"))
        assertFalse(FastMode.needsFullTools("این فایل رو اصلاح کن"))
        assertFalse(FastMode.needsFullTools("یه اپ بساز"))
    }

    @Test fun fastAndMainAgentsSurviveConfigRewrites() {
        // the phone bug: config written before 5.3 (no armanx-fast) must gain both agents on rewrite
        val old = GuestSetup.opencodeConfig(true, """{"agent":{"build":{"mode":"primary"}},"permission":{"bash":"allow"}}""")
        val agents = JSONObject(old).getJSONObject("agent")
        assertTrue(agents.has(FastMode.AGENT_ID))
        assertTrue(agents.has(FastMode.MAIN_AGENT_ID))
        // removing the offline model removes only the offline agents, never fast/main
        val spec = LocalLlm.ProviderSpec(listOf(LocalLlm.DEFAULT_MODEL), 8765, "k", 8192)
        val withLocal = GuestSetup.opencodeConfig(true, null, spec)
        val without = JSONObject(GuestSetup.opencodeConfig(false, withLocal, null)).getJSONObject("agent")
        assertTrue(without.has(FastMode.AGENT_ID))
        assertTrue(without.has(FastMode.MAIN_AGENT_ID))
        assertFalse(without.has(LocalLlm.AGENT_ID))
        assertFalse(without.has(LocalLlm.CHAT_AGENT_ID))
        // a corrupt/foreign existing config still yields both agents
        val rebuilt = JSONObject(GuestSetup.opencodeConfig(true, "not json")).getJSONObject("agent")
        assertTrue(rebuilt.has(FastMode.AGENT_ID))
        assertTrue(rebuilt.has(FastMode.MAIN_AGENT_ID))
    }

    @Test fun agentNotFoundIsRecognisedForFallback() {
        assertTrue(ErrorClassifier.isAgentNotFound(
            ApiException(FailureKind.NOT_FOUND, "Agent not found: \"armanx-fast\"", 404)))
        assertTrue(ErrorClassifier.isAgentNotFound(
            ApiException(FailureKind.SERVER, "agent not found: armanx-main", 500)))
        assertFalse(ErrorClassifier.isAgentNotFound(
            ApiException(FailureKind.NOT_FOUND, "Session not found", 404)))
        assertFalse(ErrorClassifier.isAgentNotFound(
            ApiException(FailureKind.QUOTA, "rate limit", 429)))
    }

    @Test fun mcpOutputCapsAreSlim() {
        assertTrue(GeneratedScripts.MCP.contains("MAX_OUT = 6000"))
        assertTrue(GeneratedScripts.WIKI.contains("ARMANX_WIKI_LINES:-80"))
        assertTrue(GeneratedScripts.WIKI.contains("cut -c1-300"))
        // schedule schema descriptions were slimmed
        assertFalse(GeneratedScripts.MCP.contains("every night at 23:00 check the free storage"))
    }
}
