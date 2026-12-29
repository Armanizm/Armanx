package com.ayar.agent.goals

import android.content.Context
import com.ayar.agent.App
import com.ayar.agent.Notifier
import com.ayar.agent.agent.ApprovalLevel
import com.ayar.agent.api.AgentEvent
import com.ayar.agent.api.Block
import com.ayar.agent.api.Detector
import com.ayar.agent.api.HistoryItem
import com.ayar.agent.api.PermissionDecision
import com.ayar.agent.api.PermissionReq
import com.ayar.agent.data.ServerMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 3.2: a goal session with an online model through OpenCode (the built-in server or the user's own): a new OpenCode
 * session per goal session, the checkpoint asked for as a `<checkpoint>{…}</checkpoint>` block at the end of the answer.
 * OpenCode's permission requests follow the goal's approval mode: «خودکار» (confirmed) allows them; otherwise the goal
 * waits for «اجازه»/«رد» like an offline goal (a late «اجازه» pre-approves the same request in the next session).
 */
object GoalOnline {
    /** 3.3: [phone] = names of the phone tools online models may use through `armanx-phone` (empty = none / switch off). */
    fun prompt(g: Goal, ck: Checkpoint?, lastCycle: String?, session: Int, phone: List<String> = emptyList()): String = buildString {
        append("[Nova background goal — session ").append(session).append(" of at most ").append(g.budget.maxSessions)
        append(". Nobody can answer questions now. Work step by step; keep notes in ").append(GoalPrompt.folder(g.id)).append(".]\n\n")
        append(GoalPrompt.task(g, ck, lastCycle))
        if (phone.isNotEmpty()) append("\nPhone abilities you may use (the user allowed them): `armanx-phone list` shows the schemas, `armanx-phone call <tool> '<json>'` runs one: ")
            .append(phone.joinToString(", ")).append(". Calls may wait for the user's approval; if denied, do not retry.\n")
        append("\nWhen you stop (goal done, or this session has done enough), end your reply with exactly one block:\n")
        append("<checkpoint>{\"status\":\"done|continue|blocked\",\"progress\":\"… (Persian)\",\"next_steps\":\"…\",\"files\":\"…\"}</checkpoint>")
    }

    fun permKey(r: PermissionReq) = "perm:" + r.action + ":" + r.resources.sorted().joinToString(",")

    suspend fun run(ctx: Context, g: Goal, ck: Checkpoint?, lastCycle: String?, live: GoalRunner.Live): SessionEnd = coroutineScope {
        val t0 = System.currentTimeMillis()
        val session = g.sessions + 1
        val settings = App.hub.settings
        val config = if (settings.mode == ServerMode.BUILTIN) {
            if (!App.server.start()) throw IllegalStateException("server-start-failed")
            settings.builtinConnection(settings.builtinDirectory)
        } else settings.connection()
        val api = withContext(Dispatchers.IO) { Detector.detect(config) }
        val ses = api.createSession(config.directory, "🎯 " + g.title)
        val model = runCatching { api.models().firstOrNull { it.providerId + "/" + it.modelId == g.model.id } }.getOrNull() ?: api.onlineDefault()
        val done = CompletableDeferred<String?>()
        val sent = java.util.concurrent.atomic.AtomicBoolean(false)
        val answered = java.util.Collections.synchronizedSet(HashSet<String>())
        val holdEnd = CompletableDeferred<Unit>()
        suspend fun onPermission(r: PermissionReq) {
            if (!answered.add(r.id)) return
            val auto = g.effectiveLevel == ApprovalLevel.AUTO
            val key = permKey(r)
            if (auto || key in (ck?.approved ?: emptyList())) { runCatching { api.replyPermission(r, PermissionDecision.ONCE) }; return }
            val st = GoalEngine.store(ctx)
            val ask = CompletableDeferred<Boolean>()
            live.onlineAsk = ask
            val what = r.action + " " + (r.message ?: r.resources.joinToString(" ")).take(300)
            st.update(g.id) { it.copy(state = GoalMachine.next(it.state, GoalEvent.NEED_APPROVAL) ?: it.state,
                pending = PendingAsk(r.action, (r.message ?: r.resources.joinToString("\n")).take(2000), "opencode", key, System.currentTimeMillis(), live = true)) }
            GoalEngine.changed()
            st.get(g.id)?.let { Notifier.goalApproval(ctx, it, what) }
            val allow = withTimeoutOrNull(GoalPlanner.APPROVAL_HOLD_MS) { ask.await() }
            live.onlineAsk = null
            if (allow == null) { holdEnd.complete(Unit); return }
            Notifier.cancelGoalApproval(ctx, g.id)
            st.update(g.id) { it.copy(state = GoalMachine.next(it.state, GoalEvent.APPROVED_LIVE) ?: it.state, pending = null) }
            GoalEngine.changed()
            runCatching { api.replyPermission(r, if (allow) PermissionDecision.ONCE else PermissionDecision.REJECT) }
        }
        val events = launch(Dispatchers.IO) {
            runCatching {
                api.streamEvents { ev ->
                    if (ev.sessionId != ses.id) return@streamEvents
                    when (ev) {
                        is AgentEvent.Idle -> if (sent.get()) done.complete(null)
                        is AgentEvent.Failed -> done.complete(ev.error.message)
                        is AgentEvent.PermissionAsked -> launch { onPermission(ev.request) }
                        // 5.16: goal steps count toward the provider's daily quota too
                        is AgentEvent.Usage -> runCatching {
                            val t = ev.usage.tokens
                            val (requests, tokens) = com.ayar.agent.runtime.ProviderQuota.usageDelta(
                                ev.messageId, t.input + t.output + t.reasoning, ev.accumulate)
                            settings.recordProviderUsage(ev.usage.providerId ?: model?.providerId, requests, tokens)
                        }
                        else -> Unit
                    }
                }
            }
        }
        val poll = launch(Dispatchers.IO) {
            while (!done.isCompleted) {
                delay(5000)
                runCatching { api.pendingPermissions().filter { it.sessionId == ses.id }.forEach { launch { onPermission(it) } } }
                runCatching {
                    val last = api.messages(ses.id).lastOrNull()
                    if (sent.get() && !events.isActive && last is HistoryItem.Assistant && last.blocks.any { it is Block.Text && it.text.isNotBlank() } &&
                        last.blocks.none { it is Block.Tool && (it.status == com.ayar.agent.api.ToolStatus.RUNNING || it.status == com.ayar.agent.api.ToolStatus.PENDING) }) done.complete(null)
                }
            }
        }
        try {
            delay(500)
            // 5.25: phone abilities never run on the remote server; they stay local, always
            val phone = if (com.ayar.agent.runtime.RemoteServer.phoneToolsAllowed(com.ayar.agent.App.hub.remoteInUse) &&
                com.ayar.agent.phone.PhoneSettings(ctx).allowOnline) com.ayar.agent.phone.PhoneAccess.exposedSpecs(ctx, online = true).map { it.name } else emptyList()
            api.prompt(ses.id, prompt(g, ck, lastCycle, session, phone), model, null)
            sent.set(true)
            // whichever comes first: the end, an unanswered approval, or the time budget
            val held = withTimeoutOrNull(GoalPlanner.sessionLimitMs(g)) {
                kotlinx.coroutines.selects.select<Boolean> {
                    done.onAwait { false }
                    holdEnd.onAwait { true }
                }
            }
            val now = System.currentTimeMillis()
            if (held == null || held == true) {
                runCatching { api.abort(ses.id) }
                val kind = if (held == true) EndKind.APPROVAL_HOLD else EndKind.TIME_BUDGET
                return@coroutineScope SessionEnd(kind, GoalPlanner.fallbackCheckpoint(g, session, kind, lastText(api, ses.id), emptyList(), now), now - t0)
            }
            val err = done.await()
            val text = lastText(api, ses.id)
            if (err != null) return@coroutineScope SessionEnd(EndKind.ERROR, GoalPlanner.fallbackCheckpoint(g, session, EndKind.ERROR, text, emptyList(), now), now - t0, err.take(200))
            val (clean, tagged) = Checkpoint.fromText(g.id, g.cycle.coerceAtLeast(1), session, text, now)
            SessionEnd(if (tagged != null) EndKind.CHECKPOINT else EndKind.ANSWER, tagged ?: GoalPlanner.fallbackCheckpoint(g, session, EndKind.ANSWER, clean, emptyList(), now), now - t0)
        } catch (e: kotlinx.coroutines.CancellationException) {
            withContext(kotlinx.coroutines.NonCancellable) { runCatching { api.abort(ses.id) } }
            throw e
        } finally {
            events.cancel(); poll.cancel()
        }
    }

    private suspend fun lastText(api: com.ayar.agent.api.OpenCodeApi, sid: String): String = try {
        val a = api.messages(sid).lastOrNull { it is HistoryItem.Assistant } as? HistoryItem.Assistant
        a?.blocks?.filterIsInstance<Block.Text>()?.joinToString("\n") { it.text } ?: a?.error?.message.orEmpty()
    } catch (_: Exception) { "" }
}
