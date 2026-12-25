package com.ayar.agent.runtime

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32

/**
 * 2.3.1: the phone folder the user sees in any file manager: `Download/Armanx` with clear sub-folders.
 *
 *  - `Projects` → inside Linux `/root/projects/shared` (shared projects)
 *  - `APKs`     → inside Linux `/root/armanx/APKs` (built apps; listed by «اپ‌های ساخته‌شده»)
 *  - `Tasks`    → inside Linux `/root/armanx/Tasks` (scheduled-task reports and outputs)
 *
 * The whole folder is also bound at `/root/armanx`. Pure path logic (unit-tested); Android supplies the roots.
 */
object SharedLayout {
    const val DOWNLOAD_DIR = "Download" // Environment.DIRECTORY_DOWNLOADS
    const val ROOT_NAME = "Armanx"
    const val PROJECTS = "Projects"
    const val APKS = "APKs"
    const val TASKS = "Tasks"
    val SUBFOLDERS = listOf(PROJECTS, APKS, TASKS)

    const val GUEST_ROOT = "/root/armanx"
    const val GUEST_PROJECTS = "/root/projects/shared"
    const val GUEST_APKS = "$GUEST_ROOT/$APKS"
    const val GUEST_TASKS = "$GUEST_ROOT/$TASKS"

    /** Folders used before 2.3.1, directly in the phone storage root (2.1+ and 2.0). */
    val LEGACY_NAMES = listOf("Armanx", "Ayar")
    /** The old share's APK sub-folder (`/root/projects/shared/apk`). */
    const val LEGACY_APK = "apk"

    /** Relative path inside the phone storage, as people read it ("Download/Armanx"). */
    const val DEFAULT_RELATIVE = "$DOWNLOAD_DIR/$ROOT_NAME"

    fun defaultRoot(storageRoot: File): File = File(File(storageRoot, DOWNLOAD_DIR), ROOT_NAME)

    /** The custom path from «پیشرفته» when it is valid, otherwise the default. */
    fun resolveRoot(custom: String?, storageRoot: File): File {
        val c = custom?.trim().orEmpty()
        return if (c.isNotEmpty() && validateCustom(c, storageRoot) == null) File(normalize(c)) else defaultRoot(storageRoot)
    }

    enum class PathError { NOT_ABSOLUTE, OUTSIDE_STORAGE, STORAGE_ROOT, APP_PRIVATE, BAD_CHARS }

    /** A custom shared folder must be an absolute folder inside the phone's shared storage (not its root, not Android/). */
    fun validateCustom(path: String, storageRoot: File): PathError? {
        val p = path.trim()
        if (!p.startsWith("/")) return PathError.NOT_ABSOLUTE
        if (p.any { it == '\u0000' || it == '\n' || it == ':' }) return PathError.BAD_CHARS // ':' would break proot -b
        val segs = p.split('/').filter { it.isNotEmpty() }
        if (segs.any { it == ".." || it == "." }) return PathError.BAD_CHARS
        val n = normalize(p)
        val root = normalize(storageRoot.path)
        if (n == root) return PathError.STORAGE_ROOT
        if (!n.startsWith("$root/")) return PathError.OUTSIDE_STORAGE
        val rel = n.removePrefix("$root/")
        if (rel == "Android" || rel.startsWith("Android/")) return PathError.APP_PRIVATE
        return null
    }

    fun normalize(p: String): String = "/" + p.trim().split('/').filter { it.isNotEmpty() }.joinToString("/")

    /** "Download/Armanx" for a folder inside the storage root (what a file manager shows), else the full path. */
    fun displayPath(root: File, storageRoot: File): String {
        val r = normalize(storageRoot.path); val n = normalize(root.path)
        return if (n.startsWith("$r/")) n.removePrefix("$r/") else n
    }

    /** Old folders that still hold something and are not (part of) the new one. */
    fun legacySources(storageRoot: File, newRoot: File): List<File> {
        val target = normalize(newRoot.path)
        return LEGACY_NAMES.map { File(storageRoot, it) }.filter { f ->
            val n = normalize(f.path)
            f.isDirectory && !(f.listFiles().isNullOrEmpty()) &&
                n != target && !target.startsWith("$n/") && !n.startsWith("$target/")
        }
    }

    /** Where a top-level item of an old folder goes: its `apk` folder merges into APKs, everything else into Projects. */
    fun targetFor(topName: String, isDir: Boolean, newRoot: File): File =
        if (isDir && topName.equals(LEGACY_APK, ignoreCase = true)) File(newRoot, APKS)
        else File(File(newRoot, PROJECTS), topName)

    /** Android "Files" document id of a folder inside primary storage (for the «باز کردن پوشه» button). */
    fun documentId(root: File, storageRoot: File): String? {
        val r = normalize(storageRoot.path); val n = normalize(root.path)
        return if (n.startsWith("$r/")) "primary:" + n.removePrefix("$r/") else null
    }
}

/**
 * Moves the contents of the old shared folders into the new layout without ever losing data:
 * copy every file → verify (size + CRC32) → only then delete the verified source files and the emptied folders.
 * Re-runnable: identical files already at the destination count as verified; a different file with the same name
 * is copied next to it with a "-from-Ayar" style suffix. Symlinks and unreadable files are left in place (and reported).
 */
object SharedMigration {
    data class Result(
        val copied: Int = 0,
        val alreadyThere: Int = 0,
        val renamed: List<String> = emptyList(),
        val failed: List<String> = emptyList(),
        val removedSources: List<String> = emptyList(),
        val keptSources: List<String> = emptyList(),
        val bytes: Long = 0,
    ) {
        val files get() = copied + alreadyThere
        val clean get() = failed.isEmpty() && keptSources.isEmpty()
        operator fun plus(o: Result) = Result(copied + o.copied, alreadyThere + o.alreadyThere, renamed + o.renamed,
            failed + o.failed, removedSources + o.removedSources, keptSources + o.keptSources, bytes + o.bytes)
    }

    fun migrate(sources: List<File>, newRoot: File, deleteSources: Boolean = true): Result {
        var total = Result()
        SharedLayout.SUBFOLDERS.forEach { File(newRoot, it).mkdirs() }
        for (src in sources) total += migrateOne(src, newRoot, deleteSources)
        return total
    }

    private fun migrateOne(src: File, newRoot: File, deleteSources: Boolean): Result {
        var copied = 0; var same = 0; var bytes = 0L
        val renamed = ArrayList<String>(); val failed = ArrayList<String>()
        val verified = ArrayList<File>()
        val tag = src.name

        fun copyFile(f: File, dest: File) {
            try {
                if (dest.isFile && sameContent(f, dest)) { same++; verified += f; return }
                var d = dest
                if (d.exists()) { d = uniqueName(dest, tag); renamed += d.path }
                d.parentFile?.mkdirs()
                Files.copy(f.toPath(), d.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
                if (!sameContent(f, d)) { failed += f.path; return }
                runCatching { d.setLastModified(f.lastModified()) }
                copied++; bytes += f.length(); verified += f
            } catch (e: IOException) {
                failed += f.path
            } catch (e: SecurityException) {
                failed += f.path
            }
        }

        fun walk(dir: File, destDir: File) {
            val kids = dir.listFiles()
            if (kids == null) { failed += dir.path; return }
            for (k in kids) {
                val d = File(destDir, k.name)
                when {
                    Files.isSymbolicLink(k.toPath()) -> failed += k.path
                    k.isDirectory -> {
                        val t = if (d.exists() && !d.isDirectory) uniqueName(d, tag).also { renamed += it.path } else d
                        t.mkdirs(); walk(k, t)
                    }
                    k.isFile -> copyFile(k, d)
                    else -> failed += k.path
                }
            }
        }

        val top = src.listFiles() ?: return Result(failed = listOf(src.path), keptSources = listOf(src.path))
        for (k in top) {
            if (Files.isSymbolicLink(k.toPath())) { failed += k.path; continue }
            val target = SharedLayout.targetFor(k.name, k.isDirectory, newRoot)
            when {
                k.isDirectory -> {
                    val t = if (target.exists() && !target.isDirectory) uniqueName(target, tag).also { renamed += it.path } else target
                    t.mkdirs(); walk(k, t)
                }
                k.isFile -> copyFile(k, target)
                else -> failed += k.path
            }
        }

        var removed = false
        if (deleteSources) {
            // delete only what was verified, then the folders it leaves empty; anything new or failed stays
            verified.forEach { runCatching { it.delete() } }
            pruneEmpty(src)
            removed = !src.exists()
        }
        return Result(copied, same, renamed, failed, if (removed) listOf(src.path) else emptyList(),
            if (removed) emptyList() else listOf(src.path), bytes)
    }

    /** Removes empty folders bottom-up (never follows symlinks); returns true when [dir] itself is gone. */
    fun pruneEmpty(dir: File): Boolean {
        if (Files.isSymbolicLink(dir.toPath()) || !dir.isDirectory) return false
        dir.listFiles()?.forEach { if (it.isDirectory) pruneEmpty(it) }
        return dir.listFiles()?.isEmpty() == true && dir.delete()
    }

    fun uniqueName(f: File, tag: String): File {
        val base = f.name.substringBeforeLast('.', f.name)
        val ext = if (f.name.contains('.') && !f.isDirectory && f.name.lastIndexOf('.') > 0) "." + f.name.substringAfterLast('.') else ""
        val stem = if (ext.isEmpty()) f.name else base
        var i = 1
        while (true) {
            val c = File(f.parentFile, "$stem-from-$tag" + (if (i > 1) "-$i" else "") + ext)
            if (!c.exists()) return c
            i++
        }
    }

    fun sameContent(a: File, b: File): Boolean =
        a.isFile && b.isFile && a.length() == b.length() && crc(a) == crc(b)

    private fun crc(f: File): Long {
        val c = CRC32()
        f.inputStream().use { s ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = s.read(buf); if (n < 0) break; c.update(buf, 0, n) }
        }
        return c.value
    }
}

/** 2.3.1: one Markdown report per scheduled-task run in Download/Armanx/Tasks/<task>/ (pure parts unit-tested). */
object TaskReports {
    /** Folder name from the task name: letters/digits (any script), space, - _ . kept; ≤ 60 chars; never empty. */
    fun folderName(taskName: String, taskId: String): String {
        val cleaned = taskName.trim().map { c -> if (c.isLetterOrDigit() || c == '-' || c == '_' || c == '.' || c == ' ') c else '_' }
            .joinToString("").trim('.', ' ').replace(Regex(" +"), " ").take(60).trim()
        return cleaned.takeUnless { it.all { c -> c == '_' || c == ' ' } }.orEmpty().ifEmpty { "task-" + taskId.filter { it.isLetterOrDigit() }.take(12).ifEmpty { "x" } }
    }

    /** `2026-12-18_21-07-05.md` in the phone's time zone. */
    fun fileName(startedAt: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String =
        java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss").withZone(zone).format(java.time.Instant.ofEpochMilli(startedAt)) + ".md"

    fun render(taskName: String, prompt: String, status: String, startedAt: Long, durationMs: Long, sessionId: String?,
               summary: String, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String = buildString {
        val time = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(zone).format(java.time.Instant.ofEpochMilli(startedAt))
        append("# ").append(taskName).append("\n\n")
        append("- Started: ").append(time).append('\n')
        append("- Duration: ").append(durationMs / 1000).append(" s\n")
        append("- Status: ").append(status).append('\n')
        if (sessionId != null) append("- Session: ").append(sessionId).append('\n')
        append("\n## Prompt\n\n").append(prompt.trim()).append('\n')
        if (summary.isNotBlank()) append("\n## Result\n\n").append(summary.trim()).append('\n')
    }
}
