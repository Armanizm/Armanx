package com.ayar.agent.runtime

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.ayar.agent.AgentService
import com.ayar.agent.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit

/**
 * Runs `opencode serve` inside the built-in Linux. Owned by the process; [AgentService] keeps the process in the
 * foreground while the server runs. Health-checks every 15 s and restarts a crashed server with backoff.
 */
class ServerController(private val context: Context, private val settings: Settings) {
    val runtime = LinuxRuntime(context)
    val installer = Installer(runtime, settings)
    /** 2.1: APK build toolchain inside the same Linux. */
    val toolchain = ToolchainInstaller(context, runtime, settings).also { tc ->
        tc.onFinished = { if (wantRunning) scope.launch { restart() } }
    }
    /** 2.2: the offline model (llama.cpp) in the same Linux; registered in OpenCode's config when installed. */
    val llm = LocalLlmController(context, runtime, settings) {
        if (runtime.isInstalled) runCatching { installer.writeOpenCodeConfig(settings.autoApprove) }
        if (status == ServerStatus.RUNNING) scope.launch { restart() }
    }.also { l -> installer.localSpec = { l.providerSpec() } }
    /** 2.8: «جعبه‌ابزار عامل»; after a change AGENTS.md and the offline agent's prompt are rewritten. */
    val toolkit = ToolkitInstaller(context, runtime, settings) {
        if (runtime.isInstalled) runCatching {
            runtime.guest(GuestSetup.AGENTS_PATH).writeText(GuestSetup.agentsMd(ToolchainInstaller.present(runtime), ToolkitInstaller.commandsIn(runtime), com.ayar.agent.phone.PhoneBridge.agentsSection(context)))
            installer.writeOpenCodeConfig(settings.autoApprove)
        }
        if (status == ServerStatus.RUNNING) scope.launch { restart() }
    }
    val log = LogRing(500)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.ayar.agent.crash.CrashReporter.coroutineHandler)
    private val main = Handler(Looper.getMainLooper())
    private val restart = RestartPolicy()

    @Volatile var status = ServerStatus.STOPPED
        private set
    @Volatile var lastFailure: StartFailure.Kind? = null
        private set
    @Volatile var startedAt = 0L
        private set
    @Volatile private var process: Process? = null
    @Volatile private var preFailure: StartFailure.Kind? = null
    @Volatile private var wantRunning = false
    private var superviseJob: Job? = null

    private val listeners = CopyOnWriteArraySet<(ServerStatus) -> Unit>()
    fun addListener(l: (ServerStatus) -> Unit) { listeners.add(l) }
    fun removeListener(l: (ServerStatus) -> Unit) { listeners.remove(l) }

    val isRunning get() = status == ServerStatus.RUNNING || status == ServerStatus.STARTING
    val shouldKeepService get() = wantRunning || installing || toolchain.running || llm.busy || toolkit.busy

    // ---- install / update (runs here, not in a screen, so it survives leaving the screen) ----
    @Volatile var installing = false
        private set
    @Volatile var installProgress: InstallProgress? = null
        private set
    @Volatile var installError: InstallException? = null
        private set
    @Volatile var lastUpdateResult: String? = null
        private set
    private var installJob: Job? = null
    private val installListeners = CopyOnWriteArraySet<() -> Unit>()
    fun addInstallListener(l: () -> Unit) { installListeners.add(l) }
    fun removeInstallListener(l: () -> Unit) { installListeners.remove(l) }
    private fun installChanged() = main.post { installListeners.forEach { it() }; AgentService.refresh(context) }

    /** Starts (or resumes) the install; [update] = only fetch a newer OpenCode. */
    fun beginInstall(update: Boolean = false) {
        if (installing) return
        // 4.8: a 32-bit-only phone cannot run the Linux runtime; never start downloading there
        if (!Abi.has64Bit(android.os.Build.SUPPORTED_ABIS.toList())) {
            installError = InstallException(InstallErrorKind.UNSUPPORTED_ABI, android.os.Build.SUPPORTED_ABIS.joinToString()); installChanged(); return
        }
        installing = true; installError = null; installProgress = null; lastUpdateResult = null
        installChanged()
        installJob = scope.launch {
            val wasRunning = wantRunning
            try {
                if (update) {
                    lastRollback = null
                    val v = installer.updateOpenCode { p -> installProgress = p; installChanged() }
                    lastUpdateResult = v ?: ""
                    // 4.3: the new OpenCode must pass a health check (it starts the server); a failure brings the backup back
                    if (v != null) afterUpdate(v, keepRunning = wasRunning || wantRunning || settings.autoStartServer)
                } else {
                    installer.install { p -> installProgress = p; installChanged() }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                installError = InstallException(InstallErrorKind.CANCELLED, null)
            } catch (e: InstallException) {
                installError = e
            } catch (e: Exception) {
                installError = InstallException(InstallErrorKind.STORAGE, e.message)
            } finally {
                installing = false
                installChanged()
            }
        }
    }

    fun cancelInstall() { installJob?.cancel() }

    /** 4.3: why the last update was undone ("<step>: <detail>"), null when it was not. */
    @Volatile var lastRollback: String? = null
        private set

    /**
     * 4.3: health check of a freshly updated OpenCode ([SafeUpgrade]); on failure the backup is restored, the server
     * restarted on the old version and the user told. 4.1: the server also starts when the app's start skipped it for
     * this update (first start after 1.x → 2.x).
     */
    private suspend fun afterUpdate(version: String, keepRunning: Boolean) {
        val health = healthCheck(version)
        val verdict = SafeUpgrade.verdict(version, health)
        if (verdict is SafeUpgrade.Verdict.Failed) {
            log.add("[ayar] OpenCode $version failed its health check (${SafeUpgrade.describe(verdict)})")
            if (SafeUpgrade.shouldRollBack(verdict, installer.hasBackup())) {
                stop(); stopJob?.join()
                val restored = withContext(Dispatchers.IO) { installer.restoreBackup() }
                val old = runtime.installedOpenCodeVersion().orEmpty()
                log.add(if (restored) "[ayar] rolled back to OpenCode $old" else "[ayar] rollback failed: backup could not be restored")
                if (restored) {
                    lastRollback = SafeUpgrade.describe(verdict)
                    lastUpdateResult = null
                    main.post {
                        android.widget.Toast.makeText(context, com.ayar.agent.App.localized(context).getString(
                            com.ayar.agent.R.string.oc_rolled_back, version, old.ifBlank { "?" }), android.widget.Toast.LENGTH_LONG).show()
                    }
                }
                if (keepRunning) { delay(500); start() }
            }
            return
        }
        log.add("[ayar] OpenCode $version passed the health check")
        if (!keepRunning) stop()
    }

    /** The five checks of [SafeUpgrade]; leaves the server running on the new version. */
    private suspend fun healthCheck(version: String): SafeUpgrade.Health {
        val bin = runCatching { runtime.run("${GuestSetup.OPENCODE_BIN} --version", prefs()).tail.joinToString("\n") }.getOrNull()
        if (SafeUpgrade.versionOf(bin) == null) return SafeUpgrade.Health(bin, false, null, false, null)
        stop(); stopJob?.join(); delay(500)
        val started = start()
        if (!started) return SafeUpgrade.Health(bin, false, null, false, null)
        return withContext(Dispatchers.IO) {
            val info = runCatching { JSONObjectOrNull(api("GET", "api/info")) }.getOrNull()
            val apiVersion = info?.optString("version")?.takeIf { it.isNotBlank() }
            val sid = runCatching {
                JSONObjectOrNull(api("POST", "api/session", "{\"title\":\"armanx health check\"}"))?.let { o -> (o.optJSONObject("data") ?: o).optString("id") }
            }.getOrNull()?.takeIf { it.isNotBlank() }
            sid?.let { runCatching { api("DELETE", "api/session/$it") } }
            var accepted: Boolean? = null
            for (i in 0 until 6) { // the agent list can be empty for a moment right after the start
                accepted = SafeUpgrade.configAccepted(runCatching { api("GET", "api/agent?location%5Bdirectory%5D=" + GuestSetup.PROJECTS) }.getOrNull(), settings.privateMode)
                if (accepted != null) break
                delay(1000)
            }
            SafeUpgrade.Health(bin, true, apiVersion, sid != null, accepted)
        }
    }

    @Suppress("FunctionName")
    private fun JSONObjectOrNull(s: String?): org.json.JSONObject? = s?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }

    /** One authenticated call to the built-in server (health check only); null on a non-2xx answer. */
    private fun api(method: String, path: String, body: String? = null): String? {
        val b = Request.Builder().url("http://127.0.0.1:${settings.builtinPort}/$path")
            .header("Authorization", Credentials.basic("opencode", settings.ensureBuiltinPassword()))
        val json = "application/json".toMediaType()
        b.method(method, (body ?: if (method == "POST") "{}" else null)?.toRequestBody(json))
        return checkHttp.newCall(b.build()).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
    }

    private val checkHttp = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()


    private fun set(s: ServerStatus) {
        status = s
        main.post {
            listeners.forEach { it(s) }
            AgentService.refresh(context)
        }
    }

    private fun prefs() = LinuxRuntime.Prefs(settings.link2symlink, settings.sharedFolder, settings.httpProxy.ifBlank { null }, phoneStorage = settings.phoneStorageInLinux)

    /** Starts the server (no-op when it is already up). Returns once it answers the health check or failed. */
    suspend fun start(): Boolean {
        stopJob?.join() // a stop in progress must not overwrite the new status
        if (status == ServerStatus.RUNNING && withContext(Dispatchers.IO) { healthy() }) return true
        if (!runtime.isInstalled) { lastFailure = StartFailure.Kind.NOT_INSTALLED; set(ServerStatus.FAILED); return false }
        // 2.3.1: keep the agent guide current (new Download/Armanx paths reach existing installs too)
        withContext(Dispatchers.IO) {
            runCatching {
                val tc = ToolchainInstaller.present(runtime)
                runtime.guest(GuestSetup.AGENTS_PATH).writeText(GuestSetup.agentsMd(tc, ToolkitInstaller.commandsIn(runtime), com.ayar.agent.phone.PhoneBridge.agentsSection(context)))
                ToolchainInstaller.removeOldProjectAgents(runtime) // 2.6.1: no second copy of the Android section
            }
        }
        wantRunning = true
        AgentService.refresh(context) // enter the foreground before the long start
        superviseJob?.cancel()
        val job = scope.launch { supervise() }
        superviseJob = job
        // wait for the first outcome
        val deadline = System.currentTimeMillis() + START_TIMEOUT_MS + 2000
        while (System.currentTimeMillis() < deadline) {
            when (status) {
                ServerStatus.RUNNING -> return true
                ServerStatus.FAILED -> return false
                else -> delay(300)
            }
        }
        return status == ServerStatus.RUNNING
    }

    fun startAsync() { scope.launch { start() } }

    /** Stops the server; the process is killed off the main thread (destroy can take a few seconds under proot). */
    fun stop() {
        wantRunning = false
        superviseJob?.cancel(); superviseJob = null
        set(ServerStatus.STOPPING)
        val p = process
        process = null
        stopJob = scope.launch {
            killProcess(p)
            set(ServerStatus.STOPPED)
        }
    }
    @Volatile private var stopJob: Job? = null

    suspend fun restart(): Boolean {
        stop()
        stopJob?.join()
        // wait for the port to be released by the old server
        for (i in 0 until 20) { if (withContext(Dispatchers.IO) { probe(true) } == null) break; delay(250) }
        restart.onHealthy()
        return start()
    }

    private fun killProcess(p: Process?) {
        p ?: return
        runCatching { p.destroy() } // SIGTERM to proot; --kill-on-exit takes the guest processes with it
        runCatching { if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly() }
    }

    private suspend fun supervise() {
        while (wantRunning && kotlinx.coroutines.currentCoroutineContext().isActive) {
            val exit = runOnce()
            if (!wantRunning) break
            val kind = preFailure ?: StartFailure.classify(log.snapshot(), exit)
            val delayMs = restart.onCrash(System.currentTimeMillis())
            if (delayMs == null) {
                log.add("[ayar] server keeps crashing; auto-restart stopped")
                lastFailure = kind
                wantRunning = false
                set(ServerStatus.FAILED)
                break
            }
            lastFailure = kind
            // a port taken by another server will not free itself: stop instead of looping
            if (lastFailure == StartFailure.Kind.PORT_IN_USE || lastFailure == StartFailure.Kind.NOT_INSTALLED) {
                wantRunning = false; set(ServerStatus.FAILED); break
            }
            set(ServerStatus.CRASHED)
            log.add("[ayar] restarting in ${delayMs / 1000}s")
            delay(delayMs)
        }
    }

    /**
     * 4.2: re-reads the Tars model list (GET /v1/models, short timeout) when a key is saved and writes opencode.json
     * when it changed. A failure keeps the last good list. Never logs the key. Blocking; called on the IO thread.
     */
    fun refreshTars(timeoutMs: Int = 8_000): Tars.Fetch? {
        val key = settings.tarsKey
        if (key.isBlank()) return null
        val r = Tars.fetchModels(key, timeoutMs)
        when (r) {
            is Tars.Fetch.Ok -> {
                val enc = Tars.encode(r.models)
                if (enc != settings.tarsModels) {
                    settings.tarsModels = enc
                    if (runtime.isInstalled) runCatching { installer.writeOpenCodeConfig(settings.autoApprove) }
                }
                log.add("[ayar] Tars: ${r.models.size} models")
            }
            Tars.Fetch.BadKey -> log.add("[ayar] Tars: key refused (expired?); keeping the last model list")
            is Tars.Fetch.Failed -> log.add("[ayar] Tars: model list not refreshed (${r.why}); keeping the last one")
        }
        return r
    }

    /** One server lifetime; returns its exit code (null when it never exited, e.g. start timeout). */
    private suspend fun runOnce(): Int? = withContext(Dispatchers.IO) {
        set(ServerStatus.STARTING)
        preFailure = null
        runtime.refreshNetworkFiles()
        if (portTakenByOther()) {
            log.add("[ayar] port ${settings.builtinPort} is already in use by another program")
            preFailure = StartFailure.Kind.PORT_IN_USE
            return@withContext -1
        }
        refreshTars() // 4.2: the Tars model list, fresh at every start (the last good one stays on failure)
        // 5.5: rewrite opencode.json at every start, before the server reads it. It used to be written only on
        // install/settings changes, so after an app update the server kept the old config and a plain chat
        // routed to the new armanx-fast agent failed with «Agent not found: "armanx-fast"» on the phone.
        if (runtime.isInstalled) runCatching { installer.writeOpenCodeConfig(settings.autoApprove) }
        val pw = settings.ensureBuiltinPassword()
        val pb = runtime.processBuilder(GuestSetup.serveCommand(settings.builtinPort), prefs(), GuestSetup.serveEnv(pw, settings.openRouterKey, settings.tarsKey,
                FreeProviders.Provider.entries.associateWith { settings.freeProviderKey(it) }), GuestSetup.PROJECTS)
        log.add("[ayar] starting: opencode serve --hostname 127.0.0.1 --port ${settings.builtinPort}")
        val p = try { pb.start() } catch (e: Exception) {
            log.add("[ayar] start failed: ${e.message}")
            return@withContext -1
        }
        process = p
        startedAt = System.currentTimeMillis()
        p.outputStream.close()
        val reader = launch(Dispatchers.IO) {
            runCatching { p.inputStream.bufferedReader().forEachLine { log.add(it) } }
        }
        // wait until healthy
        var up = false
        val deadline = System.currentTimeMillis() + START_TIMEOUT_MS
        while (p.isAlive && System.currentTimeMillis() < deadline) {
            if (healthy()) { up = true; break }
            delay(700)
        }
        if (!up) {
            if (p.isAlive) { log.add("[ayar] server did not answer in ${START_TIMEOUT_MS / 1000}s"); p.destroyForcibly() }
            reader.cancel()
            return@withContext if (p.isAlive) null else runCatching { p.exitValue() }.getOrNull()
        }
        set(ServerStatus.RUNNING)
        log.add("[ayar] server ready on 127.0.0.1:${settings.builtinPort}")
        var healthyFor = 0L
        var fails = 0
        while (p.isAlive && wantRunning) {
            delay(HEALTH_INTERVAL_MS)
            if (healthy()) { fails = 0; healthyFor += HEALTH_INTERVAL_MS; if (healthyFor > 120_000) restart.onHealthy() }
            else if (++fails >= 4) { log.add("[ayar] health check failed 4×; restarting"); p.destroyForcibly(); break }
        }
        val code = runCatching { p.waitFor() }.getOrNull()
        if (wantRunning) log.add("[ayar] server exited (code $code)")
        reader.cancel()
        code
    }

    private val http = OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()

    /** `GET /global/health` (1.x) or `/api/info` (2.x) with the built-in password. */
    fun healthy(): Boolean = probe(true) == 200

    /** Something answers on the port but rejects our password → another server (e.g. one started in Termux). */
    private fun portTakenByOther(): Boolean = probe(true).let { it == 401 || it == 403 }

    private fun probe(auth: Boolean): Int? {
        for (path in listOf("global/health", "api/info")) {
            try {
                val b = Request.Builder().url("http://127.0.0.1:${settings.builtinPort}/$path")
                if (auth) b.header("Authorization", Credentials.basic("opencode", settings.ensureBuiltinPassword()))
                http.newCall(b.build()).execute().use { r ->
                    val json = r.header("Content-Type")?.contains("json") == true
                    if (r.code == 200 && json) return 200
                    if (r.code == 401 || r.code == 403) return r.code
                }
            } catch (_: Exception) {
                return null
            }
        }
        return 404
    }

    companion object {
        const val START_TIMEOUT_MS = 90_000L // first start under proot on a slow phone can take a while
        const val HEALTH_INTERVAL_MS = 15_000L
    }
}
