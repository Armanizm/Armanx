package com.ayar.agent.runtime

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** File-system calls Java's File cannot do (symlink, hard link, chmod). Android uses android.system.Os; tests use java.nio. */
interface FsOps {
    fun symlink(target: String, link: File)
    /** Returns false when hard links are not allowed (Android app storage); the extractor then copies. */
    fun hardLink(existing: File, link: File): Boolean
    fun chmod(file: File, mode: Int)
}

/**
 * Minimal streaming tar reader (ustar + GNU long names + PAX paths) for unpacking the rootfs and the OpenCode
 * package without extra libraries. Device nodes and FIFOs are skipped (proot binds the host's /dev).
 */
class TarExtractor(private val fs: FsOps) {

    data class Entry(val name: String, val type: Char, val size: Long, val mode: Int, val link: String)

    /** Extracts everything under [destination]. Refuses absolute paths and `..`. Returns the number of entries. */
    fun extractAll(input: InputStream, destination: File, onEntry: (Int) -> Unit = {}): Int {
        val hardLinks = mutableListOf<Pair<File, File>>()
        var count = 0
        read(input) { e, data ->
            val rel = safeRelative(e.name) ?: return@read
            val out = File(destination, rel)
            when (e.type) {
                '5' -> { out.mkdirs(); fs.chmod(out, (e.mode and 0x1FF) or 0x1C0) }
                '2' -> {
                    out.parentFile?.mkdirs()
                    deleteNoFollow(out)
                    fs.symlink(e.link, out)
                }
                '1' -> safeRelative(e.link)?.let { hardLinks += out to File(destination, it) }
                '0', '\u0000', '7' -> {
                    out.parentFile?.mkdirs()
                    deleteNoFollow(out)
                    out.outputStream().use { o -> data.copyExactly(o, e.size) }
                    fs.chmod(out, (e.mode and 0x1FF) or 0x180) // no setuid under proot; keep owner read/write so we can update/delete later
                }
                else -> Unit
            }
            count++
            if (count % 200 == 0) onEntry(count)
        }
        for ((link, target) in hardLinks) {
            link.parentFile?.mkdirs()
            deleteNoFollow(link)
            if (!fs.hardLink(target, link)) {
                if (target.isFile) target.copyTo(link, overwrite = true)
                fs.chmod(link, 0x1ED) // 0755: hard-linked files in rootfs are mostly binaries
            }
        }
        onEntry(count)
        return count
    }

    /**
     * Extracts the first regular file whose base name is [baseName] (e.g. `opencode` from `package/bin/opencode`
     * on npm or `opencode` at the root of the GitHub tarball). Returns false if none.
     */
    fun extractSingle(input: InputStream, baseName: String, target: File): Boolean {
        var found = false
        read(input) { e, data ->
            if (found) return@read
            if ((e.type == '0' || e.type == '\u0000') && e.name.trimEnd('/').substringAfterLast('/') == baseName) {
                target.parentFile?.mkdirs()
                val tmp = File(target.path + ".new")
                tmp.outputStream().use { o -> data.copyExactly(o, e.size) }
                fs.chmod(tmp, 0x1ED)
                target.delete()
                if (!tmp.renameTo(target)) throw IOException("rename ${target.name}")
                found = true
            }
        }
        return found
    }

    /** Low-level iteration; [body] must consume exactly `size` bytes of data or none (the rest is skipped). */
    fun read(input: InputStream, body: (Entry, CountingInput) -> Unit) {
        val header = ByteArray(512)
        var longName: String? = null
        var longLink: String? = null
        while (true) {
            if (input.readFully(header) < 512 || header.all { it.toInt() == 0 }) break
            if (!checksumOk(header)) throw IOException("Corrupt tar header")
            val size = header.octal(124, 12)
            val type = header[156].toInt().toChar()
            val name = longName ?: header.tarPath()
            val link = longLink ?: header.string(157, 100)
            longName = null; longLink = null
            when (type) {
                'L' -> { longName = input.readString(size); continue }
                'K' -> { longLink = input.readString(size); continue }
                'x' -> {
                    val pax = parsePax(input.readString(size))
                    longName = pax["path"]; longLink = pax["linkpath"]
                    continue
                }
                'g' -> { input.skipFully(padded(size)); continue }
            }
            val data = CountingInput(input, if (type == '0' || type == '\u0000' || type == '7') size else 0)
            body(Entry(name, type, size, header.octal(100, 8).toInt() and 0xFFF, link), data)
            // skip whatever the body did not read, plus padding
            val bodySize = if (type == '0' || type == '\u0000' || type == '7') size else if (type == '1' || type == '2' || type == '5') 0 else size
            input.skipFully(bodySize - data.consumed)
            input.skipFully(padded(bodySize) - bodySize)
        }
    }

    class CountingInput(private val src: InputStream, private val limit: Long) {
        var consumed = 0L
            private set

        fun copyExactly(out: OutputStream, size: Long) {
            val buf = ByteArray(64 * 1024)
            var remaining = minOf(size, limit - consumed)
            while (remaining > 0) {
                val n = src.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (n < 0) throw IOException("Truncated tar entry")
                out.write(buf, 0, n)
                remaining -= n; consumed += n
            }
        }
    }

    companion object {
        /** Normalised relative path, or null for the archive root / unsafe paths. */
        fun safeRelative(name: String): String? {
            val rel = name.removePrefix("./").trimEnd('/')
            if (rel.isEmpty() || rel == ".") return null
            if (rel.startsWith("/") || rel.split('/').any { it == ".." }) throw IOException("Refusing path outside rootfs: $name")
            return rel
        }

        fun padded(size: Long): Long = (size + 511) / 512 * 512

        private fun checksumOk(h: ByteArray): Boolean {
            val stored = h.string(148, 8).trim().takeIf { it.isNotEmpty() }?.toLongOrNull(8) ?: return true
            var sum = 0L
            for (i in h.indices) sum += if (i in 148 until 156) 32 else (h[i].toInt() and 0xFF)
            return sum == stored
        }

        private fun parsePax(text: String): Map<String, String> = text.lineSequence().mapNotNull { line ->
            val record = line.substringAfter(' ', "")
            val eq = record.indexOf('=')
            if (eq <= 0) null else record.substring(0, eq) to record.substring(eq + 1)
        }.toMap()

        private fun ByteArray.string(offset: Int, length: Int): String {
            var end = offset
            while (end < offset + length && this[end].toInt() != 0) end++
            return String(this, offset, end - offset, Charsets.UTF_8)
        }

        private fun ByteArray.tarPath(): String {
            val magic = string(257, 6)
            val prefix = if (magic.startsWith("ustar")) string(345, 155) else ""
            val n = string(0, 100)
            return if (prefix.isEmpty()) n else "$prefix/$n"
        }

        private fun ByteArray.octal(offset: Int, length: Int): Long {
            // GNU base-256 for big files
            if (this[offset].toInt() and 0x80 != 0) {
                var v = 0L
                for (i in offset + 1 until offset + length) v = (v shl 8) or (this[i].toLong() and 0xFF)
                return v
            }
            return string(offset, length).trim().takeIf { it.isNotEmpty() }?.toLong(8) ?: 0L
        }

        private fun InputStream.readFully(buffer: ByteArray): Int {
            var total = 0
            while (total < buffer.size) {
                val r = read(buffer, total, buffer.size - total)
                if (r < 0) break
                total += r
            }
            return total
        }

        private fun InputStream.readString(size: Long): String {
            val bytes = ByteArray(size.toInt())
            if (readFully(bytes) < bytes.size) throw IOException("Truncated tar entry")
            skipFully(padded(size) - size)
            return String(bytes, Charsets.UTF_8).trimEnd('\u0000', '\n')
        }

        private fun InputStream.skipFully(count: Long) {
            var remaining = count
            while (remaining > 0) {
                val s = skip(remaining)
                if (s > 0) remaining -= s
                else if (read() < 0) throw IOException("Truncated tar entry") else remaining--
            }
        }

        /** Deletes a file or (dangling) symlink without following it. */
        fun deleteNoFollow(f: File) {
            try { java.nio.file.Files.deleteIfExists(f.toPath()) } catch (_: java.nio.file.DirectoryNotEmptyException) { }
        }
    }
}

/** Recursive delete that never follows symbolic links (the rootfs has links like /dev/fd → /proc/self/fd). */
fun deleteTree(root: File) {
    val path = root.toPath()
    if (!java.nio.file.Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
    java.nio.file.Files.walkFileTree(path, object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
        override fun preVisitDirectory(dir: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
            // directories extracted read-only (0555) must become writable before their children can go
            dir.toFile().setWritable(true, true)
            return java.nio.file.FileVisitResult.CONTINUE
        }
        override fun visitFile(file: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes) =
            java.nio.file.FileVisitResult.CONTINUE.also { java.nio.file.Files.deleteIfExists(file) }

        override fun visitFileFailed(file: java.nio.file.Path, exc: IOException) =
            java.nio.file.FileVisitResult.CONTINUE.also { java.nio.file.Files.deleteIfExists(file) }

        override fun postVisitDirectory(dir: java.nio.file.Path, exc: IOException?) =
            java.nio.file.FileVisitResult.CONTINUE.also { java.nio.file.Files.deleteIfExists(dir) }
    })
}

/** Bytes used under [root], not following symlinks. */
fun treeSize(root: File): Long {
    val path = root.toPath()
    if (!java.nio.file.Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return 0
    var total = 0L
    java.nio.file.Files.walkFileTree(path, object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
        override fun visitFile(file: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
            if (attrs.isRegularFile) total += attrs.size()
            return java.nio.file.FileVisitResult.CONTINUE
        }
        override fun visitFileFailed(file: java.nio.file.Path, exc: IOException) = java.nio.file.FileVisitResult.CONTINUE
    })
    return total
}
