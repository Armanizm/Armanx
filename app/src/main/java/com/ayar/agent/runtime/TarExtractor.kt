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
class TarExtractor(
    private val fs: FsOps,
    /** 4.8: total bytes of regular files one archive may write (the Ubuntu rootfs is a few hundred MB). */
    private val maxBytes: Long = MAX_BYTES,
    /** 4.8: entry cap (the rootfs has ~15k entries). */
    private val maxEntries: Int = MAX_ENTRIES,
) {

    data class Entry(val name: String, val type: Char, val size: Long, val mode: Int, val link: String)

    /** Symlinks skipped because their target would leave the archive root (4.8). */
    var skippedLinks = 0
        private set

    /**
     * Extracts everything under [destination]. Refuses absolute paths and `..`. Returns the number of entries.
     * 4.8: every write goes through [resolveInside], which follows already-extracted symlinks the way the guest
     * would (absolute targets are rootfs-relative), so no entry can write through a link that points outside
     * [destination]. Relative symlinks that climb above the root and hard links to outside are refused.
     */
    fun extractAll(input: InputStream, destination: File, onEntry: (Int) -> Unit = {}): Int {
        destination.mkdirs()
        val hardLinks = mutableListOf<Pair<File, File>>()
        var count = 0
        var bytes = 0L
        read(input) { e, data ->
            val rel = safeRelative(e.name) ?: return@read
            if (count >= maxEntries) throw IOException("Archive has too many entries (> $maxEntries)")
            val out = hostPath(destination, rel)
            when (e.type) {
                '5' -> { if (java.nio.file.Files.isSymbolicLink(out.toPath())) deleteNoFollow(out); out.mkdirs(); fs.chmod(out, (e.mode and 0x1FF) or 0x1C0) }
                '2' -> {
                    if (linkEscapes(rel, e.link)) skippedLinks++
                    else {
                        out.parentFile?.mkdirs()
                        deleteNoFollow(out)
                        fs.symlink(e.link, out)
                    }
                }
                '1' -> safeRelative(e.link)?.let { hardLinks += out to hostPath(destination, it) }
                '0', '\u0000', '7' -> {
                    bytes += e.size
                    if (bytes > maxBytes) throw IOException("Archive is larger than ${maxBytes shr 20} MB")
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
            // never link or copy something that is itself a symlink (copyTo would follow it, maybe out of the root)
            if (java.nio.file.Files.isSymbolicLink(target.toPath())) { skippedLinks++; continue }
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

    /** Host file for archive path [rel]: its parent resolved inside [root] (throws if a symlinked parent escapes). */
    private fun hostPath(root: File, rel: String): File {
        val parent = rel.substringBeforeLast('/', "")
        val dir = resolveInside(root, parent) ?: throw IOException("Refusing to write through a link outside rootfs: $rel")
        val f = File(dir, rel.substringAfterLast('/'))
        val rootCanon = root.canonicalFile
        val parentCanon = f.parentFile!!.canonicalFile
        if (parentCanon != rootCanon && !parentCanon.path.startsWith(rootCanon.path + File.separator)) {
            throw IOException("Refusing path outside rootfs: $rel")
        }
        return f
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

        const val MAX_BYTES = 4L shl 30
        const val MAX_ENTRIES = 400_000

        /**
         * 4.8: the host directory for guest-relative [rel] under [root], following symlinks that already exist there
         * the way the guest (proot with [root] as /) would: absolute targets are rootfs-relative. Null when the path
         * climbs above the root or the links loop.
         */
        fun resolveInside(root: File, rel: String): File? {
            val todo = ArrayDeque(rel.split('/').filter { it.isNotEmpty() && it != "." })
            val cur = ArrayList<String>()
            var hops = 0
            while (todo.isNotEmpty()) {
                val part = todo.removeFirst()
                if (part == "..") { if (cur.isEmpty()) return null; cur.removeAt(cur.size - 1); continue }
                cur += part
                val host = File(root, cur.joinToString("/")).toPath()
                if (java.nio.file.Files.isSymbolicLink(host)) {
                    if (++hops > 40) return null
                    val t = java.nio.file.Files.readSymbolicLink(host).toString()
                    cur.removeAt(cur.size - 1)
                    if (t.startsWith("/")) cur.clear()
                    t.split('/').filter { it.isNotEmpty() && it != "." }.asReversed().forEach { todo.addFirst(it) }
                }
            }
            return if (cur.isEmpty()) root else File(root, cur.joinToString("/"))
        }

        /** 4.8: true when a symlink at [rel] with [target] points above the archive root (absolute = rootfs-relative, fine). */
        fun linkEscapes(rel: String, target: String): Boolean {
            if (target.isEmpty()) return true
            if (target.startsWith("/")) return false
            var depth = rel.split('/').filter { it.isNotEmpty() && it != "." }.size - 1
            for (p in target.split('/')) {
                when (p) { "", "." -> Unit; ".." -> if (--depth < 0) return true; else -> depth++ }
            }
            return false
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
            // a non-empty directory stays: the archive re-lists a directory it already filled, nothing to replace
            try { java.nio.file.Files.deleteIfExists(f.toPath()) } catch (_: java.nio.file.DirectoryNotEmptyException) { /* kept on purpose */ }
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
