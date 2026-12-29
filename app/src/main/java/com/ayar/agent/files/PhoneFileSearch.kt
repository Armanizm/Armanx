package com.ayar.agent.files

/**
 * 5.24 «جست‌وجوی فایل‌های من»: pure rules for semantic search inside the user's own phone files and
 * screenshots (the idea of Kensaku, MIT; own light version). It rides Nova's existing memory index
 * (chunks + FTS5 + embeddings in `armanx-mem`), so search stays low-token: only short relevant
 * chunks reach the model. Off by default; only folders the user explicitly picked are indexed,
 * the index lives only on the phone, and it can be switched off and wiped at any time.
 */
object PhoneFileSearch {
    /** Display-path prefix of every phone-file chunk in the memory store (so the index can be wiped). */
    const val PREFIX = "phone://"

    const val MAX_FILES = 500
    const val MAX_BYTES = 20L * 1024 * 1024
    const val MAX_DEPTH = 8
    const val MAX_SECONDS = 600
    const val MAX_TEXT_CHARS = 400_000

    enum class Kind { TEXT, PDF, IMAGE, SKIP }

    private val TEXT_EXT = setOf(
        "txt", "md", "markdown", "csv", "json", "xml", "html", "htm", "log", "ini", "yaml", "yml",
        "kt", "java", "py", "js", "ts", "sh", "c", "h", "cpp", "rs", "go",
    )
    private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "webp", "bmp", "gif")

    /** What indexing does with a file: read its text, extract PDF text, OCR the image, or skip it. */
    fun kindOf(name: String, mime: String?): Kind {
        val ext = name.substringAfterLast('.', "").lowercase()
        val m = mime?.lowercase().orEmpty()
        return when {
            ext == "pdf" || m == "application/pdf" -> Kind.PDF
            ext in IMAGE_EXT || m.startsWith("image/") -> Kind.IMAGE
            ext in TEXT_EXT || m.startsWith("text/") -> Kind.TEXT
            else -> Kind.SKIP
        }
    }

    /** A file enters the index only inside the caps; oversize and unknown files are skipped, not read. */
    fun withinCaps(size: Long, seen: Int): Boolean = seen < MAX_FILES && size in 1..MAX_BYTES

    /** The stored display path: folder label + file name under [PREFIX], never a real device path. */
    fun displayPath(folderLabel: String, name: String): String =
        PREFIX + folderLabel.trim('/').ifBlank { "files" } + "/" + name.trim('/')

    /** Indexing runs only when the user switched it on and picked this exact folder. */
    fun allowed(enabled: Boolean, folders: List<String>, treeUri: String): Boolean =
        enabled && treeUri.isNotBlank() && treeUri in folders
}
