package com.ayar.agent.runtime

import com.ayar.agent.data.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * Installs the built-in Linux + OpenCode: download Ubuntu Base → unpack → configure → apt basics →
 * download OpenCode → install → verify. Resumable: finished steps leave markers, downloads resume from `.part`.
 */
class Installer(private val rt: LinuxRuntime, private val settings: Settings) {
    private val stateDir = File(rt.baseDir, "state")

    private fun done(): Set<String> = stateDir.list()?.toSet() ?: emptySet()
    private fun mark(step: InstallStep) { stateDir.mkdirs(); File(stateDir, step.marker).writeText(System.currentTimeMillis().toString()) }
    private fun unmark(vararg steps: InstallStep) = steps.forEach { File(stateDir, it.marker).delete() }

    fun remainingSteps(): List<InstallStep> = InstallStep.remaining(done())
    /** 5.10: the finished-step markers on disk, for the setup guide's live checklist. */
    fun doneMarkers(): Set<String> = done()
    fun requiredSpace(): Long = SpaceBudget.required(remainingSteps())

    private fun prefs(forceL2s: Boolean = false) =
        LinuxRuntime.Prefs(forceL2s || settings.link2symlink, settings.sharedFolder, settings.httpProxy.ifBlank { null }, phoneStorage = settings.phoneStorageInLinux)

    private fun downloader() = HttpDownloader.withProxy(proxyOf(settings.httpProxy))

    suspend fun install(onProgress: (InstallProgress) -> Unit) = withContext(Dispatchers.IO) {
        val steps = remainingSteps()
        steps.forEachIndexed { i, step ->
            fun report(f: Float?, bytes: Long = 0, total: Long? = null, line: String? = null) =
                onProgress(InstallProgress(step, i, steps.size, f, bytes, total, line))
            report(null)
            try {
                runStep(step, ::report)
            } catch (e: CancellationException) {
                throw e
            } catch (e: InstallException) {
                throw e
            } catch (e: DownloadException) {
                throw InstallErrors.fromDownload(e)
            } catch (e: java.io.IOException) {
                val noSpace = e.message?.contains("ENOSPC") == true || e.message?.contains("No space", true) == true
                throw InstallException(if (noSpace) InstallErrorKind.NO_SPACE else InstallErrorKind.STORAGE, e.message)
            }
            if (step != InstallStep.CHECK && step != InstallStep.VERIFY) mark(step)
            report(1f)
        }
    }

    private suspend fun runStep(step: InstallStep, report: (Float?, Long, Long?, String?) -> Unit) {
        val abi = rt.abi ?: throw InstallException(InstallErrorKind.UNSUPPORTED_ABI, android.os.Build.SUPPORTED_ABIS.joinToString())
        when (step) {
            InstallStep.CHECK -> {
                if (!rt.isSupported) throw InstallException(InstallErrorKind.UNSUPPORTED_ABI, android.os.Build.SUPPORTED_ABIS.joinToString())
                val need = requiredSpace()
                val free = rt.freeBytes()
                if (free in 0 until need) throw InstallException(InstallErrorKind.NO_SPACE, "$free/$need")
            }
            InstallStep.DOWNLOAD_ROOTFS -> {
                val img = RuntimeSources.rootfs(abi)
                downloader().download(img.url(settings.rootfsMirror), File(rt.downloads, img.fileName), img.sizeBytes,
                    Checksum.Hex("SHA-256", img.sha256)) { st -> reportDownload(st, report) }
            }
            InstallStep.EXTRACT_ROOTFS -> extractRootfs(abi, report)
            InstallStep.CONFIGURE -> configure(abi)
            InstallStep.APT_BASICS -> {
                rt.refreshNetworkFiles()
                // dpkg needs hard links, which Android forbids in app storage: always emulate them here
                val r = rt.run(GuestSetup.aptInstallCommand(), prefs(forceL2s = true)) { line -> report(null, 0, null, line) }
                if (!r.ok) throw commandError(r)
            }
            InstallStep.DOWNLOAD_OPENCODE -> downloadOpenCode(abi, report)
            InstallStep.INSTALL_OPENCODE -> installOpenCode()
            InstallStep.VERIFY -> {
                val r = rt.run("${GuestSetup.OPENCODE_BIN} --version", prefs()) { line -> report(null, 0, null, line) }
                if (!r.ok) throw commandError(r)
                r.tail.lastOrNull { it.isNotBlank() }?.trim()?.let { v ->
                    if (v.firstOrNull()?.isDigit() == true) rt.guest(GuestSetup.OPENCODE_VERSION_FILE).writeText(v)
                }
                rt.guest("/" + GuestSetup.READY_MARKER).writeText(System.currentTimeMillis().toString())
            }
        }
    }

    private fun reportDownload(st: DownloadState, report: (Float?, Long, Long?, String?) -> Unit) {
        if (st is DownloadState.Running) report(st.percent?.let { it / 100f }, st.bytes, st.total, null)
    }

    private fun commandError(r: LinuxRuntime.Result): InstallException = InstallException(
        when {
            InstallErrors.looksLikeNoSpace(r.tail) -> InstallErrorKind.NO_SPACE
            InstallErrors.looksLikeNetwork(r.tail) -> InstallErrorKind.NETWORK
            else -> InstallErrorKind.COMMAND
        },
        "exit ${r.exitCode}", r.tail,
    )

    private fun extractRootfs(abi: Abi, report: (Float?, Long, Long?, String?) -> Unit) {
        val img = RuntimeSources.rootfs(abi)
        val tarball = File(rt.downloads, img.fileName)
        if (!tarball.isFile) { unmark(InstallStep.DOWNLOAD_ROOTFS); throw InstallException(InstallErrorKind.STORAGE, "rootfs tarball missing") }
        val staging = File(rt.baseDir, "rootfs.staging")
        deleteTree(staging); staging.mkdirs()
        tarball.inputStream().buffered(256 * 1024).use { raw ->
            GZIPInputStream(raw, 64 * 1024).use { gz -> TarExtractor(AndroidFs).extractAll(gz, staging) { n -> report(null, n.toLong(), null, null) } }
        }
        // keep the user's projects (and agent home) from an earlier install or a "reset, keep projects"
        val keep = File(rt.baseDir, KEEP_PROJECTS)
        val oldProjects = File(rt.rootfs, "root/projects")
        val newProjects = File(staging, "root/projects")
        when {
            oldProjects.isDirectory -> { deleteTree(newProjects); newProjects.parentFile?.mkdirs(); oldProjects.renameTo(newProjects) }
            keep.isDirectory -> { deleteTree(newProjects); newProjects.parentFile?.mkdirs(); keep.renameTo(newProjects) }
        }
        deleteTree(rt.rootfs)
        if (!staging.renameTo(rt.rootfs)) throw InstallException(InstallErrorKind.STORAGE, "rename rootfs")
        tarball.delete()
    }

    /** (Re)writes the files Ayar owns inside Linux. Safe to run again (e.g. after changing a mirror). */
    fun configure(abi: Abi) {
        val etc = rt.guest("/etc")
        etc.mkdirs()
        rt.refreshNetworkFiles()
        File(etc, "apt/apt.conf.d").mkdirs()
        File(etc, "apt/apt.conf.d/99-ayar").writeText(GuestSetup.APT_CONF)
        val mirror = settings.aptMirror.ifBlank { RuntimeSources.defaultAptMirror(abi) }
        val security = if (settings.aptMirror.isBlank()) RuntimeSources.securityMirror(abi) else mirror
        File(etc, "apt/sources.list.d").mkdirs()
        File(etc, "apt/sources.list.d/ubuntu.sources").writeText(GuestSetup.aptSources(mirror, security))
        File(etc, "apt/sources.list").let { if (it.isFile) it.writeText("# see sources.list.d/ubuntu.sources (Ayar)\n") }
        rt.guest("/tmp").let { it.mkdirs(); AndroidFs.chmod(it, 0x3FF) } // 1777
        rt.guest(GuestSetup.PROJECTS).mkdirs()
        rt.guest("/root/.config/opencode").mkdirs()
        writeOpenCodeConfig(settings.autoApprove)
        rt.guest(GuestSetup.AGENTS_PATH).writeText(GuestSetup.agentsMd(ToolchainInstaller.present(rt), ToolkitInstaller.commandsIn(rt)))
        rt.guest("/root/.bashrc").let { f ->
            if (!f.isFile || !f.readText().contains("ayar")) f.appendText("\n# ayar\nexport PS1='armanx:\\w# '\n")
        }
    }

    /** 2.2: the offline model's provider block (set by [ServerController]; null = no offline model installed). */
    var localSpec: () -> LocalLlm.ProviderSpec? = { null }

    /** 4.4: writes the Nova MCP server when the setting is on and Python 3 is there; true = register it. */
    private fun writeMcpScript(): Boolean {
        if (!settings.armanxTools || !rt.guest(McpTools.PYTHON).exists()) return false
        return runCatching {
            val f = rt.guest(McpTools.SCRIPT_PATH)
            f.parentFile?.mkdirs()
            if (!f.isFile || f.readText() != McpTools.SCRIPT) f.writeText(McpTools.SCRIPT)
            true
        }.getOrDefault(false)
    }

    fun writeOpenCodeConfig(autoApprove: Boolean) {
        val f = rt.guest(GuestSetup.CONFIG_PATH)
        f.parentFile?.mkdirs()
        f.writeText(GuestSetup.opencodeConfig(autoApprove, f.takeIf { it.isFile }?.readText(), runCatching { localSpec() }.getOrNull(),
            Tars.decode(settings.tarsModels), settings.tarsKey.isNotBlank(), settings.privateMode, writeMcpScript(),
            ProviderStatus.forConfig(settings.freeProvidersSaved(), settings.providerStatusMap())))
    }

    // ---- OpenCode ----

    data class Release(val version: String, val url: String, val checksum: Checksum?, val fileName: String)

    /** Latest release metadata: custom registry → npm → npmmirror. Null when every registry is unreachable. */
    suspend fun latestRelease(abi: Abi): Release? {
        val registries = listOf(settings.npmRegistry, RuntimeSources.NPM_REGISTRY, RuntimeSources.NPM_MIRROR_PRESET)
            .map { RuntimeSources.normalizeRegistry(it.ifBlank { null }) }.distinct()
        for (reg in registries) {
            try {
                val dist = NpmMeta.parse(downloader().fetchText(RuntimeSources.npmMetadataUrl(reg, abi))) ?: continue
                return Release(dist.version, NpmMeta.tarballVia(reg, dist), Checksum.parse(dist.integrity), "opencode-${dist.version}.tgz")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // this registry/mirror failed: the loop tries the next one, the caller reports if none answers
            }
        }
        return null
    }

    private suspend fun downloadOpenCode(abi: Abi, report: (Float?, Long, Long?, String?) -> Unit) {
        val rel = latestRelease(abi)
        val pending = File(rt.downloads, "opencode.pending")
        if (rel != null) {
            try {
                downloader().download(rel.url, File(rt.downloads, rel.fileName), null, rel.checksum) { st -> reportDownload(st, report) }
                pending.writeText("${rel.fileName}\n${rel.version}")
                return
            } catch (e: DownloadException) {
                if (e.reason == DownloadError.CHECKSUM || e.reason == DownloadError.STORAGE) throw e
            }
        }
        // GitHub fallback, pinned version (no published checksum there: size/format checked on extract)
        val version = rel?.version ?: FALLBACK_VERSION
        val name = "opencode-$version-github.tar.gz"
        downloader().download(RuntimeSources.githubUrl(abi, version), File(rt.downloads, name), null, null) { st -> reportDownload(st, report) }
        pending.writeText("$name\n$version")
    }

    private fun installOpenCode() {
        val pending = File(rt.downloads, "opencode.pending")
        val lines = pending.takeIf { it.isFile }?.readLines() ?: run {
            unmark(InstallStep.DOWNLOAD_OPENCODE); throw InstallException(InstallErrorKind.STORAGE, "download missing")
        }
        val file = File(rt.downloads, lines[0])
        // 4.3: an update keeps the working binary as the one backup (a rename: no extra space, never two copies)
        val backedUp = keepBackupOnInstall && backupOpenCode()
        keepBackupOnInstall = false
        val ok = try {
            file.inputStream().buffered(256 * 1024).use { raw ->
                GZIPInputStream(raw, 64 * 1024).use { gz -> TarExtractor(AndroidFs).extractSingle(gz, "opencode", rt.guest(GuestSetup.OPENCODE_BIN)) }
            }
        } catch (e: Exception) {
            if (backedUp) restoreBackup()
            throw e
        }
        if (!ok) {
            file.delete(); unmark(InstallStep.DOWNLOAD_OPENCODE)
            if (backedUp) restoreBackup() // 4.3: a broken archive never leaves the phone without OpenCode
            throw InstallException(InstallErrorKind.CHECKSUM, "no opencode binary in archive")
        }
        rt.guest(GuestSetup.OPENCODE_VERSION_FILE).writeText(lines.getOrElse(1) { "" })
        val link = rt.guest("/usr/local/bin/opencode")
        link.parentFile?.mkdirs()
        TarExtractor.deleteNoFollow(link)
        AndroidFs.symlink(GuestSetup.OPENCODE_BIN, link)
        file.delete(); pending.delete()
    }

    /** Downloads and installs a newer OpenCode. Returns the new version, or null when already up to date. */
    suspend fun updateOpenCode(onProgress: (InstallProgress) -> Unit): String? = withContext(Dispatchers.IO) {
        val abi = rt.abi ?: throw InstallException(InstallErrorKind.UNSUPPORTED_ABI, null)
        val rel = latestRelease(abi) ?: throw InstallException(InstallErrorKind.NETWORK, "registry")
        if (!NpmMeta.newer(rel.version, rt.installedOpenCodeVersion())) return@withContext null
        unmark(InstallStep.DOWNLOAD_OPENCODE, InstallStep.INSTALL_OPENCODE)
        keepBackupOnInstall = rt.guest(GuestSetup.OPENCODE_BIN).isFile // 4.3: see [installOpenCode]
        try {
            install(onProgress)
        } catch (e: Exception) {
            // failed after the swap (e.g. VERIFY): the old binary comes back; before the swap nothing changed
            if (!rt.guest(GuestSetup.OPENCODE_BIN).isFile || e is InstallException && e.kind == InstallErrorKind.COMMAND) restoreBackup()
            throw e
        } finally {
            keepBackupOnInstall = false
        }
        rel.version
    }

    // ---- 4.3 one backup of the working OpenCode ----

    @Volatile private var keepBackupOnInstall = false

    fun hasBackup(): Boolean = rt.guest(SafeUpgrade.BACKUP_BIN).isFile

    /** Moves the current binary (and its VERSION) to the backup, replacing an older backup ([SafeUpgrade.backup]). */
    fun backupOpenCode(): Boolean = SafeUpgrade.backup(rt.guest(GuestSetup.OPENCODE_BIN), rt.guest(SafeUpgrade.BACKUP_BIN),
        rt.guest(GuestSetup.OPENCODE_VERSION_FILE), rt.guest(SafeUpgrade.BACKUP_VERSION))

    /** Puts the backup back (the failed new binary is deleted). False when there is no backup. */
    fun restoreBackup(): Boolean = SafeUpgrade.restore(rt.guest(GuestSetup.OPENCODE_BIN), rt.guest(SafeUpgrade.BACKUP_BIN),
        rt.guest(GuestSetup.OPENCODE_VERSION_FILE), rt.guest(SafeUpgrade.BACKUP_VERSION))

    /** Deletes the Linux system. With [keepProjects], /root/projects survives and comes back at the next install. */
    fun reset(keepProjects: Boolean) {
        val projects = File(rt.rootfs, "root/projects")
        val keep = File(rt.baseDir, KEEP_PROJECTS)
        if (keepProjects && projects.isDirectory) { deleteTree(keep); projects.renameTo(keep) }
        if (!keepProjects) deleteTree(keep)
        deleteTree(rt.rootfs)
        deleteTree(File(rt.baseDir, "rootfs.staging"))
        deleteTree(rt.downloads)
        deleteTree(stateDir)
        deleteTree(File(rt.baseDir, "state-toolchain"))
        deleteTree(File(rt.baseDir, "tmp"))
    }

    /** Deletes caches (apt packages and lists, ~/.cache, npm cache, tmp when the server is stopped). Returns bytes freed. */
    fun freeSpace(includeTmp: Boolean): Long {
        var freed = 0L
        for (p in GuestSetup.CACHE_PATHS) {
            if (p == "tmp" && !includeTmp) continue
            val dir = File(rt.rootfs, p)
            dir.listFiles()?.forEach { child ->
                if (child.name == "partial" || child.name == "lock") return@forEach
                freed += treeSize(child); deleteTree(child)
            }
        }
        freed += treeSize(rt.downloads).also { deleteTree(rt.downloads) }
        File(rt.rootfs, "var/lib/apt/lists/partial").mkdirs()
        File(rt.rootfs, "var/cache/apt/archives/partial").mkdirs()
        return freed
    }

    companion object {
        const val KEEP_PROJECTS = "projects.keep"
        /** Last version verified in the sandbox (4.1: OpenCode 2); used only when no registry answers. */
        const val FALLBACK_VERSION = "2.6.7"

        fun proxyOf(s: String?): java.net.Proxy? {
            val t = s?.trim()?.removePrefix("http://")?.removePrefix("https://")?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return null
            val host = t.substringBeforeLast(':')
            val port = t.substringAfterLast(':', "").toIntOrNull() ?: return null
            return java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress.createUnresolved(host, port))
        }
    }
}
