package com.ayar.agent.chat

import com.ayar.agent.files.FileKind
import com.ayar.agent.files.FileKinds
import com.ayar.agent.runtime.LocalLlm
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

/** 2.7: a file attached to an offline-chat message, already turned into text (the on-phone model reads text only). */
data class OfflineAttachment(
    val name: String,
    val kind: Kind,
    /** The extracted text (already capped at [OfflineFiles.MAX_TEXT_CHARS]). */
    val text: String,
    /** Size of the original file in bytes. */
    val size: Long,
    /** True when [text] is not the whole file (read cap). */
    val cut: Boolean = false,
    /** 2.8, pictures: the stored JPEG, relative to the app's picture folder (see [OfflineImages]). */
    val image: String? = null,
    /** 3.4, zips: absolute path of the kept copy (zip_list / zip_read / «باز کردن به‌عنوان پروژه»). */
    val zip: String? = null,
    /** 3.4, zips: number of files inside. */
    val zipFiles: Int = 0,
) {
    enum class Kind { TEXT, PDF, IMAGE, ZIP }

    val isImage: Boolean get() = kind == Kind.IMAGE
}

/** One turn of an offline chat. [content] is what the model gets; [text] is what the user typed (for «ویرایش»). */
data class OfflineMessage(
    val role: String,
    val content: String,
    val text: String = content,
    val files: List<OfflineAttachment> = emptyList(),
    val at: Long = 0L,
    /** 3.5.2: offline Wikipedia articles an agent answer was grounded on («منابع»; empty = none). */
    val sources: List<com.ayar.agent.agent.WikiGrounding.Source> = emptyList(),
)

data class OfflineChat(
    val id: String,
    var title: String,
    val created: Long,
    var updated: Long,
    /** Optional per-chat instructions («نقش»), added to the system prompt. */
    var persona: String = "",
    val messages: MutableList<OfflineMessage> = ArrayList(),
    /** 2.9: «گفتگوی خصوصی»: nothing from this chat is saved to the shared memory. */
    var privateMode: Boolean = false,
    /** 2.9: user turns already summarised into the shared memory. */
    var memTurns: Int = 0,
    /** 3.4 «حالت پروژه»: the project folder inside the Linux (/root/projects/<name>) the agent works in ("" = none). */
    var project: String = "",
) {
    val userTurns get() = messages.count { it.role == "user" }

    val isEmpty get() = messages.isEmpty()

    /** The (role, content) list [LocalLlm.chatRequest] takes. */
    fun history(): List<Pair<String, String>> = messages.map { it.role to it.content }

    /**
     * 2.8: turns with pictures for [LocalLlm.chatRequestTurns]. [dataUrl] turns a stored picture into a data URL
     * (null when it is gone: the message then carries a short note instead).
     */
    fun turns(dataUrl: (String) -> String?): List<LocalLlm.Turn> = messages.map { m ->
        val pics = m.files.filter { it.isImage }
        if (pics.isEmpty()) LocalLlm.Turn(m.role, m.content)
        else {
            val urls = ArrayList<String>(); var missing = 0
            for (p in pics) { val u = p.image?.let(dataUrl); if (u != null) urls += u else missing++ }
            val text = if (missing > 0) (List(missing) { LocalLlm.IMAGE_DROPPED_NOTE }.joinToString(" ") + "\n" + m.content).trim() else m.content
            LocalLlm.Turn(m.role, text, urls)
        }
    }

    companion object {
        fun new(now: Long = System.currentTimeMillis()) = OfflineChat(UUID.randomUUID().toString().replace("-", "").take(16), "", now, now)
    }
}

/** What a picked file is for the offline chat. */
object OfflineFiles {
    /** Read at most this many bytes of a text file (the model could never take more anyway). */
    const val MAX_READ_BYTES = 2L * 1024 * 1024
    /** PDFs up to this size are read. */
    const val MAX_PDF_BYTES = 25L * 1024 * 1024
    /** Extracted text kept per attachment (also what is saved with the chat). */
    const val MAX_TEXT_CHARS = 120_000
    const val MAX_FILES = 6
    const val PERSONA_MAX = 600

    enum class Kind { TEXT, PDF, IMAGE, UNSUPPORTED }

    private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "heif", "avif")

    /** Decides from the name, the reported MIME type and (optionally) whether the first bytes look like text. */
    fun kindOf(name: String, mime: String?, looksLikeText: Boolean? = null): Kind {
        val m = mime?.lowercase(Locale.ROOT).orEmpty()
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            ext == "pdf" || m == "application/pdf" -> Kind.PDF
            ext in IMAGE_EXT || m.startsWith("image/") && m != "image/svg+xml" -> Kind.IMAGE
            FileKinds.kind(name).let { it == FileKind.CODE || it == FileKind.TEXT } -> Kind.TEXT
            m.startsWith("text/") || m == "application/json" || m == "application/xml" || m == "application/javascript" -> Kind.TEXT
            looksLikeText == true -> Kind.TEXT
            else -> Kind.UNSUPPORTED
        }
    }

    /** Text from file bytes: UTF-8 (BOM dropped), NULs removed, capped at [MAX_TEXT_CHARS]. Returns (text, cut). */
    fun decodeText(bytes: ByteArray, len: Int = bytes.size): Pair<String, Boolean> {
        var start = 0
        if (len >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) start = 3
        val s = String(bytes, start, len - start, Charsets.UTF_8).replace("\u0000", "").replace("\r\n", "\n")
        return if (s.length > MAX_TEXT_CHARS) s.substring(0, MAX_TEXT_CHARS) to true else s to false
    }

    /** Markdown fence language for a file name ("kt", "py", "" …). */
    fun lang(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "kt", "kts" -> "kotlin"; "py" -> "python"; "js", "mjs", "cjs" -> "javascript"; "ts", "tsx" -> "typescript"
            "sh", "bash", "zsh" -> "bash"; "md", "markdown" -> "markdown"; "yml" -> "yaml"; "htm" -> "html"
            "h", "hpp", "cc", "cpp" -> "cpp"; "rs" -> "rust"; "rb" -> "ruby"; "txt", "log", "pdf" -> ""
            else -> if (ext.length in 1..10 && ext.all { it.isLetterOrDigit() }) ext else ""
        }
    }

    /** A fence longer than any backtick run inside [text], so the file can never close the block early. */
    fun fenceFor(text: String): String {
        var longest = 0; var run = 0
        for (c in text) { if (c == '`') { run++; if (run > longest) longest = run } else run = 0 }
        return "`".repeat(maxOf(3, longest + 1))
    }

    /** One attachment as it goes to the model: a labelled fenced block, cut with [cutNote] when it was shortened. */
    fun block(a: OfflineAttachment, body: String, cutNote: String?): String {
        val label = when (a.kind) { OfflineAttachment.Kind.PDF -> "📎 PDF: "; OfflineAttachment.Kind.ZIP -> "📦 ZIP: "; else -> "📎 " } + a.name
        val fence = fenceFor(body)
        return buildString {
            append(label).append('\n')
            append(fence).append(if (a.kind == OfflineAttachment.Kind.ZIP) "" else lang(a.name)).append('\n')
            append(body.trimEnd('\n')).append('\n')
            append(fence)
            if (cutNote != null) append('\n').append(cutNote)
        }
    }

    /**
     * Tokens the attachments of a new message may use: the context minus the answer budget, the system prompt, the
     * typed text, and a reserve that keeps room for the recent conversation (a quarter of what is left).
     */
    fun attachmentBudget(ctx: Int, system: String, typed: String, maxTokens: Int = LocalLlm.CHAT_MAX_TOKENS): Int {
        val free = ctx - maxTokens - LocalLlm.estimateTokens(system) - LocalLlm.estimateTokens(typed) - 192
        return (free - free / 4).coerceAtLeast(200)
    }

    /** Longest prefix of [text] whose estimate stays within [tokens], cut at a line end when one is near. */
    fun cutToTokens(text: String, tokens: Int): String {
        if (LocalLlm.estimateTokens(text) <= tokens) return text
        var lo = 0; var hi = text.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (LocalLlm.estimateTokens(text.substring(0, mid)) <= tokens) lo = mid else hi = mid - 1
        }
        val nl = text.lastIndexOf('\n', lo)
        return text.substring(0, if (nl > lo * 3 / 4) nl else lo)
    }

    /** The parts of a composed message: the model content and, per file, how much of it was kept (0..1). */
    data class Composed(val content: String, val kept: List<Double>)

    /**
     * Builds the message the model gets: each file as a fenced block, then the typed question. The files share
     * [budgetTokens] fairly: small files go in whole, what they leave is split among the bigger ones. A shortened file
     * ends with [cutNote] (given the file name and the percent kept).
     */
    fun compose(typed: String, allFiles: List<OfflineAttachment>, budgetTokens: Int, cutNote: (String, Int) -> String): Composed {
        // 2.8: pictures travel as image_url parts, not as text
        val files = allFiles.filter { !it.isImage }
        if (files.isEmpty()) return Composed(typed, emptyList())
        val need = files.map { LocalLlm.estimateTokens(it.text) + 24 }
        val share = IntArray(files.size)
        var left = budgetTokens
        val order = files.indices.sortedBy { need[it] }
        var remaining = files.size
        for (i in order) {
            val fair = left / remaining
            share[i] = minOf(need[i], fair)
            left -= share[i]; remaining--
        }
        val kept = ArrayList<Double>()
        val blocks = files.mapIndexed { i, a ->
            val fits = need[i] <= share[i] && !a.cut
            val body = if (need[i] <= share[i]) a.text else cutToTokens(a.text, (share[i] - 24 - 40).coerceAtLeast(16))
            val fraction = if (a.text.isEmpty()) 1.0 else body.length.toDouble() / a.text.length * (if (a.cut) 0.999 else 1.0)
            kept += fraction
            val pct = (fraction * 100).toInt().coerceIn(0, 99)
            block(a, body, if (fits) null else cutNote(a.name, pct))
        }
        val content = buildString {
            append(blocks.joinToString("\n\n"))
            if (typed.isNotBlank()) append("\n\n").append(typed.trim())
        }
        return Composed(content, kept)
    }

    /** The user's bubble: what they typed, then one 📎 line per file. */
    fun shown(typed: String, allFiles: List<OfflineAttachment>, fa: Boolean = java.util.Locale.getDefault().language == "fa"): String {
        val files = allFiles.filter { !it.isImage } // 2.8: pictures show as thumbnails
        if (files.isEmpty()) return typed
        val lines = files.joinToString("\n") {
            // 3.4: the Latin name and size are isolated (LRI…PDI) so «زیپ · ۴۸ فایل» never splits "1.7 MB" in an RTL bubble
            if (it.kind == OfflineAttachment.Kind.ZIP) "📦 \u2066" + it.name + "\u2069  ·  " + zipLabel(it.zipFiles, fa) + "  ·  \u2066" + Attachments.formatSize(it.size) + "\u2069"
            else "📎 " + it.name + "  ·  " + Attachments.formatSize(it.size)
        }
        return if (typed.isBlank()) lines else typed + "\n" + lines
    }

    /** 3.4: «زیپ · ۱۲ فایل» (Persian digits). */
    fun zipLabel(files: Int, fa: Boolean = java.util.Locale.getDefault().language == "fa"): String =
        if (fa) "زیپ · " + com.ayar.agent.text.Bidi.toPersianDigits(files.toString()) + " فایل"
        else "zip · " + files + (if (files == 1) " file" else " files")

    /** 3.4: zips are read through ZipInspect, never as plain text. */
    fun isZip(name: String, mime: String?): Boolean =
        name.lowercase(Locale.ROOT).endsWith(".zip") || mime?.lowercase(Locale.ROOT) in setOf("application/zip", "application/x-zip-compressed")

    /** 2.8: pictures in a message (for the size check and «needs a vision model»). */
    fun images(files: List<OfflineAttachment>): List<OfflineAttachment> = files.filter { it.isImage }

    /** 2.8: the text a picture-only message sends (the model needs some words with the picture). */
    fun imageOnlyPrompt(lang: String): String = if (lang == "fa") "این تصویر را توضیح بده." else "Describe this picture."

    /** System prompt with the chat's optional persona. */
    fun system(persona: String): String {
        val p = persona.trim().take(PERSONA_MAX)
        return if (p.isEmpty()) LocalLlm.PLAIN_CHAT_SYSTEM
        else LocalLlm.PLAIN_CHAT_SYSTEM + "\nFollow these instructions from the user for this chat: " + p
    }
}

/** Saved offline chats: one JSON file per chat in the app's private storage. Parsing is lenient and unit-tested. */
object OfflineChatStore {
    const val VERSION = 1
    const val TITLE_MAX = 60

    data class Summary(val id: String, val title: String, val updated: Long, val count: Int)

    fun toJson(c: OfflineChat): String {
        val msgs = JSONArray()
        for (m in c.messages) {
            val o = JSONObject().put("role", m.role).put("content", m.content).put("at", m.at)
            if (m.text != m.content) o.put("text", m.text)
            if (m.sources.isNotEmpty()) o.put("sources", JSONArray().apply { m.sources.forEach { put(it.json()) } })
            if (m.files.isNotEmpty()) o.put("files", JSONArray().apply {
                m.files.forEach { f ->
                    val fo = JSONObject().put("name", f.name).put("kind", f.kind.name).put("text", f.text).put("size", f.size).put("cut", f.cut)
                    if (f.image != null) fo.put("image", f.image)
                    if (f.zip != null) fo.put("zip", f.zip).put("zipFiles", f.zipFiles)
                    put(fo)
                }
            })
            msgs.put(o)
        }
        return JSONObject().put("v", VERSION).put("id", c.id).put("title", c.title).put("created", c.created)
            .put("updated", c.updated).put("persona", c.persona).put("private", c.privateMode).put("memTurns", c.memTurns).put("project", c.project)
            .put("messages", msgs).toString()
    }

    /** Null for anything that is not a saved chat (broken JSON, no id). */
    fun parse(json: String): OfflineChat? = try {
        val o = JSONObject(json)
        val id = o.optString("id").takeIf { it.isNotBlank() && it.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' } }
        if (id == null) null else {
            val list = ArrayList<OfflineMessage>()
            val arr = o.optJSONArray("messages") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val role = m.optString("role")
                if (role != "user" && role != "assistant") continue
                val content = m.optString("content")
                val files = ArrayList<OfflineAttachment>()
                m.optJSONArray("files")?.let { fa ->
                    for (j in 0 until fa.length()) {
                        val f = fa.optJSONObject(j) ?: continue
                        val kind = runCatching { OfflineAttachment.Kind.valueOf(f.optString("kind")) }.getOrDefault(OfflineAttachment.Kind.TEXT)
                        val img = f.optString("image").takeIf { it.isNotBlank() && OfflineImages.file(File("/"), it) != null }
                        files += OfflineAttachment(f.optString("name", "file"), kind, f.optString("text"), f.optLong("size"), f.optBoolean("cut"), img,
                            f.optString("zip").takeIf { it.isNotBlank() }, f.optInt("zipFiles", 0))
                    }
                }
                list += OfflineMessage(role, content, if (m.has("text")) m.optString("text") else content, files, m.optLong("at"),
                    com.ayar.agent.agent.WikiGrounding.Source.list(m.optJSONArray("sources")))
            }
            val created = o.optLong("created")
            OfflineChat(id, o.optString("title"), created, o.optLong("updated", created), o.optString("persona"), list,
                o.optBoolean("private", false), o.optInt("memTurns", 0), o.optString("project").takeIf { it.startsWith("/root/projects/") }.orEmpty())
        }
    } catch (_: Exception) {
        null
    }

    /** A short title from the first question ("" when there is none). */
    fun titleFrom(text: String): String {
        val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("📎") }.orEmpty()
        val clean = line.replace(Regex("\\s+"), " ")
        return if (clean.length <= TITLE_MAX) clean else clean.take(TITLE_MAX - 1).trimEnd() + "…"
    }

    fun file(dir: File, id: String) = File(dir, "$id.json")

    /** Writes through a temp file so a crash never leaves half a chat. */
    fun save(dir: File, c: OfflineChat) {
        dir.mkdirs()
        val tmp = File(dir, c.id + ".json.tmp")
        tmp.writeText(toJson(c))
        val f = file(dir, c.id)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    fun load(dir: File, id: String): OfflineChat? = runCatching { parse(file(dir, id).readText()) }.getOrNull()

    fun delete(dir: File, id: String): Boolean = file(dir, id).delete()

    /** 2.8: a chat's pictures folder (deleted with the chat). */
    fun imagesDir(filesDir: File, id: String): File = File(File(filesDir, OfflineImages.DIR), id)

    /** 3.5: what Home shows for a chat (title, last line, project), newest first. */
    data class Brief(val id: String, val title: String, val updated: Long, val count: Int, val lastLine: String = "", val project: String = "")

    private val briefCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Brief?>>()

    fun brief(c: OfflineChat): Brief? {
        if (c.messages.isEmpty()) return null
        val last = c.messages.lastOrNull { it.role == "assistant" && it.content.isNotBlank() } ?: c.messages.last()
        val title = c.title.ifBlank { titleFrom(c.messages.firstOrNull { it.role == "user" }?.text.orEmpty()) }
        return Brief(c.id, title, c.updated, c.messages.size, HomeModel.lastLine(last.text.ifBlank { last.content }), c.project)
    }

    /** Every non-empty chat as a [Brief]; parsed files are cached by modification time (chats can be large). */
    fun briefs(dir: File): List<Brief> {
        val files = dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray()
        val names = files.map { it.name }.toSet()
        briefCache.keys.retainAll(names)
        return files.mapNotNull { f ->
            val m = f.lastModified()
            val hit = briefCache[f.name]
            if (hit != null && hit.first == m) hit.second
            else (runCatching { parse(f.readText()) }.getOrNull()?.let { brief(it) }).also { briefCache[f.name] = m to it }
        }.sortedByDescending { it.updated }
    }

    /** Every saved chat, newest first. */
    fun list(dir: File): List<Summary> =
        (dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray()).mapNotNull { f ->
            runCatching { parse(f.readText()) }.getOrNull()?.let { Summary(it.id, it.title, it.updated, it.messages.size) }
        }.sortedByDescending { it.updated }
}
