package com.ayar.agent.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

/** The model behind the agent (llama-server in the app; a fake in tests). */
interface AgentModel {
    suspend fun complete(messages: JSONArray, tools: JSONArray?): ModelReply
}

data class ToolResult(val ok: Boolean, val output: String)

/** Runs tools (proot + file manager in the app; a fake in tests). */
interface AgentToolRunner {
    suspend fun run(call: ToolCall): ToolResult
    fun inWorkspace(path: String): Boolean = AgentPaths.under(path, AgentPaths.WORKSPACE)
    fun exists(path: String): Boolean = false
    /** 3.4: the text of a skill script inside the Linux (null = unknown → the call asks). */
    fun skillScript(guestPath: String): String? = null
    /** 3.4: what a call would change (edit_file's diff) for the approval card; null = nothing to show. */
    fun preview(call: ToolCall): String? = null
}

data class Decision(val allow: Boolean, val edited: ToolCall? = null, val reason: String = "")

fun interface AgentApprover {
    suspend fun approve(step: AgentStep, call: ToolCall, risk: Risk): Decision
}

enum class StepStatus { THINKING, WAITING, RUNNING, DONE, FAILED, DENIED, SKIPPED }

/** One card in the chat: a model turn and (usually) one tool call with its result. */
data class AgentStep(
    val index: Int,
    var status: StepStatus = StepStatus.THINKING,
    var thought: String = "",
    var tool: String? = null,
    var args: String = "",
    var result: String = "",
    var risk: String = "",
    val started: Long = System.currentTimeMillis(),
    var durationMs: Long = 0,
) {
    fun json(): JSONObject = JSONObject().put("index", index).put("status", status.name).put("thought", thought)
        .put("tool", tool ?: JSONObject.NULL).put("args", args).put("result", result).put("risk", risk)
        .put("started", started).put("durationMs", durationMs)

    companion object {
        fun from(o: JSONObject) = AgentStep(o.optInt("index"), runCatching { StepStatus.valueOf(o.optString("status")) }.getOrDefault(StepStatus.DONE),
            o.optString("thought"), o.optString("tool").takeIf { it.isNotEmpty() && it != "null" }, o.optString("args"),
            o.optString("result"), o.optString("risk"), o.optLong("started"), o.optLong("durationMs"))
    }
}

data class AgentConfig(
    val maxSteps: Int = 15,
    val stepTimeoutMs: Long = 180_000,
    val toolTimeoutMs: Long = 150_000,
    val ctx: Int = 8192,
    val maxTokens: Int = 1024,
    val level: ApprovalLevel = ApprovalLevel.SENSITIVE,
    val outputCap: Int = OutputCap.perStep(ctx),
) {
    companion object {
        const val MIN_STEPS = 3
        const val MAX_STEPS = 40
        fun steps(v: Int) = v.coerceIn(MIN_STEPS, MAX_STEPS)
    }
}

data class AgentResult(val reason: StopReason, val answer: String, val steps: List<AgentStep>, val messages: List<JSONObject>)

/**
 * plan → tool call → observe → … until the model answers without a tool call, the step limit, a loop, too many
 * failures, a timeout or the stop button (coroutine cancellation). [onChange] is called after every change of a step.
 */
class AgentLoop(
    private val model: AgentModel,
    private val runner: AgentToolRunner,
    private val approver: AgentApprover,
    private val tools: List<ToolSpec>,
    private val config: AgentConfig,
    private val onChange: (AgentStep?) -> Unit = {},
    private val log: (String) -> Unit = {},
    /** 3.2: tools that end the run when called (the goal checkpoint); the call is kept in [terminalCall]. */
    private val terminal: Set<String> = emptySet(),
    /** 3.2: what the last step is told (goal sessions also ask for a checkpoint there). */
    private val lastStepNote: String = AgentPrompt.LAST_STEP_NOTE,
    /** 3.5.2: called once when the run first reads untrusted text (approvals become «همیشه بپرس» for the rest of the run). */
    private val onGuard: (InjectionGuard.Source) -> Unit = {},
    /** 3.5.2: the agent's workspace (for telling its own files from phone / downloaded ones). */
    private val workspace: String = AgentPaths.WORKSPACE,
    /** Durable write-ahead record; if this throws, the tool is not executed. */
    private val checkpoint: suspend (AgentStep, ToolCall, AgentToolCheckpoint.State, String) -> Unit = { _, _, _, _ -> },
) {
    /** 3.5.2: the first untrusted source this run read (null = none yet). */
    @Volatile var guard: InjectionGuard.Source? = null
        private set
    /** 3.5.2: the approval level in force (the user's choice until the run reads untrusted text, then ALWAYS). */
    val level: ApprovalLevel get() = InjectionGuard.level(config.level, guard != null)
    /** 3.5.2: the user's current question (wiki results are checked against it, never the chat title). */
    private var question: String = ""

    val steps = ArrayList<AgentStep>()
    @Volatile var terminalCall: ToolCall? = null
        private set

    suspend fun run(system: String, history: List<JSONObject>, task: String, question: String = task): AgentResult {
        this.question = question.ifBlank { task }
        val messages = ArrayList<JSONObject>()
        messages += JSONObject().put("role", "system").put("content", system)
        messages += history
        messages += JSONObject().put("role", "user").put("content", task)
        val detector = LoopDetector()
        val toolsJson = AgentTools.json(tools)
        val known = tools.map { it.name }.toSet()
        val limit = (config.ctx - config.maxTokens - AgentTools.tokens(tools) - 96).coerceAtLeast(512)
        var empties = 0
        var lastText = ""
        log("task: " + task.take(500))
        try {
            for (turn in 1..config.maxSteps) {
                coroutineContext.ensureActive()
                val last = turn == config.maxSteps
                if (last) messages += JSONObject().put("role", "user").put("content", lastStepNote)
                val fitted = ContextBudget.fit(messages, limit)
                val step = AgentStep(steps.size + 1).also { steps += it; onChange(it) }
                val t0 = System.currentTimeMillis()
                val reply = try {
                    withTimeout(config.stepTimeoutMs) { model.complete(JSONArray(fitted), if (last) null else toolsJson) }
                } catch (e: TimeoutCancellationException) {
                    step.status = StepStatus.FAILED; step.result = "model timeout"; step.durationMs = System.currentTimeMillis() - t0; onChange(step)
                    log("step ${step.index}: model timeout")
                    return AgentResult(StopReason.TIMEOUT, lastText, steps, messages)
                }
                step.thought = thoughtOf(reply)
                val calls = reply.calls.filter { last.not() }.take(3)
                if (calls.isEmpty()) {
                    var text = reply.content.trim()
                    if (text.isEmpty()) {
                        steps.remove(step); onChange(null)
                        if (++empties >= 2) return AgentResult(StopReason.ERROR, lastText, steps, messages)
                        messages += JSONObject().put("role", "user").put("content", AgentPrompt.EMPTY_NOTE)
                        continue
                    }
                    if (detector.textLooping(text)) text = com.ayar.agent.runtime.LoopGuard.clean(text)
                    steps.remove(step); onChange(null)
                    messages += JSONObject().put("role", "assistant").put("content", text)
                    log("final answer (${text.length} chars)")
                    return AgentResult(StopReason.DONE, text, steps, messages)
                }
                if (reply.content.isNotBlank()) lastText = reply.content.trim()
                val tc = JSONArray()
                for (c in calls) tc.put(JSONObject().put("id", c.id).put("type", "function")
                    .put("function", JSONObject().put("name", c.name).put("arguments", c.args.toString())))
                messages += JSONObject().put("role", "assistant").put("content", reply.content).put("tool_calls", tc)
                calls.forEachIndexed { n, call0 ->
                    val s = if (n == 0) step else AgentStep(steps.size + 1).also { steps += it }
                    s.tool = call0.name; s.args = argsText(call0); s.status = StepStatus.RUNNING; onChange(s)
                    if (call0.name in terminal && call0.error == null) {
                        // 3.2: goal_checkpoint ends the session here
                        terminalCall = call0
                        s.status = StepStatus.DONE; s.result = "checkpoint saved"; s.durationMs = System.currentTimeMillis() - t0; onChange(s)
                        messages += JSONObject().put("role", "tool").put("tool_call_id", call0.id).put("name", call0.name).put("content", s.result)
                        log("step ${s.index}: ${call0.name} → session ends")
                        return AgentResult(StopReason.DONE, call0.str("progress").ifBlank { lastText }, steps, messages)
                    }
                    val out = handle(s, call0, detector, known)
                    s.durationMs = System.currentTimeMillis() - (if (n == 0) t0 else s.started)
                    onChange(s)
                    messages += JSONObject().put("role", "tool").put("tool_call_id", call0.id).put("name", call0.name).put("content", out.first)
                    if (out.second != null) return AgentResult(out.second!!, lastText, steps, messages)
                }
            }
            return AgentResult(StopReason.MAX_STEPS, lastText, steps, messages)
        } catch (e: CancellationException) {
            steps.lastOrNull()?.takeIf { it.status in setOf(StepStatus.THINKING, StepStatus.RUNNING, StepStatus.WAITING) }?.let {
                it.status = StepStatus.FAILED; it.result = it.result.ifBlank { "stopped" }; onChange(it)
            }
            log("cancelled")
            throw e
        }
    }

    /** Runs one call; returns the tool message content and a stop reason when the run must end. */
    private suspend fun handle(s: AgentStep, call0: ToolCall, detector: LoopDetector, known: Set<String>): Pair<String, StopReason?> {
        var call = call0
        if (call.name !in known) {
            s.status = StepStatus.FAILED; s.result = AgentPrompt.unknownToolNote(call.name, tools)
            log("step ${s.index}: unknown tool ${call.name}")
            return s.result to (if (detector.result(false)) StopReason.ERROR else null)
        }
        if (call.error != null) {
            s.status = StepStatus.FAILED; s.result = AgentPrompt.parseErrorNote(call)
            log("step ${s.index}: bad arguments for ${call.name}")
            return s.result to (if (detector.result(false)) StopReason.ERROR else null)
        }
        when (detector.record(call)) {
            2 -> { s.status = StepStatus.SKIPPED; s.result = "loop: same call three times"; log("step ${s.index}: loop"); return s.result to StopReason.LOOP }
            1 -> { s.status = StepStatus.SKIPPED; s.result = AgentPrompt.repeatNote(call); log("step ${s.index}: repeat skipped"); return s.result to null }
        }
        // 3.3: phone tools check their arguments before anything is asked or run
        if (com.ayar.agent.phone.PhoneTools.isPhone(call.name)) com.ayar.agent.phone.PhoneArgs.validate(call)?.let { err ->
            s.status = StepStatus.FAILED; s.result = err
            log("step ${s.index}: bad arguments for ${call.name}")
            return s.result to (if (detector.result(false)) StopReason.ERROR else null)
        }
        val risk = Approval.classify(call, runner::inWorkspace, runner::exists, runner::skillScript)
        s.risk = risk.reason
        val readOnly = AgentTools.spec(call.name)?.readOnly == true
        if (Approval.needsApproval(level, risk, readOnly)) {
            s.status = StepStatus.WAITING; onChange(s)
            log("step ${s.index}: approval asked (${risk.reason.ifBlank { "always ask" }}) ${call.name} ${argsText(call)}")
            val d = approver.approve(s, call, risk)
            if (!d.allow) {
                s.status = StepStatus.DENIED; s.result = AgentPrompt.deniedNote(d.reason)
                log("step ${s.index}: denied")
                return s.result to null
            }
            d.edited?.let { call = it; s.args = argsText(it); log("step ${s.index}: edited by user → ${s.args}") }
            if (d.edited != null && com.ayar.agent.phone.PhoneTools.isPhone(call.name)) com.ayar.agent.phone.PhoneArgs.validate(call)?.let { err ->
                s.status = StepStatus.FAILED; s.result = err; return s.result to null
            }
            log("step ${s.index}: approved")
            s.status = StepStatus.RUNNING; onChange(s)
        }
        // Write-ahead checkpoint before crossing the side-effect boundary. A process death after
        // this point leaves STARTED, which recovery treats as UNKNOWN and never replays automatically.
        checkpoint(s, call, AgentToolCheckpoint.State.STARTED, "")
        val timedOut = try {
            false
        } catch (_: Throwable) { false }
        val res = try {
            withTimeout(config.toolTimeoutMs) { runner.run(call) }
        } catch (e: TimeoutCancellationException) {
            ToolResult(false, "Error: the tool timed out after ${config.toolTimeoutMs / 1000}s")
        } catch (e: CancellationException) {
            // Intentionally keep STARTED: the tool may have produced an external side effect before cancellation.
            throw e
        } catch (e: Exception) {
            ToolResult(false, "Error: " + (e.message ?: e.javaClass.simpleName))
        }
        var out = OutputCap.cap(res.output.ifBlank { if (res.ok) "(ok, no output)" else "(failed, no output)" }, config.outputCap)
        // 3.5.2: wiki hits are checked against the current question; untrusted text turns on «همیشه بپرس» for the rest of the run
        if (call.name == AgentTools.WIKI_SEARCH && res.ok) out = WikiGrounding.annotateSearch(question, call.str("query"), out)
        InjectionGuard.sourceOf(call, workspace)?.takeIf { res.ok }?.let { src ->
            out = InjectionGuard.wrap(src, out)
            if (guard == null) { guard = src; log("step ${s.index}: untrusted ${src.key} read → approvals: always ask for the rest of this run"); onGuard(src) }
        }
        s.result = out
        s.status = if (res.ok) StepStatus.DONE else StepStatus.FAILED
        val checkpointState = when {
            out.contains("timed out", ignoreCase = true) -> AgentToolCheckpoint.State.UNKNOWN
            res.ok -> AgentToolCheckpoint.State.SUCCEEDED
            else -> AgentToolCheckpoint.State.FAILED
        }
        checkpoint(s, call, checkpointState, out.take(3000))
        log("step ${s.index}: ${call.name} ${if (res.ok) "ok" else "failed"} (${out.length} chars)")
        return out to (if (detector.result(res.ok)) StopReason.ERROR else null)
    }

    companion object {
        fun argsText(c: ToolCall): String = if (c.args.length() == 0) "" else runCatching { c.args.toString(1) }.getOrDefault(c.args.toString())

        /** A one-paragraph summary of what the model was thinking (reasoning or the text before the call). */
        fun thoughtOf(r: ModelReply): String {
            val t = (r.content.ifBlank { r.reasoning }).trim().replace(Regex("\\s+"), " ")
            return if (t.length > 280) t.take(277) + "…" else t
        }
    }
}
