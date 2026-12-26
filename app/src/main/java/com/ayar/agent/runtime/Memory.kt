package com.ayar.agent.runtime

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/**
 * 2.9 «حافظهٔ مشترک» ("one mind, many bodies"): the app's side of the shared long-term memory that lives in the built-in
 * Linux (`~/.armanx/memory`, see `scripts/armanx-mem.py`). Every model reads and writes the same store: the offline chat
 * gets the profile + the most relevant memories in its system prompt (within a token budget) and saves a short summary
 * and candidate memories after a chat; OpenCode agents use the `armanx-mem` command. Pure logic here (unit-tested); the
 * app runs the CLI through [ToolkitInstaller.runTool].
 */
object Memory {
    const val DIR = "/root/.armanx/memory"
    const val PROFILE = "$DIR/profile.md"
    const val DB = "$DIR/memory.sqlite"
    const val CLI = "armanx-mem"
    val KINDS = listOf("fact", "preference", "project", "event", "note")

    /** Memory part of the prompt: at most this share of the context, and never more than [MAX_BUDGET] tokens. */
    const val MAX_BUDGET = 700
    fun budget(ctx: Int): Int = (ctx / 8).coerceIn(150, MAX_BUDGET)
    /** The profile may use at most this share of the memory budget. */
    const val PROFILE_SHARE = 0.4
    /** Summarise after this many new user turns (and when the chat is left). 4.0: every 3 (was 6), see ThreadMemory. */
    const val SUMMARY_EVERY = com.ayar.agent.chat.ThreadMemory.SUMMARY_EVERY
    /** Words of conversation sent to the summary request (the newest part). */
    const val SUMMARY_INPUT_TOKENS = 2500

    data class Item(
        val id: Long, val kind: String, val text: String, val pinned: Boolean = false,
        val score: Double = 0.0, val source: String = "", val updated: Long = 0L,
    )
    data class Recall(
        val profile: String, val pinned: List<Item>, val items: List<Item>,
        val summaries: List<String> = emptyList(), val files: List<Pair<String, String>> = emptyList(), val mode: String = "keyword",
    )
    data class Candidate(val kind: String, val text: String)
    data class Summary(val summary: String, val memories: List<Candidate>)

    // ---------------------------------------------------------------- text (same rules as armanx-mem.py)

    private val DIAC = Regex("[\u064b-\u065f\u0670\u06d6-\u06ed]")
    private val SPACE = Regex("\\s+")
    private val WORD = Regex("[\\p{L}\\p{N}_]+")

    fun normalize(s: String): String {
        val sb = StringBuilder()
        for (ch in Normalizer.normalize(s, Normalizer.Form.NFKC)) {
            when (ch) {
                '\u064a', '\u0649' -> sb.append('\u06cc'); '\u0643' -> sb.append('\u06a9')
                '\u0640', '\u200d' -> {}
                '\u200c' -> sb.append(' ')
                '\u06c0', '\u0629' -> sb.append('\u0647')
                '\u0623', '\u0625', '\u0622' -> sb.append('\u0627')
                in '\u06f0'..'\u06f9' -> sb.append('0' + (ch - '\u06f0'))
                in '\u0660'..'\u0669' -> sb.append('0' + (ch - '\u0660'))
                else -> sb.append(ch)
            }
        }
        return SPACE.replace(DIAC.replace(sb.toString(), "").lowercase(), " ").trim()
    }

    fun tokens(s: String): List<String> = WORD.findAll(normalize(s)).map { it.value }.toList()

    /** Same memory? Same normalized text, one inside the other (≥ 12 chars), or token Jaccard ≥ 0.8. */
    fun similar(a: String, b: String): Boolean {
        val na = normalize(a); val nb = normalize(b)
        if (na.isEmpty() || nb.isEmpty()) return false
        if (na == nb) return true
        if (minOf(na.length, nb.length) >= 12 && (na in nb || nb in na)) return true
        val ta = tokens(na).toSet(); val tb = tokens(nb).toSet()
        if (ta.isEmpty() || tb.isEmpty()) return false
        return (ta intersect tb).size.toDouble() / (ta union tb).size >= 0.8
    }

    /** Candidates that are new: not like a known memory and not like an earlier candidate; short/secret-looking ones dropped. */
    fun dedupe(candidates: List<Candidate>, known: List<String>): List<Candidate> {
        val out = ArrayList<Candidate>()
        for (c in candidates) {
            val t = c.text.trim()
            if (t.length < 6 || t.length > 400 || looksSecret(t)) continue
            if (known.any { similar(it, t) } || out.any { similar(it.text, t) }) continue
            out += Candidate(if (c.kind in KINDS) c.kind else "fact", t)
        }
        return out
    }

    private val SECRET = Regex("(?i)(password|passwd|رمز|پسورد|api[ _-]?key|token|secret|کد تایید|otp|cvv|\\b\\d{12,19}\\b|sk-[a-z0-9]{10,})")
    /** Never save passwords, keys, card numbers or codes as memories. */
    fun looksSecret(text: String): Boolean = SECRET.containsMatchIn(text)

    // ---------------------------------------------------------------- the prompt block

    /** The profile without HTML comments and empty template lines; null when nothing is left. */
    fun cleanProfile(profile: String): String? {
        val t = profile.replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "").lines()
            .map { it.trimEnd() }.filter { it.isNotBlank() && !it.trim().matches(Regex("^-\\s*[^:]{1,40}:\\s*$")) && it.trim() != "# Profile" }
            .joinToString("\n").trim()
        return t.ifEmpty { null }
    }

    /** The profile as one prompt block (for OpenCode's offline agents), capped at ~400 tokens. */
    fun profileBlock(profile: String): String? = cleanProfile(profile)?.let {
        "About the user (from their Armanx memory profile):\n" + cutTokens(it, 400)
    }

    /** Cuts [text] to about [tokens] tokens (on a line or word boundary when possible). */
    fun cutTokens(text: String, tokens: Int): String {
        if (LocalLlm.estimateTokens(text) <= tokens) return text
        var lo = 0; var hi = text.length
        while (lo < hi) { val mid = (lo + hi + 1) / 2; if (LocalLlm.estimateTokens(text.substring(0, mid)) <= tokens) lo = mid else hi = mid - 1 }
        val cut = text.substring(0, lo)
        val at = maxOf(cut.lastIndexOf('\n'), cut.lastIndexOf(' '))
        return (if (at > lo / 2) cut.substring(0, at) else cut).trimEnd() + "…"
    }

    /**
     * The memory part of the offline chat's system prompt: profile (≤ [PROFILE_SHARE] of [budget]), then pinned and the
     * most relevant memories, chat summaries and file chunks while they fit in [budget] tokens. Null when there is nothing.
     */
    fun promptBlock(r: Recall, budget: Int): String? {
        val sb = StringBuilder()
        var left = budget - 30
        cleanProfile(r.profile)?.let { p ->
            val cut = cutTokens(p, (budget * PROFILE_SHARE).toInt())
            sb.append("About the user:\n").append(cut).append('\n')
            left -= LocalLlm.estimateTokens(cut)
        }
        val lines = ArrayList<String>()
        val seen = HashSet<Long>()
        for (it in r.pinned + r.items.sortedByDescending { it.score }) {
            if (!seen.add(it.id)) continue
            val line = "- " + (if (it.kind != "note") "(${it.kind}) " else "") + it.text.replace('\n', ' ')
            val cost = LocalLlm.estimateTokens(line)
            if (cost > left) continue
            lines += line; left -= cost
        }
        for (s in r.summaries) {
            val line = "- (earlier chat) " + s.replace('\n', ' ')
            val cost = LocalLlm.estimateTokens(line)
            if (cost > left) { if (left > 60) { lines += cutTokens(line, left - 5); left = 0 }; break }
            lines += line; left -= cost
        }
        for ((path, chunk) in r.files) {
            val line = "- (file ${path.substringAfterLast('/')}) " + chunk.replace('\n', ' ')
            val cost = LocalLlm.estimateTokens(line)
            if (cost > left) break
            lines += line; left -= cost
        }
        if (lines.isNotEmpty()) sb.append("What you remember (use only if relevant):\n").append(lines.joinToString("\n")).append('\n')
        if (sb.isEmpty()) return null
        return "[Long-term memory, private to this user]\n" + sb.toString().trimEnd()
    }

    /** System prompt with the memory block (unchanged when there is none). */
    fun withMemory(system: String, block: String?): String = if (block.isNullOrBlank()) system else system + "\n\n" + block

    // ---------------------------------------------------------------- CLI calls and answers

    /** Single-quoted for sh. */
    fun q(s: String): String = "'" + s.replace("'", "'\"'\"'") + "'"

    fun recallCommand(query: String, k: Int = 6): String = "timeout 60 $CLI --json recall -k $k -- " + q(query.take(1000))
    fun listCommand(query: String?, kind: String? = null): String =
        if (query.isNullOrBlank()) "$CLI --json list --limit 300" + (kind?.let { " --kind $it" } ?: "")
        else "timeout 60 $CLI --json search -k 50 " + (kind?.let { "--kind $it " } ?: "") + "-- " + q(query.take(500))
    fun addCommand(text: String, kind: String, pinned: Boolean = false, source: String = "app"): String =
        "$CLI --json add --kind $kind --source ${q(source)}" + (if (pinned) " --pin" else "") + " -- " + q(text)
    fun editCommand(id: Long, text: String, kind: String): String = "$CLI --json edit $id --kind $kind --text " + q(text)
    fun forgetCommand(ids: List<Long>): String = "$CLI --json forget " + ids.joinToString(" ")
    fun pinCommand(id: Long, pin: Boolean): String = "$CLI --json ${if (pin) "pin" else "unpin"} $id"
    fun summarizeCommand(file: String, chatId: String, title: String, source: String): String =
        "timeout 120 $CLI --json summarize-chat ${q(file)} --chat-id ${q(chatId)} --title ${q(title.take(120))} --source ${q(source)}"
    fun exportCommand(out: String): String = "$CLI --json export " + q(out)
    fun importCommand(src: String, replace: Boolean): String = "$CLI --json import " + q(src) + (if (replace) " --replace" else "")
    fun indexCommand(path: String): String = "timeout 900 $CLI --json index " + q(path)
    const val STATS_COMMAND = "$CLI --json stats"
    const val CLEAR_COMMAND = "$CLI --json clear --yes"

    /** The JSON object in a command's output (the CLI may print warnings before it). */
    fun jsonOf(out: String?): JSONObject? {
        if (out == null) return null
        for (line in out.lines().asReversed()) {
            val t = line.trim()
            if (t.startsWith("{") && t.endsWith("}")) return runCatching { JSONObject(t) }.getOrNull()
        }
        return runCatching { JSONObject(out.substring(out.indexOf('{'))) }.getOrNull()
    }

    fun items(a: JSONArray?): List<Item> {
        if (a == null) return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            Item(o.optLong("id"), o.optString("kind", "note"), o.optString("text"), o.optBoolean("pinned"),
                o.optDouble("score", 0.0).let { if (it.isNaN()) 0.0 else it }, o.optString("source"), o.optLong("updated"))
        }
    }

    fun parseRecall(out: String?): Recall? {
        val o = jsonOf(out) ?: return null
        if (o.has("error")) return null
        val sums = o.optJSONArray("summaries")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("summary") } }.orEmpty()
        val files = o.optJSONArray("files")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { f -> f.optString("path") to f.optString("text") } } }.orEmpty()
        return Recall(o.optString("profile"), items(o.optJSONArray("pinned")), items(o.optJSONArray("items")), sums, files, o.optString("mode", "keyword"))
    }

    // ---------------------------------------------------------------- after a chat

    /** The request text for the summary: the model answers with JSON only. */
    const val SUMMARY_SYSTEM = "You maintain the user's long-term memory. Read the conversation and reply with JSON only, no other text: " +
        "{\"summary\": \"2-3 sentences: what the chat was about and what was decided\", \"memories\": [{\"kind\": \"fact|preference|project|event\", " +
        "\"text\": \"one lasting fact about the user, written as a full sentence\"}]}. Memories: only things that stay true and help later " +
        "(who the user is, what they like, their projects, dates). At most 5; none is fine. Never passwords, codes or keys. " +
        "Write in the conversation's language."

    /** The conversation for the summary request (newest part, within [SUMMARY_INPUT_TOKENS]). */
    fun transcript(turns: List<Pair<String, String>>, maxTokens: Int = SUMMARY_INPUT_TOKENS): String {
        val lines = ArrayList<String>(); var left = maxTokens
        for ((role, text) in turns.asReversed()) {
            val line = (if (role == "user") "User: " else "Assistant: ") + text.trim().take(3000)
            val cost = LocalLlm.estimateTokens(line)
            if (cost > left) { if (lines.isEmpty()) lines += cutTokens(line, left); break }
            lines += line; left -= cost
        }
        return lines.asReversed().joinToString("\n\n")
    }

    /** Reads the model's JSON answer (tolerates ``` fences, thinking tags and text around the object). */
    fun parseSummary(answer: String): Summary? {
        var t = answer.replace(Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL), "").trim()
        t = t.replace(Regex("^```(?:json)?\\s*"), "").replace(Regex("\\s*```$"), "")
        val a = t.indexOf('{'); val b = t.lastIndexOf('}')
        if (a < 0 || b <= a) return null
        val o = runCatching { JSONObject(t.substring(a, b + 1)) }.getOrNull() ?: return null
        val mems = ArrayList<Candidate>()
        o.optJSONArray("memories")?.let { arr ->
            for (i in 0 until arr.length()) {
                val m = arr.opt(i)
                when (m) {
                    is JSONObject -> m.optString("text").takeIf { it.isNotBlank() }?.let { mems += Candidate(m.optString("kind", "fact").lowercase().trim(), it.trim()) }
                    is String -> if (m.isNotBlank()) mems += Candidate("fact", m.trim())
                }
            }
        }
        val s = o.optString("summary").trim()
        if (s.isEmpty() && mems.isEmpty()) return null
        return Summary(s, mems)
    }

    /** What `armanx-mem summarize-chat` reads. */
    fun summaryJson(s: Summary): String = JSONObject().put("summary", s.summary)
        .put("memories", JSONArray().apply { s.memories.forEach { put(JSONObject().put("kind", it.kind).put("text", it.text)) } }).toString()

    /** Time to summarise? After every [SUMMARY_EVERY] new user turns, or on leaving with a new one (4.0: was 2). */
    fun shouldSummarize(userTurns: Int, summarizedTurns: Int, leaving: Boolean): Boolean =
        com.ayar.agent.chat.ThreadMemory.shouldSummarize(userTurns, summarizedTurns, leaving) // 4.0
}
