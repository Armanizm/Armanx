package com.ayar.agent.files

/** 2.4 editor find / replace. Pure, unit-tested. */
object FindReplace {
    data class Options(val matchCase: Boolean = false, val wholeWord: Boolean = false, val regex: Boolean = false)

    /** Null when the pattern is an invalid regular expression. */
    fun pattern(query: String, o: Options): Regex? {
        if (query.isEmpty()) return null
        var p = if (o.regex) query else Regex.escape(query)
        if (o.wholeWord) p = "(?<![\\p{L}\\p{N}_])(?:$p)(?![\\p{L}\\p{N}_])"
        val opts = if (o.matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE)
        return try { Regex(p, opts) } catch (_: Exception) { null }
    }

    /** All matches as start..endExclusive ranges (empty matches skipped), at most [limit]. */
    fun findAll(text: CharSequence, query: String, o: Options = Options(), limit: Int = 10_000): List<IntRange> {
        val re = pattern(query, o) ?: return emptyList()
        return re.findAll(text).filter { it.value.isNotEmpty() }.take(limit).map { it.range.first until it.range.last + 1 }.toList()
    }

    /** The next match at or after [from] (wrapping around), or null. */
    fun next(text: CharSequence, query: String, from: Int, o: Options = Options()): IntRange? {
        val all = findAll(text, query, o)
        return all.firstOrNull { it.first >= from } ?: all.firstOrNull()
    }

    /** The previous match before [from] (wrapping around), or null. */
    fun previous(text: CharSequence, query: String, from: Int, o: Options = Options()): IntRange? {
        val all = findAll(text, query, o)
        return all.lastOrNull { it.first < from } ?: all.lastOrNull()
    }

    /** Replacement for one match (regex mode understands $1 groups; literal mode is literal). */
    fun replacementFor(text: CharSequence, range: IntRange, query: String, replacement: String, o: Options): String {
        if (!o.regex) return replacement
        val re = pattern(query, o) ?: return replacement
        val m = re.find(text, range.first)?.takeIf { it.range.first == range.first } ?: return replacement
        return expand(m, replacement)
    }

    /** "$1" / "${name}"-free group expansion: $0..$9 are groups, "\$" is a literal dollar. */
    fun expand(m: MatchResult, replacement: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < replacement.length) {
            val c = replacement[i]
            if (c == '\\' && i + 1 < replacement.length) { sb.append(replacement[i + 1]); i += 2; continue }
            if (c == '$' && i + 1 < replacement.length && replacement[i + 1].isDigit()) {
                val g = replacement[i + 1] - '0'
                sb.append(m.groupValues.getOrNull(g) ?: ""); i += 2; continue
            }
            sb.append(c); i++
        }
        return sb.toString()
    }

    /** Replaces every match; returns the new text and how many were replaced. */
    fun replaceAll(text: String, query: String, replacement: String, o: Options = Options()): Pair<String, Int> {
        val re = pattern(query, o) ?: return text to 0
        var n = 0
        val out = re.replace(text) { m ->
            if (m.value.isEmpty()) m.value else {
                n++
                if (o.regex) expand(m, replacement) else replacement
            }
        }
        return out to n
    }

    /** 1-based line and column of [offset]. */
    fun lineCol(text: CharSequence, offset: Int): Pair<Int, Int> {
        var line = 1; var lineStart = 0
        val end = offset.coerceIn(0, text.length)
        for (i in 0 until end) if (text[i] == '\n') { line++; lineStart = i + 1 }
        return line to (end - lineStart + 1)
    }

    /** Offset of the start of 1-based [line] (clamped). */
    fun lineStart(text: CharSequence, line: Int): Int {
        if (line <= 1) return 0
        var l = 1
        for (i in text.indices) if (text[i] == '\n') { l++; if (l == line) return i + 1 }
        return text.length
    }
}
