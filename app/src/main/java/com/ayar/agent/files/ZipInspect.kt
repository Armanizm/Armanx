package com.ayar.agent.files

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/*
 * 3.4: ZIP files the offline model can understand. Pure (no Android), unit tested in ZipInspectTest:
 *  - listing from the central directory (also the "encrypted" flag, which java.util.zip hides), with guards
 *    (entry count, total and per-entry uncompressed size, compression ratio, no absolute / `..` paths);
 *  - a compact tree (names, sizes, dates) and a budget-aware context block: tree first, then readable entries
 *    (text / code / markdown / json / csv / xml / html, PDF through a given reader, one level of nested zips) by
 *    relevance and size, each with a truncation marker;
 *  - reading one entry by line offset / char limit (agent tool zip_read);
 *  - guarded extraction (a project opened from a zip), reusing the file manager's zip-slip check.
 */
object ZipInspect {
    const val MAX_ENTRIES = 5000
    const val MAX_TOTAL = 1024L * 1024 * 1024      // uncompressed bytes for the whole archive
    const val MAX_ENTRY = 128L * 1024 * 1024       // one entry
    const val MAX_RATIO = 250                      // uncompressed / compressed (zip bombs are 1000+)
    const val READ_CAP = 400_000                   // chars read from one entry for the context / zip_read

    data class Item(val path: String, val size: Long, val compressed: Long, val time: Long, val dir: Boolean, val encrypted: Boolean)

    data class Listing(val items: List<Item>, val problem: Problem? = null, val detail: String = "") {
        val files: List<Item> get() = items.filter { !it.dir }
        val totalSize: Long get() = files.sumOf { it.size.coerceAtLeast(0) }
        val encrypted: Boolean get() = items.any { it.encrypted }
        val ok: Boolean get() = problem == null
    }

    enum class Problem { NOT_ZIP, ENCRYPTED, TOO_MANY, TOO_BIG, BOMB, UNSAFE_PATH }

    /** 3.5.1: the message in the app's language (Persian / English) for screens; [persian] stays for the model. */
    fun message(p: Problem, detail: String = "", fa: Boolean = java.util.Locale.getDefault().language == "fa"): String =
        if (fa) persian(p, detail) else when (p) {
            Problem.NOT_ZIP -> "This file is not a valid zip, or it is damaged."
            Problem.ENCRYPTED -> "This zip is password-protected. Armanx cannot open encrypted zips; please share a copy without a password."
            Problem.TOO_MANY -> "This zip has too many files (more than $MAX_ENTRIES)."
            Problem.TOO_BIG -> "This zip is too large once unpacked. $detail".trim()
            Problem.BOMB -> "This zip looks suspicious (unusual compression ratio; possible \"zip bomb\") and will not be opened."
            Problem.UNSAFE_PATH -> "This zip has an unsafe path (such as ../ or an absolute path): $detail"
        }

    /** Persian message for a problem (shown on the chip / returned to the model as is). */
    fun persian(p: Problem, detail: String = ""): String = when (p) {
        Problem.NOT_ZIP -> "این فایل زیپ سالمی نیست یا خراب است."
        Problem.ENCRYPTED -> "این زیپ رمز دارد (رمزگذاری‌شده است). آرمانکس زیپ رمزدار را باز نمی‌کند؛ لطفاً نسخهٔ بدون رمز را بدهید."
        Problem.TOO_MANY -> "این زیپ بیش از حد فایل دارد (بیشتر از $MAX_ENTRIES)."
        Problem.TOO_BIG -> "حجم بازشدهٔ این زیپ بیش از حد بزرگ است. $detail".trim()
        Problem.BOMB -> "این زیپ مشکوک است (نسبت فشرده‌سازی غیرعادی؛ احتمال «بمب زیپ») و باز نمی‌شود."
        Problem.UNSAFE_PATH -> "این زیپ مسیر ناامن دارد (مثل ../ یا مسیر مطلق): $detail"
    }

    // ------------------------------------------------------------------ listing

    /** Lists [f] from its central directory; [Listing.problem] says why it must not be opened. */
    fun list(f: File): Listing {
        val raw = runCatching { central(f) }.getOrNull()
        val items = raw ?: runCatching { ZipFile(f).use { z -> z.entries().asSequence().map { e -> item(e, false) }.toList() } }.getOrElse {
            return Listing(emptyList(), Problem.NOT_ZIP, it.message ?: "")
        }
        return Listing(items, check(items).firstOrNull()?.first, check(items).firstOrNull()?.second ?: "")
    }

    /** Listing of a zip held in memory (nested zips). */
    fun list(bytes: ByteArray): Listing {
        val items = ArrayList<Item>()
        try {
            ZipInputStream(bytes.inputStream()).use { z ->
                while (true) { val e = z.nextEntry ?: break; items += item(e, false); if (items.size > MAX_ENTRIES) break }
            }
        } catch (e: ZipException) {
            return Listing(items, if ((e.message ?: "").contains("encrypt", true)) Problem.ENCRYPTED else Problem.NOT_ZIP, e.message ?: "")
        }
        return Listing(items, check(items).firstOrNull()?.first, check(items).firstOrNull()?.second ?: "")
    }

    private fun item(e: ZipEntry, enc: Boolean) = Item(e.name.replace('\\', '/'), e.size, e.compressedSize, e.time, e.isDirectory, enc)

    /** Guard checks on a listing: problems in order of importance. */
    fun check(items: List<Item>): List<Pair<Problem, String>> {
        val out = ArrayList<Pair<Problem, String>>()
        if (items.any { it.encrypted }) out += Problem.ENCRYPTED to ""
        if (items.size > MAX_ENTRIES) out += Problem.TOO_MANY to items.size.toString()
        items.firstOrNull { !safePath(it.path) }?.let { out += Problem.UNSAFE_PATH to it.path }
        val total = items.filter { !it.dir }.sumOf { it.size.coerceAtLeast(0) }
        if (total > MAX_TOTAL || items.any { it.size > MAX_ENTRY }) out += Problem.TOO_BIG to "(${total / 1048576} MB)"
        items.firstOrNull { !it.dir && it.compressed > 0 && it.size > 1_000_000 && it.size / it.compressed > MAX_RATIO }?.let { out += Problem.BOMB to it.path }
        return out
    }

    fun safePath(p: String): Boolean {
        val n = p.replace('\\', '/')
        if (n.isEmpty() || n.startsWith("/") || n.contains('\u0000') || Regex("^[A-Za-z]:").containsMatchIn(n)) return false
        return n.split('/').none { it == ".." }
    }

    /**
     * Reads the central directory directly (flags: bit 0 = encrypted). Returns null for ZIP64 or anything unusual,
     * in which case [ZipFile] lists it (without the encryption flag, caught later when reading).
     */
    fun central(f: File): List<Item>? = RandomAccessFile(f, "r").use { r ->
        val len = r.length()
        if (len < 22) return null
        val tail = minOf(len, 65_557L).toInt()
        val buf = ByteArray(tail)
        r.seek(len - tail); r.readFully(buf)
        var eocd = -1
        for (i in tail - 22 downTo 0) if (le32(buf, i) == 0x06054b50L) { eocd = i; break }
        if (eocd < 0) return null
        val count = le16(buf, eocd + 10)
        val cdSize = le32(buf, eocd + 12)
        val cdOff = le32(buf, eocd + 16)
        if (cdOff == 0xFFFFFFFFL || count == 0xFFFF || cdOff + cdSize > len) return null
        if (count > MAX_ENTRIES + 1) return List(count) { Item("?", 0, 0, 0, false, false) } // too many: the guard says so
        val cd = ByteArray(cdSize.toInt())
        r.seek(cdOff); r.readFully(cd)
        val out = ArrayList<Item>(count)
        var p = 0
        repeat(count) {
            if (p + 46 > cd.size || le32(cd, p) != 0x02014b50L) return null
            val flags = le16(cd, p + 8)
            val dosTime = le16(cd, p + 12); val dosDate = le16(cd, p + 14)
            val comp = le32(cd, p + 20); val size = le32(cd, p + 24)
            val nLen = le16(cd, p + 28); val xLen = le16(cd, p + 30); val cLen = le16(cd, p + 32)
            if (comp == 0xFFFFFFFFL || size == 0xFFFFFFFFL) return null
            val utf8 = flags and 0x800 != 0
            val name = String(cd, p + 46, nLen, if (utf8) Charsets.UTF_8 else CP437).replace('\\', '/')
            out += Item(name, size, comp, dos(dosDate, dosTime), name.endsWith("/"), flags and 1 != 0)
            p += 46 + nLen + xLen + cLen
        }
        out
    }

    private val CP437 = runCatching { charset("IBM437") }.getOrDefault(Charsets.ISO_8859_1)
    private fun le16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
    private fun le32(b: ByteArray, i: Int) = (le16(b, i).toLong()) or (le16(b, i + 2).toLong() shl 16)
    private fun dos(d: Int, t: Int): Long = runCatching {
        java.util.GregorianCalendar(((d shr 9) and 0x7F) + 1980, ((d shr 5) and 0x0F) - 1, d and 0x1F, (t shr 11) and 0x1F, (t shr 5) and 0x3F, (t and 0x1F) * 2).timeInMillis
    }.getOrDefault(0L)

    // ------------------------------------------------------------------ kinds

    enum class Kind { TEXT, PDF, IMAGE, ZIP, BINARY }

    private val TEXT_EXT = setOf("txt", "md", "markdown", "rst", "json", "csv", "tsv", "xml", "html", "htm", "css", "js", "mjs", "cjs", "ts", "tsx", "jsx",
        "kt", "kts", "java", "gradle", "properties", "py", "rb", "go", "rs", "c", "h", "cc", "cpp", "hpp", "cs", "swift", "m", "php", "sh", "bash",
        "yml", "yaml", "toml", "ini", "cfg", "conf", "sql", "lua", "dart", "vue", "svelte", "scss", "less", "gitignore", "pro", "cmake", "mk", "env",
        "log", "tex", "r", "pl", "bat", "ps1", "dockerfile", "lock", "svg")
    private val TEXT_NAMES = setOf("makefile", "dockerfile", "readme", "license", "gradlew", "procfile", "gemfile", "cmakelists.txt")
    private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")

    fun kind(path: String): Kind {
        val n = path.substringAfterLast('/').lowercase(Locale.ROOT)
        val ext = n.substringAfterLast('.', "")
        return when {
            ext == "pdf" -> Kind.PDF
            ext in IMAGE_EXT -> Kind.IMAGE
            ext == "zip" -> Kind.ZIP
            ext in TEXT_EXT || n in TEXT_NAMES || n.startsWith(".") && ext.isEmpty() -> Kind.TEXT
            else -> Kind.BINARY
        }
    }

    // ------------------------------------------------------------------ tree

    private val fmt get() = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    fun size(b: Long): String = when {
        b < 0 -> "?"; b < 1024 -> "$b B"; b < 1048576 -> com.ayar.agent.runtime.Sizes.decimal(b / 1024.0) + " KB"; else -> com.ayar.agent.runtime.Sizes.decimal(b / 1048576.0) + " MB"
    }

    /** "path  size  date" lines (files only, sorted), at most [maxLines] then a "… N more" line. */
    fun tree(l: Listing, maxLines: Int = 120): String {
        val files = l.files.sortedBy { it.path }
        val sb = StringBuilder()
        sb.append("${files.size} files, ${size(l.totalSize)} unpacked\n")
        val dirs = files.map { it.path.substringBeforeLast('/', "") }.filter { it.isNotEmpty() }.groupingBy { it.substringBefore('/') }.eachCount()
        if (dirs.size > 1) sb.append("top folders: ").append(dirs.entries.joinToString(", ") { "${it.key}/ (${it.value})" }).append('\n')
        for (f in files.take(maxLines)) sb.append(f.path).append("  ").append(size(f.size)).append(if (f.time > 0) "  " + fmt.format(Date(f.time)) else "").append('\n')
        if (files.size > maxLines) sb.append("… ${files.size - maxLines} more files (zip_list shows all)\n")
        return sb.toString()
    }

    // ------------------------------------------------------------------ reading

    /** Bytes of one entry, at most [cap] (more = true when the entry is longer). Throws [ZipException] for encrypted entries. */
    fun entryBytes(zip: File, path: String, cap: Int = READ_CAP * 2): Pair<ByteArray, Boolean>? = ZipFile(zip).use { z ->
        val e = z.getEntry(path) ?: z.entries().asSequence().firstOrNull { it.name.replace('\\', '/') == path } ?: return null
        if (e.isDirectory) return null
        z.getInputStream(e).use { capped(it, cap) }
    }

    fun capped(s: InputStream, cap: Int): Pair<ByteArray, Boolean> {
        val out = ByteArrayOutputStream(); val b = ByteArray(16 * 1024); var more = false
        while (true) {
            val n = s.read(b); if (n < 0) break
            if (out.size() + n > cap) { out.write(b, 0, cap - out.size()); more = true; break }
            out.write(b, 0, n)
        }
        return out.toByteArray() to more
    }

    fun text(bytes: ByteArray): String {
        var start = 0
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) start = 3
        return String(bytes, start, bytes.size - start, Charsets.UTF_8).replace("\u0000", "").replace("\r\n", "\n")
    }

    /** zip_read: lines [offset, …) of an entry, at most [limit] chars, with a marker telling how to read on. */
    fun readEntry(zip: File, path: String, offset: Int = 0, limit: Int = 12_000, pdf: (ByteArray) -> String? = { null }): String {
        val l = list(zip)
        if (l.problem == Problem.ENCRYPTED || l.items.firstOrNull { it.path == path }?.encrypted == true) return "Error: " + persian(Problem.ENCRYPTED)
        if (l.problem != null && l.problem != Problem.TOO_MANY) return "Error: " + persian(l.problem, l.detail)
        val it = l.items.firstOrNull { it.path == path } ?: return "Error: no entry «$path» in the zip. Use zip_list."
        if (it.dir) return "Error: «$path» is a folder."
        val k = kind(path)
        val (bytes, more) = try { entryBytes(zip, path) ?: return "Error: cannot read «$path»" } catch (e: ZipException) { return "Error: " + persian(Problem.ENCRYPTED) }
        val body = when (k) {
            Kind.PDF -> pdf(bytes) ?: return "Error: no text in this PDF (scanned?)"
            Kind.IMAGE -> return "(image ${size(it.size)} — pictures are not text; open the zip as a project or attach the picture to see it)"
            Kind.ZIP -> return "nested zip:\n" + tree(list(bytes), 60)
            Kind.BINARY -> if (FileKinds.looksLikeText(bytes, minOf(bytes.size, 8192))) text(bytes) else return "(binary file, ${size(it.size)})"
            Kind.TEXT -> text(bytes)
        }
        val lines = body.lines()
        val from = offset.coerceIn(0, lines.size)
        val sb = StringBuilder()
        var i = from
        while (i < lines.size && sb.length + lines[i].length + 1 <= limit.coerceIn(200, 60_000)) { sb.append(lines[i]).append('\n'); i++ }
        if (i < lines.size || more) sb.append("…[more: zip_read with offset=$i; ${lines.size - i} lines left${if (more) "+" else ""}]")
        return sb.toString()
    }

    // ------------------------------------------------------------------ context for the model

    /** Order for the context: docs and build files first, then entries that match the question, then small before big. */
    fun priority(path: String, query: String): Int {
        val n = path.lowercase(Locale.ROOT); val base = n.substringAfterLast('/')
        var p = 0
        if (base.startsWith("readme")) p -= 100
        if (base in BUILD_FILES) p -= 60
        if (n.count { it == '/' } <= 1) p -= 10
        for (w in query.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}_.-]+")).filter { it.length >= 3 }) if (n.contains(w)) p -= 40
        if (n.contains("/test") || n.contains("/build/") || n.contains("node_modules") || base.endsWith(".lock") || base.endsWith(".min.js")) p += 50
        return p
    }

    val BUILD_FILES = setOf("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts", "package.json", "pyproject.toml",
        "requirements.txt", "setup.py", "cargo.toml", "go.mod", "pom.xml", "cmakelists.txt", "makefile", "androidmanifest.xml", "composer.json", "gemfile")

    data class Context(val text: String, val shown: Int, val files: Int, val problem: Problem?)

    /**
     * The block that goes into the chat: tree, then readable entries in [priority] order until [maxChars], each cut
     * with a marker; entries left out are named so the user / agent can open them («باز کردن فایل…», zip_read).
     */
    fun context(zip: File, name: String, maxChars: Int, query: String = "", pdf: (ByteArray) -> String? = { null }): Context {
        val l = list(zip)
        if (l.problem != null) return Context("📦 $name\n" + persian(l.problem, l.detail), 0, l.files.size, l.problem)
        val sb = StringBuilder()
        sb.append("📦 ZIP ").append(name).append(" — ").append(tree(l, 80)).append('\n')
        val readable = l.files.filter { kind(it.path) != Kind.BINARY && kind(it.path) != Kind.IMAGE }.sortedWith(compareBy<Item>({ priority(it.path, query) }, { it.size }))
        var shown = 0
        val left = ArrayList<String>()
        ZipFile(zip).use { z ->
            for (it in readable) {
                val room = maxChars - sb.length - 200
                if (room < 400) { left += it.path; continue }
                val e = z.getEntry(it.path) ?: continue
                val body = try {
                    val (bytes, more) = z.getInputStream(e).use { s -> capped(s, minOf(READ_CAP, room * 3)) }
                    when (kind(it.path)) {
                        Kind.PDF -> pdf(bytes)
                        Kind.ZIP -> "nested zip:\n" + tree(list(bytes), 30) + nestedTexts(bytes, minOf(room / 3, 3000))
                        else -> text(bytes) + if (more) "\n…" else ""
                    }
                } catch (e: ZipException) { "(cannot read: ${e.message})" } ?: continue
                val cut = body.length > room - 120
                val part = if (cut) body.take(room - 120) else body
                sb.append("--- ").append(it.path).append(" (").append(size(it.size)).append(") ---\n").append(part.trimEnd())
                if (cut) sb.append("\n…[cut: ${((part.length * 100.0) / body.length.coerceAtLeast(1)).toInt()}% shown; zip_read \"${it.path}\" offset=${part.count { c -> c == '\n' }} for more]")
                sb.append("\n\n"); shown++
            }
        }
        if (left.isNotEmpty()) sb.append("Not included (ask to open them: «باز کردن فایل…» / zip_read): ").append(left.take(40).joinToString(", "))
            .append(if (left.size > 40) " … +${left.size - 40}" else "").append('\n')
        return Context(sb.toString().take(maxChars), shown, l.files.size, null)
    }

    /** One level down: the small text files of a nested zip. */
    private fun nestedTexts(bytes: ByteArray, maxChars: Int): String {
        val sb = StringBuilder()
        runCatching {
            ZipInputStream(bytes.inputStream()).use { z ->
                var n = 0
                while (true) {
                    val e = z.nextEntry ?: break
                    if (++n > MAX_ENTRIES) break
                    if (e.isDirectory || kind(e.name) != Kind.TEXT) continue
                    val room = maxChars - sb.length; if (room < 200) break
                    val t = text(capped(z, room).first)
                    sb.append("  --- ").append(e.name).append(" ---\n").append(t.take(room - 60).prependIndent("  ")).append('\n')
                }
            }
        }
        return sb.toString()
    }

    /** First image entries (for the vision model). */
    fun images(zip: File, max: Int = 2, maxBytes: Int = 6 * 1024 * 1024): List<Pair<String, ByteArray>> = runCatching {
        val l = list(zip); if (l.problem != null) return emptyList()
        ZipFile(zip).use { z -> l.files.filter { kind(it.path) == Kind.IMAGE && it.size in 1..maxBytes.toLong() }.take(max)
            .mapNotNull { i -> z.getEntry(i.path)?.let { e -> i.path to z.getInputStream(e).use { s -> capped(s, maxBytes).first } } } }
    }.getOrDefault(emptyList())

    // ------------------------------------------------------------------ extraction

    data class Extracted(val files: Int, val bytes: Long, val root: File)

    /** Thrown when [extract] was stopped; nothing is left behind. */
    class StoppedException : java.io.IOException("stopped")

    /**
     * Guarded extraction into [dest] (must not exist yet, or be an empty folder): listing checks first, then while
     * writing every entry is checked again against the zip-slip rule and the byte budget (a lying header cannot exceed
     * it). Everything is written into a hidden sibling temp folder which is renamed to [dest] only at the end, so a
     * stopped ([cancelled]) or failed extraction leaves no partial project. A single top-level folder is flattened
     * (project.zip/project/… → dest/…).
     */
    fun extract(zip: File, dest: File, maxTotal: Long = MAX_TOTAL, cancelled: () -> Boolean = { false },
                progress: (files: Int, bytes: Long) -> Unit = { _, _ -> }): Extracted {
        val l = list(zip)
        l.problem?.let { throw ZipGuardException(it, l.detail) }
        if (dest.exists() && !(dest.isDirectory && dest.list().isNullOrEmpty())) throw java.io.IOException("exists: ${dest.path}")
        val names = l.files.map { it.path }
        val top = names.map { it.substringBefore('/') }.distinct()
        val strip = if (top.size == 1 && names.isNotEmpty() && names.all { it.contains('/') }) top[0] + "/" else ""
        val parent = dest.absoluteFile.parentFile ?: throw java.io.IOException("no parent: ${dest.path}")
        parent.mkdirs()
        val tmp = File(parent, ".${dest.name}.part-${System.nanoTime()}")
        tmp.mkdirs()
        var total = 0L; var files = 0
        try {
            ZipInputStream(zip.inputStream().buffered()).use { z ->
                while (true) {
                    if (cancelled()) throw StoppedException()
                    val e = z.nextEntry ?: break
                    val rel = e.name.replace('\\', '/').removePrefix(strip)
                    if (rel.isEmpty() || rel == "/") continue
                    val out = Transfer.safeEntry(tmp, rel) ?: throw ZipGuardException(Problem.UNSAFE_PATH, e.name)
                    if (e.isDirectory) { out.mkdirs(); continue }
                    if (++files > MAX_ENTRIES) throw ZipGuardException(Problem.TOO_MANY, "")
                    out.parentFile?.mkdirs()
                    out.outputStream().use { o ->
                        val b = ByteArray(64 * 1024); var one = 0L
                        while (true) {
                            val n = z.read(b); if (n < 0) break
                            one += n; total += n
                            if (one > MAX_ENTRY || total > maxTotal) throw ZipGuardException(Problem.TOO_BIG, "")
                            o.write(b, 0, n)
                            if (cancelled()) throw StoppedException()
                        }
                    }
                    if (e.time > 0) out.setLastModified(e.time)
                    progress(files, total)
                }
            }
            if (dest.isDirectory) dest.delete()
            if (!tmp.renameTo(dest)) throw java.io.IOException("rename failed: ${tmp.path} → ${dest.path}")
        } catch (t: Throwable) {
            tmp.deleteRecursively()
            throw t
        }
        return Extracted(files, total, dest)
    }

    class ZipGuardException(val problem: Problem, val detail: String) : java.io.IOException(persian(problem, detail))
}
