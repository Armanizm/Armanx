package com.ayar.agent.agent

import org.json.JSONArray
import org.json.JSONObject

/**
 * 3.5.2: offline Wikipedia grounding for the agent (pure, unit-tested in WikiGrounding352Test).
 *
 * The phone showed a bee-pollination question answered about kiwis, citing "veterinary experts": the model mixed an
 * earlier topic of the chat with weak search hits and answered from its own memory. Now:
 *  - every wiki_search result is checked against the user's CURRENT question (never the chat title or earlier turns);
 *    weak hits are marked, and the tool result reminds the model to answer only from the excerpts;
 *  - the articles actually used (read with wiki_read, or the relevant excerpts when nothing was read) become the
 *    «منابع / Sources» row under the answer (tap = the article in the offline viewer);
 *  - when Wikipedia had nothing relevant, the answer starts with an explicit notice
 *    («در ویکی‌پدیای آفلاین چیزی پیدا نشد؛ این جواب از دانش عمومی مدل است»).
 */
object WikiGrounding {
    /** One search hit as printed by `armanx-wiki`: «## [fa] Title», «path: …», snippet. */
    data class Hit(val lang: String, val title: String, val path: String, val snippet: String)

    /** A source shown under an answer (and saved with the message). */
    data class Source(val title: String, val path: String, val lang: String) {
        fun json(): JSONObject = JSONObject().put("title", title).put("path", path).put("lang", lang)
        companion object {
            fun from(o: JSONObject): Source? {
                val p = o.optString("path").takeIf { it.isNotBlank() } ?: return null
                return Source(o.optString("title").ifBlank { titleFromPath(p) }, p, o.optString("lang"))
            }
            fun list(a: JSONArray?): List<Source> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::from) }
        }
    }

    enum class Verdict { NOT_USED, GROUNDED, NOTHING_RELEVANT }

    data class Outcome(val verdict: Verdict, val sources: List<Source>)

    /** Minimum share of the question's key words a hit must contain to count as relevant. */
    const val MIN_SCORE = 0.34
    const val MAX_SOURCES = 4

    private val HEAD = Regex("^##\\s*\\[([a-z?]+)]\\s*(.+)$")
    private val MARK = Regex("\\s+\\((relevant|WEAK match[^)]*)\\)$")

    fun parse(out: String): List<Hit> {
        val hits = ArrayList<Hit>()
        var lang = ""; var title = ""; var path = ""; val snip = StringBuilder()
        fun flush() { if (title.isNotBlank() && path.isNotBlank()) hits += Hit(lang, title.trim(), path.trim(), snip.toString().trim()); title = ""; path = ""; snip.setLength(0) }
        for (raw in out.lines()) {
            val line = raw.trimEnd()
            if (line.trim().startsWith(NOTE)) continue
            val m = HEAD.find(line.trim())
            when {
                m != null -> { flush(); lang = m.groupValues[1]; title = m.groupValues[2].replace(MARK, "") }
                line.trim().startsWith("path:") && title.isNotBlank() && path.isBlank() -> path = line.trim().removePrefix("path:").trim()
                title.isNotBlank() && path.isNotBlank() -> { if (line.isNotBlank()) snip.append(line.trim()).append(' ') }
            }
        }
        flush()
        return hits
    }

    // ---------------------------------------------------------------- relevance

    private val STOP = setOf(
        // English
        "the", "and", "for", "are", "was", "were", "what", "which", "who", "whom", "how", "why", "when", "where", "does", "did",
        "with", "from", "that", "this", "these", "those", "into", "about", "can", "could", "should", "would", "will", "is",
        "of", "to", "in", "on", "a", "an", "do", "be", "it", "its", "as", "by", "or", "at", "me", "my", "you", "your", "tell",
        "explain", "please", "there", "their", "they", "them", "than", "then", "also", "some", "any", "have", "has",
        // Persian
        "چه", "چی", "چرا", "چگونه", "چطور", "کدام", "کجا", "کی", "آیا", "است", "هست", "هستند", "بود", "شود", "می‌شود", "میشود",
        "را", "از", "به", "با", "در", "برای", "که", "این", "آن", "و", "یا", "تا", "هم", "یک", "بر", "اما", "ولی", "درباره",
        "دربارهٔ", "مورد", "توضیح", "بده", "بگو", "لطفا", "لطفاً", "چیست", "کیست", "هایی", "های", "ها", "می", "شده", "کرد",
        "کند", "کنند", "دارد", "دارند", "باشد", "نقش", "چیه", "کنه",
    )

    /** Key words of a text: letters/digits, lower-case, ZWNJ split, stop words and 1–2 letter words dropped. */
    fun keywords(text: String): List<String> = text.lowercase()
        .replace('\u200c', ' ').replace('ي', 'ی').replace('ك', 'ک')
        .split(Regex("[^\\p{L}\\p{Nd}]+"))
        .filter { it.length >= 3 && it !in STOP }
        .distinct()

    private fun stem(w: String): String = when {
        w.any { it in 'a'..'z' } -> w.removeSuffix("es").removeSuffix("s").let { if (it.length > 5) it.take(it.length.coerceAtMost(7)) else it }
        else -> w.removeSuffix("های").removeSuffix("ها").removeSuffix("ی").let { if (it.length > 4) it.take(5) else it }
    }

    private fun latin(s: String) = s.count { it in 'a'..'z' || it in 'A'..'Z' }
    private fun persian(s: String) = s.count { it in '\u0600'..'\u06FF' }
    private fun sameScript(a: String, b: String) = (latin(a) >= persian(a)) == (latin(b) >= persian(b))

    /** Share (0..1) of [question]'s key words found in [text] (stems, so «زنبورها» matches «زنبور», "bees" "bee"). */
    fun overlap(question: String, text: String): Double {
        val q = keywords(question).map(::stem).distinct()
        if (q.isEmpty()) return 0.0
        val t = keywords(text).map(::stem).toSet()
        val found = q.count { w -> w in t || t.any { it.startsWith(w) || w.startsWith(it) && it.length >= 4 } }
        return found.toDouble() / q.size
    }

    /**
     * Relevance of [hit] to the user's [question]. A hit in the other script (Persian question, English article) can
     * not be compared word by word, so it is judged by the model's own [query] — but only when that query still shares
     * a key word with the question or is a translation the model chose (then the hit must match the query well).
     */
    fun score(question: String, query: String, hit: Hit): Double {
        val text = hit.title + " " + hit.title + " " + hit.snippet
        return if (sameScript(question, text)) overlap(question, text)
        else overlap(query, text) * 0.9
    }

    fun relevant(question: String, query: String, hit: Hit) = score(question, query, hit) >= MIN_SCORE

    // ---------------------------------------------------------------- tool results

    const val NOTE = "[grounding]"

    /**
     * The wiki_search result as the model sees it: the user's current question, each hit marked relevant / weak, and the
     * rule to answer only from these excerpts (or say they do not cover it).
     */
    fun annotateSearch(question: String, query: String, out: String): String {
        val hits = parse(out)
        val q = question.trim().replace(Regex("\\s+"), " ").take(300)
        return buildString {
            append(NOTE).append(" The user's CURRENT question: «").append(q).append("». Earlier topics of the chat do not matter.\n")
            if (hits.isEmpty()) {
                append(out.trim()).append('\n')
                append(NOTE).append(" Offline Wikipedia found nothing for this. Do not invent facts or sources: say in the answer that ")
                append("the offline Wikipedia had nothing and that the answer comes from general knowledge.\n")
                return@buildString
            }
            val good = hits.filter { relevant(question, query, it) }
            for (h in hits) {
                append("## [").append(h.lang).append("] ").append(h.title)
                append(if (h in good) "  (relevant)" else "  (WEAK match — probably not about the question)").append('\n')
                append("path: ").append(h.path).append('\n').append(h.snippet).append("\n\n")
            }
            if (good.isEmpty()) append(NOTE).append(" None of these is about the question. Do not use them; say that the offline Wikipedia ")
                .append("had nothing relevant and that the answer comes from general knowledge.\n")
            else append(NOTE).append(" Answer ONLY from the relevant excerpts (read an article with wiki_read for details). ")
                .append("If they do not cover the question, say so. Do not name experts, organisations or facts that are not in them.\n")
        }
    }

    /** Title for a bare article path ("wikipedia_en_all/A/Honey_bee" → "Honey bee"). */
    fun titleFromPath(p: String): String {
        val last = p.trimEnd('/').substringAfterLast('/')
        val dec = runCatching { java.net.URLDecoder.decode(last.replace("+", "%2B"), "UTF-8") }.getOrDefault(last)
        return dec.replace('_', ' ').trim().ifBlank { p }
    }

    private fun langOfPath(p: String) = Regex("wikipedia_([a-z]+)_").find(p)?.groupValues?.get(1) ?: ""

    /** What a finished run used: the articles read (or relevant excerpts), and whether Wikipedia had anything at all. */
    fun outcome(question: String, steps: List<AgentStep>): Outcome {
        val searches = steps.filter { it.tool == AgentTools.WIKI_SEARCH }
        val reads = steps.filter { it.tool == AgentTools.WIKI_READ && it.status == StepStatus.DONE && !it.result.startsWith("Error") && "article not found" !in it.result }
        if (searches.isEmpty() && reads.isEmpty()) return Outcome(Verdict.NOT_USED, emptyList())
        val allHits = ArrayList<Hit>(); val goodHits = ArrayList<Hit>()
        for (s in searches) {
            val query = runCatching { JSONObject(s.args).optString("query") }.getOrDefault("")
            val hits = parse(s.result)
            allHits += hits
            goodHits += hits.filter { relevant(question, query, it) }
        }
        val sources = LinkedHashMap<String, Source>()
        for (r in reads) {
            val p = runCatching { JSONObject(r.args).optString("path") }.getOrDefault("").trim()
            if (p.isBlank()) continue
            val known = allHits.firstOrNull { it.path == p || it.path.endsWith("/" + p) || p.endsWith("/" + it.path) }
            sources.putIfAbsent(p, Source(known?.title ?: titleFromPath(p), known?.path ?: p, known?.lang ?: langOfPath(p)))
        }
        if (sources.isEmpty()) for (h in goodHits) sources.putIfAbsent(h.path, Source(h.title, h.path, h.lang))
        val list = sources.values.take(MAX_SOURCES)
        return if (list.isEmpty()) Outcome(Verdict.NOTHING_RELEVANT, emptyList()) else Outcome(Verdict.GROUNDED, list)
    }

    /** The answer with the «nothing found» notice in front (once), when [o] says Wikipedia had nothing relevant. */
    fun withNotice(answer: String, o: Outcome, notice: String): String =
        if (o.verdict != Verdict.NOTHING_RELEVANT || answer.contains(notice)) answer else "$notice\n\n$answer"

    /** The system-prompt rule (replaces 3.0's «prefer wiki over your memory»). */
    const val PROMPT_RULE = "3. For facts use wiki_search (and memory_search) with the user's CURRENT question, not earlier topics of the chat. " +
        "Answer ONLY from the retrieved excerpts/articles and stay on the question. If they do not cover it, say so plainly " +
        "(«در ویکی‌پدیای آفلاین چیزی پیدا نشد») before any general knowledge. Never invent sources, experts or organisations. " +
        "If Persian Wikipedia has little, search English.\n"
}
