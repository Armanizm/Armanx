package com.ayar.agent.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** SSE framing + event mapping, using payload shapes taken from the OpenAPI documents in docs/. */
class SseAndEventsTest {
    private fun parse(raw: String): List<SseEvent> {
        val out = ArrayList<SseEvent>()
        val p = SseParser { out.add(it) }
        raw.split("\n").forEach { p.feedLine(it) }
        return out
    }

    @Test fun sse_multiline_comments_and_fields() {
        val ev = parse(": ping\n\nid: 7\nevent: message\ndata: {\"a\":\ndata: 1}\n\ndata:x\r\n\r\n")
        assertEquals(2, ev.size)
        assertEquals("7", ev[0].id)
        assertEquals("message", ev[0].event)
        assertEquals("{\"a\":\n1}", ev[0].data)
        assertEquals("x", ev[1].data)
    }

    @Test fun sse_ignores_event_without_data() {
        assertTrue(parse("event: foo\n\n").isEmpty())
    }

    // ---- OpenCode 2 (V2Event: {id, created, type, location, data}) ----
    private val v2 = V2EventMapper()
    private fun v2(type: String, data: String) =
        v2.map(SseEvent("evt_1", type, """{"id":"evt_1","created":1765900000000,"type":"$type","data":$data}"""))

    @Test fun v2_text_delta_and_end() {
        val d = v2("session.text.delta", """{"sessionID":"ses_1","assistantMessageID":"msg_2","ordinal":0,"delta":"سلام "}""")
        assertEquals(listOf(AgentEvent.TextDelta("ses_1", "msg_2", "t0", "سلام ")), d)
        val e = v2("session.text.ended", """{"sessionID":"ses_1","assistantMessageID":"msg_2","ordinal":0,"text":"سلام world"}""")
        assertEquals(AgentEvent.TextSet("ses_1", "msg_2", "t0", "سلام world"), e.single())
    }

    @Test fun v2_reasoning_delta() {
        val d = v2("session.reasoning.delta", """{"sessionID":"ses_1","assistantMessageID":"msg_2","ordinal":1,"delta":"hmm"}""")
        assertEquals(AgentEvent.ReasoningDelta("ses_1", "msg_2", "r1", "hmm"), d.single())
    }

    @Test fun v2_tool_lifecycle() {
        val a = v2("session.tool.input.started", """{"sessionID":"ses_1","assistantMessageID":"msg_2","id":"call_1","name":"bash"}""").single() as AgentEvent.ToolUpdate
        assertEquals("bash", a.name); assertEquals(ToolStatus.PENDING, a.status)
        val b = v2("session.tool.called", """{"sessionID":"ses_1","assistantMessageID":"msg_2","id":"call_1","input":{"command":"ls -la"},"executed":false}""").single() as AgentEvent.ToolUpdate
        assertEquals(ToolStatus.RUNNING, b.status); assertEquals("command: ls -la", b.input)
        val c = v2("session.tool.success", """{"sessionID":"ses_1","assistantMessageID":"msg_2","id":"call_1","content":[{"type":"text","text":"a.txt\nb.txt"}],"executed":true}""").single() as AgentEvent.ToolUpdate
        assertEquals(ToolStatus.COMPLETED, c.status); assertEquals("a.txt\nb.txt", c.output)
        val f = v2("session.tool.failed", """{"sessionID":"ses_1","assistantMessageID":"msg_2","id":"call_1","error":{"type":"ToolError","message":"denied"},"executed":true}""").single() as AgentEvent.ToolUpdate
        assertEquals(ToolStatus.ERROR, f.status); assertEquals("denied", f.output)
    }

    @Test fun v2_execution_states() {
        assertEquals(AgentEvent.Busy("ses_1"), v2("session.execution.started", """{"sessionID":"ses_1"}""").single())
        assertEquals(AgentEvent.Idle("ses_1"), v2("session.execution.succeeded", """{"sessionID":"ses_1"}""").single())
        assertEquals(AgentEvent.Idle("ses_1", true), v2("session.execution.interrupted", """{"sessionID":"ses_1","reason":"user"}""").single())
        val failed = v2("session.execution.failed", """{"sessionID":"ses_1","error":{"type":"RateLimitError","message":"Rate limit exceeded","status":429}}""")
        assertEquals(2, failed.size)
        val err = (failed[0] as AgentEvent.Failed).error
        assertEquals("Rate limit exceeded", err.message); assertEquals(429, err.status); assertTrue(err.isQuota)
        assertEquals(AgentEvent.Idle("ses_1"), failed[1])
    }

    @Test fun v2_status_retry_and_permission() {
        val r = v2("session.status", """{"sessionID":"ses_1","status":{"type":"retry","attempt":2,"message":"overloaded"}}""").single()
        assertEquals(AgentEvent.Retry("ses_1", "overloaded"), r)
        val p = v2("permission.asked", """{"id":"per_1","sessionID":"ses_1","action":"bash","resources":["rm -rf build"],"message":"Run command?"}""").single() as AgentEvent.PermissionAsked
        assertEquals(PermissionReq("per_1", "ses_1", "bash", listOf("rm -rf build"), "Run command?"), p.request)
        assertEquals(AgentEvent.PermissionReplied("ses_1", "per_1"), v2("permission.replied", """{"sessionID":"ses_1","requestID":"per_1","reply":"once"}""").single())
    }

    @Test fun v2_rename_and_unknown() {
        assertEquals(AgentEvent.Renamed("ses_1", "پروژه"), v2("session.renamed", """{"sessionID":"ses_1","title":"پروژه"}""").single())
        assertTrue(v2("pty.created", "{}").isEmpty())
        assertTrue(v2.map(SseEvent(null, null, "not json")).isEmpty())
    }

    // ---- OpenCode 1 ({type, properties}) ----
    private fun v1(m: V1EventMapper, type: String, props: String) = m.map(SseEvent(null, null, """{"type":"$type","properties":$props}"""))

    @Test fun v1_parts_and_deltas() {
        val m = V1EventMapper()
        val up = v1(m, "message.part.updated", """{"sessionID":"ses_1","time":1,"part":{"id":"prt_1","sessionID":"ses_1","messageID":"msg_2","type":"text","text":"Hi"}}""")
        assertEquals(AgentEvent.TextSet("ses_1", "msg_2", "prt_1", "Hi"), up.single())
        val d = v1(m, "message.part.delta", """{"sessionID":"ses_1","messageID":"msg_2","partID":"prt_1","field":"text","delta":" there"}""")
        assertEquals(AgentEvent.TextDelta("ses_1", "msg_2", "prt_1", " there"), d.single())
        v1(m, "message.part.updated", """{"sessionID":"ses_1","time":1,"part":{"id":"prt_r","sessionID":"ses_1","messageID":"msg_2","type":"reasoning","text":"","time":{"start":1}}}""")
        val rd = v1(m, "message.part.delta", """{"sessionID":"ses_1","messageID":"msg_2","partID":"prt_r","field":"text","delta":"think"}""")
        assertEquals(AgentEvent.ReasoningDelta("ses_1", "msg_2", "prt_r", "think"), rd.single())
    }

    @Test fun v1_user_parts_are_not_assistant_text() {
        val m = V1EventMapper()
        v1(m, "message.updated", """{"sessionID":"ses_1","info":{"id":"msg_u","sessionID":"ses_1","role":"user","time":{"created":1}}}""")
        assertTrue(v1(m, "message.part.updated", """{"sessionID":"ses_1","time":1,"part":{"id":"prt_u","sessionID":"ses_1","messageID":"msg_u","type":"text","text":"my prompt"}}""").isEmpty())
    }

    @Test fun v1_tool_part() {
        val m = V1EventMapper()
        val t = v1(m, "message.part.updated", """{"sessionID":"ses_1","time":1,"part":{"id":"prt_t","sessionID":"ses_1","messageID":"msg_2","type":"tool","callID":"call_9","tool":"read","state":{"status":"completed","input":{"filePath":"/a/b.kt"},"output":"file body","title":"b.kt","metadata":{},"time":{"start":1,"end":2}}}}""").single() as AgentEvent.ToolUpdate
        assertEquals("call_9", t.callId); assertEquals("read", t.name); assertEquals(ToolStatus.COMPLETED, t.status)
        assertEquals("filePath: /a/b.kt", t.input); assertEquals("file body", t.output)
    }

    @Test fun v1_status_error_permission() {
        val m = V1EventMapper()
        assertEquals(AgentEvent.Busy("ses_1"), v1(m, "session.status", """{"sessionID":"ses_1","status":{"type":"busy"}}""").single())
        assertEquals(AgentEvent.Idle("ses_1"), v1(m, "session.idle", """{"sessionID":"ses_1"}""").single())
        val e = v1(m, "session.error", """{"sessionID":"ses_1","error":{"name":"APIError","data":{"message":"You exceeded your current quota","statusCode":429,"isRetryable":false}}}""").single() as AgentEvent.Failed
        assertTrue(e.error.isQuota); assertEquals("You exceeded your current quota", e.error.message)
        assertEquals(AgentEvent.Idle("ses_1", true), v1(m, "session.error", """{"sessionID":"ses_1","error":{"name":"MessageAbortedError","data":{"message":"aborted"}}}""").single())
        val p = v1(m, "permission.asked", """{"id":"per_1","sessionID":"ses_1","permission":"edit","patterns":["src/**"],"metadata":{},"always":["src/**"]}""").single() as AgentEvent.PermissionAsked
        assertEquals("edit", p.request.action); assertEquals(listOf("src/**"), p.request.resources)
        val old = v1(m, "permission.updated", """{"id":"per_2","sessionID":"ses_1","type":"bash","pattern":"git push","title":"Run git push"}""").single() as AgentEvent.PermissionAsked
        assertEquals(listOf("git push"), old.request.resources); assertEquals("Run git push", old.request.message)
    }

    @Test fun v1_global_event_wrapper() {
        val m = V1EventMapper()
        val ev = m.map(SseEvent(null, null, """{"directory":"/p","payload":{"type":"session.idle","properties":{"sessionID":"ses_9"}}}"""))
        assertEquals(AgentEvent.Idle("ses_9"), ev.single())
    }
}
