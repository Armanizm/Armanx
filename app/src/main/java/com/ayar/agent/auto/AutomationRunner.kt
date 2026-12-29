package com.ayar.agent.auto

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import com.ayar.agent.AgentService
import com.ayar.agent.App
import com.ayar.agent.Notifier
import com.ayar.agent.api.AgentEvent
import com.ayar.agent.api.Block
import com.ayar.agent.api.Detector
import com.ayar.agent.api.HistoryItem
import com.ayar.agent.api.ModelInfo
import com.ayar.agent.api.OpenCodeApi
import com.ayar.agent.api.PermissionDecision
import com.ayar.agent.api.PermissionReq
import com.ayar.agent.api.AgentInfo
import com.ayar.agent.chat.ModelFallback
import com.ayar.agent.runtime.LocalLlm
import com.ayar.agent.data.ServerMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs one automation: check conditions → (built-in) start the server → new session in the task's project →
 * send the prompt → answer permission requests (when the task auto-approves) → wait for idle → notify + history.
 * Works against the external server too, when it is reachable.
 */
object AutomationRunner {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.ayar.agent.crash.CrashReporter.coroutineHandler)
    private val running = ConcurrentHashMap<String, String>() // taskId → name

    val active: Boolean get() = running.isNotEmpty()
    val currentName: String? get() = running.values.firstOrNull()
    fun isRunning(taskId: String) = running.containsKey(taskId)

    fun launch(ctx: Context, taskId: String, manual: Boolean) {
        val store = AutoStore(ctx)
        val task = store.task(taskId) ?: return
        if (running.putIfAbsent(taskId, task.name) != null) return // already running
        // 4.6: a daily cap on automatic runs (manual «run now» is not counted)
        if (!manual && JobCaps.capReached(store.history(), System.currentTimeMillis(), java.time.ZoneId.systemDefault(), App.hub.settings.jobsDailyCap)) {
            store.addRun(RunRecord(taskId, System.currentTimeMillis(), 0, RunStatus.SKIPPED, null, "daily-cap"))
            running.remove(taskId)
            return
        }
        AgentService.refresh(ctx)
        scope.launch {
            val started = System.currentTimeMillis()
            store.addRun(RunRecord(taskId, started, 0, RunStatus.RUNNING, null, "", manual))
            val record = try {
                run(ctx, task, started, manual)
            } catch (e: CancellationException) {
                RunRecord(taskId, started, System.currentTimeMillis() - started, RunStatus.FAILED, null, "cancelled", manual)
            } catch (e: Exception) {
                RunRecord(taskId, started, System.currentTimeMillis() - started, RunStatus.FAILED, null,
                    AutoCodec.summarize(e.message ?: e.javaClass.simpleName), manual)
            }
            store.addRun(record)
            if (record.status != RunStatus.SKIPPED) writeReport(task, record)
            if (record.status != RunStatus.SKIPPED || manual) Notifier.automationResult(ctx, task, record)
            if (record.status != RunStatus.SKIPPED) com.ayar.agent.ui.Apks.announceNew(ctx)
            running.remove(taskId)
            JobInbox.mirror(ctx)
            AgentService.refresh(ctx)
        }
    }

    /** 2.3.1: Download/Armanx/Tasks/<task>/<time>.md, when the shared folder is on (best effort). */
    private fun writeReport(task: AutoTask, r: RunRecord) {
        runCatching {
            val rt = App.server.runtime
            if (!App.hub.settings.sharedFolder || rt.ensureSharedDirs() == null) return
            val dir = java.io.File(rt.sharedTasksDir(), com.ayar.agent.runtime.TaskReports.folderName(task.name, task.id)).apply { mkdirs() }
            java.io.File(dir, com.ayar.agent.runtime.TaskReports.fileName(r.startedAt)).writeText(
                com.ayar.agent.runtime.TaskReports.render(task.name, task.prompt, r.status.name, r.startedAt, r.durationMs, r.sessionId, r.summary))
        }
    }

    private suspend fun run(ctx: Context, task: AutoTask, started: Long, manual: Boolean): RunRecord {
        fun rec(st: RunStatus, sid: String?, summary: String) =
            RunRecord(task.id, started, System.currentTimeMillis() - started, st, sid, summary, manual)

        // conditions (a manual "run now" ignores them)
        if (!manual) {
            val unmet = task.conditions.unmet(onWifi(ctx), charging(ctx))
            if (unmet.isNotEmpty()) return rec(RunStatus.SKIPPED, null, "condition:" + unmet.joinToString(","))
        }
        val settings = App.hub.settings
        val config = if (settings.mode == ServerMode.BUILTIN) {
            if (!App.server.start()) return rec(RunStatus.FAILED, null, "server-start-failed")
            settings.builtinConnection(task.directory.ifBlank { settings.builtinDirectory })
        } else {
            settings.connection().copy(directory = task.directory.ifBlank { settings.directory }.ifBlank { null })
        }
        val api: OpenCodeApi = Detector.detect(config)
        // 4.6: a fresh session per run (never the main chat)
        val session = api.createSession(config.directory, "⏱ " + task.name)
        val llm = App.server.llm
        val offlineInfo: () -> Pair<ModelInfo, AgentInfo>? = {
            val inst = llm.installedModels()
            val lm = inst.firstOrNull { it.id == llm.selected().id && it.agentTools } ?: inst.firstOrNull { it.agentTools }
                ?: inst.firstOrNull { it.id == llm.selected().id } ?: inst.firstOrNull()
            lm?.let { ModelInfo(LocalLlm.PROVIDER_ID, it.id, it.title, LocalLlm.PROVIDER_NAME, free = true, contextLimit = llm.ctx().toLong()) to
                AgentInfo(LocalLlm.agentFor(it), "offline", null) }
        }
        val onlineAgent = AgentInfo(ModelFallback.onlineAgentId(null), "build", null)
        var model: ModelInfo?
        var agent: AgentInfo?
        if (task.offline) {
            if (settings.mode != ServerMode.BUILTIN || !llm.anyReady()) return rec(RunStatus.FAILED, session.id, "offline-model-missing")
            val o = offlineInfo() ?: return rec(RunStatus.FAILED, session.id, "offline-model-missing")
            if (!llm.ensureRunning()) return rec(RunStatus.FAILED, session.id, "offline-model-start-failed")
            model = o.first; agent = o.second
        } else {
            model = resolveModel(api, task.modelKey) ?: runCatching { api.onlineDefault() }.getOrNull() // 2.6.1: not the phone model by accident
            agent = onlineAgent
        }
        val tried = HashSet<String>().apply { model?.let { add(it.key) } }

        val doneRef = java.util.concurrent.atomic.AtomicReference(CompletableDeferred<String?>()) // null = idle, else error text
        val sent = java.util.concurrent.atomic.AtomicBoolean(false)
        val failure = java.util.concurrent.atomic.AtomicReference<com.ayar.agent.api.ServerError?>(null)
        val waiting = ConcurrentHashMap<String, PermissionReq>() // asked the user, not answered yet
        val handled = ConcurrentHashMap.newKeySet<String>()
        fun onPermission(req: PermissionReq) {
            if (!handled.add(req.id)) return
            when (JobPolicy.decide(req.action, req.resources, task.allow)) {
                JobDecision.APPROVE -> scope.launch { runCatching { api.replyPermission(req, PermissionDecision.ONCE) } }
                JobDecision.REJECT -> scope.launch { runCatching { api.replyPermission(req, PermissionDecision.REJECT) } }
                JobDecision.ASK -> { waiting[req.id] = req; Notifier.jobApproval(ctx, task.name, req) }
            }
        }
        val events = scope.launch {
            try {
                api.streamEvents { ev ->
                    if (ev.sessionId != session.id) return@streamEvents
                    when (ev) {
                        is AgentEvent.Idle -> if (sent.get()) doneRef.get().complete(null)
                        is AgentEvent.Failed -> { failure.set(ev.error); doneRef.get().complete(ev.error.message) }
                        is AgentEvent.PermissionAsked -> onPermission(ev.request)
                        // 5.16: automation steps count toward the provider's daily quota too
                        is AgentEvent.Usage -> runCatching {
                            val t = ev.usage.tokens
                            val (requests, tokens) = com.ayar.agent.runtime.ProviderQuota.usageDelta(
                                ev.messageId, t.input + t.output + t.reasoning, ev.accumulate)
                            settings.recordProviderUsage(ev.usage.providerId ?: model?.providerId, requests, tokens)
                        }
                        else -> Unit
                    }
                }
            } catch (_: Exception) {
                // stream dropped: the poll below still notices the end
            }
        }
        try {
            delay(500) // let the stream subscribe before the prompt
            api.prompt(session.id, task.prompt, model, agent)
            sent.set(true)
            val clock = JobClock(task.timeoutMinutes * 60_000L, JobCaps.APPROVAL_TIMEOUT_MS, System.currentTimeMillis())
            var attempts = 0
            while (true) {
                delay(2000)
                // fallback poll: permissions that arrived before the stream, answered ones, the end of the run
                val pend = runCatching { api.pendingPermissions().filter { it.sessionId == session.id } }.getOrNull()
                pend?.forEach { onPermission(it) }
                if (pend != null) waiting.keys.retainAll(pend.map { it.id }.toSet())
                val expired = clock.tick(System.currentTimeMillis(), waiting.isNotEmpty())
                if (expired != null) {
                    waiting.values.forEach { r -> runCatching { api.replyPermission(r, PermissionDecision.REJECT) }; Notifier.cancelPermission(ctx, r.id) }
                    runCatching { api.abort(session.id) }
                    val why = if (expired == JobClock.Expired.APPROVAL) "approval-timeout" else "max-runtime"
                    return rec(RunStatus.TIMEOUT, session.id, AutoCodec.summarize(why + " · " + lastText(api, session.id)))
                }
                if (!doneRef.get().isCompleted && waiting.isEmpty() && finishedByPoll(api, session.id, streamAlive = events.isActive)) doneRef.get().complete(null)
                if (!doneRef.get().isCompleted) continue
                val err = doneRef.get().await() ?: break
                // 4.6: online jobs use the fallback chain (offline jobs: the on-phone model only)
                val trig = failure.get()?.let { ModelFallback.trigger(it) }
                if (task.offline || trig == null || !settings.fallbackChain || attempts >= 4) return rec(RunStatus.FAILED, session.id, AutoCodec.summarize(err))
                attempts++
                val models = runCatching { api.models() }.getOrDefault(emptyList())
                val chain = ModelFallback.chain(models, model, ModelFallback.parseOrder(settings.fallbackOrder),
                    settings.openRouterKey.isNotBlank(), settings.tarsKey.isNotBlank(),
                    if (settings.mode == ServerMode.BUILTIN && llm.anyReady()) offlineInfo()?.first else null,
                    settings.fallbackFreeProviderIds()) // 5.14: fresh health-check reds are skipped for a while
                val next = ModelFallback.next(chain, tried, com.ayar.agent.chat.FallbackCooling.map, System.currentTimeMillis())
                    ?: return rec(RunStatus.FAILED, session.id, AutoCodec.summarize(err))
                tried.add(next.key)
                model = next
                agent = if (LocalLlm.isLocalProvider(next.providerId)) { llm.ensureRunning(); offlineInfo()?.second } else onlineAgent
                doneRef.set(CompletableDeferred())
                failure.set(null)
                api.prompt(session.id, task.prompt, next, agent)
            }
            return rec(RunStatus.SUCCESS, session.id, lastText(api, session.id))
        } finally {
            events.cancel()
            waiting.keys.forEach { Notifier.cancelPermission(ctx, it) }
        }
    }

    /** The last assistant message has finished text and no running tools (used when no Idle event arrived). */
    private suspend fun finishedByPoll(api: OpenCodeApi, sid: String, streamAlive: Boolean): Boolean {
        return try {
            val busy = busyState(api, sid)
            // with a live event stream and no status endpoint (OpenCode 2), wait for the Idle event
            if (busy == true || (busy == null && streamAlive)) return false
            if (busy == false) return api.messages(sid).lastOrNull() is HistoryItem.Assistant
            val last = api.messages(sid).lastOrNull()
            last is HistoryItem.Assistant && last.error == null && last.blocks.any { it is Block.Text && it.text.isNotBlank() } &&
                last.blocks.none { it is Block.Tool && (it.status == com.ayar.agent.api.ToolStatus.RUNNING || it.status == com.ayar.agent.api.ToolStatus.PENDING) }
        } catch (_: Exception) {
            false
        }
    }

    /** OpenCode 1 `GET /session/status`: true = busy/retry, false = idle (idle sessions are omitted), null = unknown. */
    private suspend fun busyState(api: OpenCodeApi, sid: String): Boolean? = try {
        if (api.version != com.ayar.agent.api.ApiVersion.V1) null
        else {
            val r = api.core.raw("GET", api.core.url("session/status", mapOf("directory" to api.core.config.directory)))
            if (r.code != 200 || !r.isJson) null
            else SessionStatusParser.busy(r.body, sid)
        }
    } catch (_: Exception) {
        null
    }

    private suspend fun lastText(api: OpenCodeApi, sid: String): String = try {
        val a = api.messages(sid).lastOrNull { it is HistoryItem.Assistant } as? HistoryItem.Assistant
        AutoCodec.summarize(a?.blocks?.filterIsInstance<Block.Text>()?.joinToString("\n") { it.text } ?: a?.error?.message)
    } catch (_: Exception) {
        ""
    }

    private suspend fun resolveModel(api: OpenCodeApi, key: String): ModelInfo? {
        if (key.isBlank()) return null
        return try {
            api.models().firstOrNull { it.providerId + "/" + it.modelId == key }
        } catch (_: Exception) {
            null
        }
    }

    fun onWifi(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    } catch (_: Exception) {
        false
    }

    fun charging(ctx: Context): Boolean {
        val i: Intent? = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val st = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        return st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
    }
}
