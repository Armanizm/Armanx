package com.ayar.agent.crash

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/*
 * 3.0.1 «گزارش خطا»: the pure (Android-free, unit-tested) half of the crash reporter: secret redaction, stack text with
 * causes, report sections, the compact clipboard version, the report folder with retention, and the meaning of
 * ApplicationExitInfo reasons. Nothing here touches the network; reports leave the phone only when the user taps
 * «کپی گزارش» or «اشتراک‌گذاری».
 */

/** Removes secrets before anything is written into a report. */
object Redactor {
    const val MASK = "‹redacted›"

    private val rules: List<Pair<Regex, String>> = listOf(
        // Authorization headers / bearer tokens
        Regex("(?i)(authorization\\s*[:=]\\s*)(bearer|basic|token)?\\s*[^\\s\"',;]+") to "$1$MASK",
        Regex("(?i)\\bbearer\\s+[A-Za-z0-9._~+/=-]{6,}") to "Bearer $MASK",
        // key=value / "key": "value" for anything that sounds secret (api_key, token, password, secret, storePassword …)
        Regex("(?i)(\"?[A-Za-z0-9_.-]*(?:api[_-]?key|apikey|access[_-]?token|refresh[_-]?token|auth[_-]?token|token|secret|passw(?:or)?d|passwd|pwd|storepassword|keypassword|credential|cookie|session[_-]?id)\"?\\s*[:=]\\s*\"?)([^\"\\s,;}&]+)") to "$1$MASK",
        // well-known key shapes
        Regex("\\bsk-(?:ant-|proj-|or-)?[A-Za-z0-9_-]{16,}") to MASK,
        Regex("\\bgh[pousr]_[A-Za-z0-9]{20,}") to MASK,
        Regex("\\bgithub_pat_[A-Za-z0-9_]{20,}") to MASK,
        Regex("\\bAIza[0-9A-Za-z_-]{30,}") to MASK,
        Regex("\\bxox[abpr]-[A-Za-z0-9-]{10,}") to MASK,
        Regex("\\beyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{5,}") to MASK, // JWT
        Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?(-----END [A-Z ]*PRIVATE KEY-----|$)") to MASK,
        // user:password@ in URLs
        Regex("(?i)(\\b[a-z][a-z0-9+.-]*://[^/\\s:@]+:)[^@\\s/]+@") to "$1$MASK@",
    )

    /** Long file contents an agent wrote (write_file "content", python "code", memory text) become a length note. */
    private val contentArgs = Regex("(\"(?:content|code|text)\"\\s*:\\s*\")((?:[^\"\\\\]|\\\\.){80,})(\")")

    fun redact(text: String, known: Collection<String> = emptyList()): String {
        var t = text
        for (k in known) if (k.length >= 6) t = t.replace(k, MASK)
        for ((re, rep) in rules) t = re.replace(t, rep)
        t = contentArgs.replace(t) { m -> m.groupValues[1] + "‹" + m.groupValues[2].length + " chars›" + m.groupValues[3] }
        return com.ayar.agent.phone.PersonalRedactor.text(t) // 3.3: phone numbers, e-mails and names seen by phone tools (switch on by default)
    }
}

/** Throwable → text with every cause and suppressed exception. */
object StackText {
    fun of(t: Throwable, maxFramesPerCause: Int = 80): String {
        val sb = StringBuilder()
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
        fun one(e: Throwable, prefix: String, depth: Int) {
            if (!seen.add(e) || depth > 12) { sb.append(prefix).append("[CIRCULAR or too deep] ").append(e).append('\n'); return }
            sb.append(prefix).append(e.toString()).append('\n')
            val frames = e.stackTrace
            frames.take(maxFramesPerCause).forEach { sb.append("\tat ").append(it).append('\n') }
            if (frames.size > maxFramesPerCause) sb.append("\t… ").append(frames.size - maxFramesPerCause).append(" more\n")
            e.suppressed.forEach { one(it, "Suppressed: ", depth + 1) }
            e.cause?.let { one(it, "Caused by: ", depth + 1) }
        }
        one(t, "", 0)
        return sb.toString()
    }

    /** The innermost cause's "Class: message" (the line people search for). */
    fun rootCause(t: Throwable): Throwable {
        var c = t; var n = 0
        while (c.cause != null && c.cause !== c && n++ < 12) c = c.cause!!
        return c
    }

    /**
     * Shortens a stack text: per exception block at most [keep] frames, preferring our own frames (com.ayar) plus the
     * first frames of the block; the rest is replaced by "… n more".
     */
    fun trim(stack: String, keep: Int = 14): String {
        val out = StringBuilder()
        var block = ArrayList<String>()
        fun flush() {
            if (block.isEmpty()) return
            val ours = block.withIndex().filter { it.value.contains("com.ayar.") }.map { it.index }.toSet()
            val chosen = (block.indices.take(keep / 2) + ours.take(keep)).distinct().sorted().take(keep).toSet()
            var skipped = 0
            block.forEachIndexed { i, l ->
                if (i in chosen) { if (skipped > 0) { out.append("\t… ").append(skipped).append(" frames\n"); skipped = 0 }; out.append(l).append('\n') }
                else skipped++
            }
            if (skipped > 0) out.append("\t… ").append(skipped).append(" frames\n")
            block = ArrayList()
        }
        for (l in stack.lines()) {
            if (l.trimStart().startsWith("at ") || l.trimStart().startsWith("… ")) block += l
            else { flush(); if (l.isNotEmpty()) out.append(l).append('\n') }
        }
        flush()
        return out.toString()
    }
}

/** A report kind decides the title and whether the «برنامه به‌طور غیرمنتظره بسته شد» dialog is shown. */
enum class ReportKind(val key: String, val showsDialog: Boolean) {
    CRASH("crash", true),            // uncaught Java/Kotlin exception (our handler)
    NATIVE("native", true),          // native crash seen in ApplicationExitInfo
    ANR("anr", true),                // app not responding
    MEMORY("memory", true),          // killed by the system for memory while in use / while the agent ran
    KILLED("killed", false),         // other system kill (background, battery saver …) — kept, no dialog
    NONFATAL("nonfatal", false),     // caught by a CoroutineExceptionHandler: shown as an error, not a crash
    SERVICE("service", false),       // foreground service / agent ended abnormally
    PROCESS("process", false),       // llama-server (or another Linux process) exited abnormally
    STATUS("status", false),         // «ساخت گزارش وضعیت» (no crash)
    SELFTEST("selftest", false);     // 3.4 «خودآزمایی» report

    companion object { fun from(k: String?) = entries.firstOrNull { it.key == k } ?: CRASH }
}

/** Ordered "title → body" sections; rendered as the full file and as the compact clipboard text. */
class ReportDoc(val kind: ReportKind, val time: Long, val headline: String) {
    val sections = ArrayList<Pair<String, String>>()
    fun add(title: String, body: String?): ReportDoc { if (!body.isNullOrBlank()) sections += title to body.trimEnd(); return this }

    companion object {
        /** Reads a saved report back (for the compact clipboard copy of an older report). */
        fun parse(text: String): ReportDoc {
            val lines = text.lines()
            val kind = ReportKind.from(lines.firstOrNull()?.removePrefix("=== Armanx report: ")?.removeSuffix(" ===")?.trim())
            var time = 0L
            var head = ""
            val doc = ArrayList<Pair<String, StringBuilder>>()
            for (l in lines.drop(1)) {
                when {
                    doc.isEmpty() && l.startsWith("time: ") -> time = runCatching { SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).parse(l.removePrefix("time: "))!!.time }.getOrDefault(0L)
                    doc.isEmpty() && l.startsWith("headline: ") -> head = l.removePrefix("headline: ")
                    l.startsWith("--- ") && l.endsWith(" ---") && l.length > 8 -> doc += l.removePrefix("--- ").removeSuffix(" ---") to StringBuilder()
                    doc.isNotEmpty() -> doc.last().second.append(l).append('\n')
                }
            }
            return ReportDoc(kind, time, head).also { d -> doc.forEach { (t, b) -> d.add(t, b.toString()) } }
        }
    }

    fun full(): String = buildString {
        append("=== Armanx report: ").append(kind.key).append(" ===\n")
        append("time: ").append(ReportText.stamp(time)).append('\n')
        append("headline: ").append(headline).append("\n")
        for ((t, b) in sections) append("\n--- ").append(t).append(" ---\n").append(b).append('\n')
    }

    /**
     * The clipboard version (≤ [cap] chars): header, the key sections whole, the stack trimmed to our frames, and only
     * the tail of long logs — what fits in one chat message.
     */
    fun compact(cap: Int = ReportText.COMPACT_CAP): String {
        val head = StringBuilder()
        head.append("Armanx ").append(kind.key).append(" · ").append(ReportText.stamp(time)).append('\n').append(headline).append('\n')
        val parts = ArrayList<String>()
        for ((t, b) in sections) {
            val body = when {
                t in ReportText.STACK_SECTIONS -> StackText.trim(b)
                t in ReportText.LOG_SECTIONS -> ReportText.tailLines(b, 40, 2500)
                else -> ReportText.cut(b, 2000)
            }
            parts += "--- $t ---\n$body"
        }
        val out = StringBuilder(head)
        for (p in parts) {
            val room = cap - out.length - 40
            if (room <= 200) { out.append("\n[… cut, share the full report for the rest]"); break }
            out.append('\n').append(if (p.length > room) ReportText.cut(p, room) else p)
        }
        return out.toString().take(cap)
    }
}

object ReportText {
    const val COMPACT_CAP = 12_000
    val STACK_SECTIONS = setOf("stack", "trace")
    val LOG_SECTIONS = setOf("logcat", "agent log", "llama-server log", "events", "process output")

    fun stamp(t: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date(t))
    fun fileStamp(t: Long): String = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(t))

    /** Head 60% + tail of a long text, with a marker. */
    fun cut(s: String, max: Int): String {
        if (s.length <= max) return s
        val note = "\n…[${s.length - max} chars cut]…\n"
        val h = ((max - note.length) * 0.6).toInt().coerceAtLeast(0)
        val t = (max - note.length - h).coerceAtLeast(0)
        return s.take(h) + note + s.takeLast(t)
    }

    /** The last [n] lines, at most [maxChars] (the end of a log is what matters). */
    fun tailLines(s: String, n: Int, maxChars: Int): String {
        val lines = s.trimEnd().lines()
        val t = lines.takeLast(n).joinToString("\n")
        val body = if (t.length > maxChars) "…" + t.takeLast(maxChars) else t
        return if (lines.size > n) "[… ${lines.size - n} earlier lines]\n$body" else body
    }

    fun mb(bytes: Long): String = if (bytes < 0) "?" else String.format(Locale.US, "%.0f MB", bytes / 1048576.0)

    /** Each log line shortened (huge JSON / tool output) and redacted. */
    fun logLines(lines: List<String>, last: Int, perLine: Int = 400, known: Collection<String> = emptyList()): String =
        lines.takeLast(last).joinToString("\n") { Redactor.redact(if (it.length > perLine) it.take(perLine) + " …" else it, known) }
}

/** The reports folder: one .txt per report (newest first by name), [keep] at most, plus the "show me" marker. */
class ReportStore(val dir: File, private val keep: Int = KEEP) {
    data class Entry(val file: File, val kind: ReportKind, val time: Long, val headline: String)

    fun save(doc: ReportDoc): File {
        dir.mkdirs()
        val f = File(dir, NAME_PREFIX + ReportText.fileStamp(doc.time) + "-" + doc.kind.key + ".txt")
        val tmp = File(dir, f.name + ".tmp")
        tmp.writeText(doc.full())
        if (!tmp.renameTo(f)) { f.writeText(doc.full()); tmp.delete() }
        if (doc.kind.showsDialog) markPending(f)
        prune()
        return f
    }

    fun list(): List<Entry> = (dir.listFiles { f -> f.isFile && f.name.startsWith(NAME_PREFIX) && f.name.endsWith(".txt") } ?: emptyArray())
        .sortedByDescending { it.name }
        .map { f -> parse(f) }

    fun prune() {
        dir.listFiles { f -> f.isFile && f.name.startsWith(NAME_PREFIX) && f.name.endsWith(".txt") }?.sortedByDescending { it.name }?.drop(keep)?.forEach { it.delete() }
        dir.listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() }
    }

    fun deleteAll() {
        dir.listFiles()?.forEach { it.delete() }
    }

    private val marker get() = File(dir, PENDING)
    fun markPending(f: File) { dir.mkdirs(); marker.writeText(f.name) }
    /** The report the dialog should show (once), or null. */
    fun pending(): File? = marker.takeIf { it.isFile }?.readText()?.trim()?.let { File(dir, it) }?.takeIf { it.isFile }
    fun clearPending() { marker.delete() }

    companion object {
        const val KEEP = 20
        const val NAME_PREFIX = "report-"
        const val PENDING = "pending"

        fun parse(f: File): Entry {
            val kind = ReportKind.from(f.name.removeSuffix(".txt").substringAfterLast('-'))
            var head = ""
            var time = f.lastModified()
            runCatching {
                f.bufferedReader().use { r ->
                    repeat(4) {
                        val l = r.readLine() ?: return@repeat
                        if (l.startsWith("headline: ")) head = l.removePrefix("headline: ")
                        if (l.startsWith("time: ")) runCatching { time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).parse(l.removePrefix("time: "))!!.time }
                    }
                }
            }
            return Entry(f, kind, time, head)
        }
    }
}

/**
 * ApplicationExitInfo reasons (API 30+) as plain values, so the decision "is this worth a report / a dialog" is testable.
 * Constants copied from android.app.ApplicationExitInfo.
 */
object ExitReasons {
    const val UNKNOWN = 0; const val EXIT_SELF = 1; const val SIGNALED = 2; const val LOW_MEMORY = 3; const val CRASH = 4
    const val CRASH_NATIVE = 5; const val ANR = 6; const val INITIALIZATION_FAILURE = 7; const val PERMISSION_CHANGE = 8
    const val EXCESSIVE_RESOURCE_USAGE = 9; const val USER_REQUESTED = 10; const val USER_STOPPED = 11
    const val DEPENDENCY_DIED = 12; const val OTHER = 13; const val FREEZER = 14; const val PACKAGE_STATE_CHANGE = 15
    const val PACKAGE_UPDATED = 16
    /** RunningAppProcessInfo importance at or below this = the user was using the app (foreground / FGS). */
    const val IMPORTANCE_FOREGROUND_SERVICE = 125
    const val SIGKILL = 9

    fun name(r: Int): String = when (r) {
        EXIT_SELF -> "EXIT_SELF"; SIGNALED -> "SIGNALED"; LOW_MEMORY -> "LOW_MEMORY"; CRASH -> "CRASH"; CRASH_NATIVE -> "CRASH_NATIVE"
        ANR -> "ANR"; INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"; PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"; USER_REQUESTED -> "USER_REQUESTED"; USER_STOPPED -> "USER_STOPPED"
        DEPENDENCY_DIED -> "DEPENDENCY_DIED"; OTHER -> "OTHER"; FREEZER -> "FREEZER"; PACKAGE_STATE_CHANGE -> "PACKAGE_STATE_CHANGE"
        PACKAGE_UPDATED -> "PACKAGE_UPDATED"; else -> "UNKNOWN($r)"
    }

    /**
     * What a past process death means for us. [wasBusy] = our own breadcrumb says the agent / llama-server / a chat answer
     * was running at the time. Returns null for normal ends (user swiped it away, update, our own exit).
     */
    fun classify(reason: Int, status: Int, importance: Int, wasBusy: Boolean, description: String? = null): ReportKind? {
        val inUse = importance in 1..IMPORTANCE_FOREGROUND_SERVICE || wasBusy
        val d = description?.lowercase(Locale.US) ?: ""
        val lmk = "lmk" in d || "low mem" in d || "oom" in d || ("mem" in d && "kill" in d)
        return when (reason) {
            CRASH -> ReportKind.CRASH
            CRASH_NATIVE -> ReportKind.NATIVE
            ANR -> ReportKind.ANR
            INITIALIZATION_FAILURE -> ReportKind.CRASH
            LOW_MEMORY -> if (inUse) ReportKind.MEMORY else ReportKind.KILLED
            EXCESSIVE_RESOURCE_USAGE -> if (inUse) ReportKind.MEMORY else ReportKind.KILLED
            // HyperOS / MIUI kill with SIGKILL from their own memory/battery managers; while busy that is what the user sees as a crash
            SIGNALED -> when {
                status == SIGKILL && inUse -> ReportKind.MEMORY
                lmk && inUse -> ReportKind.MEMORY
                else -> ReportKind.KILLED
            }
            DEPENDENCY_DIED, OTHER, UNKNOWN -> if (wasBusy) ReportKind.KILLED else null
            else -> null // EXIT_SELF, USER_REQUESTED, USER_STOPPED, PACKAGE_UPDATED, PERMISSION_CHANGE, FREEZER, PACKAGE_STATE_CHANGE
        }
    }

    /** Our Java handler already wrote a report for this death (same time ± 60 s) → do not add a second one. */
    fun alreadyReported(exitTime: Long, reportTimes: List<Long>): Boolean = reportTimes.any { kotlin.math.abs(it - exitTime) < 60_000 }

    fun memoryNote(kind: ReportKind, reason: Int): String? = when {
        kind == ReportKind.MEMORY -> "The system killed Armanx to free memory (reason ${name(reason)}). Likely cause: the offline model " +
            "(llama-server) + embedding server + the app together used too much RAM. Try a smaller context, fewer threads, or close other apps."
        reason == LOW_MEMORY -> "Killed for low memory while in the background."
        else -> null
    }
}

/** Printable ASCII runs from a binary (tombstone protobuf on API 31+): function names, paths, abort messages. */
object Printable {
    fun strings(bytes: ByteArray, min: Int = 6, maxChars: Int = 30_000): String {
        val sb = StringBuilder()
        val cur = StringBuilder()
        for (b in bytes) {
            val c = b.toInt() and 0xff
            if (c in 0x20..0x7e || c == 0x09) cur.append(c.toChar())
            else { if (cur.length >= min) sb.append(cur).append('\n'); cur.setLength(0) }
            if (sb.length > maxChars) break
        }
        if (cur.length >= min) sb.append(cur)
        return sb.toString().take(maxChars)
    }

    fun looksBinary(bytes: ByteArray): Boolean = bytes.take(4096).count { it.toInt() == 0 } > 2
}
