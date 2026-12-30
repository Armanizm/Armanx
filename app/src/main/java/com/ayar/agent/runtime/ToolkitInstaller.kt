package com.ayar.agent.runtime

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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArraySet

/** What the toolkit screen shows while an install runs. */
data class ToolkitProgress(
    val itemId: String,
    val step: Step,
    /** 0..1 or null (indeterminate). */
    val fraction: Float?,
    val bytes: Long = 0,
    val total: Long? = null,
    val line: String? = null,
) {
    enum class Step { APT, DOWNLOAD, SETUP, UNINSTALL }
}

/**
 * 2.8 «جعبه‌ابزار عامل»: runs [Toolkit]'s plan for one item at a time inside the built-in Ubuntu (apt through the
 * user's apt mirror, pinned downloads with the GitHub / Hugging Face mirrors, then wrappers), and keeps the agent's
 * AGENTS.md and the offline agent's prompt in step with what is installed. Lives in the process (owned by the app's
 * [ServerController]) so an install survives leaving the screen.
 */
class ToolkitInstaller(
    private val context: Context,
    private val rt: LinuxRuntime,
    private val settings: Settings,
    /** AGENTS.md / OpenCode config rewrite after a change (the offline prompt lists the installed tools). */
    private val onChanged: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.ayar.agent.crash.CrashReporter.coroutineHandler)
    private val main = Handler(Looper.getMainLooper())
    val log = LogRing(300)

    @Volatile var running: String? = null
        private set
    @Volatile var progress: ToolkitProgress? = null
        private set
    @Volatile var error: Pair<String, InstallException>? = null
        private set
    private var job: Job? = null
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() = main.post { listeners.forEach { it() }; AgentService.refresh(context) }

    val busy get() = running != null
    val linuxReady get() = rt.isInstalled
    val supported get() = rt.abi == Abi.ARM64

    private fun exists(p: String) = rt.guest(p).exists()
    fun installed(item: Toolkit.Item): Boolean = exists(item.check)
    fun installedItems(): List<Toolkit.Item> = Toolkit.installed(::exists)
    fun installedZims(): List<Toolkit.Download> = Toolkit.installedZims(::exists)
    fun plan(item: Toolkit.Item, zimId: String? = null): Toolkit.Plan = Toolkit.plan(listOf(item), zimId, ::exists)
    fun freeBytes(): Long = rt.freeBytes()

    /** The apt mirror in use (empty = Ubuntu's own), shown on the screen so a slow/blocked mirror is easy to spot. */
    fun aptMirror(): String = settings.aptMirror.ifBlank { RuntimeSources.defaultAptMirror(rt.abi ?: Abi.ARM64) }

    /** True when this OCR / STT can be used by the offline chat's quick actions. */
    fun ocrReady() = installed(Toolkit.OCR)
    /** 2.9: the shared memory command is installed. */
    fun memoryReady() = supported && linuxReady && installed(Toolkit.MEMORY)
    fun installedEmbeds(): List<Toolkit.Download> = Toolkit.installedEmbeds(::exists)

    /**
     * 3.5: an app update brings a newer armanx-mem (e.g. the keyword-search fix); rewrite the installed copy when it
     * differs so nobody has to reinstall «حافظه». The user's data (~/.armanx/memory) is never touched. True = rewritten.
     */
    fun refreshMemScript(): Boolean = runCatching {
        if (!memoryReady()) return@runCatching false
        val f = rt.guest(Toolkit.MEM_PY)
        val want = ToolkitScripts.MEM_PY.trimEnd('\n') + "\n"
        if (f.isFile && f.readText() == want) return@runCatching false
        f.parentFile?.mkdirs()
        val tmp = java.io.File(f.parentFile, f.name + ".new")
        tmp.writeText(want)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        true
    }.getOrDefault(false)
    /** A file inside the built-in Linux (for the memory screen: profile, import/export files). */
    fun guestFile(path: String): java.io.File = rt.guest(path)
    fun sttReady() = installed(Toolkit.STT)

    private fun prefs() = LinuxRuntime.Prefs(settings.link2symlink, settings.sharedFolder, settings.httpProxy.ifBlank { null }, phoneStorage = settings.phoneStorageInLinux)
    private fun downloader() = HttpDownloader.withProxy(Installer.proxyOf(settings.httpProxy))

    /** Installs [item] (and the Wikipedia file [zimId] for «دانش آفلاین»); resumes downloads after a cancel. */
    fun install(item: Toolkit.Item, zimId: String? = null) {
        if (busy) return
        running = item.id; error = null; progress = null
        changed()
        job = scope.launch {
            try {
                doInstall(item, zimId) { p -> progress = p; changed() }
            } catch (e: CancellationException) {
                error = item.id to InstallException(InstallErrorKind.CANCELLED, null)
            } catch (e: InstallException) {
                error = item.id to e
            } catch (e: DownloadException) {
                error = item.id to InstallErrors.fromDownload(e)
            } catch (e: java.io.IOException) {
                val noSpace = e.message?.contains("ENOSPC") == true || e.message?.contains("No space", true) == true
                error = item.id to InstallException(if (noSpace) InstallErrorKind.NO_SPACE else InstallErrorKind.STORAGE, e.message)
            } catch (e: Exception) {
                error = item.id to InstallException(InstallErrorKind.STORAGE, e.message)
            } finally {
                running = null; progress = null
                runCatching { onChanged() }
                changed()
            }
        }
    }

    fun uninstall(item: Toolkit.Item) {
        if (busy) return
        running = item.id; error = null
        progress = ToolkitProgress(item.id, ToolkitProgress.Step.UNINSTALL, null)
        changed()
        job = scope.launch {
            try {
                val script = rt.guest("/tmp/armanx-toolkit-rm.sh")
                script.parentFile?.mkdirs(); script.writeText(Toolkit.uninstallScript(item, installedItems()))
                val r = rt.run("sh /tmp/armanx-toolkit-rm.sh", prefs()) { line -> log.add(line); progress = ToolkitProgress(item.id, ToolkitProgress.Step.UNINSTALL, null, line = line); changed() }
                script.delete()
                if (!r.ok) throw commandError(r)
            } catch (e: CancellationException) {
                error = item.id to InstallException(InstallErrorKind.CANCELLED, null)
            } catch (e: InstallException) {
                error = item.id to e
            } catch (e: Exception) {
                error = item.id to InstallException(InstallErrorKind.STORAGE, e.message)
            } finally {
                running = null; progress = null
                runCatching { onChanged() }
                changed()
            }
        }
    }

    /** Removes one downloaded Wikipedia file (2.9: or embedding model). */
    fun deleteZim(z: Toolkit.Download) {
        rt.guest(z.guestPath).delete()
        java.io.File(rt.guest(z.guestPath).path + ".part").delete()
        changed()
    }

    /** 4.3: Settings › Storage deleted a file here (AGENTS.md / offline prompt are rewritten by the listener). */
    fun notifyChanged() = changed()

    fun cancel() { job?.cancel() }

    private suspend fun doInstall(item: Toolkit.Item, zimId: String?, report: (ToolkitProgress) -> Unit) = withContext(Dispatchers.IO) {
        if (!supported) throw InstallException(InstallErrorKind.UNSUPPORTED_ABI, rt.abi?.name)
        if (!linuxReady) throw InstallException(InstallErrorKind.COMMAND, "linux not installed")
        val plan = plan(item, zimId)
        val free = rt.freeBytes()
        val need = plan.installedBytes + plan.downloadBytes / 2 + 100_000_000L
        if (free in 0 until need) throw InstallException(InstallErrorKind.NO_SPACE, "$free/$need")
        if (plan.apt.isNotEmpty()) {
            report(ToolkitProgress(item.id, ToolkitProgress.Step.APT, null))
            rt.refreshNetworkFiles()
            val r = rt.run(Toolkit.aptCommand(plan.apt), prefs()) { line ->
                log.add(line); report(ToolkitProgress(item.id, ToolkitProgress.Step.APT, null, line = line))
            }
            if (!r.ok) throw commandError(r)
        }
        val total = plan.downloads.sumOf { it.sizeBytes }.coerceAtLeast(1)
        var before = 0L
        for (d in plan.downloads) {
            val target = rt.guest(d.downloadPath)
            downloader().download(d.url(settings.githubMirror.ifBlank { null }, settings.hfMirror.ifBlank { null }), target, d.sizeBytes,
                Checksum.Hex("SHA-256", d.sha256)) { st ->
                if (st is DownloadState.Running) report(ToolkitProgress(item.id, ToolkitProgress.Step.DOWNLOAD,
                    (before + st.bytes).toFloat() / total, before + st.bytes, total, d.fileName))
            }
            before += d.sizeBytes
        }
        report(ToolkitProgress(item.id, ToolkitProgress.Step.SETUP, null))
        val script = rt.guest("/tmp/armanx-toolkit.sh")
        script.parentFile?.mkdirs(); script.writeText(plan.script)
        val r = rt.run("sh /tmp/armanx-toolkit.sh", prefs()) { line -> log.add(line); report(ToolkitProgress(item.id, ToolkitProgress.Step.SETUP, null, line = line)) }
        script.delete()
        if (!r.ok) throw commandError(r)
    }

    /** Runs a toolkit command on a file the app wrote into the guest's /tmp; returns its output (null on failure). */
    /** 3.0 agent: runs [command] in the guest and returns the exit code and the whole output (capped at [cap] chars). */
    suspend fun exec(command: String, cwd: String = "/root", cap: Int = 400_000, onProcess: (Process) -> Unit = {}): Pair<Int, String> = withContext(Dispatchers.IO) {
        val sb = StringBuilder()
        val r = rt.run(command, prefs(), cwd = cwd, onProcess = onProcess) { line -> if (sb.length < cap) sb.append(line).append('\n') }
        r.exitCode to sb.toString()
    }

    suspend fun runTool(command: String, onLine: (String) -> Unit = {}): String? = withContext(Dispatchers.IO) {
        val sb = StringBuilder()
        val r = rt.run(command, prefs()) { line -> if (sb.length < 200_000) sb.append(line).append('\n'); onLine(line) }
        if (r.ok) sb.toString() else null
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
        /** Installed toolkit commands, for AGENTS.md and the offline agent's prompt. */
        fun commandsIn(rt: LinuxRuntime): List<String> =
            runCatching { Toolkit.commands(Toolkit.installed { rt.guest(it).exists() }) }.getOrDefault(emptyList())
    }
}
