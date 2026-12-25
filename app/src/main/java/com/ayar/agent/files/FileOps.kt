package com.ayar.agent.files

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

/** One row of the file manager. */
data class FileEntry(
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val modified: Long,
    val isLink: Boolean = false,
    val linkTarget: String? = null,
) {
    val hidden get() = name.startsWith(".")
    val ext get() = name.substringAfterLast('.', "").lowercase()
}

enum class SortBy(val key: String) {
    NAME("name"), DATE("date"), SIZE("size"), TYPE("type");

    companion object { fun from(k: String?) = entries.firstOrNull { it.key == k } ?: NAME }
}

class FileOpException(val kind: Kind, val path: String? = null, cause: Throwable? = null) : IOException(kind.name + (path?.let { ": $it" } ?: ""), cause) {
    enum class Kind { BAD_NAME, EXISTS, NOT_FOUND, OUTSIDE_ROOT, INTO_ITSELF, FAILED, CANCELLED }
}

/**
 * 2.4 file manager operations. Pure JVM (java.io / java.nio), so they run in unit tests on real temp folders.
 * Symlinks are never followed when deleting, copying or searching (the Linux rootfs is full of absolute links that
 * point at guest paths, and link2symlink turns hard links into links too).
 */
object FileOps {
    /** Helper files of proot's link2symlink: an implementation detail of the Linux system, never shown. */
    fun isProotInternal(name: String) = name.startsWith(".l2s.")

    fun isLink(f: File): Boolean = try { Files.isSymbolicLink(f.toPath()) } catch (_: Exception) { false }

    fun entry(f: File): FileEntry {
        val link = isLink(f)
        val target = if (link) runCatching { Files.readSymbolicLink(f.toPath()).toString() }.getOrNull() else null
        val dir = f.isDirectory // follows the link: a link to a folder opens like a folder
        return FileEntry(f.name, dir, if (dir) 0 else f.length(), f.lastModified(), link, target)
    }

    fun list(dir: File, showHidden: Boolean): List<FileEntry> =
        (dir.listFiles() ?: emptyArray()).asSequence()
            .filter { !isProotInternal(it.name) && (showHidden || !it.name.startsWith(".")) }
            .map { entry(it) }
            .toList()

    fun sort(items: List<FileEntry>, by: SortBy, descending: Boolean): List<FileEntry> {
        val cmp: Comparator<FileEntry> = when (by) {
            SortBy.NAME -> Comparator { a, b -> naturalCompare(a.name, b.name) }
            SortBy.DATE -> compareBy<FileEntry> { it.modified }.thenComparator { a, b -> naturalCompare(a.name, b.name) }
            SortBy.SIZE -> compareBy<FileEntry> { it.size }.thenComparator { a, b -> naturalCompare(a.name, b.name) }
            SortBy.TYPE -> compareBy<FileEntry> { it.ext }.thenComparator { a, b -> naturalCompare(a.name, b.name) }
        }
        val ordered = if (descending) cmp.reversed() else cmp
        // folders always first, whatever the order
        return items.sortedWith(compareBy<FileEntry> { !it.isDir }.then(ordered))
    }

    /** Case-insensitive, digits compared as numbers: file2 < file10. */
    fun naturalCompare(a: String, b: String): Int {
        var i = 0; var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]; val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ei = i; while (ei < a.length && a[ei].isDigit()) ei++
                var ej = j; while (ej < b.length && b[ej].isDigit()) ej++
                val na = a.substring(i, ei).trimStart('0'); val nb = b.substring(j, ej).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val c = na.compareTo(nb)
                if (c != 0) return c
                i = ei; j = ej
            } else {
                val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (c != 0) return c
                i++; j++
            }
        }
        return (a.length - i) - (b.length - j)
    }

    private fun checked(root: File, dir: File, name: String): File {
        PathGuard.checkName(name)?.let { throw FileOpException(FileOpException.Kind.BAD_NAME, name) }
        val f = File(dir, name.trim())
        if (!PathGuard.isInsideLexically(root, f) || !PathGuard.isInside(root, dir)) throw FileOpException(FileOpException.Kind.OUTSIDE_ROOT, f.path)
        if (f.exists() || isLink(f)) throw FileOpException(FileOpException.Kind.EXISTS, f.name)
        return f
    }

    fun mkdir(root: File, dir: File, name: String): File {
        val f = checked(root, dir, name)
        if (!f.mkdirs()) throw FileOpException(FileOpException.Kind.FAILED, f.path)
        return f
    }

    fun createFile(root: File, dir: File, name: String): File {
        val f = checked(root, dir, name)
        if (!f.createNewFile()) throw FileOpException(FileOpException.Kind.FAILED, f.path)
        return f
    }

    fun rename(root: File, f: File, newName: String): File {
        if (!PathGuard.isInsideLexically(root, f) || f.absolutePath == root.absolutePath) throw FileOpException(FileOpException.Kind.OUTSIDE_ROOT, f.path)
        if (newName.trim() == f.name) return f
        val dest = checked(root, f.parentFile!!, newName)
        try {
            Files.move(f.toPath(), dest.toPath(), LinkOption.NOFOLLOW_LINKS)
        } catch (e: Exception) {
            throw FileOpException(FileOpException.Kind.FAILED, f.path, e)
        }
        return dest
    }

    /** Deletes a file, a link (never its target) or a whole folder. Returns how many entries were removed. */
    fun delete(root: File, f: File, cancelled: () -> Boolean = { false }): Int {
        if (!PathGuard.isInsideLexically(root, f) || PathGuard.normalize(f.absolutePath) == PathGuard.normalize(root.absolutePath))
            throw FileOpException(FileOpException.Kind.OUTSIDE_ROOT, f.path)
        return deleteTree(f, cancelled)
    }

    private fun deleteTree(f: File, cancelled: () -> Boolean): Int {
        if (cancelled()) throw FileOpException(FileOpException.Kind.CANCELLED)
        var n = 0
        if (!isLink(f) && f.isDirectory) f.listFiles()?.forEach { n += deleteTree(it, cancelled) }
        try {
            Files.deleteIfExists(f.toPath())
        } catch (e: Exception) {
            throw FileOpException(FileOpException.Kind.FAILED, f.path, e)
        }
        return n + 1
    }

    /**
     * Copies [src] (file, link or folder) into the folder [destDir] under [destRoot]. A name already taken gets
     * " (2)". Returns the new file.
     */
    fun copy(srcRoot: File, src: File, destRoot: File, destDir: File, cancelled: () -> Boolean = { false }): File {
        guardTransfer(srcRoot, src, destRoot, destDir)
        val name = PathGuard.freeName(src.name) { File(destDir, it).exists() || isLink(File(destDir, it)) }
        val dest = File(destDir, name)
        copyTree(src, dest, cancelled)
        return dest
    }

    /** Moves [src] into [destDir]: a rename on the same file system, otherwise copy + delete. */
    fun move(srcRoot: File, src: File, destRoot: File, destDir: File, cancelled: () -> Boolean = { false }): File {
        guardTransfer(srcRoot, src, destRoot, destDir)
        if (src.parentFile?.absolutePath == destDir.absolutePath) return src
        val name = PathGuard.freeName(src.name) { File(destDir, it).exists() || isLink(File(destDir, it)) }
        val dest = File(destDir, name)
        try {
            Files.move(src.toPath(), dest.toPath(), LinkOption.NOFOLLOW_LINKS)
            return dest
        } catch (_: Exception) {
            // different file systems (app storage ↔ shared storage): copy, then delete the original
        }
        copyTree(src, dest, cancelled)
        deleteTree(src, cancelled)
        return dest
    }

    private fun guardTransfer(srcRoot: File, src: File, destRoot: File, destDir: File) {
        if (!PathGuard.isInsideLexically(srcRoot, src) || PathGuard.normalize(src.absolutePath) == PathGuard.normalize(srcRoot.absolutePath))
            throw FileOpException(FileOpException.Kind.OUTSIDE_ROOT, src.path)
        if (!PathGuard.isInside(destRoot, destDir) || !destDir.isDirectory) throw FileOpException(FileOpException.Kind.OUTSIDE_ROOT, destDir.path)
        if (!src.exists() && !isLink(src)) throw FileOpException(FileOpException.Kind.NOT_FOUND, src.path)
        if (!isLink(src) && src.isDirectory && PathGuard.isInsideLexically(src, destDir)) throw FileOpException(FileOpException.Kind.INTO_ITSELF, src.name)
    }

    private fun copyTree(src: File, dest: File, cancelled: () -> Boolean) {
        if (cancelled()) throw FileOpException(FileOpException.Kind.CANCELLED)
        try {
            when {
                isLink(src) -> Files.copy(src.toPath(), dest.toPath(), LinkOption.NOFOLLOW_LINKS, StandardCopyOption.COPY_ATTRIBUTES)
                src.isDirectory -> {
                    if (!dest.mkdirs() && !dest.isDirectory) throw FileOpException(FileOpException.Kind.FAILED, dest.path)
                    src.listFiles()?.forEach { copyTree(it, File(dest, it.name), cancelled) }
                    dest.setLastModified(src.lastModified())
                }
                else -> {
                    Files.copy(src.toPath(), dest.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
                    if (src.canExecute()) dest.setExecutable(true, false)
                }
            }
        } catch (e: FileOpException) {
            throw e
        } catch (e: Exception) {
            throw FileOpException(FileOpException.Kind.FAILED, src.path, e)
        }
    }

    /** Folders not worth searching (huge, generated). */
    val SEARCH_SKIP = setOf(".git", "node_modules", ".gradle", ".cache")

    /**
     * Finds entries under [dir] whose name contains [query] (case-insensitive). Links are listed but not entered.
     * Stops after [limit] hits or [maxVisited] entries. Returns (relative path under [dir], entry).
     */
    fun search(dir: File, query: String, limit: Int = 300, maxVisited: Int = 30_000, cancelled: () -> Boolean = { false }): List<Pair<String, FileEntry>> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val out = ArrayList<Pair<String, FileEntry>>()
        var visited = 0
        val queue = ArrayDeque<Pair<File, String>>()
        queue.add(dir to "")
        while (queue.isNotEmpty() && out.size < limit && visited < maxVisited && !cancelled()) {
            val (d, rel) = queue.removeFirst()
            val kids = d.listFiles() ?: continue
            for (k in kids.sortedBy { it.name }) {
                visited++
                if (isProotInternal(k.name)) continue
                val r = if (rel.isEmpty()) k.name else "$rel/${k.name}"
                if (k.name.lowercase().contains(q)) { out += r to entry(k); if (out.size >= limit) break }
                if (!isLink(k) && k.isDirectory && k.name !in SEARCH_SKIP) queue.add(k to r)
            }
        }
        return out
    }
}
