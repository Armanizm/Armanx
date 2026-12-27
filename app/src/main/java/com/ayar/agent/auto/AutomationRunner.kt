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
        val session = api.createSession(config.directory, "⏱ " + task.name)
        val model = resolveModel(api, task.modelKey)

        val done = CompletableDeferred<String?>() // null = idle, else error text
        val sent = java.util.concurrent.atomic.AtomicBoolean(false)
        val events = scope.launch {
            try {
                api.streamEvents { ev ->
                    if (ev.sessionId != session.id) return@streamEvents
                    when (ev) {
                        is AgentEvent.Idle -> if (sent.get()) done.complete(null)
                        is AgentEvent.Failed -> done.complete(ev.error.message)
                        is AgentEvent.PermissionAsked -> if (task.autoApprove) scope.launch {
                            runCatching { api.replyPermission(ev.request, autoDecision(ev.request)) }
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
            api.prompt(session.id, task.prompt, model ?: api.onlineDefault(), null) // 2.6.1: not the phone model by accident
            sent.set(true)
            val result = withTimeoutOrNull(task.timeoutMinutes * 60_000L) {
                // fallback poll: permissions that arrived before the stream, and the end of the run
                while (!done.isCompleted) {
                    delay(5000)
                    if (task.autoApprove) runCatching {
                        api.pendingPermissions().filter { it.sessionId == session.id }.forEach { api.replyPermission(it, autoDecision(it)) }
                    }
                    if (finishedByPoll(api, session.id, streamAlive = events.isActive)) done.complete(null)
                }
                done.await()
            }
            if (result == null && !done.isCompleted) {
                runCatching { api.abort(session.id) }
                return rec(RunStatus.TIMEOUT, session.id, lastText(api, session.id))
            }
            val err = done.await()
            val text = lastText(api, session.id)
            return if (err != null) rec(RunStatus.FAILED, session.id, AutoCodec.summarize(err)) else rec(RunStatus.SUCCESS, session.id, text)
        } finally {
            events.cancel()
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

    /**
     * 4.3: in private mode a deletion always needs the user's approval card; a scheduled task has nobody to ask, so it
     * is declined (the task's answer says so) instead of auto-approved.
     */
    private fun autoDecision(req: com.ayar.agent.api.PermissionReq): PermissionDecision =
        if (com.ayar.agent.App.hub.settings.privateMode && com.ayar.agent.runtime.PrivateMode.isDeletion(req.action, req.resources))
            PermissionDecision.REJECT else PermissionDecision.ALWAYS
}
