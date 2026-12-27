package com.ayar.agent.share

import java.time.LocalDate

/**
 * 4.4 «اشتراک با آرمانکس» (Share to Armanx): what another app shared (ACTION_SEND / ACTION_SEND_MULTIPLE) turned into
 * the text of a new chat's composer. Files are copied into the built-in Linux under `/root/armanx/inbox/<date>/` (the
 * folder the online model may read even in private mode) and named in the composer with a hint of what to do with them.
 * Nothing is sent by itself. Pure; unit-tested (ShareIntakeTest).
 */
object ShareIntake {
    const val INBOX = "/root/armanx/inbox"

    enum class Kind { IMAGE, AUDIO, VIDEO, PDF, TEXT, FILE }

    /** One shared file: its display name (may be null) and MIME type (may be null or a wildcard). */
    data class Item(val name: String?, val mime: String?)

    data class Shared(val text: String?, val items: List<Item>) {
        val isEmpty get() = text.isNullOrBlank() && items.isEmpty()
    }

    /** Text of EXTRA_TEXT with EXTRA_SUBJECT in front when it adds something (e.g. a page title before its link). */
    fun text(subject: String?, text: String?): String? {
        val t = text?.trim().orEmpty(); val s = subject?.trim().orEmpty()
        val out = when {
            s.isEmpty() -> t
            t.isEmpty() -> s
            t.contains(s) -> t
            else -> "$s\n$t"
        }
        return out.takeIf { it.isNotEmpty() }
    }

    fun inboxDir(date: LocalDate): String = "$INBOX/$date"

    private val EXT = mapOf(
        "image/jpeg" to "jpg", "image/png" to "png", "image/webp" to "webp", "image/gif" to "gif", "image/heic" to "heic",
        "audio/mpeg" to "mp3", "audio/mp4" to "m4a", "audio/ogg" to "ogg", "audio/opus" to "opus", "audio/wav" to "wav",
        "audio/x-wav" to "wav", "audio/aac" to "aac", "audio/amr" to "amr", "audio/flac" to "flac",
        "video/mp4" to "mp4", "application/pdf" to "pdf", "text/plain" to "txt",
    )

    fun kindOf(name: String?, mime: String?): Kind {
        val m = mime?.lowercase().orEmpty()
        val ext = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return when {
            m.startsWith("image/") && m != "image/*" -> Kind.IMAGE
            m.startsWith("audio/") && m != "audio/*" -> Kind.AUDIO
            m.startsWith("video/") && m != "video/*" -> Kind.VIDEO
            m == "application/pdf" -> Kind.PDF
            ext in setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "bmp", "tif", "tiff") -> Kind.IMAGE
            ext in setOf("mp3", "m4a", "ogg", "opus", "wav", "aac", "amr", "flac") -> Kind.AUDIO
            ext in setOf("mp4", "mkv", "webm", "3gp", "mov") -> Kind.VIDEO
            ext == "pdf" -> Kind.PDF
            m.startsWith("text/") || ext in setOf("txt", "md", "csv", "json", "log") -> Kind.TEXT
            m.startsWith("image/") -> Kind.IMAGE
            m.startsWith("audio/") -> Kind.AUDIO
            m.startsWith("video/") -> Kind.VIDEO
            else -> Kind.FILE
        }
    }

    /**
     * A safe file name: no folders, no control or shell-awkward characters, never hidden or empty, at most 100 characters,
     * with an extension from the MIME type when the name has none. [index] numbers unnamed items.
     */
    fun safeName(raw: String?, mime: String?, index: Int): String {
        var n = raw?.substringAfterLast('/')?.substringAfterLast('\\').orEmpty()
        n = n.replace(Regex("[\\u0000-\\u001f\\u007f\"'`$\\\\:*?<>|;&]"), "_").trim().trimStart('.', '-').trim()
        val ext = EXT[mime?.lowercase()]
        if (n.isEmpty()) n = "shared-${index + 1}" + (ext?.let { ".$it" } ?: "")
        else if (!n.contains('.') && ext != null) n = "$n.$ext"
        if (n.length > 100) {
            val e = n.substringAfterLast('.', "").take(10)
            n = n.take(100 - e.length - 1).trimEnd() + if (e.isNotEmpty()) ".$e" else ""
        }
        return n
    }

    /** [name], or name-2.ext, name-3.ext … when [taken] says the name is already used in the folder. */
    fun unique(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 }
        val base = if (dot != null) name.substring(0, dot) else name
        val ext = if (dot != null) name.substring(dot) else ""
        var i = 2
        while (taken("$base-$i$ext")) i++
        return "$base-$i$ext"
    }

    /** Which hint the composer gets: one kind (singular or plural) or the generic one for mixed files. */
    fun hintKind(kinds: List<Kind>): Pair<Kind, Boolean>? {
        if (kinds.isEmpty()) return null
        val k = kinds.distinct().singleOrNull() ?: return Kind.FILE to true
        return k to (kinds.size > 1)
    }

    /**
     * The composer text: the shared text, then each copied file's guest path on its own line, then the hint
     * ([hint] gives the localized hint for a kind, plural or not).
     */
    fun composer(text: String?, files: List<Pair<String, Kind>>, hint: (Kind, Boolean) -> String): String = buildString {
        text?.trim()?.takeIf { it.isNotEmpty() }?.let { append(it) }
        if (files.isNotEmpty()) {
            if (isNotEmpty()) append("\n\n")
            files.forEach { append(it.first).append('\n') }
            hintKind(files.map { it.second })?.let { (k, many) -> append(hint(k, many)) }
        }
    }.trimEnd()
}
