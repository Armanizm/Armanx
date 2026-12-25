package com.ayar.agent.goals

import com.ayar.agent.agent.AgentApprover
import com.ayar.agent.agent.AgentConfig
import com.ayar.agent.agent.AgentLoop
import com.ayar.agent.agent.AgentModel
import com.ayar.agent.agent.AgentResult
import com.ayar.agent.agent.AgentStep
import com.ayar.agent.agent.AgentToolRunner
import com.ayar.agent.agent.StopReason
import com.ayar.agent.agent.ToolSpec
import kotlinx.coroutines.CancellationException

/**
 * 3.2: one session of a goal on top of the 3.0 agent loop (pure: the model, the tools and the approver are passed in, so
 * the same code runs in the app, in unit tests with a scripted model and in the real-model sandbox test).
 * The session ends when the agent calls `goal_checkpoint`, answers, runs out of steps or is stopped from outside
 * ([stop] with the reason first, then the caller cancels the coroutine; or the approver throws [HoldException]).
 */
class GoalSession(
    private val goal: Goal,
    private val checkpoint: Checkpoint?,
    private val model: AgentModel,
    private val runner: AgentToolRunner,
    private val approver: AgentApprover,
    private val tools: List<ToolSpec>,
    private val config: AgentConfig,
    private val baseSystem: String,
    private val lastCycle: String? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onChange: (AgentStep?) -> Unit = {},
    private val log: (String) -> Unit = {},
) {
    /** Thrown by an approver that gave up waiting: the session closes and the goal keeps waiting for the answer. */
    class HoldException : CancellationException("waiting for the user's approval")

    @Volatile private var stopKind: EndKind? = null
    @Volatile private var stopDetail: String = ""
    @Volatile var loop: AgentLoop? = null; private set
    val number: Int get() = goal.sessions + 1

    /** Records why the session is being stopped from outside (call before cancelling its coroutine). */
    fun stop(kind: EndKind, detail: String = "") { if (stopKind == null) { stopKind = kind; stopDetail = detail } }

    val steps: List<AgentStep> get() = loop?.steps?.toList() ?: emptyList()

    suspend fun run(): Pair<SessionEnd, AgentResult?> {
        val t0 = clock()
        val all = tools.filter { it.name != GoalPrompt.TOOL } + GoalPrompt.SPEC
        val l = AgentLoop(model, runner, approver, all, config, onChange, log, terminal = setOf(GoalPrompt.TOOL), lastStepNote = GoalPrompt.LAST_STEP_NOTE)
        loop = l
        val system = baseSystem + GoalPrompt.system(goal, number, config.maxSteps)
        val task = GoalPrompt.task(goal, checkpoint, lastCycle)
        log("goal ${goal.id} session $number (cycle ${goal.cycle.coerceAtLeast(1)})")
        val res: AgentResult? = try {
            l.run(system, emptyList(), task)
        } catch (e: HoldException) {
            stop(EndKind.APPROVAL_HOLD); null
        } catch (e: CancellationException) {
            if (stopKind == null) stop(EndKind.CANCELLED)
            null
        }
        val now = clock()
        val dur = now - t0
        val touched = GoalFiles.touched(l.steps)
        val cycle = goal.cycle.coerceAtLeast(1)
        var kind: EndKind
        var ck: Checkpoint?
        var lastText = ""
        if (res == null) {
            kind = stopKind ?: EndKind.CANCELLED
            ck = null
            lastText = l.steps.lastOrNull { it.thought.isNotBlank() }?.thought.orEmpty()
        } else {
            val tc = l.terminalCall
            when {
                tc != null -> { kind = EndKind.CHECKPOINT; ck = Checkpoint.fromArgs(goal.id, cycle, number, tc.args, now); lastText = ck.progress }
                else -> {
                    val (clean, tagged) = Checkpoint.fromText(goal.id, cycle, number, res.answer, now)
                    lastText = clean
                    ck = tagged
                    kind = when (res.reason) {
                        StopReason.DONE -> if (tagged != null) EndKind.CHECKPOINT else EndKind.ANSWER
                        StopReason.MAX_STEPS -> EndKind.MAX_STEPS
                        StopReason.TIMEOUT -> EndKind.TIMEOUT
                        StopReason.LOOP -> EndKind.LOOP
                        StopReason.CANCELLED -> stopKind ?: EndKind.CANCELLED
                        StopReason.ERROR -> EndKind.ERROR
                    }
                    // a final answer written on the forced last step without a checkpoint: the budget ran out, not "done"
                    if (kind == EndKind.ANSWER && l.steps.isNotEmpty() && l.steps.size >= config.maxSteps - 1 && tagged == null) {
                        ck = GoalPlanner.fallbackCheckpoint(goal, number, EndKind.MAX_STEPS, clean, touched, now)
                        kind = EndKind.MAX_STEPS
                    }
                }
            }
        }
        val base = ck ?: GoalPlanner.fallbackCheckpoint(goal, number, kind, lastText, touched, now)
        val finalCk = base.copy(files = (base.files.map { com.ayar.agent.agent.AgentPaths.resolve(it) } + touched).distinct())
        log("goal ${goal.id} session $number ended: $kind / ${finalCk.status.key}")
        return SessionEnd(kind, finalCk, dur, if (kind == EndKind.GUARD || kind == EndKind.ERROR || kind == EndKind.LOOP) stopDetail.ifBlank { res?.answer?.take(200).orEmpty() } else stopDetail) to res
    }
}
