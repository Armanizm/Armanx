package com.ayar.agent.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.os.Environment
import android.os.StatFs
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * The app's private Linux system: `files/linux/rootfs` run through proot from nativeLibraryDir (the only app
 * location Android lets us execve() on targetSdk ≥ 29, which is why proot ships as lib*.so jniLibs).
 */
class LinuxRuntime(private val context: Context) {
    val baseDir = File(context.filesDir, "linux")
    val rootfs = File(baseDir, "rootfs")
    val downloads = File(baseDir, "downloads")
    private val hostLib = File(baseDir, "lib")
    private val tmp = File(baseDir, "tmp")
    private val fakeProc = File(baseDir, "proc")
    private val nativeDir = File(context.applicationInfo.nativeLibraryDir)

    /** Null on 32-bit-only phones: the APK carries a placeholder lib there so external mode still installs. */
    val abi: Abi? = Abi.fromNativeDirName(nativeDir.name)

    val prootBinary = File(nativeDir, "libproot.so")

    val isSupported: Boolean get() = abi != null && prootBinary.isFile && File(nativeDir, "libproot-loader.so").isFile
    val isInstalled: Boolean get() = File(rootfs, GuestSetup.READY_MARKER).isFile && guest(GuestSetup.OPENCODE_BIN).isFile

    fun guest(path: String): File = File(rootfs, path.removePrefix("/"))

    fun installedOpenCodeVersion(): String? = guest(GuestSetup.OPENCODE_VERSION_FILE).takeIf { it.isFile }?.readText()?.trim()

    /** Free bytes on the partition that holds the app's files. */
    fun freeBytes(): Long = try { StatFs(context.filesDir.path).availableBytes } catch (_: Exception) { -1 }

    /** Phone shared storage root (/storage/emulated/0, shown as /sdcard). */
    fun storageRoot(): File = Environment.getExternalStorageDirectory()

    /**
     * 2.3.1: the folder people see in their file manager: Download/Armanx (or the custom path from «پیشرفته»), with
     * Projects / APKs / Tasks inside (see [SharedLayout]). Before 2.3.1 it was /sdcard/Armanx (2.0: /sdcard/Ayar);
     * [StorageMigrator] moves those contents here.
     */
    fun sharedHostDir(): File = SharedLayout.resolveRoot(
        context.getSharedPreferences("ayar", Context.MODE_PRIVATE).getString("shared_root", ""), storageRoot())

    fun sharedProjectsDir(): File = File(sharedHostDir(), SharedLayout.PROJECTS)
    fun sharedApkDir(): File = File(sharedHostDir(), SharedLayout.APKS)
    fun sharedTasksDir(): File = File(sharedHostDir(), SharedLayout.TASKS)

    /** Creates the folder and its sub-folders; null when Android does not let us (no "All files" access). */
    fun ensureSharedDirs(): File? {
        if (!sharedFolderAllowed()) return null
        val root = sharedHostDir()
        SharedLayout.SUBFOLDERS.forEach { File(root, it).mkdirs() }
        return root.takeIf { File(it, SharedLayout.PROJECTS).isDirectory }
    }

    fun sharedFolderAllowed(): Boolean =
        // 2.4: never throw (the file manager and the review ask from background threads; some test/OEM builds throw)
        android.os.Build.VERSION.SDK_INT >= 30 && runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)

    private fun paths() = ProotPaths(
        proot = prootBinary.absolutePath,
        loader = File(nativeDir, "libproot-loader.so").absolutePath,
        loader32 = File(nativeDir, "libproot-loader32.so").takeIf { it.isFile }?.absolutePath,
        nativeDir = nativeDir.absolutePath,
        hostLibDir = hostLib.absolutePath,
        tmpDir = tmp.absolutePath,
        rootfs = rootfs.absolutePath,
        fakeProcDir = fakeProc.absolutePath,
    )

    private fun prepareHost() {
        tmp.mkdirs(); hostLib.mkdirs(); fakeProc.mkdirs()
        // proot is linked against libtalloc.so.2, but an APK can only carry lib*.so names.
        val talloc = File(hostLib, "libtalloc.so.2")
        val target = File(nativeDir, "libtalloc.so").absolutePath
        if (runCatching { Os.readlink(talloc.absolutePath) }.getOrNull() != target) {
            talloc.delete()
            Os.symlink(target, talloc.absolutePath)
        }
        FAKE_PROC.forEach { (name, content) ->
            val f = File(fakeProc, name)
            if (!f.isFile) f.writeText(content)
        }
        File(rootfs, "tmp").mkdirs()
    }

    private fun unreadableProc(): List<String> = FAKE_PROC.keys.filter { name ->
        runCatching { File("/proc/$name").inputStream().use { it.read() } }.isFailure
    }

    /** Reads the settings that shape every command (link2symlink, shared folder, proxy). */
    data class Prefs(val link2symlink: Boolean, val sharedFolder: Boolean, val proxy: String?, val phoneStorage: Boolean = false) // #37: whole phone storage in the guest is opt-in

    /** 2.4: what a PTY (terminal tab) needs to start the same proot command a [ProcessBuilder] would run. */
    data class PtySpec(val executable: String, val args: List<String>, val env: List<String>, val hostCwd: String)

    private fun commandLine(guestCommand: List<String>, prefs: Prefs, extraEnv: Map<String, String>, cwd: String): List<String> {
        prepareHost()
        val shared = if (prefs.sharedFolder) ensureSharedDirs() else null
        if (shared != null) { guest(SharedLayout.GUEST_PROJECTS).mkdirs(); guest(SharedLayout.GUEST_ROOT).mkdirs() }
        val tz = ProotCommand.posixTimeZone(java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()))
        // 3.0.1: the phone storage at /sdcard, /storage/emulated/0 and /root/storage (only with "All files access")
        val phone = if (prefs.phoneStorage && sharedFolderAllowed()) runCatching { storageRoot().absolutePath }.getOrNull() else null
        if (phone != null) PhoneStorage.GUEST_PATHS.forEach { runCatching { guest(it).mkdirs() } }
        val opts = ProotOptions(prefs.link2symlink, shared?.let { File(it, SharedLayout.PROJECTS).absolutePath },
            sharedRootDir = shared?.absolutePath, fakeProc = unreadableProc(), cwd = cwd, phoneStorageDir = phone)
        // 2.1: once the APK toolchain exists, every command (server, terminal, automations) sees JAVA_HOME/ANDROID_HOME/PATH
        val env = if (ToolchainInstaller.present(this)) Toolchain.env() + extraEnv else extraEnv
        return ProotCommand.args(paths(), opts, ProotCommand.guestEnv(tz, prefs.proxy, env), guestCommand)
    }

    fun processBuilder(
        guestCommand: List<String>,
        prefs: Prefs,
        extraEnv: Map<String, String> = emptyMap(),
        cwd: String = "/root",
    ): ProcessBuilder {
        val args = commandLine(guestCommand, prefs, extraEnv, cwd)
        return ProcessBuilder(args).apply {
            directory(baseDir)
            redirectErrorStream(true)
            environment().apply {
                clear()
                putAll(ProotCommand.hostEnv(paths()))
            }
        }
    }

    /** 2.4: an interactive login shell in [cwd] for a terminal tab (argv[0] included, as execvp wants it). */
    fun ptySpec(prefs: Prefs, cwd: String): PtySpec {
        val shell = if (guest("/bin/bash").exists()) listOf("/bin/bash", "-l") else listOf("/bin/sh", "-l")
        val args = commandLine(shell, prefs, ProotCommand.TERMINAL_ENV, cwd)
        return PtySpec(args.first(), args, ProotCommand.hostEnv(paths()).map { (k, v) -> "$k=$v" }, baseDir.absolutePath)
    }

    data class Result(val exitCode: Int, val tail: List<String>) {
        val ok get() = exitCode == 0
    }

    /** Runs a shell command to completion (bash once installed, sh before), streaming lines to [onLine]. */
    suspend fun run(
        command: String,
        prefs: Prefs,
        extraEnv: Map<String, String> = emptyMap(),
        cwd: String = "/root",
        onProcess: (Process) -> Unit = {},
        onLine: (String) -> Unit = {},
    ): Result = withContext(Dispatchers.IO) {
        val shell = if (guest("/bin/bash").exists()) "/bin/bash" else "/bin/sh"
        val p = processBuilder(listOf(shell, "-c", command), prefs, extraEnv, cwd).start()
        onProcess(p)
        p.outputStream.close()
        val tail = ArrayDeque<String>()
        try {
            // 3.0.1: bounded lines (a huge output line no longer exhausts the heap)
            p.inputStream.bufferedReader().use { r ->
                BoundedLines.forEach(r) { raw ->
                    coroutineContext.ensureActive()
                    // apt/git progress uses \r; show the last state of each line
                    val line = raw.substringAfterLast('\r')
                    onLine(line)
                    tail.addLast(line)
                    if (tail.size > 60) tail.removeFirst()
                    true
                }
            }
            Result(p.waitFor(), tail.toList())
        } finally {
            if (p.isAlive) p.destroyForcibly()
        }
    }

    /** Phone's current DNS servers (for resolv.conf). */
    fun phoneDns(): List<String> = try {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        cm?.getLinkProperties(cm.activeNetwork)?.dnsServers?.mapNotNull { it.hostAddress } ?: emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    /** Writes resolv.conf/hosts again (networks change: Wi-Fi ↔ mobile ↔ VPN). */
    fun refreshNetworkFiles() {
        if (!rootfs.isDirectory) return
        runCatching {
            val r = guest("/etc/resolv.conf"); TarExtractor.deleteNoFollow(r); r.writeText(GuestSetup.resolvConf(phoneDns()))
            guest("/etc/hosts").writeText(GuestSetup.HOSTS)
        }
    }

    companion object {
        /** Android hides these /proc files from apps; tools (ps, top, node's os module) read them. */
        val FAKE_PROC = mapOf(
            "loadavg" to "0.12 0.07 0.02 2/165 765\n",
            "uptime" to "124.08 932.80\n",
            "version" to "Linux version 6.1.0-ayar-proot (proot@ayar) #1 SMP PREEMPT\n",
            "stat" to "cpu  1957 0 2877 93280 262 342 254 87 0 0\ncpu0 1957 0 2877 93280 262 342 254 87 0 0\n" +
                "intr 63361 0\nctxt 38014093\nbtime 1694292441\nprocesses 26442\nprocs_running 1\nprocs_blocked 0\n" +
                "softirq 75663 0 5903 6 25375 10774 0 243 11685 0 21677\n",
            "vmstat" to "nr_free_pages 136451\nnr_inactive_anon 0\nnr_active_anon 0\nnr_inactive_file 0\nnr_active_file 0\n" +
                "pgpgin 0\npgpgout 0\npswpin 0\npswpout 0\n",
        )
    }
}

/** android.system.Os implementation of [FsOps]. */
object AndroidFs : FsOps {
    override fun symlink(target: String, link: File) = Os.symlink(target, link.path)
    override fun hardLink(existing: File, link: File): Boolean = runCatching { Os.link(existing.path, link.path) }.isSuccess
    override fun chmod(file: File, mode: Int) { runCatching { Os.chmod(file.path, mode) } }
}

