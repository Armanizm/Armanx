package com.ayar.agent.selftest

import com.ayar.agent.crash.Redactor
import com.ayar.agent.crash.ReportDoc
import com.ayar.agent.crash.ReportKind
import com.ayar.agent.crash.ReportText
import com.ayar.agent.crash.StackText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.coroutineContext

/*
 * 3.4 «خودآزمایی»: the pure half of the built-in self-test (no Android): checks, the isolated runner (every check in its
 * own coroutine with a hard timeout, nothing it throws — not even an Error — reaches the app), cleanup of everything a
 * check created, and the plain-text report (Persian + English, redacted, a ≤ 12 000-char short form for the clipboard).
 * Unit tested in SelfTestCoreTest. The Android checks live in SelfTestChecks.kt.
 */

enum class CheckStatus(val key: String, val mark: String, val fa: String, val en: String) {
    PENDING("pending", "·", "در انتظار", "pending"),
    RUNNING("running", "…", "در حال اجرا", "running"),
    PASS("pass", "✓", "قبول", "pass"),
    WARN("warn", "⚠", "هشدار", "warning"),
    FAIL("fail", "✗", "ناموفق", "failed"),
    SKIP("skip", "⏭", "رد شد", "skipped");

    val finished: Boolean get() = this == PASS || this == WARN || this == FAIL || this == SKIP
}

enum class TestLevel(val key: String, val fa: String, val en: String) {
    QUICK("quick", "سریع", "quick"), FULL("full", "کامل", "full");
    companion object { fun from(k: String?) = entries.firstOrNull { it.key == k } ?: QUICK }
}

/** What a check found. [detail] is one or a few lines for the report (redacted later). */
data class Outcome(val status: CheckStatus, val detail: String = "", val error: Throwable? = null) {
    companion object {
        fun pass(d: String = "") = Outcome(CheckStatus.PASS, d)
        fun warn(d: String) = Outcome(CheckStatus.WARN, d)
        fun fail(d: String, e: Throwable? = null) = Outcome(CheckStatus.FAIL, d, e)
        fun skip(d: String) = Outcome(CheckStatus.SKIP, d)
    }
}

/** Things a check created (a temp file, a test goal, a memory entry); all are undone at the end, also after a failure. */
class Cleanup {
    private val actions = ArrayList<Pair<String, suspend () -> Unit>>()
    fun add(label: String, action: suspend () -> Unit) = synchronized(actions) { actions += label to action }
    val size: Int get() = synchronized(actions) { actions.size }

    /** Runs every action newest first (each isolated, [perActionMs] max); returns one line per action. */
    suspend fun runAll(perActionMs: Long = 20_000, dispatcher: CoroutineDispatcher = Dispatchers.IO): List<String> = withContext(NonCancellable) {
        val list = synchronized(actions) { actions.toList().asReversed().also { actions.clear() } }
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val out = ArrayList<String>()
        for ((label, act) in list) {
            val d = scope.async { runCatching { act() } }
            val r = withTimeoutOrNull(perActionMs) { d.await() }
            out += when {
                r == null -> { d.cancel(); "✗ $label: timeout" }
                r.isFailure -> "✗ $label: " + (r.exceptionOrNull()?.let { it.javaClass.simpleName + ": " + (it.message ?: "") } ?: "?").take(200)
                else -> "✓ $label"
            }
        }
        scope.cancel()
        out
    }
}

/** Passed to every check. [note] adds a line to the check's own log (shown under it in the full report). */
class CheckScope(val level: TestLevel, val options: SelfTestOptions, val cleanup: Cleanup, private val sink: (String) -> Unit) {
    fun note(line: String) = sink(line)
    /** A result of an earlier check (for checks that build on another, e.g. the agent run needs the model). */
    var earlier: (String) -> CheckResult? = { null }
}

data class SelfTestOptions(
    val level: TestLevel = TestLevel.QUICK,
    /** Sensitive phone abilities the user ticked for this test (keys of [com.ayar.agent.phone.Ability]). */
    val sensitive: Set<String> = emptySet(),
)

/** One item of the checklist. [needs] = ids of checks that must have passed (or warned) first, else this is skipped. */
class SelfCheck(
    val id: String,
    val fa: String,
    val en: String,
    val level: TestLevel = TestLevel.QUICK,
    val timeoutMs: Long = 20_000,
    val needs: List<String> = emptyList(),
    /** Runs on the main thread (UI checks); others run on the IO dispatcher. */
    val ui: Boolean = false,
    val body: suspend CheckScope.() -> Outcome,
)

data class CheckResult(
    val id: String,
    val fa: String,
    val en: String,
    val status: CheckStatus = CheckStatus.PENDING,
    val detail: String = "",
    val durationMs: Long = 0,
    val error: String? = null,
    val notes: List<String> = emptyList(),
    val level: TestLevel = TestLevel.QUICK,
)

/**
 * Runs [checks] one after another. Each body runs in its own supervisor scope and is awaited with a timeout; a check
 * that blocks a thread (no suspension point) is abandoned at its timeout and the runner goes on. Throwable of any kind
 * becomes a FAIL with a trimmed stack. Cancelling the caller (the «توقف» button) marks the rest as skipped; cleanup
 * still runs.
 */
class SelfTestRunner(
    private val checks: List<SelfCheck>,
    private val options: SelfTestOptions,
    private val onUpdate: (List<CheckResult>) -> Unit = {},
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val main: CoroutineDispatcher? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val cleanup = Cleanup()
    private val results = checks.map { CheckResult(it.id, it.fa, it.en, level = it.level) }.toMutableList()
    @Volatile var cleanupLines: List<String> = emptyList(); private set
    @Volatile var stopped = false; private set

    fun snapshot(): List<CheckResult> = synchronized(results) { results.toList() }
    private fun set(i: Int, r: CheckResult) { synchronized(results) { results[i] = r }; runCatching { onUpdate(snapshot()) } }

    suspend fun run(): List<CheckResult> {
        runCatching { onUpdate(snapshot()) }
        try {
            for ((i, c) in checks.withIndex()) {
                coroutineContext.ensureActive()
                set(i, runOne(c, i))
            }
        } catch (e: CancellationException) {
            stopped = true
            synchronized(results) { for (i in results.indices) if (!results[i].status.finished) results[i] = results[i].copy(status = CheckStatus.SKIP, detail = STOPPED) }
            runCatching { onUpdate(snapshot()) }
            cleanupLines = cleanup.runAll(dispatcher = io)
            throw e
        }
        cleanupLines = cleanup.runAll(dispatcher = io)
        return snapshot()
    }

    private suspend fun runOne(c: SelfCheck, i: Int): CheckResult {
        val base = results[i]
        if (c.level == TestLevel.FULL && options.level == TestLevel.QUICK) return base.copy(status = CheckStatus.SKIP, detail = ONLY_FULL)
        for (n in c.needs) {
            val r = synchronized(results) { results.firstOrNull { it.id == n } }
            if (r != null && r.status != CheckStatus.PASS && r.status != CheckStatus.WARN) return base.copy(status = CheckStatus.SKIP, detail = "needs $n (${r.status.en})")
        }
        set(i, base.copy(status = CheckStatus.RUNNING))
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        val scope = CheckScope(options.level, options, cleanup) { line -> if (notes.size < MAX_NOTES) notes += line.take(MAX_NOTE) }
        scope.earlier = { id -> synchronized(results) { results.firstOrNull { it.id == id } } }
        val t0 = clock()
        val sup = CoroutineScope(SupervisorJob() + (if (c.ui && main != null) main else io))
        val d = sup.async { runCatching { c.body(scope) } }
        val got = try {
            withTimeoutOrNull(c.timeoutMs) { d.await() }
        } catch (e: CancellationException) {
            d.cancel(); sup.cancel(); throw e
        }
        val dur = clock() - t0
        sup.cancel()
        val out: Outcome = when {
            got == null -> { d.cancel(); Outcome.fail("timeout after ${c.timeoutMs / 1000} s") }
            got.isFailure -> got.exceptionOrNull()!!.let { e -> Outcome.fail(e.javaClass.simpleName + ": " + (e.message ?: ""), e) }
            else -> got.getOrThrow()
        }
        val err = out.error?.let { StackText.trim(StackText.of(it, 30), 10).take(MAX_STACK) }
        return base.copy(status = out.status, detail = out.detail.take(MAX_DETAIL), durationMs = dur, error = err, notes = notes.toList())
    }

    companion object {
        const val ONLY_FULL = "only in the full test"
        const val STOPPED = "stopped by the user"
        const val MAX_DETAIL = 2000
        const val MAX_NOTE = 400
        const val MAX_NOTES = 40
        const val MAX_STACK = 3000
    }
}

// ------------------------------------------------------------------------------------------------ report

/** Extra redaction for reports that leave the phone: IPs (not loopback), MACs, serial-like ids, the user's file names. */
object SelfTestRedact {
    /** Not part of a longer dotted token (build ids such as OS1.0.24.1.0.UNPCNXM keep their numbers). */
    private val IPV4 = Regex("(?<![\\w.])(?!127\\.0\\.0\\.1(?![\\w.]))(?!0\\.0\\.0\\.0(?![\\w.]))(?:\\d{1,3}\\.){3}\\d{1,3}(?![\\w]|\\.\\w)")
    private val MAC = Regex("\\b[0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5}\\b")
    private val IPV6 = Regex("\\b(?:[0-9A-Fa-f]{1,4}:){4,7}[0-9A-Fa-f]{1,4}\\b")
    private val SERIAL = Regex("(?i)\\b(serial|android_id|imei|ssid|bssid|account)\\s*[:=]\\s*\\S+")
    /** Paths in the user's own folders other than Armanx's: keep the folder, hide the file name. */
    private val USER_FILE = Regex("(/(?:sdcard|storage/emulated/0)/(?:Download|DCIM|Pictures|Documents|Music|Movies)/)(?!Armanx\\b)([^\\s/'\"]+(?:/[^\\s'\"]+)?)")

    fun text(s: String, known: Collection<String> = emptyList()): String {
        var t = Redactor.redact(s, known)
        t = IPV4.replace(t) { m -> if (m.value.split('.').all { (it.toIntOrNull() ?: 999) <= 255 } && !versionBefore(t, m.range.first)) "‹ip›" else m.value }
        t = MAC.replace(t, "‹mac›")
        t = IPV6.replace(t, "‹ip6›")
        t = SERIAL.replace(t) { m -> m.groupValues[1] + ": ‹redacted›" }
        t = USER_FILE.replace(t) { m -> m.groupValues[1] + "‹file›" }
        return t
    }

    /** "version 1.2.3.4" is not an address. */
    private fun versionBefore(t: String, at: Int): Boolean = t.substring((at - 9).coerceAtLeast(0), at).lowercase(Locale.US).contains("version")
}

/** Everything a finished self-test reports. Text is built here; [doc] is what goes to the report list. */
class SelfTestReport(
    val level: TestLevel,
    val started: Long,
    val ended: Long,
    val results: List<CheckResult>,
    /** "key: value" lines about the app and the phone (versions, device, RAM, storage). */
    val header: List<Pair<String, String>>,
    val cleanup: List<String>,
    val crashes: String = "",
    val logcat: String = "",
    val stopped: Boolean = false,
    private val known: Collection<String> = emptyList(),
) {
    fun count(s: CheckStatus) = results.count { it.status == s }

    val headline: String get() = "self-test ${level.en}: " + listOf(CheckStatus.PASS, CheckStatus.WARN, CheckStatus.FAIL, CheckStatus.SKIP)
        .joinToString(" · ") { "${it.mark} ${count(it)} ${it.en}" } + if (stopped) " (stopped)" else ""

    private fun r(s: String) = SelfTestRedact.text(s, known)

    fun summaryText(): String = buildString {
        append("خودآزمایی آرمانکس / Armanx self-test — ").append(level.fa).append(" / ").append(level.en).append('\n')
        append("زمان / time: ").append(ReportText.stamp(started)).append(" · ").append(secs(ended - started)).append('\n')
        append("نتیجه / result: ")
        append(listOf(CheckStatus.PASS, CheckStatus.WARN, CheckStatus.FAIL, CheckStatus.SKIP).joinToString(" · ") { "${it.mark} ${count(it)} ${it.fa}/${it.en}" })
        if (stopped) append(" · متوقف شد / stopped")
        append('\n')
        for ((k, v) in header) append(k).append(": ").append(r(v)).append('\n')
    }

    /** One check: mark, status, id, both titles, time; then detail, notes and (failures) the stack. */
    fun checkText(c: CheckResult, short: Boolean): String = buildString {
        append(c.status.mark).append(' ').append(c.status.key.uppercase(Locale.US).padEnd(4)).append(' ').append(c.id)
            .append(" — ").append(c.fa).append(" / ").append(c.en)
        if (c.durationMs > 0) append(" (").append(secs(c.durationMs)).append(')')
        append('\n')
        val detail = r(c.detail)
        if (detail.isNotBlank()) append(indent(if (short) ReportText.cut(detail, if (c.status == CheckStatus.FAIL || c.status == CheckStatus.WARN) 600 else 220) else detail)).append('\n')
        val notes = if (short) (if (c.status == CheckStatus.FAIL) c.notes.takeLast(6) else emptyList()) else c.notes
        for (n in notes) append("    · ").append(r(n)).append('\n')
        if (c.error != null && (!short || c.status == CheckStatus.FAIL)) append(indent("stack: " + r(if (short) StackText.trim(c.error, 6).take(900) else c.error))).append('\n')
    }

    fun checksText(short: Boolean): String = results.joinToString("") { checkText(it, short) }

    /** Saved in «گزارش خطاها» (kind selftest); the full text of each part. */
    fun doc(): ReportDoc = ReportDoc(ReportKind.SELFTEST, ended, headline)
        .add("summary", summaryText())
        .add("checks", checksText(short = false))
        .add("cleanup", if (cleanup.isEmpty()) "nothing to clean up" else cleanup.joinToString("\n"))
        .add("crash reports", r(crashes).ifBlank { "none" })
        .add("logcat", r(logcat))

    fun full(): String = doc().full()
    fun short(cap: Int = ReportText.COMPACT_CAP): String = SelfTestText.short(doc(), cap)

    companion object {
        fun secs(ms: Long): String = if (ms < 1000) "${ms} ms" else String.format(Locale.US, "%.1f s", ms / 1000.0)
        fun indent(s: String): String = s.trimEnd().lines().joinToString("\n") { "    $it" }
    }
}

/** The clipboard version of a saved self-test report (also for one opened later from the report list). */
object SelfTestText {
    /**
     * ≤ [cap] chars, always with the summary and every check line; the details shrink step by step (pass details,
     * then notes, then the logcat tail) until it fits. Failures keep their stack head.
     */
    fun short(doc: ReportDoc, cap: Int = ReportText.COMPACT_CAP): String {
        val sec = doc.sections.toMap()
        val summary = sec["summary"].orEmpty()
        val checks = sec["checks"].orEmpty()
        val cleanup = sec["cleanup"].orEmpty()
        val crashes = sec["crash reports"].orEmpty()
        val logcat = sec["logcat"].orEmpty()
        val blocks = parseChecks(checks)
        for (level in 0..4) {
            val out = StringBuilder()
            out.append(summary.trimEnd()).append("\n\n--- checks ---\n")
            for (b in blocks) out.append(shrink(b, level)).append('\n')
            out.append("\n--- cleanup ---\n").append(ReportText.cut(cleanup.trimEnd(), if (level < 3) 800 else 300)).append('\n')
            if (crashes.isNotBlank()) out.append("\n--- crash reports ---\n").append(ReportText.cut(crashes.trimEnd(), if (level < 2) 1500 else 500)).append('\n')
            val tail = when (level) { 0 -> 60; 1 -> 40; 2 -> 25; 3 -> 12; else -> 0 }
            if (tail > 0 && logcat.isNotBlank()) out.append("\n--- logcat (tail) ---\n").append(ReportText.tailLines(logcat, tail, tail * 160)).append('\n')
            out.append("\n[short form — share the file for everything]")
            if (out.length <= cap) return out.toString()
        }
        // still too long (hundreds of checks): head lines only
        val sb = StringBuilder(summary.take(cap / 3)).append("\n--- checks ---\n")
        for (b in blocks) { val l = b.lines().first() + "\n"; if (sb.length + l.length > cap - 60) break; sb.append(l) }
        return sb.append("\n[cut — share the file]").toString().take(cap)
    }

    /** Check blocks: a line starting with a status mark, then its indented lines. */
    fun parseChecks(text: String): List<String> {
        val out = ArrayList<StringBuilder>()
        for (l in text.lines()) {
            if (l.isNotEmpty() && !l.startsWith(" ")) out += StringBuilder(l) else if (out.isNotEmpty() && l.isNotBlank()) out.last().append('\n').append(l)
        }
        return out.map { it.toString() }
    }

    private fun shrink(block: String, level: Int): String {
        val lines = block.lines()
        val head = lines.first()
        val failed = head.startsWith(CheckStatus.FAIL.mark)
        val warned = head.startsWith(CheckStatus.WARN.mark)
        val body = lines.drop(1)
        val keep = when {
            failed -> body.take(when (level) { 0, 1 -> 18; 2, 3 -> 10; else -> 5 })
            warned -> body.filter { !it.trimStart().startsWith("·") }.take(when (level) { 0, 1 -> 6; 2, 3 -> 3; else -> 1 })
            else -> body.filter { !it.trimStart().startsWith("·") && !it.trimStart().startsWith("stack:") }.take(when (level) { 0 -> 3; 1 -> 2; 2 -> 1; else -> 0 })
        }
        return (listOf(head) + keep.map { if (it.length > 300) it.take(297) + "…" else it }).joinToString("\n")
    }
}
