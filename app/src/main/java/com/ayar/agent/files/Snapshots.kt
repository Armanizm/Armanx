package com.ayar.agent.files

import java.io.File
import java.security.MessageDigest

/** A changed file in the review (git or snapshot). [patch] is a unified diff ("" when there is none to show). */
data class ChangedFile(
    val path: String,
    val status: Status,
    val patch: String,
    val additions: Int,
    val deletions: Int,
    /** Snapshot mode: false for binary / large files the snapshot only recorded by size and time (no revert). */
    val revertible: Boolean = true,
) {
    enum class Status { ADDED, MODIFIED, DELETED, RENAMED, UNTRACKED }
}

/**
 * 2.4 snapshot-based review for projects without git: before the agent's first prompt in a folder the app copies its
 * text files (≤ [maxFileBytes] each, ≤ [maxTotalBytes] in all) into its private storage. The review compares the
 * folder with that copy; «پذیرفتن» updates the copy, «برگرداندن» restores it. Pure JVM, unit-tested on temp folders.
 *
 * Layout: `<store>/<id>/manifest.tsv` (path, size, mtime, stored 0/1) and `<store>/<id>/files/<path>`.
 */
class Snapshots(
    private val store: File,
    private val maxFileBytes: Long = 512 * 1024,
    private val maxTotalBytes: Long = 40L * 1024 * 1024,
    private val maxFiles: Int = 6000,
) {
    data class Meta(val size: Long, val mtime: Long, val stored: Boolean)

    private fun idOf(dir: File): String =
        MessageDigest.getInstance("SHA-1").digest(dir.absolutePath.toByteArray()).joinToString("") { "%02x".format(it) }.take(20)

    private fun base(dir: File) = File(store, idOf(dir))
    private fun manifestFile(dir: File) = File(base(dir), "manifest.tsv")
    private fun copyOf(dir: File, path: String) = File(File(base(dir), "files"), path)

    fun exists(dir: File) = manifestFile(dir).isFile

    fun takenAt(dir: File): Long? = manifestFile(dir).takeIf { it.isFile }?.lastModified()

    /** Folders never snapshotted: dependencies and build output. */
    val skipDirs = setOf(".git", "node_modules", "build", ".gradle", ".idea", ".cache", "__pycache__", ".venv", "venv", "dist", "target", ".dart_tool")

    /** Every file under [dir] (relative paths), skipping [skipDirs], links and proot helper files. */
    fun walk(dir: File): List<String> {
        val out = ArrayList<String>()
        fun rec(d: File, rel: String) {
            val kids = d.listFiles() ?: return
            for (k in kids.sortedBy { it.name }) {
                if (out.size >= maxFiles) return
                if (FileOps.isLink(k) || FileOps.isProotInternal(k.name)) continue
                val r = if (rel.isEmpty()) k.name else "$rel/${k.name}"
                if (k.isDirectory) { if (k.name !in skipDirs) rec(k, r) } else if (k.isFile) out += r
            }
        }
        rec(dir, "")
        return out
    }

    /** Takes (or replaces) the snapshot of [dir]. Returns how many files were copied. */
    fun take(dir: File): Int {
        val b = base(dir)
        if (b.exists()) b.deleteRecursively()
        val files = File(b, "files").apply { mkdirs() }
        var total = 0L
        var stored = 0
        val sb = StringBuilder()
        for (p in walk(dir)) {
            val f = File(dir, p)
            val size = f.length()
            val keep = size <= maxFileBytes && total + size <= maxTotalBytes && FileKinds.looksLikeText(f)
            if (keep) {
                val dest = File(files, p)
                dest.parentFile?.mkdirs()
                f.copyTo(dest, overwrite = true)
                total += size; stored++
            }
            sb.append(esc(p)).append('\t').append(size).append('\t').append(f.lastModified()).append('\t').append(if (keep) 1 else 0).append('\n')
        }
        manifestFile(dir).writeText(sb.toString())
        return stored
    }

    fun manifest(dir: File): Map<String, Meta> {
        val m = manifestFile(dir).takeIf { it.isFile } ?: return emptyMap()
        val out = LinkedHashMap<String, Meta>()
        m.forEachLine { line ->
            val parts = line.split('\t')
            if (parts.size == 4) out[unesc(parts[0])] = Meta(parts[1].toLongOrNull() ?: 0, parts[2].toLongOrNull() ?: 0, parts[3] == "1")
        }
        return out
    }

    private fun writeManifest(dir: File, m: Map<String, Meta>) {
        manifestFile(dir).writeText(m.entries.joinToString("") { (p, v) -> "${esc(p)}\t${v.size}\t${v.mtime}\t${if (v.stored) 1 else 0}\n" })
    }

    /** What changed in [dir] since its snapshot (empty when there is no snapshot). */
    fun changes(dir: File): List<ChangedFile> {
        if (!exists(dir)) return emptyList()
        val snap = manifest(dir)
        val now = walk(dir).toSet()
        val out = ArrayList<ChangedFile>()
        for ((p, meta) in snap) {
            val cur = File(dir, p)
            if (p !in now) {
                if (meta.stored) {
                    val old = copyOf(dir, p).readText()
                    val patch = TextDiff.unified("a/$p", "/dev/null", old, "")
                    out += ChangedFile(p, ChangedFile.Status.DELETED, patch, 0, TextDiff.lines(old).size)
                } else out += ChangedFile(p, ChangedFile.Status.DELETED, "", 0, 0, revertible = false)
                continue
            }
            if (meta.stored) {
                if (cur.length() == meta.size && cur.lastModified() == meta.mtime) continue
                val old = copyOf(dir, p).readText()
                if (!FileKinds.looksLikeText(cur) || cur.length() > maxFileBytes * 4) {
                    out += ChangedFile(p, ChangedFile.Status.MODIFIED, "", 0, 0); continue
                }
                val new = cur.readText()
                if (new == old) continue
                val patch = TextDiff.unified("a/$p", "b/$p", old, new)
                val st = TextDiff.countPatch(patch)
                out += ChangedFile(p, ChangedFile.Status.MODIFIED, patch, st.additions, st.deletions)
            } else if (cur.length() != meta.size || cur.lastModified() != meta.mtime) {
                out += ChangedFile(p, ChangedFile.Status.MODIFIED, "", 0, 0, revertible = false)
            }
        }
        for (p in now) {
            if (p in snap) continue
            val f = File(dir, p)
            val text = f.length() <= maxFileBytes && FileKinds.looksLikeText(f)
            if (text) {
                val new = f.readText()
                out += ChangedFile(p, ChangedFile.Status.ADDED, TextDiff.unified("/dev/null", "b/$p", "", new), TextDiff.lines(new).size, 0)
            } else out += ChangedFile(p, ChangedFile.Status.ADDED, "", 0, 0)
        }
        return out.sortedBy { it.path }
    }

    /** Keeps the current version of [path]: the snapshot now holds it (or forgets it when it was deleted). */
    fun accept(dir: File, path: String) {
        val m = LinkedHashMap(manifest(dir))
        val cur = File(dir, path)
        val copy = copyOf(dir, path)
        if (!cur.isFile) { m.remove(path); copy.delete() } else {
            val keep = cur.length() <= maxFileBytes && FileKinds.looksLikeText(cur)
            if (keep) { copy.parentFile?.mkdirs(); cur.copyTo(copy, overwrite = true) } else copy.delete()
            m[path] = Meta(cur.length(), cur.lastModified(), keep)
        }
        writeManifest(dir, m)
    }

    /** Puts [path] back as it was in the snapshot (deletes it when it was added). False when that is not possible. */
    fun revert(dir: File, path: String): Boolean {
        val meta = manifest(dir)[path]
        val cur = File(dir, path)
        if (!PathGuard.isInsideLexically(dir, cur)) return false
        if (meta == null) { // added since the snapshot
            return cur.delete()
        }
        if (!meta.stored) return false
        val copy = copyOf(dir, path)
        cur.parentFile?.mkdirs()
        copy.copyTo(cur, overwrite = true)
        cur.setLastModified(meta.mtime)
        return true
    }

    fun drop(dir: File) { base(dir).deleteRecursively() }

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")
    private fun unesc(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                sb.append(when (s[i + 1]) { 't' -> '\t'; 'n' -> '\n'; else -> s[i + 1] }); i += 2
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }
}
