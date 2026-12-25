package com.ayar.agent.goals

import android.content.Context
import com.ayar.agent.App
import com.ayar.agent.Notifier
import com.ayar.agent.agent.AgentApprover
import com.ayar.agent.agent.AgentCommands
import com.ayar.agent.agent.AgentConfig
import com.ayar.agent.agent.AgentPrompt
import com.ayar.agent.agent.AgentRunner
import com.ayar.agent.agent.AgentTools
import com.ayar.agent.agent.Decision
import com.ayar.agent.agent.LlamaAgentModel
import com.ayar.agent.agent.StopReason
import com.ayar.agent.chat.OfflineChat
import com.ayar.agent.runtime.LocalLlm
import com.ayar.agent.runtime.Memory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.net.Proxy
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * 3.2: runs one goal session at a time. Offline goals ride on [AgentRunner] (its single run slot, AgentService, wake
 * lock, approvals, logs); online goals talk to OpenCode ([GoalOnline]). A monitor checks the battery / heat guard,
 * the goal's conditions and its time budget every 30 s. At the end: checkpoint → goal folder + shared memory, the
 * goal's next state, «نتایج», notification, llama-server stopped to free RAM, the next queued goal.
 */
object GoalRunner {
    class Live(val goalId: String, val online: Boolean) {
        @Volatile var session: GoalSession? = null
        @Volatile var job: Job? = null
        @Volatile var onlineAsk: CompletableDeferred<Boolean>? = null
        @Volatile var onlineStop: EndKind? = null
        val started = System.currentTimeMillis()
    }

    @Volatile var live: Live? = null; private set
    val active: Boolean get() = live != null
    val liveId: String? get() = live?.goalId
    fun isLive(id: String) = live?.goalId == id

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + com.ayar.agent.crash.CrashReporter.coroutineHandler)
    private val zone: ZoneId get() = ZoneId.systemDefault()

    /** From AgentService (ACTION_RUN_GOAL). */
    fun launch(ctx: Context, id: String) {
        val app = ctx.applicationContext
        if (active || AgentRunner.active) { GoalEngine.kickLater(app); return }
        val st = GoalEngine.store(app)
        val g0 = st.get(id) ?: return
        if (g0.state != GoalState.PENDING) return
        GoalEngine.ready(g0, GoalDevice.read(app))?.let { why -> st.update(id) { it.copy(note = why) }; GoalEngine.changed(); return }
        val g = st.update(id) { GoalPlanner.begin(it, System.currentTimeMillis()) } ?: return
        val l = Live(id, g.model.online)
        live = l
        GoalEngine.crumb("goal $id session ${g.sessions + 1} cycle ${g.cycle} start (${if (g.model.online) "online " + g.model.id else "offline"})")
        GoalEngine.changed()
        if (g.model.online) {
            l.job = scope.launch(kotlinx.coroutines.CoroutineName("goal-online")) {
                com.ayar.agent.AgentService.refresh(app)
                val ck = withContext(Dispatchers.IO) { st.checkpoint(id) }
                val lastCycle = st.results(id).firstOrNull()?.summary
                val monitor = launch { monitor(app, l, g) }
                val end = try {
                    GoalOnline.run(app, g, ck, lastCycle, l)
                } catch (e: CancellationException) {
                    SessionEnd(l.onlineStop ?: EndKind.CANCELLED, GoalPlanner.fallbackCheckpoint(g, g.sessions + 1, EndKind.CANCELLED, "", emptyList(), System.currentTimeMillis()), System.currentTimeMillis() - l.started)
                } catch (e: Throwable) {
                    com.ayar.agent.crash.CrashReporter.nonFatal("goal online", e)
                    SessionEnd(EndKind.ERROR, GoalPlanner.fallbackCheckpoint(g, g.sessions + 1, EndKind.ERROR, "", emptyList(), System.currentTimeMillis()),
                        System.currentTimeMillis() - l.started, (e.message ?: e.javaClass.simpleName).take(200))
                }
                monitor.cancel()
                withContext(NonCancellable) { finish(app, g, end, null) }
            }
            return
        }
        // offline: the 3.0 agent run slot
        val chat = OfflineChat("goal-$id", g.title, System.currentTimeMillis(), System.currentTimeMillis())
        val run = AgentRunner.Run("run-" + System.currentTimeMillis(), chat, g.description, g.model.id.ifBlank { runCatching { App.server.llm.selected().id }.getOrDefault("") }, 0)
        run.goalId = id
        val ok = AgentRunner.startGoal(app, run) { r, ex -> offlineSession(app, g, r, ex, l) }
        if (!ok) {
            live = null
            st.update(id) { it.copy(state = GoalState.PENDING, nextAt = System.currentTimeMillis() + GoalPlanner.SESSION_GAP_MS, note = GoalNote.WAIT_BUSY) }
            GoalEngine.changed()
        }
    }

    private suspend fun offlineSession(app: Context, g: Goal, run: AgentRunner.Run, ex: com.ayar.agent.agent.AgentExec, l: Live) {
        val st = GoalEngine.store(app)
        val hub = App.hub
        val llm = App.server.llm
        var end: SessionEnd? = null
        val monitor = scope.launch { monitor(app, l, g) }
        try {
            val want = LocalLlm.model(g.model.id)?.takeIf { llm.modelInstalled(it) } ?: llm.selected().takeIf { llm.modelInstalled(it) }
                ?: llm.installedModels().firstOrNull() ?: throw IllegalStateException(app.getString(com.ayar.agent.R.string.goal_err_no_model))
            val m = AgentRunner.ensureModel(run, want)
            val env = withContext(Dispatchers.IO) { ex.env(memoryWritable = true) }
            val sk = runCatching { com.ayar.agent.skills.Skills.forRun(app, g.title + "\n" + g.description, llm.ctx()) }.getOrNull() // 3.4
            val tools = AgentTools.available(env) + sk?.tools.orEmpty()
            val ck = withContext(Dispatchers.IO) { st.checkpoint(g.id) }
            val memBlock = if (App.server.toolkit.memoryReady() && hub.settings.memoryUse) withContext(Dispatchers.IO) {
                runCatching { App.server.toolkit.runTool(Memory.recallCommand(g.title + "\n" + g.description))?.let { Memory.parseRecall(it) }?.let { Memory.promptBlock(it, Memory.budget(llm.ctx())) } }.getOrNull()
            } else null
            val base = AgentRunner.config(llm.ctx())
            val cfg = base.copy(maxSteps = AgentConfig.steps(g.budget.maxSteps), level = g.effectiveLevel)
            val system = AgentPrompt.system(tools, com.ayar.agent.agent.AgentPaths.WORKSPACE, cfg.maxSteps, memBlock, "", env.phoneStorage, skills = sk?.block)
            val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).connectTimeout(10, TimeUnit.SECONDS).readTimeout(cfg.stepTimeoutMs + 5000, TimeUnit.MILLISECONDS).build()
            val model = LlamaAgentModel(http, LocalLlm.baseUrl(hub.settings.offlinePort), hub.settings.ensureOfflineApiKey(), m, cfg.maxTokens, hub.settings.offlineThinking && m.thinking)
            run.log += "goal ${g.id} «${g.title}» · session ${g.sessions + 1}/${g.budget.maxSessions} · model ${m.id} · approvals ${cfg.level.key}"
            val approver = AgentApprover { step, call, risk -> approve(app, g, run, step, call, risk, ck?.approved ?: emptyList()) }
            val s = GoalSession(g, ck, model, ex, approver, tools, cfg, system, st.results(g.id).firstOrNull()?.summary,
                onChange = { _ ->
                    AgentRunner.attachLoop(l.session?.loop)
                    val ls = l.session?.steps
                    if (ls != null) synchronized(run.steps) { run.steps.clear(); run.steps += ls }
                    if (ex.storageDenied) run.storageDenied = true
                    llm.touch(); AgentRunner.notifyChanged() },
                log = { line -> synchronized(run.log) { run.log += java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date()) + " " + line } })
            l.session = s
            val (e, res) = s.run()
            AgentRunner.attachLoop(null)
            synchronized(run.steps) { run.steps.clear(); run.steps += s.steps }
            run.answer = e.checkpoint.progress.ifBlank { res?.answer.orEmpty() }
            run.reason = res?.reason ?: StopReason.CANCELLED
            run.state = when (e.kind) { EndKind.ANSWER, EndKind.CHECKPOINT -> AgentRunner.State.DONE; EndKind.ERROR, EndKind.LOOP, EndKind.TIMEOUT -> AgentRunner.State.FAILED; else -> AgentRunner.State.STOPPED }
            end = e
        } catch (e: CancellationException) {
            end = SessionEnd(l.onlineStop ?: EndKind.CANCELLED, GoalPlanner.fallbackCheckpoint(g, g.sessions + 1, EndKind.CANCELLED, "", emptyList(), System.currentTimeMillis()), System.currentTimeMillis() - l.started)
            run.state = AgentRunner.State.STOPPED
        } catch (e: Throwable) {
            com.ayar.agent.crash.CrashReporter.nonFatal("goal session", e)
            end = SessionEnd(EndKind.ERROR, GoalPlanner.fallbackCheckpoint(g, g.sessions + 1, EndKind.ERROR, "", emptyList(), System.currentTimeMillis()),
                System.currentTimeMillis() - l.started, (e.message ?: e.javaClass.simpleName).take(200))
            run.state = AgentRunner.State.FAILED; run.reason = StopReason.ERROR
            run.answer = app.getString(com.ayar.agent.R.string.agent_error, (e.message ?: e.javaClass.simpleName).take(300))
        } finally {
            monitor.cancel()
            run.ended = System.currentTimeMillis()
            withContext(NonCancellable) { finish(app, g, end ?: SessionEnd(EndKind.CANCELLED, GoalPlanner.fallbackCheckpoint(g, g.sessions + 1, EndKind.CANCELLED, "", emptyList(), run.ended), run.ended - l.started), run) }
        }
    }

    /** Offline approvals: pre-approved by a late «اجازه», or wait (notification + card) up to the hold time. */
    private suspend fun approve(app: Context, g: Goal, run: AgentRunner.Run, step: com.ayar.agent.agent.AgentStep, call: com.ayar.agent.agent.ToolCall,
                                risk: com.ayar.agent.agent.Risk, preApproved: List<String>): Decision {
        if (call.key in preApproved) { synchronized(run.log) { run.log += "pre-approved by the user: ${call.name}" }; return Decision(true) }
        val st = GoalEngine.store(app)
        val d = CompletableDeferred<Decision>()
        run.pending = AgentRunner.Pending(step, call, risk, d)
        val text = if (com.ayar.agent.phone.PhoneTools.isPhone(call.name)) com.ayar.agent.phone.PhoneUiText.describe(App.localized(app), call, private = true) // 3.3
            else call.name + " " + com.ayar.agent.agent.AgentLoop.argsText(call).take(300)
        st.update(g.id) { it.copy(state = GoalMachine.next(it.state, GoalEvent.NEED_APPROVAL) ?: it.state,
            pending = PendingAsk(call.name, com.ayar.agent.agent.AgentLoop.argsText(call).take(2000), risk.reason, call.key, System.currentTimeMillis(), live = true)) }
        GoalEngine.changed(); AgentRunner.notifyChanged()
        st.get(g.id)?.let { Notifier.goalApproval(app, it, text) }
        val res = try { withTimeoutOrNull(GoalPlanner.APPROVAL_HOLD_MS) { d.await() } } finally { run.pending = null }
        if (res == null) throw GoalSession.HoldException()
        Notifier.cancelGoalApproval(app, g.id)
        st.update(g.id) { it.copy(state = GoalMachine.next(it.state, GoalEvent.APPROVED_LIVE) ?: it.state, pending = null) }
        GoalEngine.changed(); AgentRunner.notifyChanged()
        return res
    }

    /** Guard, conditions and the time budget, every 30 s while a session runs. */
    private suspend fun monitor(app: Context, l: Live, g: Goal) {
        val limit = GoalPlanner.sessionLimitMs(g)
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            delay(30_000)
            if (live !== l) return
            val d = GoalDevice.read(app)
            val trip = GoalGuards.trip(d) ?: g.conditions.unmet(d, g.model.online).firstOrNull()
            when {
                trip != null -> { GoalEngine.crumb("goal ${g.id}: guard $trip, pausing the session"); stopLive(EndKind.GUARD, trip); return }
                System.currentTimeMillis() - l.started > limit -> { GoalEngine.crumb("goal ${g.id}: time budget used"); stopLive(EndKind.TIME_BUDGET); return }
            }
        }
    }

    /** Stops the live session for [kind] (pause, cancel, guard, time budget); its end is handled by [finish]. */
    fun stopLive(kind: EndKind, detail: String = "") {
        val l = live ?: return
        if (l.online) { l.onlineStop = l.onlineStop ?: kind; l.onlineAsk?.complete(false); l.job?.cancel(); return }
        l.session?.stop(kind, detail)
        if (l.session == null) l.onlineStop = kind
        AgentRunner.stop()
    }

    fun answerOnline(allow: Boolean): Boolean = live?.onlineAsk?.complete(allow) == true

    /** A cycle that cannot start (budget used up by guards / restarts). */
    fun failCycle(app: Context, g: Goal, note: String) {
        val st = GoalEngine.store(app)
        val now = System.currentTimeMillis()
        val ck = st.checkpoint(g.id)
        st.addResult(g.id, GoalResult(g.cycle.coerceAtLeast(1), g.cycleStart.takeIf { it > 0 } ?: now, now, GoalState.FAILED,
            ck?.progress.orEmpty(), ck?.files.orEmpty(), ck?.runs.orEmpty(), g.sessions))
        st.clearCheckpoint(g.id)
        val next = GoalPlanner.nextCycle(g.schedule, now, zone)
        st.update(g.id) { it.copy(state = if (next != null) GoalState.PENDING else GoalState.FAILED, nextAt = next, sessions = 0, usedMs = 0, failures = 0, note = note, lastResult = GoalState.FAILED.key) }
            ?.let { GoalEngine.schedule(app, it); Notifier.goalDone(app, it, false, app.getString(com.ayar.agent.R.string.goal_note_budget)) }
        GoalEngine.changed()
    }

    private suspend fun finish(app: Context, g0: Goal, end: SessionEnd, agentRun: AgentRunner.Run?) = withContext(Dispatchers.IO) {
        val st = GoalEngine.store(app)
        val now = System.currentTimeMillis()
        try {
            val g = st.get(g0.id)
            if (g == null) { live = null; return@withContext }
            val prev = st.checkpoint(g.id)
            var ck = end.checkpoint.copy(runs = listOfNotNull(agentRun?.id))
            ck = prev?.let { it.copy(approved = emptyList()).then(ck) } ?: ck // late approvals are used once
            val after = GoalPlanner.after(g, end, now, zone)
            if (agentRun != null) AgentRunner.saveRunLog(app, agentRun)
            when {
                end.kind == EndKind.CANCELLED -> st.clearCheckpoint(g.id)
                after.cycleEnded -> { st.saveLastCheckpoint(ck); st.clearCheckpoint(g.id) } // 3.5: keep what ended the cycle
                else -> st.saveCheckpoint(ck)
            }
            if (after.cycleEnded && after.result != null) {
                st.addResult(g.id, GoalResult(g.cycle.coerceAtLeast(1), g.cycleStart.takeIf { it > 0 } ?: now, now, after.result, ck.progress, ck.files, ck.runs, g.sessions + 1))
            }
            st.save(after.goal)
            GoalEngine.crumb("goal ${g.id} session end ${end.kind} → ${after.goal.state.key} ${after.goal.note}")
            writeNotes(app, g, ck, end, after)
            when {
                after.cycleEnded -> Notifier.goalDone(app, after.goal, after.result == GoalState.DONE, ck.progress.ifBlank { app.getString(com.ayar.agent.R.string.goal_done_plain) })
                after.goal.state == GoalState.PAUSED && GoalNote.code(after.goal.note) == GoalNote.BLOCKED -> Notifier.goalDone(app, after.goal, false, GoalNote.detail(after.goal.note))
                after.goal.state == GoalState.WAITING_APPROVAL -> after.goal.pending?.let { Notifier.goalApproval(app, after.goal, it.tool + " " + it.args.take(200)) }
            }
            GoalEngine.schedule(app, after.goal)
            GoalEngine.ensureWatchdog(app)
        } catch (e: Throwable) {
            com.ayar.agent.crash.CrashReporter.nonFatal("goal finish", e)
        } finally {
            live = null
            // free the model's RAM between sessions (unless the user is in the offline chat right now)
            if (!g0.model.online && AgentRunner.visibleChat == null) withContext(Dispatchers.Main) { runCatching { App.server.llm.stop() } }
            GoalEngine.changed()
            withContext(Dispatchers.Main) { com.ayar.agent.AgentService.refresh(app); GoalEngine.kickLater(app) }
        }
    }

    /** The checkpoint as a note in the goal folder (Linux) and one line in the shared memory. Best effort. */
    private suspend fun writeNotes(app: Context, g: Goal, ck: Checkpoint, end: SessionEnd, after: AfterSession) {
        runCatching {
            val tk = App.server.toolkit
            val f = tk.guestFile(GoalPrompt.folder(g.id) + "/checkpoint.md")
            f.parentFile?.mkdirs()
            f.writeText(buildString {
                append("# ").append(g.title).append("\n\n").append(g.description).append("\n\n")
                append("cycle ").append(ck.cycle).append(" · session ").append(ck.session).append(" · ").append(end.kind).append(" → ").append(after.goal.state.key).append("\n\n")
                append(ck.promptBlock())
            })
        }
        val s = App.hub.settings
        val tk = App.server.toolkit
        if (s.memoryAuto && tk.memoryReady() && ck.progress.isNotBlank() && end.kind != EndKind.CANCELLED) runCatching {
            val line = (if (after.cycleEnded) "نتیجهٔ هدف «" else "پیشرفت هدف «") + g.title + "»: " + ck.progress.take(400)
            tk.runTool(AgentCommands.memAdd(line, "project"))
        }
    }
}
