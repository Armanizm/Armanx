package com.ayar.agent.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.1: responses recorded from a real OpenCode 2.6.7 server (`opencode serve`, linux-arm64 npm build
 * `@opencode/cli-linux-arm64`, 2026-12-26) with a free model (big-pickle): models, agents, sessions, a chat with a
 * shell tool call, and the `/api/event` stream. They must parse into what the app shows.
 */
class OpenCode2LiveTest {
    private fun res(name: String): String =
        javaClass.getResource("/oc2/$name")?.readText() ?: error("missing fixture $name")

    @Test fun modelsParseAndDefaultIsFreeOnline() {
        val list = V2Client.parseModels(res("models.json"))
        assertTrue(list.size >= 9)
        assertTrue(list.any { it.providerId == "opencode" && it.modelId == "big-pickle" && it.free })
        val d = V2Client.pickFreeDefault(list)!!
        assertEquals("opencode", d.providerId)
        assertEquals("big-pickle", d.modelId) // verified to answer with OpenCode 2.6.7
        assertTrue(list.first().free) // free models first in the picker
    }

    @Test fun defaultNeverTheOnPhoneModel() {
        val list = V2Client.parseModels(res("models.json")).filter { it.providerId != "opencode" }
        assertNull(V2Client.pickFreeDefault(list.filter { it.providerId == com.ayar.agent.runtime.LocalLlm.PROVIDER_ID }))
    }

    @Test fun openRouterOnlyFreeAndBackupIsTheFreeRouter() {
        val body = """{"data":[
            {"id":"openrouter/free","providerID":"openrouter","type":"chat","name":"Free Models Router","cost":[{"input":0,"output":0}]},
            {"id":"z-ai/glm-5.3:free","providerID":"openrouter","type":"chat","name":"GLM 5.3 (free)","cost":[{"input":0,"output":0}]},
            {"id":"openai/gpt-5.4","providerID":"openrouter","type":"chat","name":"GPT-5.4","cost":[{"input":2.5,"output":10}]},
            {"id":"big-pickle","providerID":"opencode","type":"chat","name":"Big Pickle","cost":[{"input":0,"output":0}]}]}"""
        val list = V2Client.parseModels(body)
        assertEquals(3, list.size) // the paid OpenRouter model is hidden
        assertEquals("openrouter/free", V2Client.openRouterBackup(list)!!.modelId)
        assertEquals("big-pickle", V2Client.pickFreeDefault(list)!!.modelId)
        assertNull(V2Client.openRouterBackup(list.filter { it.providerId != "openrouter" }))
    }

    @Test fun agentsSkipHiddenAndSubagents() {
        val ids = V2Client.parseAgents(res("agents.json")).map { it.id }
        assertTrue("build" in ids)
        assertTrue("plan" in ids)
        assertTrue("general" !in ids && "title" !in ids && "compaction" !in ids)
    }

    @Test fun sessionsCarryTheirFolder() {
        val s = V2Client.parseSessions(res("sessions.json"))
        assertTrue(s.isNotEmpty())
        assertTrue(s.all { it.directory == "/tmp/oc2home/projects" && it.updated > 0 })
    }

    @Test fun messagesWithShellTool() {
        val h = V2Client.parseMessages(res("messages.json"))
        val users = h.filterIsInstance<HistoryItem.User>()
        assertTrue(users.any { it.text.contains("hello armanx") })
        val blocks = h.filterIsInstance<HistoryItem.Assistant>().flatMap { it.blocks }
        val tool = blocks.filterIsInstance<Block.Tool>().first()
        assertEquals("shell", tool.name)
        assertEquals(ToolStatus.COMPLETED, tool.status)
        assertTrue(tool.output!!.contains("armanx-ok"))
        assertTrue(blocks.filterIsInstance<Block.Text>().any { it.text == "hello armanx" })
    }

    @Test fun liveEventStreamMaps() {
        val events = ArrayList<AgentEvent>()
        val m = V2EventMapper()
        val p = SseParser { events.addAll(m.map(it)) }
        res("events.txt").lines().forEach { p.feedLine(it) }
        assertTrue(events.any { it is AgentEvent.Connected })
        assertTrue(events.any { it is AgentEvent.Busy })
        assertTrue(events.any { it is AgentEvent.Idle })
        assertTrue(events.any { it is AgentEvent.TextSet && it.text == "hello armanx" })
        val text = events.filterIsInstance<AgentEvent.TextDelta>().filter { it.partKey == "t0" }.joinToString("") { it.delta }
        assertTrue(text.contains("hello armanx"))
        val tools = events.filterIsInstance<AgentEvent.ToolUpdate>()
        // v2 names the tool on the earlier "pending" event; the "running" update may come without a name
        assertTrue(tools.any { it.status == ToolStatus.PENDING && it.name == "shell" })
        assertTrue(tools.any { it.status == ToolStatus.RUNNING })
        assertTrue(tools.any { it.status == ToolStatus.COMPLETED && it.output?.contains("armanx-ok") == true })
        assertNotNull(events.filterIsInstance<AgentEvent.Usage>().firstOrNull())
    }
}
