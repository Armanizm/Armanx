package com.ayar.agent.chat

import com.ayar.agent.api.FileAttachment
import java.util.Base64
import java.util.Locale

/** Pure helpers for files attached to a prompt (encoding, limits, labels). Android reading lives in the UI. */
object Attachments {
    /** Per-file and per-message limits; OpenCode 2 accepts up to 20 MB, a phone upload should stay well below. */
    const val MAX_FILE_BYTES = 10L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 15L * 1024 * 1024
    const val MAX_FILES = 6

    private val EXT_MIME = mapOf(
        "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif", "webp" to "image/webp",
        "heic" to "image/heic", "bmp" to "image/bmp", "svg" to "image/svg+xml", "pdf" to "application/pdf",
        "txt" to "text/plain", "md" to "text/markdown", "json" to "application/json", "csv" to "text/csv",
        "html" to "text/html", "xml" to "application/xml", "zip" to "application/zip", "kt" to "text/plain",
        "java" to "text/plain", "py" to "text/plain", "js" to "text/javascript", "ts" to "text/plain", "sh" to "text/plain",
        "yaml" to "text/plain", "yml" to "text/plain", "log" to "text/plain",
    )

    /** The provider's MIME type when it is specific, otherwise a guess from the file extension. */
    fun mimeFor(name: String, reported: String?): String {
        val r = reported?.trim()?.lowercase(Locale.ROOT)
        if (!r.isNullOrEmpty() && r != "application/octet-stream" && r != "*/*") return r
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return EXT_MIME[ext] ?: "application/octet-stream"
    }

    fun isImage(mime: String): Boolean = mime.startsWith("image/")

    fun dataUrl(mime: String, bytes: ByteArray): String = "data:$mime;base64," + Base64.getEncoder().encodeToString(bytes)

    fun create(name: String, reportedMime: String?, bytes: ByteArray): FileAttachment {
        val clean = name.substringAfterLast('/').ifBlank { "file" }
        val mime = mimeFor(clean, reportedMime)
        return FileAttachment(clean, mime, dataUrl(mime, bytes), bytes.size.toLong())
    }

    enum class Reject { TOO_BIG, TOO_MANY, TOTAL_TOO_BIG }

    /** Why a new file of [size] bytes cannot be added to [current] (null = fine). */
    fun check(current: List<FileAttachment>, size: Long): Reject? = when {
        size > MAX_FILE_BYTES -> Reject.TOO_BIG
        current.size >= MAX_FILES -> Reject.TOO_MANY
        current.sumOf { it.size } + size > MAX_TOTAL_BYTES -> Reject.TOTAL_TOO_BIG
        else -> null
    }

    /** "1.4 MB", "820 KB", "12 B". */
    fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024 -> com.ayar.agent.runtime.Sizes.decimal(bytes / (1024.0 * 1024.0)) + " MB" // 3.5.2: "3 MB", not "3.0 MB"
        bytes >= 1024 -> "${(bytes + 512) / 1024} KB"
        else -> "$bytes B"
    }

    /** What the user's bubble shows for a prompt with attachments: the text, then one 📎 line per file. */
    fun shownText(text: String, files: List<FileAttachment>): String {
        if (files.isEmpty()) return text
        val list = files.joinToString("\n") { (if (isImage(it.mime)) "🖼 " else "📎 ") + it.name }
        return if (text.isBlank()) list else text + "\n" + list
    }
}
