package com.ayar.agent.runtime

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

    @Test fun mcpOutputCapsAreSlim() {
        assertTrue(GeneratedScripts.MCP.contains("MAX_OUT = 6000"))
        assertTrue(GeneratedScripts.WIKI.contains("ARMANX_WIKI_LINES:-80"))
        assertTrue(GeneratedScripts.WIKI.contains("cut -c1-300"))
        // schedule schema descriptions were slimmed
        assertFalse(GeneratedScripts.MCP.contains("every night at 23:00 check the free storage"))
    }
}
