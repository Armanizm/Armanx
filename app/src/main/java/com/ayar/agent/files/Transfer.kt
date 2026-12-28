package com.ayar.agent.files

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 2.7 bulk copy / move between any two roots (phone storage ↔ Linux projects ↔ Armanx), zip and unzip, with progress,
 * cancel and conflict handling. Pure JVM (java.io / java.nio / java.util.zip) and unit-tested on temp folders.
 *
 * Links are never followed (copied as links when the file system allows it, otherwise skipped).
 */
object Transfer {
    /** What to do when the destination already has an item with the same name. */
    enum class Choice { REPLACE, KEEP_BOTH, SKIP }

    /** A conflict answer; [applyToAll] reuses it for every later conflict of the same job. */
    data class Answer(val choice: Choice, val applyToAll: Boolean = false)

    data class Progress(
        val filesDone: Int, val filesTotal: Int,
        val bytesDone: Long, val bytesTotal: Long,
        val current: String,
    )

    data class Totals(val files: Int, val dirs: Int, val bytes: Long)

    data class Result(val done: Int, val skipped: Int, val outputs: List<File>)

    /** Counts files, folders and bytes below [items] (links count as one small file). */
    fun measure(items: List<File>, cancelled: () -> Boolean = { false }): Totals {
        var files = 0; var dirs = 0; var bytes = 0L
        val stack = ArrayDeque<File>(items)
        while (stack.isNotEmpty()) {
            if (cancelled()) throw FileOpException(FileOpException.Kind.CANCELLED)
            val f = stack.removeLast()
            if (!FileOps.isLink(f) && f.isDirectory) {
                dirs++
                f.listFiles()?.let { stack.addAll(it) }
            } else {
                files++
                if (!FileOps.isLink(f)) bytes += f.length()
            }
        }
        return Totals(files, dirs, bytes)
    }

    /**
     * Copies or moves [items] (each inside [srcRoot]) into [destDir] (inside [destRoot]).
     * [ask] is called on the calling thread for each conflict unless an earlier answer had applyToAll.
     * Copying into the folder an item already lives in always keeps both ("name (2)").
     */
    fun run(
        items: List<File>,
        srcRoot: File,
        destRoot: File,
        destDir: File,
        move: Boolean,
        ask: (name: String, isDir: Boolean) -> Answer,
        progress: (Progress) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): Result {
        for (s in items) guard(srcRoot, s, destRoot, destDir)
        val totals = measure(items, cancelled)
        val job = Job(totals, ask, progress, cancelled)
        val outputs = ArrayList<File>()
        for (src in items) {
            job.check()
            val sameDir = src.parentFile?.absolutePath == destDir.absolutePath
            if (sameDir && move) { job.skipTree(src); continue } // moving into its own folder: nothing to do
            val target = File(destDir, src.name)
            val out = if (sameDir) {
                File(destDir, freeName(destDir, src.name))
            } else if (exists(target)) {
                when (job.resolve(src.name, src.isDirectory && !FileOps.isLink(src))) {
                    Choice.SKIP -> { job.skipTree(src); null }
                    Choice.KEEP_BOTH -> File(destDir, freeName(destDir, src.name))
                    Choice.REPLACE -> target
                }
            } else target
            if (out == null) continue
            if (move) job.moveItem(src, out) else job.copyItem(src, out)
            outputs += out
        }
        job.report("")
        return Result(job.done, job.skipped, outputs)
    }

    private fun exists(f: File) = f.exists() || FileOps.isLink(f)

    fun freeName(dir: File, name: String): String = PathGuard.freeName(name) { exists(File(dir, it)) }

    private fun guard(srcRoot: File, src: File, destRoot: File, destDir: File) {
        if (!PathGuard.isInsideLexically(srcRoot, src) || PathGuard.normalize(src.absolutePath) == PathGuard.normalize(srcRoot.absolutePath))
            throw FileOpException(FileOpException.Kind.OUTSIDE_ROOT, src.path)
        if (!PathGuard.isInside(destRoot, destDir) || !destDir.isDirectory) throw FileOpException(FileOpException.Kind.OUTSIDE_ROOT, destDir.path)
        if (!exists(src)) throw FileOpException(FileOpException.Kind.NOT_FOUND, src.path)
        if (!FileOps.isLink(src) && src.isDirectory && PathGuard.isInsideLexically(src, destDir)) throw FileOpException(FileOpException.Kind.INTO_ITSELF, src.name)
    }

    private class Job(
        val totals: Totals,
        val ask: (String, Boolean) -> Answer,
        val progress: (Progress) -> Unit,
        val cancelled: () -> Boolean,
    ) {
        var done = 0; var skipped = 0
        var filesDone = 0; var bytesDone = 0L
        var sticky: Choice? = null
        private var lastReport = 0L

        fun check() { if (cancelled()) throw FileOpException(FileOpException.Kind.CANCELLED) }

        fun report(name: String, force: Boolean = true) {
            val now = System.currentTimeMillis()
            if (!force && now - lastReport < 100) return
            lastReport = now
            progress(Progress(filesDone, totals.files, bytesDone, totals.bytes, name))
        }

        fun resolve(name: String, isDir: Boolean): Choice {
            sticky?.let { return it }
            val a = ask(name, isDir)
            if (a.applyToAll) sticky = a.choice
            return a.choice
        }

        fun skipTree(src: File) {
            val t = measure(listOf(src), cancelled)
            filesDone += t.files; bytesDone += t.bytes; skipped++
            report(src.name)
        }

        fun copyItem(src: File, dest: File) {
            check()
            val link = FileOps.isLink(src)
            when {
                link -> {
                    deleteIfReplacing(dest, wantDir = false)
                    try { Files.copy(src.toPath(), dest.toPath(), LinkOption.NOFOLLOW_LINKS) } catch (_: Exception) { skipped++ } // shared storage (FUSE) has no links
                    filesDone++; report(src.name, force = false)
                }
                src.isDirectory -> {
                    if (exists(dest) && !(dest.isDirectory && !FileOps.isLink(dest))) deleteIfReplacing(dest, wantDir = true)
                    if (!dest.isDirectory && !dest.mkdirs()) throw FileOpException(FileOpException.Kind.FAILED, dest.path)
                    for (k in src.listFiles().orEmpty().sortedBy { it.name }) {
                        val t = File(dest, k.name)
                        // merging into an existing folder: conflicts inside are asked about too
                        val out = if (exists(t)) when (resolve(k.name, k.isDirectory && !FileOps.isLink(k))) {
                            Choice.SKIP -> { skipTree(k); null }
                            Choice.KEEP_BOTH -> File(dest, freeName(dest, k.name))
                            Choice.REPLACE -> t
                        } else t
                        if (out != null) copyItem(k, out)
                    }
                    dest.setLastModified(src.lastModified())
                }
                else -> {
                    deleteIfReplacing(dest, wantDir = false)
                    copyFile(src, dest)
                    filesDone++
                    report(src.name, force = false)
                }
            }
            done++
        }

        private fun deleteIfReplacing(dest: File, wantDir: Boolean) {
            if (!exists(dest)) return
            val isDir = dest.isDirectory && !FileOps.isLink(dest)
            if (isDir && wantDir) return
            deleteTree(dest)
        }

        private fun copyFile(src: File, dest: File) {
            val tmp = File(dest.parentFile, ".armanx-part-" + dest.name.take(80))
            try {
                FileInputStream(src).use { input -> FileOutputStream(tmp).use { out -> pump(input, out, src.name) } }
                if (exists(dest)) deleteTree(dest)
                if (!tmp.renameTo(dest)) throw FileOpException(FileOpException.Kind.FAILED, dest.path)
                dest.setLastModified(src.lastModified())
                if (src.canExecute()) dest.setExecutable(true, false)
            } catch (e: FileOpException) {
                tmp.delete(); throw e
            } catch (e: Exception) {
                tmp.delete(); throw FileOpException(FileOpException.Kind.FAILED, src.path, e)
            }
        }

        fun pump(input: InputStream, out: OutputStream, name: String) {
            val buf = ByteArray(128 * 1024)
            while (true) {
                check()
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                bytesDone += n
                report(name, force = false)
            }
        }

        fun moveItem(src: File, dest: File) {
            check()
            // same volume and nothing in the way: a rename, instant even for big folders
            if (!exists(dest)) {
                try {
                    Files.move(src.toPath(), dest.toPath(), LinkOption.NOFOLLOW_LINKS)
                    val t = measureQuiet(dest)
                    filesDone += t.files; bytesDone += t.bytes; done++
                    report(src.name, force = false)
                    return
                } catch (_: Exception) {
                    // another file system: copy, then delete the original
                }
            }
            val bothDirs = !FileOps.isLink(src) && src.isDirectory && dest.isDirectory && !FileOps.isLink(dest)
            if (bothDirs) {
                // merge: move each child, then remove the source folder when it is empty
                for (k in src.listFiles().orEmpty().sortedBy { it.name }) {
                    val t = File(dest, k.name)
                    val out = if (exists(t)) when (resolve(k.name, k.isDirectory && !FileOps.isLink(k))) {
                        Choice.SKIP -> { skipTree(k); null }
                        Choice.KEEP_BOTH -> File(dest, freeName(dest, k.name))
                        Choice.REPLACE -> t
                    } else t
                    if (out != null) moveItem(k, out)
                }
                if (src.listFiles().isNullOrEmpty()) src.delete()
                done++
                return
            }
            if (exists(dest)) {
                deleteTree(dest)
                try {
                    Files.move(src.toPath(), dest.toPath(), LinkOption.NOFOLLOW_LINKS)
                    val t = measureQuiet(dest)
                    filesDone += t.files; bytesDone += t.bytes; done++
                    report(src.name, force = false)
                    return
                } catch (_: Exception) { /* rename across folders not possible: fall through to copy + delete below */ }
            }
            copyItem(src, dest)
            deleteTree(src)
        }

        private fun measureQuiet(f: File): Totals = try { measure(listOf(f)) } catch (_: Exception) { Totals(1, 0, 0) }
    }

    /** Deletes a file, a link (never its target) or a whole folder. */
    fun deleteTree(f: File) {
        if (!FileOps.isLink(f) && f.isDirectory) f.listFiles()?.forEach { deleteTree(it) }
        try { Files.deleteIfExists(f.toPath()) } catch (e: Exception) { throw FileOpException(FileOpException.Kind.FAILED, f.path, e) }
    }

    // ------------------------------------------------------------------ zip

    /**
     * The safe output file for zip entry [entryName] under [destDir], or null when the entry would land outside it
     * (zip-slip: "../x", "/etc/x", "a/../../x", "C:\x") or has an unusable name.
     */
    fun safeEntry(destDir: File, entryName: String): File? {
        val n = entryName.replace('\\', '/')
        if (n.isEmpty() || n.startsWith("/") || n.contains('\u0000') || Regex("^[A-Za-z]:").containsMatchIn(n)) return null
        val parts = n.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        if (parts.any { PathGuard.checkName(it).let { p -> p != null && p != PathGuard.NameProblem.RESERVED } }) return null
        var f = destDir
        for (p in parts) f = File(f, p)
        return if (PathGuard.isInsideLexically(destDir, f) && f.absolutePath != destDir.absolutePath) f else null
    }

    /** Zips [items] into [zipFile] (folders recursively, links skipped). Entry names are relative to each item's parent. */
    fun zip(items: List<File>, zipFile: File, progress: (Progress) -> Unit = {}, cancelled: () -> Boolean = { false }): Int {
        val totals = measure(items, cancelled)
        val job = Job(totals, { _, _ -> Answer(Choice.SKIP) }, progress, cancelled)
        var count = 0
        val tmp = File(zipFile.parentFile, ".armanx-part-" + zipFile.name.take(80))
        try {
            ZipOutputStream(FileOutputStream(tmp).buffered()).use { zo ->
                fun add(f: File, name: String) {
                    job.check()
                    if (FileOps.isLink(f)) { job.filesDone++; return }
                    if (f.absolutePath == tmp.absolutePath) return
                    if (f.isDirectory) {
                        zo.putNextEntry(ZipEntry("$name/").apply { time = f.lastModified() }); zo.closeEntry()
                        f.listFiles().orEmpty().sortedBy { it.name }.forEach { add(it, "$name/${it.name}") }
                    } else {
                        zo.putNextEntry(ZipEntry(name).apply { time = f.lastModified() })
                        FileInputStream(f).use { job.pump(it, zo, f.name) }
                        zo.closeEntry()
                        job.filesDone++; count++
                        job.report(f.name, force = false)
                    }
                }
                val used = HashSet<String>()
                for (it in items) {
                    // two selected items with the same name (from search results) get distinct entries
                    val n = PathGuard.freeName(it.name) { c -> c in used }
                    used += n
                    add(it, n)
                }
            }
            if (exists(zipFile)) deleteTree(zipFile)
            if (!tmp.renameTo(zipFile)) throw FileOpException(FileOpException.Kind.FAILED, zipFile.path)
        } catch (e: FileOpException) {
            tmp.delete(); throw e
        } catch (e: Exception) {
            tmp.delete(); throw FileOpException(FileOpException.Kind.FAILED, zipFile.path, e)
        }
        job.report("")
        return count
    }

    /** Thrown for a zip entry that tries to leave the destination folder. */
    class ZipSlipException(val entry: String) : java.io.IOException("unsafe zip entry: $entry")

    /**
     * Extracts [zipFile] into [destDir] (created when missing). Any entry that would land outside [destDir] stops the
     * whole extraction (nothing outside is ever written). Existing files are asked about with [ask].
     * Returns the number of files written.
     */
    fun unzip(
        zipFile: File,
        destDir: File,
        ask: (name: String, isDir: Boolean) -> Answer = { _, _ -> Answer(Choice.KEEP_BOTH, true) },
        progress: (Progress) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): Int {
        // first pass: validate every name and add up the sizes, so a bad archive writes nothing
        var total = 0L; var files = 0
        ZipInputStream(FileInputStream(zipFile).buffered()).use { zi ->
            while (true) {
                val e = zi.nextEntry ?: break
                if (safeEntry(destDir, e.name) == null) throw ZipSlipException(e.name)
                if (!e.isDirectory) { files++; if (e.size > 0) total += e.size }
            }
        }
        if (!destDir.isDirectory && !destDir.mkdirs()) throw FileOpException(FileOpException.Kind.FAILED, destDir.path)
        val job = Job(Totals(files, 0, total), ask, progress, cancelled)
        var written = 0
        ZipInputStream(FileInputStream(zipFile).buffered()).use { zi ->
            while (true) {
                job.check()
                val e = zi.nextEntry ?: break
                val out = safeEntry(destDir, e.name) ?: throw ZipSlipException(e.name)
                if (e.isDirectory) { out.mkdirs(); continue }
                out.parentFile?.mkdirs()
                var target = out
                if (exists(out)) {
                    when (job.resolve(out.name, false)) {
                        Choice.SKIP -> { job.filesDone++; job.skipped++; continue }
                        Choice.KEEP_BOTH -> target = File(out.parentFile, freeName(out.parentFile!!, out.name))
                        Choice.REPLACE -> deleteTree(out)
                    }
                }
                FileOutputStream(target).use { job.pump(zi, it, out.name) }
                if (e.time > 0) target.setLastModified(e.time)
                job.filesDone++; written++
                job.report(out.name, force = false)
            }
        }
        job.report("")
        return written
    }
}
