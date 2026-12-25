package com.ayar.agent.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.2 parsers: usage limits, context usage, commands, token usage on events and history, v1 revert. */
class UsageApiTest {
    private fun v2(type: String, data: String) = V2EventMapper().map(SseEvent(null, null, """{"id":"e","created":1,"type":"$type","data":$data}"""))

    @Test fun usage_limits_go_and_budgets() {
        val body = """{"location":{"directory":"/p"},"data":{"workspace":{"id":"w","usageURL":"https://opencode.ai/u"},
            "go":{"rolling":{"percent":12.5,"limited":false,"resetsAt":1},"weekly":{"percent":40,"limited":false,"resetsAt":2},"monthly":{"percent":5,"limited":false,"resetsAt":3}},
            "budgets":[{"id":"b1","limit":10,"spent":2.5,"scope":"each","per":"set","coverage":"all","models":[],"vendors":[],"picked":true,"shared":false,"resetsAt":4}]}}"""
        val q = V2Client.parseUsageLimits(body)!!
        assertEquals(listOf("rolling", "weekly", "monthly", "budget:b1"), q.meters.map { it.id })
        assertEquals(25.0, q.meters[3].usedPercent, 1e-9)
        assertEquals("https://opencode.ai/u", q.usageUrl)
        assertNull(V2Client.parseUsageLimits("""{"location":{"directory":"/p"},"data":null}"""))
    }

    @Test fun context_usage_and_commands() {
        val c = V2Client.parseContextUsage("""{"data":{"sessionID":"ses_1","window":{"measured":64000,"limit":128000,"lastOutput":1,"lastReasoning":0}}}""")
        assertEquals(ContextUsage(64000, 128000), c)
        assertNull(V2Client.parseContextUsage("""{"data":{"window":{"measured":1,"limit":0}}}"""))
        assertEquals(listOf(CommandInfo("init", "make AGENTS.md"), CommandInfo("review", null)),
            V2Client.parseCommands("""{"data":[{"name":"init","description":"make AGENTS.md"},{"name":"/review"}]}"""))
        assertEquals(listOf("init"), V2Client.parseCommands("""[{"name":"init","template":"x","hints":[]}]""").map { it.name })
    }

    @Test fun v2_step_ended_carries_tokens_and_compaction_reloads() {
        val u = v2("session.step.ended", """{"sessionID":"ses_1","assistantMessageID":"msg_2","finish":"stop","cost":0.01,
            "tokens":{"input":100,"output":20,"reasoning":5,"cache":{"read":1000,"write":0}}}""").single() as AgentEvent.Usage
        assertEquals(1125L, u.usage.tokens.contextTokens)
        assertTrue(u.accumulate)
        assertEquals(AgentEvent.HistoryChanged("ses_1"), v2("session.compaction.ended", """{"sessionID":"ses_1","reason":"manual","text":"…"}""").single())
    }

    @Test fun v1_message_updated_usage_and_retry_after() {
        val m = V1EventMapper()
        val evs = m.map(SseEvent(null, null, """{"type":"message.updated","properties":{"info":{"id":"msg_2","sessionID":"ses_1","role":"assistant",
            "providerID":"opencode","modelID":"big-pickle","cost":0,"tokens":{"input":5000,"output":300,"reasoning":0,"cache":{"read":0,"write":0}},
            "error":{"name":"APIError","data":{"message":"Too many requests","statusCode":429,"isRetryable":true,"responseHeaders":{"Retry-After":"30"}}}}}}"""))
        val usage = evs[0] as AgentEvent.Usage
        assertEquals("big-pickle", usage.usage.modelId)
        assertEquals(5300L, usage.usage.tokens.contextTokens)
        val fail = evs[1] as AgentEvent.Failed
        assertTrue(fail.error.isQuota)
        assertEquals(30_000L, fail.error.retryAfterMs)
        assertEquals(AgentEvent.HistoryChanged("ses_1"), m.map(SseEvent(null, null, """{"type":"session.compacted","properties":{"sessionID":"ses_1"}}""")).single())
    }

    @Test fun history_usage_model_limits_and_v1_revert_filter() {
        val v1 = """[{"info":{"id":"msg_1","role":"user","sessionID":"s"},"parts":[{"id":"p1","type":"text","text":"a"}]},
            {"info":{"id":"msg_2","role":"assistant","sessionID":"s","providerID":"p","modelID":"m","cost":0.5,"tokens":{"input":1,"output":2,"reasoning":0,"cache":{"read":0,"write":0}}},"parts":[{"id":"p2","type":"text","text":"b"}]},
            {"info":{"id":"msg_3","role":"user","sessionID":"s"},"parts":[{"id":"p3","type":"text","text":"c"}]}]"""
        val all = V1Client.parseMessages(v1)
        assertEquals(3, all.size)
        assertEquals(0.5, (all[1] as HistoryItem.Assistant).usage!!.cost, 1e-9)
        assertEquals(2, V1Client.parseMessages(v1, revertFrom = "msg_3").size)
        val models = V1Client.parseProviders("""{"providers":[{"id":"opencode","name":"OpenCode","models":{"big-pickle":{"id":"big-pickle","name":"Big Pickle","cost":{"input":0,"output":0},"limit":{"context":200000,"output":32000}}}}]}""")
        assertEquals(200_000L, models.single().contextLimit)
        val v2m = V2Client.parseModels("""{"data":[{"id":"m1","providerID":"opencode","name":"M1","type":"chat","limit":{"context":131072,"output":8192},"cost":[]}]}""")
        assertEquals(131_072L, v2m.single().contextLimit)
        val v2h = V2Client.parseMessages("""{"data":[{"id":"msg_9","type":"assistant","time":{"created":1},"agent":"build","model":{"id":"m1","providerID":"opencode"},
            "content":[{"type":"text","text":"x"}],"cost":0,"tokens":{"input":10,"output":1,"reasoning":0,"cache":{"read":0,"write":0}}}]}""")
        assertEquals("m1", (v2h.single() as HistoryItem.Assistant).usage!!.modelId)
    }
}
