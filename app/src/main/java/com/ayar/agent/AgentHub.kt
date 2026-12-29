package com.ayar.agent

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.ayar.agent.api.AgentEvent
import com.ayar.agent.api.ApiException
import com.ayar.agent.api.ConnectionConfig
import com.ayar.agent.api.Detector
import com.ayar.agent.api.FailureKind
import com.ayar.agent.api.OpenCodeApi
import com.ayar.agent.api.PermissionDecision
import com.ayar.agent.api.PermissionReq
import com.ayar.agent.data.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Process-wide owner of the OpenCode client and its single SSE event stream. Screens subscribe to events;
 * the hub tracks running sessions and pending permissions and drives the foreground service + notifications.
 */
class AgentHub(private val app: Context) {
    enum class Link { DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING }

    val settings = Settings(app)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + com.ayar.agent.crash.CrashReporter.coroutineHandler)
    private val main = Handler(Looper.getMainLooper())

    @Volatile var api: OpenCodeApi? = null
        private set
    @Volatile var link = Link.DISCONNECTED
        private set
    var lastStreamError: ApiException? = null
        private set

    val busySessions: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** 4.0: hidden helper sessions (the memory summary's child session): their events never reach screens or notifications. */
    val quietSessions: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val pendingPermissions = ConcurrentHashMap<String, PermissionReq>()
    /** Session whose chat is on screen (no notification needed for it). */
    @Volatile var visibleSession: String? = null

    /** How long the server has been out of reach (drives the "is the Omalauncher terminal open?" card). */
    val reachability = com.ayar.agent.chat.Reachability()

    private val listeners = CopyOnWriteArraySet<(AgentEvent) -> Unit>()
    private val linkListeners = CopyOnWriteArraySet<(Link) -> Unit>()
    private var streamJob: Job? = null

    fun addListener(l: (AgentEvent) -> Unit) { listeners.add(l) }
    fun removeListener(l: (AgentEvent) -> Unit) { listeners.remove(l) }
    fun addLinkListener(l: (Link) -> Unit) { linkListeners.add(l) }
    fun removeLinkListener(l: (Link) -> Unit) { linkListeners.remove(l) }

    /** 5.25: the remote server is the one in use right now (header badge; phone tools stay local). */
    @Volatile var remoteInUse = false
        private set
    /** 5.25: one short Persian notice is owed to the chat after a remote → built-in fallback. */
    @Volatile var remoteFallbackNotice = false
    private var remoteDownUntil = 0L

    /**
     * Detects the server version and (re)starts the event stream. Throws [ApiException] on failure.
     * 5.25: when the remote server is on but unreachable (timeout or 5xx), fall back automatically to
     * the built-in server, skip the dead remote for a few minutes, and owe the chat one short notice.
     * A wrong password is reported, not hidden. Explicit configs (connect screen) never fall back.
     */
    suspend fun connect(config: ConnectionConfig? = null): OpenCodeApi {
        val cfg = config ?: run {
            val c = settings.connection()
            if (c.remote && System.currentTimeMillis() < remoteDownUntil && settings.onboardingDone)
                settings.builtinConnection() else c
        }
        setLink(Link.CONNECTING)
        val client = try {
            Detector.detect(cfg)
        } catch (e: ApiException) {
            if (config == null && cfg.remote &&
                com.ayar.agent.runtime.RemoteServer.fallbackable(e.kind, e.httpStatus) && settings.onboardingDone
            ) {
                remoteDownUntil = System.currentTimeMillis() + com.ayar.agent.runtime.RemoteServer.DOWN_SKIP_MS
                remoteFallbackNotice = true
                runCatching { App.server.startAsync() }
                return connect(settings.builtinConnection())
            }
            lastStreamError = e
            setLink(Link.DISCONNECTED); throw e
        }
        api = client
        remoteInUse = cfg.remote
        connectedDirectory = cfg.directory
        startStream(client)
        return client
    }

    private var connectJob: Job? = null

    /** 2.6.1: the folder the current connection (and its event stream) was made for; null = server default. */
    @Volatile var connectedDirectory: String? = null
        private set

    /**
     * Connects to the saved server in the background, retrying with backoff (1 s … 15 s) while it is not
     * reachable yet, e.g. right after launch before `opencode serve` is up. 5.1: for the built-in
     * server a "not OpenCode / wrong password" answer during the start grace period is transient
     * (the port answers before the API is ready), so it is retried too ([StartupConnect]); an
     * external server's wrong address/password still stops at once.
     */
    fun autoConnect() {
        if (api != null || connectJob?.isActive == true || !settings.canConnect) return
        connectJob = scope.launch {
            var backoff = 1000L
            val startedAt = System.currentTimeMillis()
            while (isActive && api == null) {
                try {
                    ensure(); return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ApiException) {
                    lastStreamError = e
                    val builtin = settings.mode == com.ayar.agent.data.ServerMode.BUILTIN
                    if (!com.ayar.agent.chat.StartupConnect.retry(e.kind, builtin, System.currentTimeMillis() - startedAt)) {
                        setLink(Link.DISCONNECTED); return@launch
                    }
                } catch (e: Exception) {
                    lastStreamError = ApiException(FailureKind.UNREACHABLE, e.message, cause = e)
                }
                setLink(Link.RECONNECTING)
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(15_000L)
            }
        }
    }

    private var inFlight: Deferred<OpenCodeApi>? = null

    /** Returns the client, connecting with saved settings if needed (concurrent callers share one attempt). */
    suspend fun ensure(): OpenCodeApi {
        api?.let { return it }
        val d = inFlight?.takeIf { it.isActive } ?: scope.async { connect() }.also { inFlight = it }
        return d.await()
    }

    /** "Try again" from the unreachable card: skip the backoff wait and attempt right now. */
    fun retryNow() {
        val client = api
        if (client == null) {
            connectJob?.cancel(); connectJob = null
            inFlight = null
            autoConnect()
        } else {
            startStream(client)
        }
    }

    /** True when the link has been down for over 10 s for a reachability reason (not a wrong password). */
    fun serverUnreachableLong(now: Long = System.currentTimeMillis()): Boolean {
        val e = lastStreamError
        if (link == Link.CONNECTED) return false
        if (e != null && e.kind != FailureKind.UNREACHABLE) return false
        return reachability.shouldShowHelp(now)
    }

    fun disconnect() {
        connectJob?.cancel(); connectJob = null
        streamJob?.cancel(); streamJob = null; api = null; remoteInUse = false
        busySessions.clear(); pendingPermissions.clear()
        setLink(Link.DISCONNECTED)
        AgentService.stop(app)
    }

    private fun startStream(client: OpenCodeApi) {
        streamJob?.cancel()
        streamJob = scope.launch(Dispatchers.IO) {
            var backoff = 1000L
            var first = true
            while (isActive) {
                try {
                    // after a drop, only report "connected" once the server really answers again
                    if (!first) client.info()
                    first = false
                    refreshPermissions(client)
                    setLink(Link.CONNECTED)
                    lastStreamError = null
                    client.streamEvents { ev -> backoff = 1000L; dispatch(ev) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ApiException) {
                    lastStreamError = e
                    if (e.kind == FailureKind.UNAUTHORIZED) { setLink(Link.DISCONNECTED); return@launch }
                } catch (e: Exception) {
                    lastStreamError = ApiException(FailureKind.UNREACHABLE, e.message, cause = e)
                }
                if (!isActive) break
                setLink(Link.RECONNECTING)
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(15_000L)
            }
        }
    }

    private suspend fun refreshPermissions(client: OpenCodeApi) {
        try {
            client.pendingPermissions().forEach { p ->
                if (pendingPermissions.put(p.id, p) == null) dispatch(AgentEvent.PermissionAsked(p))
            }
        } catch (_: Exception) {
            // optional endpoint; events still deliver new requests
        }
    }

    private fun dispatch(ev: AgentEvent) {
        // 5.16 «شمارندهٔ سهمیه»: every model step counts toward its provider's day, quiet helper
        // sessions included; the provider comes from the event (v1) or the prompt that started it (v2).
        if (ev is AgentEvent.Usage) runCatching {
            val pid = ev.usage.providerId ?: com.ayar.agent.runtime.ProviderQuota.sessionProvider(ev.sessionId)
            val t = ev.usage.tokens
            val (requests, tokens) = com.ayar.agent.runtime.ProviderQuota.usageDelta(
                ev.messageId, t.input + t.output + t.reasoning, ev.accumulate)
            settings.recordProviderUsage(pid, requests, tokens)
        }
        if (ev.sessionId != null && ev.sessionId in quietSessions) return // 4.0
        main.post {
            when (ev) {
                is AgentEvent.Busy -> markBusy(ev.sessionId)
                is AgentEvent.Idle -> markIdle(ev.sessionId, ev.interrupted)
                is AgentEvent.Failed -> {
                    if (ev.sessionId != visibleSession || !App.foreground) Notifier.error(app, ev.sessionId, ev.error)
                }
                is AgentEvent.PermissionAsked -> {
                    pendingPermissions[ev.request.id] = ev.request
                    if (ev.request.sessionId != visibleSession || !App.foreground) Notifier.permission(app, ev.request)
                }
                is AgentEvent.PermissionReplied -> {
                    pendingPermissions.remove(ev.requestId); Notifier.cancelPermission(app, ev.requestId)
                }
                else -> Unit
            }
            listeners.forEach { it(ev) }
        }
    }

    // ---- 5.26: a saved key reaches OpenCode only in the server environment at start, so saving one
    // while work is running marks a restart pending instead of silently keeping the old environment.
    private val keyRestart = com.ayar.agent.runtime.KeyRestart.Tracker()
    private var keyRestartJob: Job? = null

    /** A key restart is waiting for the current work to finish (Settings shows the note + button). */
    val keyRestartPending: Boolean get() = keyRestart.pending

    /**
     * A key (or the Cloudflare account id) changed: restart the built-in server now when it is idle,
     * otherwise mark it pending and restart by itself as soon as the last busy session ends, then
     * reconnect like the OpenRouter path always did.
     */
    fun requestKeyRestart(): com.ayar.agent.runtime.KeyRestart.Decision {
        val builtin = settings.mode == com.ayar.agent.data.ServerMode.BUILTIN
        val decision = keyRestart.request(builtin && App.server.isRunning, busySessions.size)
        when (decision) {
            com.ayar.agent.runtime.KeyRestart.Decision.NOW -> restartServerNow()
            com.ayar.agent.runtime.KeyRestart.Decision.PENDING -> watchKeyRestart()
            com.ayar.agent.runtime.KeyRestart.Decision.NONE -> Unit
        }
        return decision
    }

    /** «الان ریستارت کن»: restart at once even while work is running (the caller confirms first). */
    fun restartServerNow() {
        keyRestart.clear()
        keyRestartJob?.cancel(); keyRestartJob = null
        if (settings.mode != com.ayar.agent.data.ServerMode.BUILTIN || !App.server.isRunning) return
        scope.launch { App.server.restart(); disconnect(); autoConnect() }
    }

    private fun watchKeyRestart() {
        if (keyRestartJob?.isActive == true) return
        keyRestartJob = scope.launch {
            while (isActive && keyRestart.pending) {
                if (keyRestart.onBusyChanged(busySessions.size)) { restartServerNow(); break }
                delay(500)
            }
        }
    }

    fun markBusy(sessionId: String) {
        if (busySessions.add(sessionId)) AgentService.refresh(app)
    }

    private fun markIdle(sessionId: String, interrupted: Boolean) {
        if (busySessions.remove(sessionId)) {
            if (!interrupted && (sessionId != visibleSession || !App.foreground)) Notifier.done(app, sessionId)
            if (!interrupted) com.ayar.agent.ui.Apks.announceNew(app) // 2.1: offer to install an APK the agent just built
        }
        if (busySessions.isEmpty()) AgentService.stop(app) else AgentService.update(app)
    }

    fun reply(req: PermissionReq, decision: PermissionDecision, onError: (Exception) -> Unit = {}) {
        scope.launch {
            try {
                ensure().replyPermission(req, decision)
                pendingPermissions.remove(req.id)
                Notifier.cancelPermission(app, req.id)
                listeners.forEach { it(AgentEvent.PermissionReplied(req.sessionId, req.id)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    private fun setLink(l: Link) {
        link = l
        if (l == Link.DISCONNECTED && lastStreamError?.kind != FailureKind.UNREACHABLE) reachability.reset()
        else reachability.onLink(l == Link.CONNECTED, System.currentTimeMillis())
        main.post { linkListeners.forEach { it(l) } }
    }
}
