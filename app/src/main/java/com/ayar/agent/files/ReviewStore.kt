package com.ayar.agent.files

import com.ayar.agent.App
import com.ayar.agent.runtime.LinuxRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 2.4: review of what the agent changed in a project folder (Android side of [GitReview] / [Snapshots]).
 * Git projects: working tree vs index, through git inside the Linux system. Others: the app's snapshot.
 */
object ReviewStore {
    val snapshots by lazy { Snapshots(File(App.instance.filesDir, "review-snapshots")) }

    private val rt get() = App.server.runtime

    fun prefs() = App.hub.settings.let { LinuxRuntime.Prefs(it.link2symlink, it.sharedFolder, it.httpProxy.ifBlank { null }, phoneStorage = it.phoneStorageInLinux) }

    fun hostFor(guest: String): File? =
        GuestMap.hostFor(guest, rt.rootfs, if (rt.sharedFolderAllowed()) rt.sharedHostDir() else null)

    /** Has a .git folder (seen from the phone side; no Linux start needed). */
    fun isGit(host: File): Boolean {
        var d: File? = host
        while (d != null) {
            if (File(d, ".git").exists()) return true
            if (d.absolutePath == rt.rootfs.absolutePath) break
            d = d.parentFile
        }
        return false
    }

    /**
     * Before the agent's first prompt in a project without git: copy its text files so the review can show and undo
     * the agent's changes. Only for a project folder (/root/projects/<name> or a deeper one), never the whole
     * /root/projects; only when there is no snapshot yet (accepting all starts a fresh one).
     */
    suspend fun autoSnapshot(guestDir: String) = withContext(Dispatchers.IO) {
        runCatching {
            val n = PathGuard.normalize(guestDir) ?: return@runCatching
            if (n.count { it == '/' } < 3 || !n.startsWith("/root/")) return@runCatching
            val host = hostFor(n)?.takeIf { it.isDirectory } ?: return@runCatching
            if (isGit(host) || snapshots.exists(host)) return@runCatching
            snapshots.take(host)
        }
    }

    sealed class Result {
        data class Git(val entries: List<GitReview.Entry>, val files: List<ChangedFile>) : Result()
        data class Snapshot(val takenAt: Long?, val files: List<ChangedFile>) : Result()
        data class Failed(val message: String) : Result()
    }

    suspend fun load(guestDir: String): Result = withContext(Dispatchers.IO) {
        val host = hostFor(guestDir) ?: return@withContext Result.Failed(guestDir)
        if (!host.isDirectory) return@withContext Result.Failed(guestDir)
        if (!isGit(host)) return@withContext Result.Snapshot(snapshots.takenAt(host), snapshots.changes(host))
        val status = ArrayList<String>()
        val r = rt.run(GitReview.statusCommand(guestDir), prefs()) { status += it }
        if (!r.ok) return@withContext Result.Failed(r.tail.takeLast(6).joinToString("\n"))
        val entries = GitReview.parseStatus(status).filter { it.pending }
        val diffOut = ArrayList<String>()
        if (entries.any { !it.untracked }) rt.run(GitReview.diffAllCommand(guestDir), prefs()) { diffOut += it }
        val patches = GitReview.splitDiff(diffOut)
        val files = entries.map { e ->
            if (e.untracked) {
                val f = File(host, e.path)
                val text = f.isFile && f.length() <= 512 * 1024 && FileKinds.looksLikeText(f)
                val content = if (text) f.readText() else ""
                ChangedFile(e.path, ChangedFile.Status.UNTRACKED,
                    if (text) TextDiff.unified("/dev/null", "b/${e.path}", "", content) else "", TextDiff.lines(content).size, 0)
            } else {
                val p = patches[e.path].orEmpty()
                val st = TextDiff.countPatch(p)
                ChangedFile(e.path, e.status(), p, st.additions, st.deletions)
            }
        }
        Result.Git(entries, files)
    }

    suspend fun accept(guestDir: String, f: ChangedFile, git: GitReview.Entry?): Boolean = withContext(Dispatchers.IO) {
        if (git != null) rt.run(GitReview.acceptCommand(guestDir, f.path), prefs()).ok
        else { hostFor(guestDir)?.let { snapshots.accept(it, f.path) }; true }
    }

    suspend fun revert(guestDir: String, f: ChangedFile, git: GitReview.Entry?): Boolean = withContext(Dispatchers.IO) {
        if (git != null) rt.run(GitReview.revertCommand(guestDir, git), prefs()).ok
        else hostFor(guestDir)?.let { snapshots.revert(it, f.path) } ?: false
    }

    suspend fun takeSnapshot(guestDir: String): Int = withContext(Dispatchers.IO) {
        hostFor(guestDir)?.takeIf { it.isDirectory }?.let { snapshots.take(it) } ?: 0
    }
}
