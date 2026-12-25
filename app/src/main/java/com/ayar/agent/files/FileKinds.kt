package com.ayar.agent.files

import java.io.File

/** What a file is, for its icon and what a tap does. */
enum class FileKind { FOLDER, CODE, TEXT, IMAGE, APK, ARCHIVE, AUDIO, VIDEO, PDF, OTHER }

object FileKinds {
    private val CODE = setOf(
        "kt", "kts", "java", "js", "mjs", "cjs", "ts", "tsx", "jsx", "py", "sh", "bash", "zsh", "c", "h", "cc", "cpp", "hpp",
        "go", "rs", "rb", "php", "swift", "dart", "lua", "gradle", "json", "xml", "html", "htm", "css", "scss", "yml", "yaml",
        "toml", "sql", "mk", "cmake", "pro", "properties", "vue", "svelte",
    )
    private val TEXT = setOf("txt", "md", "markdown", "log", "csv", "tsv", "ini", "cfg", "conf", "env", "gitignore", "rst", "lock", "diff", "patch")
    private val TEXT_NAMES = setOf("makefile", "dockerfile", "readme", "license", "agents.md", ".bashrc", ".profile", "gradlew", "cmakelists.txt")
    private val IMAGE = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "heic", "ico")
    private val ARCHIVE = setOf("zip", "tar", "gz", "tgz", "xz", "bz2", "7z", "rar", "jar", "aar", "zst")
    private val AUDIO = setOf("mp3", "wav", "ogg", "m4a", "flac", "aac", "opus")
    private val VIDEO = setOf("mp4", "mkv", "webm", "mov", "avi", "3gp")

    fun kind(e: FileEntry): FileKind = if (e.isDir) FileKind.FOLDER else kind(e.name)

    fun kind(name: String): FileKind {
        val n = name.lowercase()
        val ext = n.substringAfterLast('.', "")
        return when {
            ext == "apk" -> FileKind.APK
            ext == "pdf" -> FileKind.PDF
            ext in CODE -> FileKind.CODE
            ext in TEXT || n in TEXT_NAMES || (n.startsWith(".") && !n.drop(1).contains('.')) -> FileKind.TEXT
            ext in IMAGE -> FileKind.IMAGE
            ext in ARCHIVE -> FileKind.ARCHIVE
            ext in AUDIO -> FileKind.AUDIO
            ext in VIDEO -> FileKind.VIDEO
            else -> FileKind.OTHER
        }
    }

    /** Small glyph shown on the row's tinted badge. */
    fun glyph(k: FileKind): String = when (k) {
        FileKind.FOLDER -> "📁"
        FileKind.CODE -> "</>"
        FileKind.TEXT -> "📄"
        FileKind.IMAGE -> "🖼"
        FileKind.APK -> "📦"
        FileKind.ARCHIVE -> "🗜"
        FileKind.AUDIO -> "🎵"
        FileKind.VIDEO -> "🎬"
        FileKind.PDF -> "📕"
        FileKind.OTHER -> "📎"
    }

    /**
     * A file name as shown in the Persian UI: "یادداشت.md" would show its Latin extension in front ("md.یادداشت")
     * because the dot joins the Persian run; a left-to-right mark before the dot keeps ".md" together at the end.
     */
    fun displayName(name: String): String {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return name
        val rtl = name.substring(0, dot).any { Character.getDirectionality(it).let { d -> d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC } }
        return if (rtl) name.substring(0, dot) + "\u200E" + name.substring(dot) else name
    }

    fun mime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "apk" -> "application/vnd.android.package-archive"
            "pdf" -> "application/pdf"
            "png" -> "image/png"; "jpg", "jpeg" -> "image/jpeg"; "gif" -> "image/gif"; "webp" -> "image/webp"; "svg" -> "image/svg+xml"
            "mp3" -> "audio/mpeg"; "wav" -> "audio/wav"; "ogg", "opus" -> "audio/ogg"; "m4a", "aac" -> "audio/mp4"
            "mp4" -> "video/mp4"; "webm" -> "video/webm"; "mkv" -> "video/x-matroska"
            "zip" -> "application/zip"; "json" -> "application/json"; "html", "htm" -> "text/html"
            "md", "markdown" -> "text/markdown"; "csv" -> "text/csv"; "xml" -> "text/xml"
            else -> if (kind(name) == FileKind.CODE || kind(name) == FileKind.TEXT) "text/plain" else "*/*"
        }
    }

    /**
     * Looks at the first 8 KB: text when it has no NUL byte and decodes as UTF-8 (a cut multi-byte sequence at the end
     * is fine).
     */
    fun looksLikeText(head: ByteArray, len: Int = head.size): Boolean {
        if (len == 0) return true
        for (i in 0 until len) if (head[i] == 0.toByte()) return false
        // a multi-byte sequence cut by the 8 KB window is fine: retry without up to 3 trailing bytes
        for (cut in 0..minOf(3, len - 1)) if (decodes(head, len - cut)) return true
        return false
    }

    private fun decodes(b: ByteArray, len: Int): Boolean = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(b, 0, len))
        true
    } catch (_: Exception) {
        false
    }

    fun looksLikeText(f: File): Boolean = try {
        f.inputStream().use { s ->
            val b = ByteArray(8192)
            var n = 0
            while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }
            looksLikeText(b, n)
        }
    } catch (_: Exception) { false }
}

/** Large-file guard of the editor (2.4). */
object EditorLimits {
    /** Above this the editor refuses (offer «باز کردن با برنامهٔ دیگر» instead). */
    const val MAX_OPEN_BYTES = 4L * 1024 * 1024
    /** Above this the file opens read-only with a warning (editing a huge EditText is slow on phones). */
    const val READ_ONLY_BYTES = 1L * 1024 * 1024
    /** Above this there is no syntax colouring. */
    const val HIGHLIGHT_BYTES = 256L * 1024

    enum class Decision { EDIT, READ_ONLY, TOO_LARGE, BINARY }

    fun decide(size: Long, isText: Boolean): Decision = when {
        !isText -> Decision.BINARY
        size > MAX_OPEN_BYTES -> Decision.TOO_LARGE
        size > READ_ONLY_BYTES -> Decision.READ_ONLY
        else -> Decision.EDIT
    }
}
