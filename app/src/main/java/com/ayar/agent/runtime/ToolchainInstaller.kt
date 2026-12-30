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
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

data class ToolchainProgress(
    val step: ToolchainStep,
    val index: Int,
    val count: Int,
    /** 0..1 inside the step, null = indeterminate. */
    val fraction: Float?,
    val bytes: Long = 0,
    val total: Long? = null,
    /** Current file (downloads) or last output line (apt / scripts). */
    val line: String? = null,
)

/**
 * 2.1 «نصب ابزار ساخت APK». Runs [Toolchain]'s plan inside the built-in Ubuntu: apt JDK → checksum-verified downloads
 * (resumable `.part` files, mirrors) → unpack script → env/Gradle/agent files → verify. Every finished step leaves a
 * marker, so a cancelled or failed install resumes; "repair" re-checks every component and fetches only what is missing.
 * The job lives here (not in a screen) so it survives leaving the screen; the foreground service stays up meanwhile.
 */
class ToolchainInstaller(private val context: Context, private val rt: LinuxRuntime, private val settings: Settings) {
    private val stateDir = File(rt.baseDir, "state-toolchain")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.ayar.agent.crash.CrashReporter.coroutineHandler)
    private val main = Handler(Looper.getMainLooper())

    @Volatile var running = false
        private set
    @Volatile var progress: ToolchainProgress? = null
        private set
    @Volatile var error: InstallException? = null
        private set
    /** Last finished action, for a one-line result under the buttons. */
    @Volatile var lastResult: Result? = null
        private set
    enum class Result { INSTALLED, UNINSTALLED }

    private var job: Job? = null
    /** Called after a successful install/uninstall (the server restarts so OpenCode's shell gets the new env). */
    var onFinished: (() -> Unit)? = null
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() = main.post { listeners.forEach { it() }; AgentService.refresh(context) }

    private fun done(): Set<String> = stateDir.list()?.toSet() ?: emptySet()
    private fun mark(s: ToolchainStep) { stateDir.mkdirs(); File(stateDir, s.marker).writeText(System.currentTimeMillis().toString()) }
    private fun clearMarks() { stateDir.listFiles()?.forEach { it.delete() } }

    val supported: Boolean get() = rt.abi == Abi.ARM64
    val linuxReady: Boolean get() = rt.isInstalled
    val installed: Boolean get() = present(rt) && missing().isEmpty() && !needApt()
    /** Some markers exist but the install is not finished. */
    val partial: Boolean get() = !installed && done().isNotEmpty()

    fun missing(): List<ToolchainComponent> = Toolchain.COMPONENTS.filter { !rt.guest(it.installedCheck).isFile }
    fun needApt(): Boolean = Toolchain.APT_CHECKS.any { !rt.guest(it).isFile }
    fun requiredSpace(): Long = Toolchain.requiredSpace(missing(), needApt())
    fun downloadSize(): Long = missing().sumOf { it.file.sizeBytes } + if (needApt()) Toolchain.APT_DOWNLOAD_APPROX else 0L
    fun freeBytes(): Long = rt.freeBytes()

    fun remainingSteps(): List<ToolchainStep> = ToolchainStep.remaining(done())

    private fun prefs() = LinuxRuntime.Prefs(true, settings.sharedFolder, settings.httpProxy.ifBlank { null }, phoneStorage = settings.phoneStorageInLinux)
    private fun downloader() = HttpDownloader.withProxy(Installer.proxyOf(settings.httpProxy))
    private fun mirrors() = ToolchainMirrors(settings.sdkMirror.ifBlank { null }, settings.gradleMirror.ifBlank { null }, settings.githubMirror.ifBlank { null })

    /** Starts or resumes; with [repair] every step runs again (components already in place are skipped inside). */
    fun begin(repair: Boolean = false) {
        if (running) return
        running = true; error = null; progress = null; lastResult = null
        if (repair) clearMarks()
        changed()
        job = scope.launch {
            try {
                install { p -> progress = p; changed() }
                lastResult = Result.INSTALLED
                onFinished?.invoke()
            } catch (e: CancellationException) {
                error = InstallException(InstallErrorKind.CANCELLED, null)
            } catch (e: InstallException) {
                error = e
            } catch (e: DownloadException) {
                error = InstallErrors.fromDownload(e)
            } catch (e: Exception) {
                error = InstallException(InstallErrorKind.STORAGE, e.message)
            } finally {
                running = false
                changed()
            }
        }
    }

    fun cancel() { job?.cancel() }

    fun beginUninstall(removeJdk: Boolean, removeCaches: Boolean) {
        if (running) return
        running = true; error = null; progress = null; lastResult = null
        changed()
        job = scope.launch {
            try {
                val r = rt.run(Toolchain.uninstallCommand(removeJdk, removeCaches), prefs())
                if (!r.ok) throw commandError(r)
                rt.guest(Toolchain.GRADLE_PROPS).let { f ->
                    if (f.isFile) Toolchain.removeProps(f.readText())?.let { f.writeText(it) } ?: f.delete()
                }
                rt.guest(Toolchain.PROJECT_AGENTS).delete()
                clearMarks()
                writeAgents(false)
                lastResult = Result.UNINSTALLED
                onFinished?.invoke()
            } catch (e: CancellationException) {
                error = InstallException(InstallErrorKind.CANCELLED, null)
            } catch (e: InstallException) {
                error = e
            } catch (e: Exception) {
                error = InstallException(InstallErrorKind.STORAGE, e.message)
            } finally {
                running = false
                changed()
            }
        }
    }

    private suspend fun install(onProgress: (ToolchainProgress) -> Unit) = withContext(Dispatchers.IO) {
        val steps = remainingSteps()
        steps.forEachIndexed { i, step ->
            fun report(f: Float?, bytes: Long = 0, total: Long? = null, line: String? = null) =
                onProgress(ToolchainProgress(step, i, steps.size, f, bytes, total, line))
            report(null)
            try {
                runStep(step, ::report)
            } catch (e: java.io.IOException) {
                val noSpace = e.message?.contains("ENOSPC") == true || e.message?.contains("No space", true) == true
                throw InstallException(if (noSpace) InstallErrorKind.NO_SPACE else InstallErrorKind.STORAGE, e.message)
            }
            if (step != ToolchainStep.CHECK && step != ToolchainStep.VERIFY) mark(step)
            report(1f)
        }
    }

    private suspend fun runStep(step: ToolchainStep, report: (Float?, Long, Long?, String?) -> Unit) {
        when (step) {
            ToolchainStep.CHECK -> {
                if (!supported) throw InstallException(InstallErrorKind.UNSUPPORTED_ABI, rt.abi?.name)
                if (!linuxReady) throw InstallException(InstallErrorKind.COMMAND, "linux not installed")
                val need = requiredSpace(); val free = rt.freeBytes()
                if (free in 0 until need) throw InstallException(InstallErrorKind.NO_SPACE, "$free/$need")
            }
            ToolchainStep.APT_JDK -> if (needApt()) {
                rt.refreshNetworkFiles()
                val r = rt.run(Toolchain.aptCommand(), prefs()) { line -> report(null, 0, null, line) }
                if (!r.ok) throw commandError(r)
            }
            ToolchainStep.DOWNLOAD -> {
                val files = missing().map { it.file }
                val total = files.sumOf { it.sizeBytes }
                var before = 0L
                val m = mirrors()
                for (f in files) {
                    val target = rt.guest(Toolchain.guestFile(f))
                    downloader().download(f.url(m), target, f.sizeBytes, Checksum.Hex("SHA-256", f.sha256)) { st ->
                        if (st is DownloadState.Running) {
                            val b = before + st.bytes
                            report(if (total > 0) b.toFloat() / total else null, b, total, f.fileName)
                        }
                    }
                    before += f.sizeBytes
                }
            }
            ToolchainStep.INSTALL_SDK -> {
                val script = rt.guest("/tmp/armanx-toolchain-install.sh")
                script.parentFile?.mkdirs()
                script.writeText(Toolchain.installScript())
                val r = rt.run("bash /tmp/armanx-toolchain-install.sh", prefs()) { line -> report(null, 0, null, line) }
                script.delete()
                if (!r.ok) {
                    // a zip that went missing (e.g. "free space" ran) must be downloaded again
                    if (r.tail.any { it.contains("cannot find or open") }) stateDir.resolve(ToolchainStep.DOWNLOAD.marker).delete()
                    throw commandError(r)
                }
            }
            ToolchainStep.CONFIGURE -> writeConfig()
            ToolchainStep.VERIFY -> {
                val r = rt.run(Toolchain.verifyCommand(), prefs()) { line -> report(null, 0, null, line) }
                if (!r.ok) throw commandError(r)
            }
        }
    }

    /**
     * (Re)writes everything Nova owns for the toolchain: /etc/profile.d, our block of ~/.gradle/gradle.properties
     * (aapt2 override, phone-sized JVM, proxy from Settings), the Maven-mirror init script and the agent guide.
     * Also called when mirrors/proxy change.
     */
    fun writeConfig() {
        rt.guest(Toolchain.PROFILE_D).apply { parentFile?.mkdirs(); writeText(Toolchain.PROFILE_SCRIPT) }
        val props = rt.guest(Toolchain.GRADLE_PROPS)
        props.parentFile?.mkdirs()
        val proxy = Installer.proxyOf(settings.httpProxy)?.address() as? java.net.InetSocketAddress
        props.writeText(Toolchain.mergeProps(props.takeIf { it.isFile }?.readText(), Toolchain.gradleProps(proxy)))
        val init = rt.guest(Toolchain.GRADLE_INIT)
        val mirror = MavenMirror.parse(settings.mavenMirror)
        if (mirror != null) { init.parentFile?.mkdirs(); init.writeText(Toolchain.mavenInitScript(mirror)) } else init.delete()
        removeOldProjectAgents(rt) // 2.6.1: the global AGENTS.md carries the section; a copy here doubled it
        writeAgents(true)
    }

    private fun writeAgents(withToolchain: Boolean) {
        val f = rt.guest(GuestSetup.AGENTS_PATH)
        f.parentFile?.mkdirs()
        f.writeText(GuestSetup.agentsMd(withToolchain, ToolkitInstaller.commandsIn(rt)))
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
        /** 2.6.1: deletes the pre-2.6.1 copy of the Android section in /root/projects (only when it is ours). */
        fun removeOldProjectAgents(rt: LinuxRuntime) {
            val f = rt.guest(Toolchain.PROJECT_AGENTS)
            if (f.isFile && f.length() < 64 * 1024 && Toolchain.isOurProjectAgents(runCatching { f.readText() }.getOrNull())) f.delete()
        }
        /** The SDK folder exists ⇒ add the toolchain env to every Linux command and keep its agent guide. */
        fun present(rt: LinuxRuntime): Boolean = rt.guest(Toolchain.SDK + "/build-tools").isDirectory
    }
}
