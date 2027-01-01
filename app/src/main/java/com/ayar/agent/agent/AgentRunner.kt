package com.ayar.agent.agent

import android.content.Context
import com.ayar.agent.AgentService
import com.ayar.agent.App
import com.ayar.agent.Notifier
import com.ayar.agent.chat.OfflineChat
import com.ayar.agent.chat.OfflineChatStore
import com.ayar.agent.chat.OfflineMessage
import com.ayar.agent.runtime.LocalLlm
import com.ayar.agent.runtime.LocalModel
import com.ayar.agent.runtime.Memory
import com.ayar.agent.runtime.ServerStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** llama-server's OpenAI endpoint without streaming; the call is cancelled with the coroutine (stop / step timeout). */
class LlamaAgentModel(
    private val http: OkHttpClient, private val url: String, private val key: String, private val m: LocalModel,
    private val maxTokens: Int, private val thinking: Boolean,
) : AgentModel {
    override suspend fun complete(messages: JSONArray, tools: JSONArray?): ModelReply {
        val s = m.sampling
        val body = JSONObject().put("model", m.id).put("messages", messages).put("stream", false)
            .put("max_tokens", maxTokens + if (thinking) LocalLlm.THINKING_EXTRA_TOKENS else 0)
            .put("temperature", s.temperature.coerceAtMost(0.7)).put("top_p", s.topP).put("top_k", s.topK).put("min_p", s.minP)
            .put("repeat_penalty", s.repeatPenalty).put("cache_prompt", true)
        if (tools != null && tools.length() > 0) body.put("tools", tools).put("tool_choice", "auto").put("parallel_tool_calls", false)
        if (m.thinking) body.put("chat_template_kwargs", JSONObject().put("enable_thinking", thinking))
        val req = Request.Builder().url("$url/chat/completions").header("Authorization", "Bearer $key")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        val text = suspendCancellableCoroutine<String> { cont ->
            val c = http.newCall(req)
            cont.invokeOnCancellation { c.cancel() }
            c.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
                override fun onResponse(call: Call, response: Response) {
                    response.use { r ->
                        val b = r.body?.string().orEmpty()
                        if (!r.isSuccessful) { if (cont.isActive) cont.resumeWithException(IOException("HTTP ${r.code}: " + b.take(300))); return }
                        if (cont.isActive) cont.resume(b)
                    }
                }
            })
        }
        return ToolCallParser.parseResponse(text)
    }
}

/**
 * 3.0: the one agent run of the app (lives outside the activity, so it continues with the screen off or the chat
 * closed; the foreground service and a wake lock keep the process alive while [active]).
 */
object AgentRunner {
    enum class State { RUNNING, DONE, STOPPED, FAILED }

    class Run(val id: String, val chat: OfflineChat, val task: String, val model: String, val startIndex: Int) {
        val steps = ArrayList<AgentStep>()
        val log = ArrayList<String>()
        @Volatile var state = State.RUNNING
        @Volatile var reason: StopReason? = null
        @Volatile var answer: String = ""
        @Volatile var pending: Pending? = null
        val started = System.currentTimeMillis()
        @Volatile var ended = 0L
        @Volatile var phase: String = ""
        /** 3.0.1: a tool needed the phone storage without "All files access" (the panel shows the grant button). */
        @Volatile var storageDenied = false
        /** 3.2: set when this run is a background goal session (not a chat run). */
        @Volatile var goalId: String? = null
        /** 3.5.2: the untrusted source that switched this run to «همیشه بپرس» (null = none). */
        @Volatile var guard: InjectionGuard.Source? = null
        /** 3.5.2: offline Wikipedia articles the answer used («منابع»). */
        @Volatile var sources: List<WikiGrounding.Source> = emptyList()
    }

    class Pending(val step: AgentStep, val call: ToolCall, val risk: Risk, val reply: CompletableDeferred<Decision>,
                  /** 3.4: edit_file's diff for the approval card. */ val preview: String? = null)

    @Volatile var current: Run? = null; private set
    @Volatile private var job: Job? = null
    private var exec: AgentExec? = null
    private val listeners = LinkedHashSet<() -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile var visibleChat: String? = null

    val active: Boolean get() = AgentRunGate.isBusy(current?.state?.name, job?.isActive == true)

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() = main.post { listeners.toList().forEach { it() }; AgentService.refresh(App.instance) }
    /** 3.2: for the goal runner (same listeners, same service refresh). */
    fun notifyChanged() = changed()

    fun runsDir(ctx: Context) = File(ctx.filesDir, "agent_runs")

    fun config(ctx: Int): AgentConfig {
        val s = App.hub.settings
        return AgentConfig(maxSteps = AgentConfig.steps(s.agentMaxSteps), stepTimeoutMs = s.agentStepTimeout.coerceIn(60, 1200) * 1000L,
            toolTimeoutMs = 15 * 60_000L, ctx = ctx, level = ApprovalLevel.from(s.agentApproval))
    }

    /** Starts a run for [task] in [chat] (the user message is already in the chat). */
    @Synchronized
    fun start(ctx: Context, chat: OfflineChat, task: String) {
        if (active) return
        val app = ctx.applicationContext
        val hub = App.hub
        val llm = App.server.llm
        val run = Run("run-" + System.currentTimeMillis(), chat, task, llm.selected().id, chat.messages.size)
        current = run
        // 3.4 «حالت پروژه»: the agent's workspace is the project folder
        val ws = chat.project.takeIf { it.startsWith(AgentExec.PROJECTS + "/") } ?: AgentPaths.WORKSPACE
        val ex = AgentExec(App.server.runtime, App.server.toolkit, hub.settings, ws).also { exec = it }
        changed()
        com.ayar.agent.crash.CrashReporter.event("agent run start ${run.id} model ${run.model}")
        // 3.0.1: anything that escapes the loop (also an Error such as OutOfMemoryError) ends the run with an error card
        // in the chat instead of closing the app; the handler only sees what the catch blocks below could not handle.
        val guard = kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
            com.ayar.agent.crash.CrashReporter.nonFatal("agent run", e)
            run.state = State.FAILED; run.reason = StopReason.ERROR
            run.answer = app.getString(com.ayar.agent.R.string.agent_error, e.javaClass.simpleName + ": " + (e.message ?: ""))
            run.ended = System.currentTimeMillis()
            main.post { runCatching { if (run.chat.messages.lastOrNull()?.content != run.answer) run.chat.messages += OfflineMessage("assistant", run.answer, run.answer, emptyList(), System.currentTimeMillis()) } }
            changed()
        }
        job = hub.scope.launch(guard + kotlinx.coroutines.CoroutineName("agent-run")) {
            try {
                val want = llm.selected().takeIf { llm.modelInstalled(it) } ?: llm.runningModel?.takeIf { llm.isRunning } ?: llm.installedModels().first()
                if (!llm.isRunning || llm.status != ServerStatus.RUNNING || llm.runningModel?.id != want.id) {
                    run.phase = "start"; changed()
                    if (!llm.start(want)) throw IllegalStateException(app.getString(com.ayar.agent.R.string.agent_model_failed))
                }
                llm.touch()
                val m = llm.runningModel ?: want
                val memOn = App.server.toolkit.memoryReady()
                val env = withContext(Dispatchers.IO) { ex.env(memoryWritable = !chat.privateMode) }
                    .copy(zips = chat.messages.any { m -> m.files.any { it.zip != null } }, project = ws != AgentPaths.WORKSPACE)
                // 3.4: compact project index (tree, languages, build files, entry points, one line per file) sized for the context
                val projectBlock = if (ws == AgentPaths.WORKSPACE) null else withContext(Dispatchers.IO) {
                    runCatching { ex.projectRoot?.let { r -> com.ayar.agent.project.ProjectIndex.block(
                        com.ayar.agent.project.ProjectIndex.build(r, java.io.File(r, ".armanx/index.json")), com.ayar.agent.project.ProjectPrompt.indexChars(llm.ctx())) } }.getOrNull()
                }
                // 3.4 «مهارت‌ها»: relevant skills by name + description, and the skill tools
                val sk = runCatching { com.ayar.agent.skills.Skills.forRun(app, task, llm.ctx()) }.getOrNull()
                val tools = AgentTools.available(env) + sk?.tools.orEmpty()
                run.phase = "memory"; changed()
                // 4.0: query from the recent topic; + the main thread's rolling summary and the project's notes (same
                // context block as the offline and online chats)
                val memBlock = withContext(Dispatchers.IO) {
                    val hist = chat.messages.dropLast(1).map { it.role to (if (it.role == "user") it.text.ifBlank { it.content } else it.content) }
                    val mem = if (memOn && hub.settings.memoryUse) com.ayar.agent.runtime.MemoryBridge.recallBlock(
                        com.ayar.agent.chat.ThreadMemory.buildQuery(task, hist), Memory.budget(llm.ctx())) else null
                    val main = chat.id == hub.settings.mainOfflineChatId && !chat.privateMode
                    val rolling = if (main) com.ayar.agent.runtime.MemoryBridge.rolling() else null
                    val notes = if (ws != AgentPaths.WORKSPACE) com.ayar.agent.runtime.MemoryBridge.readNotes(ws) else null
                    com.ayar.agent.chat.ThreadMemory.contextBlock(mem, rolling, notes, ws.substringAfterLast('/'), Memory.budget(llm.ctx()) / 2)
                }
                val cfg = config(llm.ctx())
                val system = AgentPrompt.system(tools, ws, cfg.maxSteps, memBlock, chat.persona, env.phoneStorage, skills = sk?.block,
                    project = projectBlock ?: if (ws != AgentPaths.WORKSPACE) "PROJECT ${ws.substringAfterLast('/')}" else null)
                if (sk != null && (sk.names.isNotEmpty() || sk.tools.isNotEmpty())) run.log += "skills: " + sk.names.joinToString(",").ifBlank { "none listed" } + " (" + sk.how + ")"
                if (!env.phoneStorage) run.log += "phone storage: no \"All files access\" (tools will report it)"
                val history = chat.messages.dropLast(1).takeLast(6).map {
                    JSONObject().put("role", if (it.role == "user") "user" else "assistant").put("content", (if (it.role == "user") it.text.ifBlank { it.content } else it.content).take(1500))
                }
                val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(cfg.stepTimeoutMs + 5000, TimeUnit.MILLISECONDS).build()
                val model = LlamaAgentModel(http, LocalLlm.baseUrl(hub.settings.offlinePort), hub.settings.ensureOfflineApiKey(), m,
                    cfg.maxTokens, hub.settings.offlineThinking && m.thinking)
                run.log += "model: ${m.id} · ctx ${cfg.ctx} · steps ${cfg.maxSteps} · approvals ${cfg.level.key} · tools " + tools.joinToString(",") { it.name }
                run.phase = ""
                val loop = AgentLoop(model, ex, { step, call, risk -> askUser(app, run, step, call, risk) }, tools, cfg,
                    onChange = { st -> synchronized(run.steps) { if (st != null && st !in run.steps) run.steps += st; run.steps.retainAll(loopSteps(st, run)) }
                        if (ex.storageDenied) run.storageDenied = true; llm.touch(); changed() },
                    log = { synchronized(run.log) { run.log += time() + " " + it } },
                    onGuard = { src -> run.guard = src; changed() }, workspace = ws,
                    checkpoint = { step, call, state, result ->
                        val redactor = com.ayar.agent.phone.PersonalRedactor
                        withContext(Dispatchers.IO) {
                            AgentCheckpointStore(File(app.filesDir, "agent_checkpoints")).record(
                                AgentToolCheckpoint(run.id, run.chat.id, step.index, call.id, call.name,
                                    redactor.args(call.name, AgentLoop.argsText(call)), state,
                                    result = redactor.result(call.name, result).take(3000))
                            )
                        }
                    })
                loopRef = loop
                // 3.5.2: the user's own words of this turn (not attachments, not the chat title) for wiki relevance
                val question = chat.messages.lastOrNull { it.role == "user" }?.text?.takeIf { it.isNotBlank() } ?: task
                val res = loop.run(system, history, task, question)
                synchronized(run.steps) { run.steps.clear(); run.steps += res.steps }
                run.reason = res.reason
                val wiki = WikiGrounding.outcome(question, res.steps)
                run.sources = wiki.sources
                run.answer = res.answer.ifBlank { app.getString(reasonText(res.reason)) }
                    .let { WikiGrounding.withNotice(it, wiki, App.localized(app).getString(com.ayar.agent.R.string.wiki_none_notice)) }
                    .let { if (res.reason == StopReason.DONE) it else it + "\n\n" + "⚠️ " + app.getString(reasonText(res.reason)) }
                run.state = if (res.reason == StopReason.DONE) State.DONE else State.FAILED
                if (ex.storageDenied) run.storageDenied = true
                safeFinish(app, run)
                if (ws != AgentPaths.WORKSPACE) withContext(Dispatchers.IO) { // 4.0: a dated line in the project's notes
                    com.ayar.agent.runtime.MemoryBridge.appendNote(ws, "offline agent", run.task + " → " +
                        (run.answer.lineSequence().firstOrNull { it.isNotBlank() } ?: run.state.name))
                }
                remember(app, run, m)
            } catch (e: CancellationException) {
                run.state = State.STOPPED; run.reason = StopReason.CANCELLED
                run.answer = app.getString(com.ayar.agent.R.string.agent_stopped)
                withContext(kotlinx.coroutines.NonCancellable) { safeFinish(app, run) }
            } catch (e: Throwable) {
                // 3.0.1: Throwable, not Exception — an OutOfMemoryError / StackOverflowError in the loop closed the app
                com.ayar.agent.crash.CrashReporter.nonFatal("agent loop", e)
                run.state = State.FAILED; run.reason = StopReason.ERROR
                run.answer = app.getString(com.ayar.agent.R.string.agent_error, (e.message ?: e.javaClass.simpleName).take(500))
                safeFinish(app, run)
            } finally {
                com.ayar.agent.crash.CrashReporter.event("agent run end ${run.id}: ${run.state} ${run.reason ?: ""}")
                loopRef = null
                exec = null
                changed()
                com.ayar.agent.goals.GoalEngine.kickLater(app) // 3.2: queued goals waited for this run
            }
        }
    }

    /**
     * 3.2: a background goal session in the same single run slot as chat runs (foreground service, wake lock, stop button,
     * «اجازه»/«رد» via [decide], logs). [body] does the work; this only owns the slot. False when the slot is taken.
     */
    @Synchronized
    fun startGoal(ctx: Context, run: Run, body: suspend (Run, AgentExec) -> Unit): Boolean {
        if (active) return false
        val app = ctx.applicationContext
        current = run
        val ex = AgentExec(App.server.runtime, App.server.toolkit, App.hub.settings).also { exec = it }
        changed()
        com.ayar.agent.crash.CrashReporter.event("goal session start ${run.goalId} ${run.id} model ${run.model}")
        val guard = kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
            com.ayar.agent.crash.CrashReporter.nonFatal("goal session", e)
            run.state = State.FAILED; run.reason = StopReason.ERROR; run.ended = System.currentTimeMillis()
            changed()
        }
        job = App.hub.scope.launch(guard + kotlinx.coroutines.CoroutineName("goal-session")) {
            try {
                body(run, ex)
            } finally {
                com.ayar.agent.crash.CrashReporter.event("goal session end ${run.goalId} ${run.id}: ${run.state} ${run.reason ?: ""}")
                if (run.state == State.RUNNING) run.state = State.STOPPED
                if (run.ended == 0L) run.ended = System.currentTimeMillis()
                loopRef = null
                exec = null
                changed()
            }
        }
        return true
    }

    /** 3.2: the goal runner shows its loop's live steps through the same panel code. */
    fun attachLoop(l: AgentLoop?) { loopRef = l }

    /** 3.2: model start shared by chat runs and goal sessions. */
    suspend fun ensureModel(run: Run, want: LocalModel): LocalModel {
        val llm = App.server.llm
        if (!llm.isRunning || llm.status != ServerStatus.RUNNING || llm.runningModel?.id != want.id) {
            run.phase = "start"; changed()
            if (!llm.start(want)) throw IllegalStateException(App.instance.getString(com.ayar.agent.R.string.agent_model_failed))
        }
        llm.touch()
        run.phase = ""
        return llm.runningModel ?: want
    }

    fun saveRunLog(ctx: Context, run: Run) = runCatching { saveLog(ctx, run) }

    @Volatile private var loopRef: AgentLoop? = null
    private fun loopSteps(st: AgentStep?, run: Run): List<AgentStep> = loopRef?.steps?.toList() ?: run.steps.toList()

    private fun time() = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())

    fun reasonText(r: StopReason): Int = when (r) {
        StopReason.DONE -> com.ayar.agent.R.string.agent_done
        StopReason.MAX_STEPS -> com.ayar.agent.R.string.agent_max_steps
        StopReason.CANCELLED -> com.ayar.agent.R.string.agent_stopped
        StopReason.LOOP -> com.ayar.agent.R.string.agent_loop
        StopReason.TIMEOUT -> com.ayar.agent.R.string.agent_timeout
        StopReason.ERROR -> com.ayar.agent.R.string.agent_failed
    }

    private suspend fun askUser(ctx: Context, run: Run, step: AgentStep, call: ToolCall, risk: Risk): Decision {
        val d = CompletableDeferred<Decision>()
        run.pending = Pending(step, call, risk, d, runCatching { exec?.preview(call) }.getOrNull())
        changed()
        if (visibleChat != run.chat.id) runCatching { Notifier.agentApproval(ctx, run.chat.id,
            if (com.ayar.agent.phone.PhoneTools.isPhone(call.name)) com.ayar.agent.phone.PhoneUiText.describe(App.localized(ctx), call, private = true) // 3.3: nothing personal on the lock screen
            else call.name + " " + AgentLoop.argsText(call).take(200)) }
        return try { d.await() } finally { run.pending = null; Notifier.cancelAgentApproval(ctx); changed() }
    }

    /** «اجازه» / «رد» / «ویرایش» from the approval card or the notification. */
    fun decide(decision: Decision) { current?.pending?.reply?.complete(decision) }

    fun stop() {
        current?.pending?.reply?.complete(Decision(false, reason = "stopped"))
        exec?.kill()
        job?.cancel()
    }

    /** 3.0.1: finishing must never throw out of a catch block (that crashed the app with the original error lost). */
    private suspend fun safeFinish(ctx: Context, run: Run) {
        try { finish(ctx, run) } catch (e: CancellationException) { throw e } catch (e: Throwable) { com.ayar.agent.crash.CrashReporter.nonFatal("agent finish", e) }
    }

    private suspend fun finish(ctx: Context, run: Run) {
        run.ended = System.currentTimeMillis()
        withContext(Dispatchers.Main) {
            run.chat.messages += OfflineMessage("assistant", run.answer, run.answer, emptyList(), System.currentTimeMillis(), run.sources)
            run.chat.updated = System.currentTimeMillis()
        }
        withContext(Dispatchers.IO) {
            runCatching { OfflineChatStore.save(File(ctx.filesDir, com.ayar.agent.ui.OfflineChatActivity.CHATS_DIR), run.chat.copy(messages = ArrayList(run.chat.messages))) }
            runCatching { saveLog(ctx, run) }
        }
        if (visibleChat != run.chat.id) runCatching { Notifier.agentDone(ctx, run.chat.id, run.state == State.DONE, run.answer) }
    }

    // ---------------------------------------------------------------- log

    /** 3.3: personal data (numbers, message text, contact names, location, screen text) is masked unless the user turned that off. */
    fun logJson(run: Run): JSONObject {
        val R = com.ayar.agent.phone.PersonalRedactor
        val steps = JSONArray(); synchronized(run.steps) { run.steps.forEach { st ->
            steps.put(st.copy(thought = R.text(st.thought), args = R.args(st.tool, st.args), result = R.result(st.tool, st.result)).json()) } }
        val log = JSONArray(); synchronized(run.log) { run.log.forEach { log.put(R.logLine(it)) } }
        return JSONObject().put("id", run.id).put("chatId", run.chat.id).put("task", R.text(run.task)).put("model", run.model)
            .put("started", run.started).put("ended", run.ended).put("state", run.state.name).put("reason", run.reason?.name ?: "")
            .put("answer", R.text(run.answer)).put("steps", steps).put("log", log).put("redacted", R.enabled)
    }

    private fun saveLog(ctx: Context, run: Run) {
        val dir = runsDir(ctx).apply { mkdirs() }
        File(dir, run.id + ".json").writeText(logJson(run).toString(1))
        // keep the newest 100 runs
        dir.listFiles()?.sortedByDescending { it.name }?.drop(100)?.forEach { it.delete() }
    }

    /** Tool calls interrupted between STARTED and a terminal journal record need human reconciliation. */
    fun unresolvedCheckpoints(ctx: Context): List<AgentToolCheckpoint> =
        AgentCheckpointStore(File(ctx.filesDir, "agent_checkpoints")).unresolved()

    fun savedRuns(ctx: Context, chatId: String? = null): List<JSONObject> =
        (runsDir(ctx).listFiles()?.sortedByDescending { it.name } ?: emptyList()).mapNotNull { f -> runCatching { JSONObject(f.readText()) }.getOrNull() }
            .filter { chatId == null || it.optString("chatId") == chatId }

    /** Plain-text report of a run (export / share). */
    fun report(o: JSONObject): String = buildString {
        append("Nova agent run ").append(o.optString("id")).append('\n')
        append("model: ").append(o.optString("model")).append(" · state: ").append(o.optString("state")).append(" ").append(o.optString("reason")).append('\n')
        val dur = (o.optLong("ended") - o.optLong("started")).coerceAtLeast(0) / 1000
        append("duration: ").append(dur).append(" s\n\nTASK:\n").append(o.optString("task")).append("\n\n")
        val st = o.optJSONArray("steps") ?: JSONArray()
        for (i in 0 until st.length()) {
            val s = AgentStep.from(st.getJSONObject(i))
            append("--- step ").append(s.index).append(" [").append(s.status).append("] ").append(s.tool ?: "-").append(" (").append(s.durationMs / 1000.0).append(" s)\n")
            if (s.thought.isNotBlank()) append("thought: ").append(s.thought).append('\n')
            if (s.args.isNotBlank()) append("args: ").append(s.args).append('\n')
            if (s.risk.isNotBlank()) append("risk: ").append(s.risk).append('\n')
            if (s.result.isNotBlank()) append("result:\n").append(s.result).append('\n')
        }
        append("\nANSWER:\n").append(o.optString("answer")).append("\n\nLOG:\n")
        val lg = o.optJSONArray("log") ?: JSONArray()
        for (i in 0 until lg.length()) append(lg.optString(i)).append('\n')
    }

    // ---------------------------------------------------------------- memory

    /** After a run: a short summary and learned facts into the shared memory (never in a private chat or with auto-remember off). */
    private suspend fun remember(ctx: Context, run: Run, m: LocalModel) {
        val s = App.hub.settings
        val tk = App.server.toolkit
        val main = run.chat.id == s.mainOfflineChatId && !run.chat.privateMode // 4.0: the main thread's rolling summary
        if (run.chat.privateMode || run.state != State.DONE) return
        if (!s.memoryAuto || !tk.memoryReady()) {
            if (main) com.ayar.agent.runtime.MemoryBridge.addRolling(com.ayar.agent.chat.ThreadMemory.plainNote(listOf("user" to run.task, "assistant" to run.answer)))
            return
        }
        withContext(Dispatchers.IO) {
            runCatching {
                val tools = synchronized(run.steps) { run.steps.mapNotNull { it.tool }.distinct().joinToString(", ") }
                val turns = listOf("user" to run.task, "assistant" to ("[agent used: $tools]\n" + run.answer))
                val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", Memory.SUMMARY_SYSTEM))
                    .put(JSONObject().put("role", "user").put("content", Memory.transcript(turns)))
                val body = JSONObject().put("model", m.id).put("messages", msgs).put("stream", false).put("max_tokens", 400).put("temperature", 0.3)
                if (m.thinking) body.put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
                val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).readTimeout(180, TimeUnit.SECONDS).build()
                val req = Request.Builder().url(LocalLlm.baseUrl(s.offlinePort) + "/chat/completions")
                    .header("Authorization", "Bearer " + s.ensureOfflineApiKey())
                    .post(body.toString().toRequestBody("application/json".toMediaType())).build()
                // 4.0: a failed summary call stores the plain note instead of nothing
                val answer = runCatching { http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) "" else JSONObject(r.body?.string().orEmpty()).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
                } }.getOrDefault("")
                val sum = Memory.parseSummary(answer) ?: Memory.Summary("Agent task: " + run.task.take(200) + " → " + run.answer.take(300), emptyList())
                if (main) com.ayar.agent.runtime.MemoryBridge.addRolling(sum.summary)
                val clean = Memory.Summary(sum.summary, Memory.dedupe(sum.memories, emptyList()))
                val rel = "/tmp/armanx-agent-${run.id}.json"
                tk.guestFile(rel).apply { parentFile?.mkdirs(); writeText(Memory.summaryJson(clean)) }
                tk.runTool(Memory.summarizeCommand(rel, "agent-" + run.id, "عامل: " + run.task.take(60), "offline-agent:" + m.id))
                tk.guestFile(rel).delete()
                synchronized(run.log) { run.log += time() + " memory: summary saved (" + clean.memories.size + " facts)" }
                saveLog(ctx, run)
            }
        }
    }
}
