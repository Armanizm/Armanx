package com.ayar.agent.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 3.0: the agent loop with a scripted model and fake tools: control flow, approvals, limits, loops, cancellation. */
class AgentLoopTest {
    private fun tc(name: String, vararg kv: Pair<String, Any>) =
        ToolCall("c" + System.nanoTime(), name, JSONObject().apply { kv.forEach { put(it.first, it.second) } })

    /** Plays back replies; records what it was sent. */
    class Script(private val replies: List<ModelReply>, private val delayMs: Long = 0) : AgentModel {
        val seen = ArrayList<JSONArray>(); val toolsSeen = ArrayList<JSONArray?>()
        var i = 0
        override suspend fun complete(messages: JSONArray, tools: JSONArray?): ModelReply {
            seen += messages; toolsSeen += tools
            if (delayMs > 0) delay(delayMs)
            return replies.getOrElse(i++) { replies.last() }
        }
    }

    class Tools(val fail: Boolean = false, val delayMs: Long = 0) : AgentToolRunner {
        val ran = ArrayList<ToolCall>()
        override suspend fun run(call: ToolCall): ToolResult {
            if (delayMs > 0) delay(delayMs)
            ran += call
            return if (fail) ToolResult(false, "boom") else ToolResult(true, "ok:" + call.name + ":" + call.args.toString())
        }
    }

    private val allow = AgentApprover { _, _, _ -> Decision(true) }
    private val tools = AgentTools.available(ToolEnv(setOf("armanx-mem"), python = true))
    private fun cfg(steps: Int = 15, level: ApprovalLevel = ApprovalLevel.SENSITIVE) =
        AgentConfig(maxSteps = steps, stepTimeoutMs = 5_000, toolTimeoutMs = 5_000, ctx = 8192, level = level)

    @Test fun planToolObserveAnswer() = runBlocking {
        val model = Script(listOf(
            ModelReply("Plan: list then answer", calls = listOf(tc("list_dir", "path" to "."))),
            ModelReply("", calls = listOf(tc("read_file", "path" to "a.txt"))),
            ModelReply("دو فایل پیدا شد."),
        ))
        val t = Tools()
        val loop = AgentLoop(model, t, allow, tools, cfg())
        val r = loop.run("sys", emptyList(), "list files")
        assertEquals(StopReason.DONE, r.reason)
        assertEquals("دو فایل پیدا شد.", r.answer)
        assertEquals(2, t.ran.size)
        assertEquals(2, r.steps.size)
        assertEquals(StepStatus.DONE, r.steps[0].status)
        assertEquals("Plan: list then answer", r.steps[0].thought)
        // the third request carried: system, task, assistant+tool, assistant+tool
        val third = model.seen[2]
        assertEquals(6, third.length())
        assertEquals("tool", third.getJSONObject(3).getString("role"))
        assertTrue(third.getJSONObject(2).getJSONArray("tool_calls").getJSONObject(0).getJSONObject("function").getString("arguments").contains("\".\""))
        assertTrue(model.toolsSeen[0]!!.length() > 5)
    }

    @Test fun stepLimitForcesFinalAnswerWithoutTools() = runBlocking {
        val model = Script(listOf(ModelReply("", calls = listOf(tc("run_shell", "command" to "ls")))))
        val r = AgentLoop(model, Tools(), allow, tools, cfg(steps = 3)).run("sys", emptyList(), "x")
        // step 3 sends no tools and a last-step note; the script keeps returning a call, which is ignored → empty text twice → ends
        assertEquals(null, model.toolsSeen[2])
        assertTrue(model.seen[2].toString().contains("last step"))
        assertTrue(r.reason == StopReason.MAX_STEPS || r.reason == StopReason.ERROR)
    }

    @Test fun differentCallsUpToLimit() = runBlocking {
        var n = 0
        val model = object : AgentModel {
            override suspend fun complete(messages: JSONArray, tools: JSONArray?): ModelReply =
                if (tools == null) ModelReply("خلاصه") else ModelReply("", calls = listOf(ToolCall("c${n}", "run_shell", JSONObject().put("command", "echo ${n++}"))))
        }
        val r = AgentLoop(model, Tools(), allow, tools, cfg(steps = 5)).run("s", emptyList(), "t")
        assertEquals(StopReason.DONE, r.reason) // the last step had no tools and answered
        assertEquals(4, r.steps.size)
        assertEquals("خلاصه", r.answer)
    }

    @Test fun repeatedCallIsSkippedThenLoopStops() = runBlocking {
        val model = Script(listOf(ModelReply("", calls = listOf(ToolCall("a", "list_dir", JSONObject().put("path", "x"))))))
        val t = Tools()
        val r = AgentLoop(model, t, allow, tools, cfg()).run("s", emptyList(), "t")
        assertEquals(StopReason.LOOP, r.reason)
        assertEquals(1, t.ran.size)
        assertEquals(StepStatus.SKIPPED, r.steps[1].status)
        assertTrue(r.messages.any { it.optString("content").contains("same arguments") })
    }

    @Test fun consecutiveFailuresStop() = runBlocking {
        var n = 0
        val model = object : AgentModel {
            override suspend fun complete(messages: JSONArray, tools: JSONArray?) =
                ModelReply("", calls = listOf(ToolCall("c$n", "run_shell", JSONObject().put("command", "false ${n++}"))))
        }
        val r = AgentLoop(model, Tools(fail = true), allow, tools, cfg()).run("s", emptyList(), "t")
        assertEquals(StopReason.ERROR, r.reason)
        assertEquals(4, r.steps.size)
    }

    @Test fun malformedAndUnknownCallsGetErrorsBack() = runBlocking {
        val model = Script(listOf(
            ModelReply("", calls = listOf(ToolCall("a", "run_shell", JSONObject().put("_raw", "ls"), "bad json"))),
            ModelReply("", calls = listOf(ToolCall("b", "format_phone", JSONObject()))),
            ModelReply("done"),
        ))
        val t = Tools()
        val r = AgentLoop(model, t, allow, tools, cfg()).run("s", emptyList(), "t")
        assertEquals(StopReason.DONE, r.reason)
        assertTrue(t.ran.isEmpty())
        assertTrue(r.messages.any { it.optString("content").contains("not valid JSON") })
        assertTrue(r.messages.any { it.optString("content").contains("unknown tool 'format_phone'") })
    }

    @Test fun sensitiveCallAsksAndDenialIsReported() = runBlocking {
        val asked = ArrayList<String>()
        val model = Script(listOf(ModelReply("", calls = listOf(tc("run_shell", "command" to "rm -rf /root/x"))), ModelReply("باشه، حذف نکردم.")))
        val t = Tools()
        val r = AgentLoop(model, t, { _, c, risk -> asked += c.name + ":" + risk.reason; Decision(false, reason = "no") }, tools, cfg()).run("s", emptyList(), "t")
        assertEquals(listOf("run_shell:rm"), asked)
        assertTrue(t.ran.isEmpty())
        assertEquals(StepStatus.DENIED, r.steps[0].status)
        assertTrue(r.messages.any { it.optString("content").startsWith("Denied by the user") })
        assertEquals(StopReason.DONE, r.reason)
    }

    @Test fun editedCallRunsTheEditedVersion() = runBlocking {
        val model = Script(listOf(ModelReply("", calls = listOf(tc("delete_path", "path" to "/root/a"))), ModelReply("ok")))
        val t = Tools()
        AgentLoop(model, t, { _, c, _ -> Decision(true, c.copy(args = JSONObject().put("path", "/root/armanx-agent/a"))) }, tools, cfg()).run("s", emptyList(), "t")
        assertEquals("/root/armanx-agent/a", t.ran.single().str("path"))
    }

    @Test fun approvalLevelsDecideWhoIsAsked() = runBlocking {
        for ((level, expectAsks) in listOf(ApprovalLevel.ALWAYS to 1, ApprovalLevel.SENSITIVE to 0, ApprovalLevel.AUTO to 0)) {
            var asks = 0
            val model = Script(listOf(ModelReply("", calls = listOf(tc("write_file", "path" to "n.txt", "content" to "x"), tc("list_dir", "path" to "."))), ModelReply("ok")))
            AgentLoop(model, Tools(), { _, _, _ -> asks++; Decision(true) }, tools, cfg(level = level)).run("s", emptyList(), "t")
            assertEquals(level.name, expectAsks, asks)
        }
        var asks = 0
        val model = Script(listOf(ModelReply("", calls = listOf(tc("delete_path", "path" to "x"))), ModelReply("ok")))
        AgentLoop(model, Tools(), { _, _, _ -> asks++; Decision(true) }, tools, cfg(level = ApprovalLevel.AUTO)).run("s", emptyList(), "t")
        assertEquals(0, asks)
    }

    @Test fun waitingForApprovalCanBeCancelled() = runBlocking {
        val gate = CompletableDeferred<Decision>()
        val model = Script(listOf(ModelReply("", calls = listOf(tc("delete_path", "path" to "x")))))
        val loop = AgentLoop(model, Tools(), { _, _, _ -> gate.await() }, tools, cfg())
        val d = async { loop.run("s", emptyList(), "t") }
        delay(100)
        assertEquals(StepStatus.WAITING, loop.steps.single().status)
        d.cancel()
        try { d.await(); fail("should be cancelled") } catch (_: CancellationException) {}
        assertEquals(StepStatus.FAILED, loop.steps.single().status)
    }

    @Test fun cancellationStopsALongTool() = runBlocking {
        val model = Script(listOf(ModelReply("", calls = listOf(tc("run_shell", "command" to "sleep 100")))))
        val t = Tools(delayMs = 60_000)
        val loop = AgentLoop(model, t, allow, tools, cfg().copy(toolTimeoutMs = 120_000))
        val d = async { loop.run("s", emptyList(), "t") }
        delay(150)
        val t0 = System.currentTimeMillis()
        d.cancel()
        try { d.await() } catch (_: CancellationException) {}
        assertTrue(System.currentTimeMillis() - t0 < 2000)
        assertTrue(t.ran.isEmpty())
    }

    @Test fun modelTimeoutEndsTheRun() = runBlocking {
        val model = Script(listOf(ModelReply("late")), delayMs = 2_000)
        val r = AgentLoop(model, Tools(), allow, tools, cfg().copy(stepTimeoutMs = 200)).run("s", emptyList(), "t")
        assertEquals(StopReason.TIMEOUT, r.reason)
        assertEquals(StepStatus.FAILED, r.steps.single().status)
    }

    @Test fun toolTimeoutIsAnErrorResultNotACrash() = runBlocking {
        val model = Script(listOf(ModelReply("", calls = listOf(tc("run_shell", "command" to "x"))), ModelReply("done")))
        val r = AgentLoop(model, Tools(delayMs = 2_000), allow, tools, cfg().copy(toolTimeoutMs = 200)).run("s", emptyList(), "t")
        assertEquals(StopReason.DONE, r.reason)
        assertEquals(StepStatus.FAILED, r.steps[0].status)
        assertTrue(r.steps[0].result.contains("timed out"))
    }

    @Test fun emptyRepliesGetANudgeThenStop() = runBlocking {
        val model = Script(listOf(ModelReply("")))
        val r = AgentLoop(model, Tools(), allow, tools, cfg()).run("s", emptyList(), "t")
        assertEquals(StopReason.ERROR, r.reason)
        assertTrue(model.seen[1].toString().contains("empty"))
    }

    @Test fun longToolOutputIsCappedInTheConversation() = runBlocking {
        val model = Script(listOf(ModelReply("", calls = listOf(tc("read_file", "path" to "big"))), ModelReply("ok")))
        val big = object : AgentToolRunner { override suspend fun run(call: ToolCall) = ToolResult(true, "y".repeat(100_000)) }
        val r = AgentLoop(model, big, allow, tools, cfg()).run("s", emptyList(), "t")
        val toolMsg = r.messages.first { it.optString("role") == "tool" }.getString("content")
        assertTrue(toolMsg.length <= OutputCap.perStep(8192) + 100)
        assertTrue(toolMsg.contains("chars cut"))
    }

    @Test fun historyAndLoopingTextAreHandled() = runBlocking {
        val loopy = "این یک جمله است. ".repeat(60)
        val model = Script(listOf(ModelReply(loopy)))
        val hist = listOf(JSONObject().put("role", "user").put("content", "قبلی"), JSONObject().put("role", "assistant").put("content", "پاسخ"))
        val r = AgentLoop(model, Tools(), allow, tools, cfg()).run("s", hist, "t")
        assertEquals(4, model.seen[0].length())
        assertTrue(r.answer.length < loopy.length)
        assertFalse(r.answer.isBlank())
    }

    @Test fun stepJsonRoundTrip() {
        val s = AgentStep(3, StepStatus.DENIED, "t", "run_shell", "{}", "r", "rm", 5L, 1200L)
        assertEquals(s, AgentStep.from(s.json()))
        assertEquals(15, AgentConfig.steps(15)); assertEquals(3, AgentConfig.steps(0)); assertEquals(40, AgentConfig.steps(99))
    }
    @Test fun toolCancellationLeavesOnlyWriteAheadCheckpoint() = runBlocking {
        val model = Script(listOf(ModelReply("", calls = listOf(tc("run_shell", "command" to "sleep 100")))))
        val t = Tools(delayMs = 60_000)
        val states = ArrayList<AgentToolCheckpoint.State>()
        val loop = AgentLoop(model, t, allow, tools, cfg().copy(toolTimeoutMs = 120_000),
            checkpoint = { _, _, state, _ -> states += state })
        val d = async { loop.run("s", emptyList(), "t") }
        delay(150)
        d.cancel()
        try { d.await() } catch (_: CancellationException) {}
        assertEquals(listOf(AgentToolCheckpoint.State.STARTED), states)
    }

    @Test fun successfulToolWritesStartedThenSucceeded() = runBlocking {
        val model = Script(listOf(
            ModelReply("", calls = listOf(tc("list_dir", "path" to "."))),
            ModelReply("done")
        ))
        val states = ArrayList<AgentToolCheckpoint.State>()
        val loop = AgentLoop(model, Tools(), allow, tools, cfg(),
            checkpoint = { _, _, state, _ -> states += state })
        val result = loop.run("s", emptyList(), "t")
        assertEquals(StopReason.DONE, result.reason)
        assertEquals(listOf(AgentToolCheckpoint.State.STARTED, AgentToolCheckpoint.State.SUCCEEDED), states)
    }

}
