package com.ayar.agent.runtime

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.ayar.agent.AgentService
import com.ayar.agent.data.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.Proxy
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit

/** Steps of "get the offline model ready"; each one is skipped when its result is already there. */
enum class LlmStep { CHECK, APT, ENGINE_DOWNLOAD, ENGINE_INSTALL, MODEL_DOWNLOAD, CONFIGURE }

data class LlmProgress(val step: LlmStep, val fraction: Float?, val bytes: Long = 0, val total: Long? = null, val line: String? = null)

/**
 * 2.2 «مدل آفلاین»: downloads llama.cpp and a model (resumable, SHA-256-checked, mirrors), runs `llama-server` in the
 * built-in Ubuntu, health-checks it, stops it after an idle time and registers it in OpenCode's config. Lives in the
 * process (owned by [ServerController]) so a download or a running model survives leaving the screen; the foreground
 * service stays up meanwhile.
 */
class LocalLlmController(
    private val context: Context,
    private val rt: LinuxRuntime,
    private val settings: Settings,
    /** Rewrites OpenCode's config (provider + offline agent) and restarts OpenCode when it runs. */
    private val onModelsChanged: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.ayar.agent.crash.CrashReporter.coroutineHandler)
    private val main = Handler(Looper.getMainLooper())
    val log = LogRing(300)
    private val idle = IdleWatch()

    @Volatile var status = ServerStatus.STOPPED
        private set
    @Volatile var runningModel: LocalModel? = null
        private set
    @Volatile var startedAt = 0L
        private set
    @Volatile var installing = false
        private set
    @Volatile var progress: LlmProgress? = null
        private set
    @Volatile var error: InstallException? = null
        private set
    /** Why the last start failed, in plain words for the screen (null = it did not fail). */
    @Volatile var startError: String? = null
        private set
    /** Speed of the last answer in the offline chat (prompt / generation tokens per second). */
    @Volatile var lastSpeed: LocalLlm.Speed? = null

    @Volatile private var process: Process? = null
    private var installJob: Job? = null
    private var runJob: Job? = null
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() = main.post { listeners.forEach { it() }; AgentService.refresh(context) }

    val isRunning get() = status == ServerStatus.RUNNING || status == ServerStatus.STARTING
    /** Keep the foreground service while downloading or serving. */
    val busy get() = installing || isRunning

    val supported: Boolean get() = rt.abi == Abi.ARM64
    val linuxReady: Boolean get() = rt.isInstalled

    /** 2.8: the new engine (b13605) is unpacked. */
    fun engineInstalled(): Boolean = rt.guest(LocalLlm.READY_MARKER).isFile && rt.guest(LocalLlm.SERVER_BIN).isFile && !needApt()
    /** 2.8: the 2.2–2.7 engine (b13435) is still there (existing installs, until the new one is downloaded). */
    fun legacyEngineInstalled(): Boolean = rt.guest(LocalLlm.LEGACY_READY_MARKER).isFile && !needApt()
    /** Engine folder that can run [m] now, or null (download needed). */
    fun engineDirFor(m: LocalModel): String? = LocalLlm.engineDirFor(m, engineInstalled(), legacyEngineInstalled())
    fun needApt(): Boolean = !rt.guest(LocalLlm.APT_CHECK).exists()
    /** Weights and (2.8) the vision projector, both complete. */
    fun modelInstalled(m: LocalModel): Boolean = rt.guest(m.guestPath).let { it.isFile && it.length() == m.sizeBytes } &&
        (m.mmproj == null || rt.guest(m.mmprojGuestPath!!).let { it.isFile && it.length() == m.mmproj.sizeBytes })
    fun partialBytes(m: LocalModel): Long {
        fun part(p: String) = File(rt.guest(p).path + ".part").let { if (it.isFile) it.length() else 0L }
        fun whole(p: String, size: Long) = rt.guest(p).let { if (it.isFile && it.length() == size) size else 0L }
        val main = part(m.guestPath)
        val proj = m.mmproj?.let { part(m.mmprojGuestPath!!) + whole(m.mmprojGuestPath!!, it.sizeBytes) } ?: 0L
        val mainDone = whole(m.guestPath, m.sizeBytes)
        val sum = main + proj + mainDone
        return if (modelInstalled(m)) 0L else sum
    }
    fun installedModels(): List<LocalModel> = LocalLlm.MODELS.filter { modelInstalled(it) }
    /** 2.8: a saved choice always wins (no auto-switch on update); see [LocalLlm.resolveSelected]. */
    fun selected(): LocalModel = LocalLlm.resolveSelected(settings.offlineModelSaved, installedModels().map { it.id }.toSet())
    /** The chosen model is downloaded and an engine that runs it is in place. */
    fun ready(): Boolean = selected().let { modelInstalled(it) && engineDirFor(it) != null }
    fun anyReady(): Boolean = installedModels().any { engineDirFor(it) != null }
    /** 2.8: a vision model that can run now (for «switch to a model that sees pictures»). */
    fun readyVisionModel(): LocalModel? = installedModels().firstOrNull { it.vision && engineDirFor(it) != null }

    /** Writes OpenCode's config again (after the port, context or key changed) and restarts OpenCode when it runs. */
    fun registerInOpenCode() = runCatching { onModelsChanged() }

    fun freeBytes(): Long = rt.freeBytes()
    fun requiredSpace(m: LocalModel): Long =
        LocalLlm.requiredSpace(m.takeIf { !modelInstalled(it) }, engineDirFor(m) == null || (m.needsNewEngine && !engineInstalled())) - partialBytes(m)

    fun totalRamMb(): Long = try {
        val mi = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(mi)
        mi.totalMem / (1024 * 1024)
    } catch (_: Exception) { -1 }

    fun threads(): Int = LocalLlm.threads(settings.offlineThreads, Runtime.getRuntime().availableProcessors())
    fun ctx(): Int = LocalLlm.context(settings.offlineContext)
    /** 2.8: picture detail (image tokens); the setting when set, otherwise the model's own default. */
    fun imageTokens(m: LocalModel): Int = settings.offlineImageTokens.takeIf { it in 64..2048 } ?: m.imageTokens

    /** For OpenCode's config: installed models only (a model that is still downloading must not appear). */
    fun providerSpec(): LocalLlm.ProviderSpec? {
        if (!engineInstalled()) return null
        val ms = installedModels()
        if (ms.isEmpty()) return null
        return LocalLlm.ProviderSpec(ms.filter { engineDirFor(it) != null }.ifEmpty { return null }, settings.offlinePort,
            settings.ensureOfflineApiKey(), ctx(), Toolkit.commands(Toolkit.installed { rt.guest(it).exists() }),
            // 2.9: the shared memory's profile (local only; read straight from the Linux files)
            runCatching { rt.guest(Memory.PROFILE).takeIf { it.isFile }?.readText()?.take(8000) }.getOrNull().orEmpty())
    }

    private fun prefs() = LinuxRuntime.Prefs(settings.link2symlink, settings.sharedFolder, settings.httpProxy.ifBlank { null }, phoneStorage = settings.phoneStorageInLinux)
    private fun downloader() = HttpDownloader.withProxy(Installer.proxyOf(settings.httpProxy))

    // ---------------------------------------------------------------- download / install

    /** Downloads what is missing for [m] (engine, libgomp, model) and registers it in OpenCode. Resumes after a cancel. */
    /** 2.8: fetch only the new engine (existing installs on the 2.2–2.7 engine); the chosen model stays as it is. */
    fun updateEngine() { forceEngine = true; download(selected(), select = false) }
    @Volatile private var forceEngine = false

    fun download(m: LocalModel, select: Boolean = true) {
        if (installing) return
        installing = true; error = null; progress = null
        if (select) settings.offlineModel = m.id
        changed()
        installJob = scope.launch {
            val before = installedModels().map { it.id }.toSet()
            try {
                prepare(m) { p -> progress = p; changed() }
            } catch (e: CancellationException) {
                error = InstallException(InstallErrorKind.CANCELLED, null)
            } catch (e: InstallException) {
                error = e
            } catch (e: DownloadException) {
                error = InstallErrors.fromDownload(e)
            } catch (e: java.io.IOException) {
                val noSpace = e.message?.contains("ENOSPC") == true || e.message?.contains("No space", true) == true
                error = InstallException(if (noSpace) InstallErrorKind.NO_SPACE else InstallErrorKind.STORAGE, e.message)
            } catch (e: Exception) {
                error = InstallException(InstallErrorKind.STORAGE, e.message)
            } finally {
                installing = false; forceEngine = false
                if (installedModels().map { it.id }.toSet() != before) runCatching { onModelsChanged() }
                changed()
            }
        }
    }

    fun cancelDownload() { installJob?.cancel() }

    private suspend fun prepare(m: LocalModel, report: (LlmProgress) -> Unit) = withContext(Dispatchers.IO) {
        report(LlmProgress(LlmStep.CHECK, null))
        if (!supported) throw InstallException(InstallErrorKind.UNSUPPORTED_ABI, rt.abi?.name)
        if (!linuxReady) throw InstallException(InstallErrorKind.COMMAND, "linux not installed")
        val need = requiredSpace(m); val free = rt.freeBytes()
        if (free in 0 until need) throw InstallException(InstallErrorKind.NO_SPACE, "$free/$need")

        if (needApt()) {
            report(LlmProgress(LlmStep.APT, null))
            rt.refreshNetworkFiles()
            val r = rt.run(LocalLlm.aptCommand(), prefs()) { line -> report(LlmProgress(LlmStep.APT, null, line = line)) }
            if (!r.ok) throw commandError(r)
        }
        // 2.8: the new engine is needed for Qwen3.5 / Gemma 4, and for anyone without the old one; it replaces the old one
        if (!rt.guest(LocalLlm.READY_MARKER).isFile && (forceEngine || m.needsNewEngine || !rt.guest(LocalLlm.LEGACY_READY_MARKER).isFile)) {
            val f = LocalLlm.LLAMA
            val target = rt.guest(LocalLlm.guestArchive())
            val mirrors = ToolchainMirrors(github = settings.githubMirror.ifBlank { null })
            downloader().download(f.url(mirrors), target, f.sizeBytes, Checksum.Hex("SHA-256", f.sha256)) { st ->
                if (st is DownloadState.Running) report(LlmProgress(LlmStep.ENGINE_DOWNLOAD, st.bytes.toFloat() / f.sizeBytes, st.bytes, f.sizeBytes, f.fileName))
            }
            report(LlmProgress(LlmStep.ENGINE_INSTALL, null))
            val script = rt.guest("/tmp/armanx-llm-install.sh")
            script.parentFile?.mkdirs(); script.writeText(LocalLlm.installScript())
            val r = rt.run("sh /tmp/armanx-llm-install.sh", prefs()) { line -> report(LlmProgress(LlmStep.ENGINE_INSTALL, null, line = line)); log.add(line) }
            script.delete()
            if (!r.ok) throw commandError(r)
        }
        if (forceEngine) { report(LlmProgress(LlmStep.CONFIGURE, 1f)); return@withContext }
        val total = m.totalBytes
        val mainFile = rt.guest(m.guestPath)
        if (!(mainFile.isFile && mainFile.length() == m.sizeBytes)) {
            downloader().download(m.url(settings.hfMirror), mainFile, m.sizeBytes, Checksum.Hex("SHA-256", m.sha256)) { st ->
                when (st) {
                    is DownloadState.Running -> report(LlmProgress(LlmStep.MODEL_DOWNLOAD, st.bytes.toFloat() / total, st.bytes, total, m.title))
                    is DownloadState.Verifying -> report(LlmProgress(LlmStep.MODEL_DOWNLOAD, null, m.sizeBytes, total, m.title))
                    else -> Unit
                }
            }
        }
        // 2.8: the vision projector, from the same repo and revision, also SHA-256 checked
        m.mmproj?.let { part ->
            val f = rt.guest(m.mmprojGuestPath!!)
            if (!(f.isFile && f.length() == part.sizeBytes)) {
                downloader().download(m.mmprojUrl(settings.hfMirror)!!, f, part.sizeBytes, Checksum.Hex("SHA-256", part.sha256)) { st ->
                    when (st) {
                        is DownloadState.Running -> report(LlmProgress(LlmStep.MODEL_DOWNLOAD, (m.sizeBytes + st.bytes).toFloat() / total, m.sizeBytes + st.bytes, total, m.title + " · vision"))
                        is DownloadState.Verifying -> report(LlmProgress(LlmStep.MODEL_DOWNLOAD, null, total, total, m.title + " · vision"))
                        else -> Unit
                    }
                }
            }
        }
        report(LlmProgress(LlmStep.CONFIGURE, 1f))
    }

    /** Removes a model file (and a half-finished download). The engine stays: it is small. */
    fun delete(m: LocalModel) {
        if (runningModel?.id == m.id) stop()
        // 2.8: deleting the chosen model moves the choice to another installed one (e.g. old Qwen3 4B → Qwen3.5 4B)
        if (settings.offlineModelSaved == m.id) installedModels().firstOrNull { it.id != m.id }?.let { settings.offlineModel = it.id }
        val f = rt.guest(m.guestPath)
        f.delete(); File(f.path + ".part").delete()
        m.mmprojGuestPath?.let { p -> val g = rt.guest(p); g.delete(); File(g.path + ".part").delete() }
        runCatching { onModelsChanged() }
        changed()
    }

    /** Removes the engine and every model. */
    fun deleteAll() {
        stop()
        scope.launch {
            rt.guest(LocalLlm.MODELS_DIR).deleteRecursively()
            rt.run("rm -rf ${LocalLlm.DIR} ${LocalLlm.DL_DIR}", prefs())
            runCatching { onModelsChanged() }
            changed()
        }
    }

    // ---------------------------------------------------------------- run

    private val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
        .connectTimeout(2, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()

    fun healthy(): Boolean = try {
        http.newCall(Request.Builder().url("http://127.0.0.1:${settings.offlinePort}/health").build()).execute().use { it.code == 200 }
    } catch (_: Exception) { false }

    /**
     * 2.4.1: while llama-server reads a long prompt (OpenCode's, on a phone: a minute or more) its main loop cannot answer
     * `/slots`, so a timeout here means "busy", not "unknown". In 2.4 it meant unknown and an agent run longer than the idle
     * time could have the model stopped under it.
     */
    private fun slotsBusy(): Boolean? = try {
        http.newCall(Request.Builder().url("http://127.0.0.1:${settings.offlinePort}/slots")
            .header("Authorization", "Bearer " + settings.ensureOfflineApiKey()).build()).execute().use {
            if (it.code == 200) LocalLlm.slotsBusy(it.body?.string()) else null
        }
    } catch (_: java.io.InterruptedIOException) { true } catch (_: Exception) { null }

    /** Marks activity (a chat message was just sent), so the idle timer starts over. */
    fun touch() = idle.touch()

    fun startAsync(m: LocalModel = selected()) { scope.launch { start(m) } }

    /** Starts the chosen model (or switches to [m]); returns once it answers /health, or false when it failed. */
    suspend fun start(m: LocalModel = selected()): Boolean {
        if (status == ServerStatus.RUNNING && runningModel?.id == m.id && withContext(Dispatchers.IO) { healthy() }) { idle.touch(); return true }
        if (isRunning) { stop(); stopJob?.join() }
        startError = null
        if (engineDirFor(m) == null || !modelInstalled(m)) { startError = "not-installed"; status = ServerStatus.FAILED; changed(); return false }
        settings.offlineModel = m.id
        runningModel = m
        status = ServerStatus.STARTING
        changed()
        val job = scope.launch { runOnce(m) }
        runJob = job
        val deadline = System.currentTimeMillis() + START_TIMEOUT_MS + 2000
        while (System.currentTimeMillis() < deadline) {
            when (status) {
                ServerStatus.RUNNING -> return true
                ServerStatus.FAILED, ServerStatus.STOPPED -> return false
                else -> delay(300)
            }
        }
        return status == ServerStatus.RUNNING
    }

    /** Used by the chat fallback and the offline chat: start when needed. */
    suspend fun ensureRunning(): Boolean = start(runningModel?.takeIf { isRunning } ?: selected())

    @Volatile private var stopJob: Job? = null

    fun stop() {
        val p = process
        process = null
        runJob?.cancel(); runJob = null
        if (status == ServerStatus.STOPPED) return
        status = ServerStatus.STOPPING; changed()
        stopJob = scope.launch {
            val before = withContext(Dispatchers.IO) { serverProcesses() }
            p?.let { runCatching { it.destroy() }; runCatching { if (!it.waitFor(3, TimeUnit.SECONDS)) it.destroyForcibly() } }
            // 3.5: on Android destroy() and destroyForcibly() both send SIGTERM to proot only; make sure the traced
            // llama-server is gone too (by PID: TERM, wait, KILL, wait), so the model's RAM is really given back.
            withContext(Dispatchers.IO) { killLeftovers(before.map { it.pid }) }
            status = ServerStatus.STOPPED; runningModel = null; changed()
        }
    }

    /** 3.5: the llama-server processes of this app (proot wrapper + the server itself), with their RSS. */
    fun serverProcesses(): List<ProcScan.Proc> =
        runCatching { ProcScan.matching(java.io.File("/proc"), ProcScan.llamaNeedles(settings.offlinePort), android.os.Process.myPid()) }.getOrDefault(emptyList())

    /** 3.5: signals [pids] (plus any server process still found) until they exit; returns the PIDs that survived. */
    suspend fun killLeftovers(pids: List<Int>): List<Int> {
        val proc = java.io.File("/proc")
        val all = (pids + serverProcesses().map { it.pid }).distinct()
        if (all.isEmpty()) return emptyList()
        suspend fun waitGone(ms: Long): List<Int> {
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end) { if (ProcScan.survivors(proc, all).isEmpty()) return emptyList(); delay(150) }
            return ProcScan.survivors(proc, all)
        }
        var left = waitGone(1500)
        if (left.isNotEmpty()) { left.forEach { runCatching { android.os.Process.sendSignal(it, 15) } }; left = waitGone(3000) }
        if (left.isNotEmpty()) { left.forEach { runCatching { android.os.Process.sendSignal(it, 9) } }; left = waitGone(3000) }
        if (left.isNotEmpty()) log.add("[armanx] llama-server still alive after SIGKILL: pid " + left.joinToString())
        else log.add("[armanx] llama-server stopped (pid " + all.joinToString() + ")")
        return left
    }

    private suspend fun runOnce(m: LocalModel) = withContext(Dispatchers.IO) {
        if (healthy()) {
            // something already answers on the port (a server left over from a crash of the app, or another program)
            log.add("[armanx] port ${settings.offlinePort} is already in use")
            startError = "port"; status = ServerStatus.FAILED; changed(); return@withContext
        }
        val t = threads(); val c = ctx()
        val dir = engineDirFor(m) ?: LocalLlm.INSTALL_DIR
        val pb = rt.processBuilder(LocalLlm.serverCommand(m, settings.offlinePort, c, t, dir, imageTokens(m)), prefs(),
            LocalLlm.serverEnv(settings.ensureOfflineApiKey(), dir), "/root")
        log.add("[armanx] starting llama-server ${dir.substringAfterLast("llama-")}: ${m.fileName}" +
            (m.mmproj?.let { " + ${it.localName}" } ?: "") + ", ctx $c, threads $t")
        val p = try { pb.start() } catch (e: Exception) {
            log.add("[armanx] start failed: ${e.message}")
            startError = "exec"; status = ServerStatus.FAILED; changed(); return@withContext
        }
        process = p
        p.outputStream.close()
        // 3.0.1: bounded lines (llama-server can print very long lines, e.g. a whole prompt with --verbose)
        val reader = launch { runCatching { p.inputStream.bufferedReader().use { r -> BoundedLines.forEach(r, 4000) { log.add(it); true } } } }
        var up = false
        val deadline = System.currentTimeMillis() + START_TIMEOUT_MS
        while (p.isAlive && System.currentTimeMillis() < deadline && isActive) {
            if (healthy()) { up = true; break }
            delay(700)
        }
        if (!up) {
            val oom = log.snapshot().takeLast(30).any { it.contains("failed to allocate", true) || it.contains("out of memory", true) }
            startError = when { oom || (!p.isAlive && runCatching { p.exitValue() }.getOrNull() == 137) -> "memory"; p.isAlive -> "timeout"; else -> "crash" }
            if (isActive && status != ServerStatus.STOPPING) com.ayar.agent.crash.CrashReporter.processExit("llama-server", runCatching { p.exitValue() }.getOrNull(),
                "start failed: $startError · model ${m.id} ctx $c threads $t", log.snapshot().takeLast(60)) // 3.0.1
            if (p.isAlive) p.destroyForcibly()
            reader.cancel(); process = null
            if (status != ServerStatus.STOPPING) { status = ServerStatus.FAILED; runningModel = null; changed() }
            return@withContext
        }
        startedAt = System.currentTimeMillis()
        idle.touch()
        status = ServerStatus.RUNNING; changed()
        log.add("[armanx] ready on 127.0.0.1:${settings.offlinePort}")
        var idleStopped = false
        while (p.isAlive && isActive) {
            delay(IDLE_POLL_MS)
            if (idle.shouldStop(settings.offlineIdleMinutes, slotsBusy())) {
                idleStopped = true
                log.add("[armanx] idle for ${settings.offlineIdleMinutes} min: stopping to free memory")
                process = null
                runCatching { p.destroy(); if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly() }
                runCatching { killLeftovers(emptyList()) } // 3.5
                break
            }
        }
        reader.cancel()
        if (status == ServerStatus.RUNNING) {
            val code = runCatching { p.exitValue() }.getOrNull()
            if (!idleStopped && code != null && code != 0 && code != 143) {
                log.add("[armanx] llama-server exited (code $code)"); startError = if (code == 137) "memory" else "crash"; status = ServerStatus.FAILED
                com.ayar.agent.crash.CrashReporter.processExit("llama-server", code, "exited while serving · model ${m.id} ctx $c threads $t" +
                    if (com.ayar.agent.agent.AgentRunner.active) " · agent run active" else "", log.snapshot().takeLast(60)) // 3.0.1
            }
            else status = ServerStatus.STOPPED
            runningModel = null; process = null; changed()
        }
    }

    private fun commandError(r: LinuxRuntime.Result): InstallException = InstallException(
        when {
            InstallErrors.looksLikeNoSpace(r.tail) -> InstallErrorKind.NO_SPACE
            InstallErrors.looksLikeNetwork(r.tail) -> InstallErrorKind.NETWORK
            else -> InstallErrorKind.COMMAND
        },
        "exit ${r.exitCode}", r.tail,
    )

    companion object {
        const val START_TIMEOUT_MS = 180_000L // a 4–7 GB model can take a while to map from flash
        const val IDLE_POLL_MS = 30_000L
    }
}
