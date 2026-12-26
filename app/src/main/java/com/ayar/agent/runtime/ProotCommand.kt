package com.ayar.agent.runtime

/** Host paths proot needs; all absolute. */
data class ProotPaths(
    val proot: String,        // <nativeLibraryDir>/libproot.so
    val loader: String,       // <nativeLibraryDir>/libproot-loader.so
    val loader32: String?,    // <nativeLibraryDir>/libproot-loader32.so (arm64 only)
    val nativeDir: String,
    val hostLibDir: String,   // holds the libtalloc.so.2 → libtalloc.so symlink
    val tmpDir: String,       // PROOT_TMP_DIR
    val rootfs: String,
    val fakeProcDir: String,
)

data class ProotOptions(
    /** Emulate hard links with symlinks (Android's SELinux forbids link() in app storage; dpkg/apt need it). */
    val link2symlink: Boolean = true,
    /** Host folder shown inside Linux at [sharedGuestPath] (2.3.1: Download/Armanx/Projects). */
    val sharedHostDir: String? = null,
    val sharedGuestPath: String = SharedLayout.GUEST_PROJECTS,
    /** 2.3.1: the whole Download/Armanx folder, shown at [sharedRootGuestPath] (APKs, Tasks). */
    val sharedRootDir: String? = null,
    val sharedRootGuestPath: String = SharedLayout.GUEST_ROOT,
    /** /proc entries Android hides from apps; each one is bound from [ProotPaths.fakeProcDir]. */
    val fakeProc: List<String> = emptyList(),
    val cwd: String = "/root",
    /** 3.0.1: the phone storage (/storage/emulated/0) when "All files access" is granted; shown at [PhoneStorage.GUEST_PATHS]. */
    val phoneStorageDir: String? = null,
)

/** 3.0.1: where the phone storage appears inside the built-in Linux (same paths as in the agent's file tools). */
object PhoneStorage {
    val GUEST_PATHS = listOf("/sdcard", "/storage/emulated/0", "/root/storage")
    const val DOWNLOAD = "/sdcard/Download"

    /** proot -b pairs (host:guest) for the phone storage; nothing when access is not granted. */
    fun binds(hostDir: String?): List<String> =
        if (hostDir.isNullOrBlank()) emptyList() else GUEST_PATHS.flatMap { listOf("-b", hostDir.trimEnd('/') + ":" + it) }
}

/**
 * Builds the proot command line and host environment. Pure, so it is unit-tested; the Android side only starts it.
 * Mirrors what proot-distro / Hermes Pocket use on Android: fake root (-0), /dev /proc /sys bound from the host,
 * /dev/fd and /dev/shm fixed up, a clean guest environment via `env -i`.
 */
object ProotCommand {
    val GUEST_PATH = "/root/.local/bin:/root/.npm-global/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

    fun args(paths: ProotPaths, opts: ProotOptions, guestEnv: Map<String, String>, guestCommand: List<String>): List<String> {
        val a = mutableListOf(paths.proot, "--kill-on-exit")
        if (opts.link2symlink) a += "--link2symlink"
        a += listOf("--sysvipc", "-L", "-0", "-r", paths.rootfs)
        a += listOf(
            "-b", "/dev",
            "-b", "/dev/urandom:/dev/random",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "/proc/self/fd:/dev/fd",
            "-b", "/proc/self/fd/0:/dev/stdin",
            "-b", "/proc/self/fd/1:/dev/stdout",
            "-b", "/proc/self/fd/2:/dev/stderr",
            "-b", paths.rootfs.trimEnd('/') + "/tmp:/dev/shm",
        )
        for (name in opts.fakeProc) a += listOf("-b", "${paths.fakeProcDir.trimEnd('/')}/$name:/proc/$name")
        opts.sharedHostDir?.let { a += listOf("-b", "$it:${opts.sharedGuestPath}") }
        opts.sharedRootDir?.let { a += listOf("-b", "$it:${opts.sharedRootGuestPath}") }
        a += PhoneStorage.binds(opts.phoneStorageDir)
        a += listOf("-w", opts.cwd, "/usr/bin/env", "-i")
        guestEnv.forEach { (k, v) -> a += "$k=$v" }
        a += guestCommand
        return a
    }

    /** 2.4: extra guest variables of a terminal tab (Termux's emulator draws 24-bit colour). */
    val TERMINAL_ENV = mapOf("COLORTERM" to "truecolor", "TERM" to "xterm-256color")

    /** Environment of the proot process itself (not the guest's). */
    fun hostEnv(paths: ProotPaths): Map<String, String> = buildMap {
        put("PROOT_TMP_DIR", paths.tmpDir)
        put("PROOT_LOADER", paths.loader)
        paths.loader32?.let { put("PROOT_LOADER_32", it) }
        put("LD_LIBRARY_PATH", "${paths.hostLibDir}:${paths.nativeDir}")
        put("HOME", paths.tmpDir)
        put("PATH", "/system/bin:/system/xbin")
    }

    /** Clean guest environment: what a login shell in the Linux system sees. */
    fun guestEnv(tz: String, proxy: String? = null, extra: Map<String, String> = emptyMap()): Map<String, String> {
        val m = linkedMapOf(
            "HOME" to "/root",
            "USER" to "root",
            "LOGNAME" to "root",
            "SHELL" to "/bin/bash",
            "LANG" to "C.UTF-8",
            "LC_ALL" to "C.UTF-8",
            "TERM" to "xterm-256color",
            "TMPDIR" to "/tmp",
            "PATH" to GUEST_PATH,
            "TZ" to tz,
            "DEBIAN_FRONTEND" to "noninteractive",
            // pip refuses to install into Ubuntu's Python without this (PEP 668); this system is the agent's sandbox
            "PIP_BREAK_SYSTEM_PACKAGES" to "1",
            "NPM_CONFIG_PREFIX" to "/root/.npm-global",
            // read-only git calls (status) must not hold .git/index.lock: they are slow under proot
            "GIT_OPTIONAL_LOCKS" to "0",
        )
        proxy?.trim()?.takeIf { it.isNotEmpty() }?.let { p ->
            val url = if (p.contains("://")) p else "http://$p"
            for (k in listOf("http_proxy", "https_proxy", "HTTP_PROXY", "HTTPS_PROXY")) m[k] = url
            m["no_proxy"] = "127.0.0.1,localhost"; m["NO_PROXY"] = "127.0.0.1,localhost"
        }
        m.putAll(extra)
        return m
    }

    /** Hides secrets when a command line is shown in logs. */
    fun redact(args: List<String>, secretKeys: Set<String> = setOf("OPENCODE_PASSWORD", "OPENCODE_SERVER_PASSWORD", "OPENROUTER_API_KEY", "TARS_API_KEY")): String =
        args.joinToString(" ") { arg ->
            val eq = arg.indexOf('=')
            if (eq > 0 && arg.substring(0, eq) in secretKeys) arg.substring(0, eq) + "=***" else arg
        }

    /**
     * The phone's UTC offset as a POSIX TZ string, e.g. `<+0330>-03:30` for Tehran: the rootfs ships no zone database
     * and POSIX counts hours *west* of UTC, hence the flipped sign.
     */
    fun posixTimeZone(offsetMillis: Int): String {
        val minutes = offsetMillis / 60_000
        val abs = kotlin.math.abs(minutes)
        val hh = abs / 60
        val mm = abs % 60
        val east = minutes >= 0
        return String.format(java.util.Locale.ROOT, "<%s%02d%02d>%s%02d:%02d", if (east) "+" else "-", hh, mm, if (east) "-" else "+", hh, mm)
    }
}
