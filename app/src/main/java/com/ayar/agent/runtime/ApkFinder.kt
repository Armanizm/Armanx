package com.ayar.agent.runtime

import java.io.File
import java.nio.file.Files

/** An APK built inside the Linux projects folder (or the shared phone folder). */
data class ApkEntry(val file: File, val guestPath: String, val project: String, val size: Long, val modified: Long) {
    val name: String get() = file.name
}

/**
 * 2.1: finds APKs the agent built. Walks /root/projects (host side: rootfs/root/projects) a few levels deep, skipping
 * build caches, VCS and dependency folders and never following symlinks; unsigned APKs are left out (they cannot be
 * installed). Pure file-system code, unit-tested with a temp folder.
 */
object ApkFinder {
    val SKIP_DIRS = setOf(".git", ".gradle", ".idea", "node_modules", "intermediates", "tmp", ".cxx", "caches", "kotlin", "generated", ".kotlin")
    const val MAX_DEPTH = 9
    const val LIMIT = 100

    fun installable(name: String): Boolean = name.endsWith(".apk", ignoreCase = true) && !name.endsWith("-unsigned.apk", ignoreCase = true)

    /** Newest first. [guestRoot] is how [root] is seen inside Linux. */
    fun scan(root: File, guestRoot: String, maxDepth: Int = MAX_DEPTH, limit: Int = LIMIT): List<ApkEntry> {
        val out = ArrayList<ApkEntry>()
        fun walk(dir: File, rel: String, depth: Int) {
            if (depth > maxDepth || out.size >= limit * 4) return
            val kids = dir.listFiles() ?: return
            for (f in kids) {
                if (Files.isSymbolicLink(f.toPath())) continue
                val r = if (rel.isEmpty()) f.name else "$rel/${f.name}"
                if (f.isDirectory) {
                    if (f.name !in SKIP_DIRS) walk(f, r, depth + 1)
                } else if (f.isFile && installable(f.name) && f.length() > 0) {
                    out += ApkEntry(f, guestRoot.trimEnd('/') + "/" + r, projectOf(r), f.length(), f.lastModified())
                }
            }
        }
        if (root.isDirectory) walk(root, "", 0)
        return out.sortedByDescending { it.modified }.take(limit)
    }

    /** First path segment = project folder ("" for files right in the root). */
    fun projectOf(rel: String): String = rel.substringBefore('/', "").ifEmpty { "" }

    /** APKs worth a "new APK" notification: changed after [sinceMs] and not announced before (path + mtime). */
    fun fresh(entries: List<ApkEntry>, announced: Set<String>, sinceMs: Long): List<ApkEntry> =
        entries.filter { it.modified >= sinceMs && announceKey(it) !in announced }

    fun announceKey(e: ApkEntry): String = e.guestPath + "@" + e.modified

    /** Merges lists from several roots, newest first, without duplicate files. */
    fun merge(vararg lists: List<ApkEntry>): List<ApkEntry> =
        lists.flatMap { it }.distinctBy { it.file.absolutePath }.sortedByDescending { it.modified }
}
