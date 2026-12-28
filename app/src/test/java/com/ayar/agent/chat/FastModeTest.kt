package com.ayar.agent.chat

import com.ayar.agent.runtime.GuestSetup
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 5.3 «پاسخ سریع»: plain conversation routes to the light agent, real work stays on the full one. */
class FastModeTest {
    private fun route(t: String) = FastMode.route(t)

    @Test fun chatAndOpinionGoFast() {
        // the message that used to take 2–3 minutes: a comparison with scores
        assertEquals(FastMode.Route.FAST, route("میخوام برام یه مقایسه از میوز و هارک انجام بدی و بگی برتری هر کدوم چیه و از ۱ تا ۱۰ نمره بدی"))
        assertEquals(FastMode.Route.FAST, route("سلام نوا، خوبی؟"))
        assertEquals(FastMode.Route.FAST, route("به نظرت کدوم گوشی بهتره؟"))
        assertEquals(FastMode.Route.FAST, route("what do you think about owls?"))
        assertEquals(FastMode.Route.FAST, route("یادت باشه که من جغد دوست دارم"))
    }

    @Test fun realWorkStaysFull() {
        assertEquals(FastMode.Route.FULL, route("یه اپ بساز که یادداشت نگه داره"))
        assertEquals(FastMode.Route.FULL, route("این فایل رو اصلاح کن"))
        assertEquals(FastMode.Route.FULL, route("fix the bug in MainActivity"))
        assertEquals(FastMode.Route.FULL, route("run the tests and commit"))
        assertEquals(FastMode.Route.FULL, route("هر روز صبح ساعت ۸ یادآوری بذار"))
        assertEquals(FastMode.Route.FULL, route("این لینک رو بخون https://example.com/page"))
        assertEquals(FastMode.Route.FULL, route("x".repeat(FastMode.MAX_FAST_CHARS + 1)))
    }

    @Test fun attachmentsProjectsAndUserPickStayFull() {
        assertEquals(FastMode.Route.FULL, FastMode.route("این عکس چیه؟", hasAttachments = true))
        assertEquals(FastMode.Route.FULL, FastMode.route("سلام", inProject = true))
        assertEquals(FastMode.Route.FULL, FastMode.route("سلام", userPickedAgent = true))
        assertEquals(FastMode.Route.FULL, route("  "))
    }

    @Test fun fastAgentIsInTheOpenCodeConfig() {
        val o = JSONObject(GuestSetup.opencodeConfig(true))
        val fast = o.getJSONObject("agent").getJSONObject(FastMode.AGENT_ID)
        assertEquals("primary", fast.getString("mode"))
        val tools = fast.getJSONObject("tools")
        // web stays, everything else is off — including the Armanx MCP tools
        assertFalse(tools.has("websearch"))
        assertFalse(tools.has("webfetch"))
        assertEquals(false, tools.getBoolean("bash"))
        assertEquals(false, tools.getBoolean("edit"))
        assertEquals(false, tools.getBoolean("armanx_memory_search"))
        // the search rule rides in the prompt: web for current/uncertain only, never for opinion/comparison
        val prompt = fast.getString("prompt")
        assertTrue(prompt.contains("اطلاعات روز"))
        assertTrue(prompt.contains("مقایسه"))
        // and in the full agent's global instructions too
        assertTrue(GuestSetup.AGENTS_MD.contains("search the web only for current information"))
    }

    @Test fun fastAgentSurvivesConfigRewriteWithLocalModel() {
        val spec = com.ayar.agent.runtime.LocalLlm.ProviderSpec(
            listOf(com.ayar.agent.runtime.LocalLlm.DEFAULT_MODEL), 8765, "k", 8192)
        val with = GuestSetup.opencodeConfig(true, null, spec)
        val agents = JSONObject(with).getJSONObject("agent")
        assertTrue(agents.has(FastMode.AGENT_ID))
        assertTrue(agents.has(com.ayar.agent.runtime.LocalLlm.AGENT_ID))
        // rewriting without the local model keeps the fast agent, drops the offline ones
        val without = JSONObject(GuestSetup.opencodeConfig(false, with, null)).getJSONObject("agent")
        assertTrue(without.has(FastMode.AGENT_ID))
        assertFalse(without.has(com.ayar.agent.runtime.LocalLlm.AGENT_ID))
    }
}
