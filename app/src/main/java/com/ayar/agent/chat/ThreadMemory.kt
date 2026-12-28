package com.ayar.agent.chat

import com.ayar.agent.runtime.LocalLlm
import com.ayar.agent.runtime.Memory
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 4.0 «یک گفتگوی پیوسته، یک حافظه»: the pure rules behind the main chat thread and the shared memory of both modes
 * (no Android here, unit-tested in ThreadMemoryTest).
 *
 * - The main chat is one ongoing thread per mode (online = one OpenCode session, offline = one offline chat). All its
 *   messages stay on screen, but the model only gets the newest [KEEP_USER_TURNS] user turns verbatim, plus the
 *   shared-memory block and a rolling summary of the older turns ([appendRolling], shared by both modes).
 * - Memory is recalled before every message with a query built from the recent topic ([buildQuery]), not only the last
 *   message, and summarised every [SUMMARY_EVERY] user turns ([shouldSummarize]); when no model can write the summary a
 *   plain «user asked X → answer Y» note is stored instead ([plainNote]), so nothing is lost.
 * - «یادت باشه …» / «remember …» in a message is saved at once as a pinned memory ([rememberRequest]).
 * - Projects keep a dated one-line log in `.armanx/notes.md` ([notesLine]) that the agent reads at chat start ([notesTail]).
 */
object ThreadMemory {
    /** User turns the model gets verbatim in the main thread (older ones arrive through the rolling summary). */
    const val KEEP_USER_TURNS = 6
    /** Summarise after this many new user turns (3.x: 6), and on leaving with at least one new turn. */
    const val SUMMARY_EVERY = 3
    /** Online main thread: ask OpenCode to compact its history after this many user turns since the last compaction.
     *  5.3: 6, not 12 — between compactions the history (tool outputs, web results, hidden context blocks) grows
     *  without a cap, and every model call re-reads all of it. */
    const val COMPACT_EVERY = 6
    /** 5.3: compact sooner when the server-measured context passes this, however few turns it took. */
    const val COMPACT_TOKENS = 28_000L
    /** 5.3: tokens the online memory block may use per turn (was 700; it is stored in the history and re-read). */
    const val ONLINE_MEMORY_BUDGET = 300
    /** Characters kept in the rolling summary (oldest lines go first). */
    const val ROLLING_MAX_CHARS = 2400
    /** Characters of the conversation that feed the memory query. */
    const val QUERY_MAX_CHARS = 1000
    /** Characters of a project's notes.md the agent reads at chat start (the newest part). */
    const val NOTES_MAX_CHARS = 1500
    /** Relative path of a project's notes inside its folder. */
    const val NOTES_FILE = ".armanx/notes.md"

    // ---------------------------------------------------------------- what the model gets

    /**
     * Index of the first message the model gets: the start of the [keep]-th newest user turn (0 = everything). [roles]
     * are the messages' roles in order ("user" / "assistant").
     */
    fun windowStart(roles: List<String>, keep: Int = KEEP_USER_TURNS): Int {
        if (keep <= 0) return roles.size
        var seen = 0
        for (i in roles.indices.reversed()) {
            if (roles[i] == "user") { seen++; if (seen == keep) return i }
        }
        return 0
    }

    /**
     * Index of the first message the main thread sends: the newest [keep] user turns, but never past a turn that is not
     * summarised yet (the rolling summary must cover everything left out). [summarizedTurns] = user turns already in it.
     */
    fun sendFrom(roles: List<String>, summarizedTurns: Int, keep: Int = KEEP_USER_TURNS): Int {
        val users = roles.count { it == "user" }
        val unsummarized = (users - summarizedTurns).coerceAtLeast(1)
        return minOf(windowStart(roles, keep), windowStart(roles, unsummarized))
    }

    /** Time to summarise? Every [SUMMARY_EVERY] new user turns, or on leaving with at least one new turn. */
    fun shouldSummarize(userTurns: Int, summarizedTurns: Int, leaving: Boolean): Boolean {
        val fresh = userTurns - summarizedTurns
        return if (leaving) fresh >= 1 else fresh >= SUMMARY_EVERY
    }

    /**
     * Online main thread: compact once [COMPACT_EVERY] user turns piled up since the last compaction, or as soon as
     * the measured context ([contextTokens], null when the server does not report it) passes [COMPACT_TOKENS] —
     * a few tool-heavy turns can bloat the context faster than the turn counter notices (5.3).
     */
    fun shouldCompact(userTurns: Int, compactedAt: Int, contextTokens: Long? = null): Boolean =
        userTurns - compactedAt >= COMPACT_EVERY || (contextTokens != null && contextTokens >= COMPACT_TOKENS && userTurns > compactedAt)

    // ---------------------------------------------------------------- recall query

    /**
     * The recall query for the message being sent: the message itself first, then the two previous user turns and the
     * start of the last answer (the topic of the conversation, so «و قیمتش؟» still finds the phone that was discussed),
     * duplicate lines dropped, at most [max] characters. [history] = (role, text) before [current], oldest first.
     */
    fun buildQuery(current: String, history: List<Pair<String, String>>, max: Int = QUERY_MAX_CHARS): String {
        val parts = ArrayList<String>()
        fun add(s: String?, cap: Int) {
            val t = s?.replace(Regex("\\s+"), " ")?.trim()?.take(cap) ?: return
            if (t.isEmpty()) return
            if (parts.any { Memory.normalize(it) == Memory.normalize(t) }) return
            parts += t
        }
        add(current, max)
        history.asReversed().filter { it.first == "user" }.take(2).forEach { add(it.second, 300) }
        add(history.lastOrNull { it.first != "user" }?.second, 200)
        return parts.joinToString("\n").take(max).trim()
    }

    // ---------------------------------------------------------------- summaries

    /** «user asked X → answer Y», one line per exchange (the fallback when no model can summarise). */
    fun plainNote(turns: List<Pair<String, String>>, maxChars: Int = 900): String {
        val lines = ArrayList<String>()
        var ask: String? = null
        fun flat(s: String, n: Int) = s.replace(Regex("\\s+"), " ").trim().let { if (it.length > n) it.take(n).trimEnd() + "…" else it }
        for ((role, text) in turns) {
            if (role == "user") { ask?.let { lines += "User asked: " + flat(it, 160) }; ask = text }
            else if (ask != null) { lines += "User asked: " + flat(ask, 160) + " → Answer: " + flat(text, 200); ask = null }
        }
        ask?.let { lines += "User asked: " + flat(it, 160) }
        val out = StringBuilder()
        for (l in lines.asReversed()) { if (out.length + l.length + 1 > maxChars) break; out.insert(0, l + "\n") }
        return out.toString().trim()
    }

    /** The rolling summary with [piece] added at the end; the oldest lines drop off past [max] characters. */
    fun appendRolling(old: String, piece: String, max: Int = ROLLING_MAX_CHARS): String {
        val p = piece.trim()
        if (p.isEmpty()) return old.trim()
        val lines = (old.trim().lines() + p.lines()).map { it.trimEnd() }.filter { it.isNotBlank() }.toMutableList()
        while (lines.size > 1 && lines.sumOf { it.length + 1 } > max) lines.removeAt(0)
        val joined = lines.joinToString("\n")
        return if (joined.length > max) joined.takeLast(max) else joined
    }

    // ---------------------------------------------------------------- «یادت باشه»

    private val REMEMBER = listOf(
        Regex("^(?:لطفا\\s*|لطفاً\\s*)?(?:اینو\\s+|این\\s+رو\\s+|این\\s+را\\s+)?(?:یادت\\s+(?:باشه|باشد|بمونه|بماند)|به\\s+خاطر\\s+بسپار|بخاطر\\s+بسپار|یادداشت\\s+کن|حفظ\\s+کن)\\s*(?:که\\s+)?[:：،,\\-–]?\\s*", RegexOption.IGNORE_CASE),
        Regex("^(?:please\\s+)?(?:remember(?:\\s+that\\b|\\s*:)|keep\\s+in\\s+mind(?:\\s+that\\b|\\s*:))\\s*", RegexOption.IGNORE_CASE),
    )
    private val REMEMBER_TAIL = Regex("[،,]?\\s*(?:اینو\\s+|این\\s+رو\\s+)?(?:یادت\\s+(?:باشه|باشد|بمونه|بماند)|به\\s+خاطر\\s+بسپار)\\s*[.!؟?]*\\s*$")

    /**
     * The fact to pin when a message asks to remember something («یادت باشه که …», «remember that …», or «… یادت باشه»
     * at the end); null when it does not, when nothing is left after the trigger, or when it looks like a secret.
     */
    fun rememberRequest(message: String): String? {
        val t = message.trim()
        if (t.isEmpty()) return null
        for (r in REMEMBER) {
            val m = r.find(t) ?: continue
            return clean(t.substring(m.range.last + 1))
        }
        REMEMBER_TAIL.find(t)?.let { return clean(t.substring(0, it.range.first)) }
        return null
    }

    private fun clean(s: String): String? {
        val f = s.trim().trim('.', '!', '؟', '?', ':', '،', ',').trim()
        if (f.length < 4 || Memory.looksSecret(f)) return null
        return f.take(400)
    }

    // ---------------------------------------------------------------- the context block (both modes)

    /**
     * The one context block both modes get: the shared-memory block ([Memory.promptBlock]: profile + relevant memories),
     * the rolling summary of older turns and the project's notes. Null when all are empty.
     */
    fun contextBlock(memory: String?, rolling: String?, projectNotes: String? = null, project: String? = null, rollingTokens: Int = 250): String? {
        val sb = StringBuilder()
        memory?.trim()?.takeIf { it.isNotEmpty() }?.let { sb.append(it).append("\n\n") }
        rolling?.trim()?.takeIf { it.isNotEmpty() }?.let {
            sb.append("[Earlier in this conversation (summary of older turns)]\n").append(tailTokens(it, rollingTokens.coerceAtLeast(60))).append("\n\n")
        }
        projectNotes?.trim()?.takeIf { it.isNotEmpty() }?.let {
            sb.append("[Project notes").append(project?.let { p -> " — $p" } ?: "").append(" (.armanx/notes.md, newest last)]\n").append(it).append("\n\n")
        }
        val out = sb.toString().trim()
        return out.ifEmpty { null }
    }

    /** The newest lines of [text] within about [tokens] tokens (the rolling summary keeps its end). */
    fun tailTokens(text: String, tokens: Int): String {
        val lines = text.trim().lines().toMutableList()
        while (lines.size > 1 && LocalLlm.estimateTokens(lines.joinToString("\n")) > tokens) lines.removeAt(0)
        val t = lines.joinToString("\n")
        return if (LocalLlm.estimateTokens(t) > tokens) Memory.cutTokens(t, tokens) else t
    }

    // ---------------------------------------------------------------- per-project notes

    /** True for a project folder of the built-in Linux (/root/projects/<name>), not the projects root itself. */
    fun isProjectDir(dir: String?, root: String = "/root/projects"): Boolean {
        val d = dir?.trim()?.trimEnd('/') ?: return false
        return d.startsWith("$root/") && d.length > root.length + 1
    }

    /** One dated log line for notes.md: «- 2026-12-26 14:03 · online · <what happened>». */
    fun notesLine(now: Long, mode: String, text: String): String {
        val day = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(now))
        val t = text.replace(Regex("\\s+"), " ").trim().let { if (it.length > 180) it.take(180).trimEnd() + "…" else it }
        return "- $day · $mode · $t"
    }

    /** The newest part of a project's notes (whole lines, at most [max] characters); null when empty. */
    fun notesTail(notes: String?, max: Int = NOTES_MAX_CHARS): String? {
        val t = notes?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (t.length <= max) return t
        val cut = t.takeLast(max)
        val nl = cut.indexOf('\n')
        return (if (nl in 0 until cut.length - 1) cut.substring(nl + 1) else cut).trim()
    }

    /** The first lines a new notes.md gets. */
    const val NOTES_HEADER = "# Project notes\n\nThe Armanx app adds one dated line after each chat or agent run; you may add your own notes too.\n\n"

    /** Tokens the context block may use in the offline prompt (same share as the memory block). */
    fun offlineBudget(ctx: Int): Int = Memory.budget(ctx)

    /** Rough token count (same estimate the offline chat uses). */
    fun tokens(s: String): Int = LocalLlm.estimateTokens(s)
}
