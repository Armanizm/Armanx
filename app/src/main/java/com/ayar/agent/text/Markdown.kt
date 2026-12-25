package com.ayar.agent.text

/**
 * Lightweight Markdown model: splits a message into prose, fenced code and pipe-table segments, and parses
 * prose lines into simple styled spans plus a per-line text direction. Rendering to Android views/spans lives
 * in ui/MarkdownRenderer and ui/ChatAdapter; this part is pure (unit tested).
 */
object Markdown {
    sealed class Segment {
        data class Prose(val text: String) : Segment()
        data class Code(val lang: String, val code: String, val closed: Boolean) : Segment()
        data class Table(val header: List<String>, val rows: List<List<String>>, val aligns: List<Align>) : Segment()
    }

    enum class Align { START, CENTER, END }

    private val FENCE = Regex("^\\s{0,3}(```+|~~~+)\\s*([^`\\s]*).*$")
    private val TABLE_SEP = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")

    fun segments(src: String): List<Segment> {
        val out = ArrayList<Segment>()
        val prose = StringBuilder()
        val lines = src.replace("\r\n", "\n").split('\n')
        fun flushProse() {
            if (prose.isNotBlank()) out.add(Segment.Prose(prose.toString().trim('\n')))
            prose.setLength(0)
        }
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val m = FENCE.matchEntire(line)
            if (m != null) {
                val fence = m.groupValues[1]
                val lang = m.groupValues[2]
                flushProse()
                val code = StringBuilder()
                var j = i + 1
                var closed = false
                while (j < lines.size) {
                    val t = lines[j].trim()
                    if (t.startsWith(fence.substring(0, 3)) && t.trim(fence[0]).isEmpty()) { closed = true; break }
                    if (j > i + 1) code.append('\n')
                    code.append(lines[j]); j++
                }
                out.add(Segment.Code(lang, code.toString(), closed))
                i = j + 1
                continue
            }
            if (line.contains('|') && i + 1 < lines.size && TABLE_SEP.matches(lines[i + 1]) && lines[i + 1].contains('-')) {
                val header = splitRow(line)
                val sepCells = splitRow(lines[i + 1])
                if (header.size >= 2 && sepCells.size == header.size) {
                    flushProse()
                    val aligns = sepCells.map { c ->
                        val t = c.trim()
                        when {
                            t.startsWith(":") && t.endsWith(":") -> Align.CENTER
                            t.endsWith(":") -> Align.END
                            else -> Align.START
                        }
                    }
                    val rows = ArrayList<List<String>>()
                    var j = i + 2
                    while (j < lines.size && lines[j].contains('|') && lines[j].isNotBlank()) {
                        val cells = splitRow(lines[j])
                        rows.add(List(header.size) { k -> cells.getOrElse(k) { "" } })
                        j++
                    }
                    out.add(Segment.Table(header, rows, aligns))
                    i = j
                    continue
                }
            }
            prose.append(line)
            if (i < lines.size - 1) prose.append('\n')
            i++
        }
        flushProse()
        return out
    }

    /** `| a | b \| c |` → ["a", "b | c"]. */
    fun splitRow(line: String): List<String> {
        var s = line.trim()
        if (s.startsWith("|")) s = s.substring(1)
        if (s.endsWith("|") && !s.endsWith("\\|")) s = s.dropLast(1)
        val cells = ArrayList<String>()
        val cur = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length && s[i + 1] == '|') { cur.append('|'); i += 2; continue }
            if (c == '|') { cells.add(cur.toString().trim()); cur.setLength(0) } else cur.append(c)
            i++
        }
        cells.add(cur.toString().trim())
        return cells
    }

    enum class Style { BOLD, ITALIC, CODE, LINK, STRIKE }
    data class Span(val start: Int, val end: Int, val style: Style, val url: String? = null)
    enum class LineKind { PLAIN, H1, H2, H3, BULLET, NUMBERED, TASK, QUOTE, RULE }
    data class Line(val kind: LineKind, val text: String, val spans: List<Span>, val marker: String = "", val indent: Int = 0)

    private val HEADING = Regex("^\\s{0,3}(#{1,6})\\s+(.*?)\\s*#*\\s*$")
    private val TASK = Regex("^(\\s*)[-*+]\\s+\\[([ xX])]\\s+(.*)$")
    private val BULLET = Regex("^(\\s*)[-*+]\\s+(.*)$")
    private val NUMBERED = Regex("^(\\s*)(\\d+)[.)]\\s+(.*)$")
    private val RULE = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")

    /** Nesting level from leading whitespace (2 spaces or a tab per level, capped at 4). */
    private fun level(ws: String): Int = (ws.replace("\t", "  ").length / 2).coerceAtMost(4)

    fun parseLine(raw: String): Line {
        HEADING.matchEntire(raw)?.let { m ->
            val k = when (m.groupValues[1].length) { 1 -> LineKind.H1; 2 -> LineKind.H2; else -> LineKind.H3 }
            return inline(m.groupValues[2], k)
        }
        if (RULE.matches(raw)) return Line(LineKind.RULE, "", emptyList())
        TASK.matchEntire(raw)?.let {
            val done = it.groupValues[2].isNotBlank()
            return inline(it.groupValues[3], LineKind.TASK, if (done) "☑" else "☐", level(it.groupValues[1]))
        }
        BULLET.matchEntire(raw)?.let { return inline(it.groupValues[2], LineKind.BULLET, "•", level(it.groupValues[1])) }
        NUMBERED.matchEntire(raw)?.let { return inline(it.groupValues[3], LineKind.NUMBERED, it.groupValues[2] + ".", level(it.groupValues[1])) }
        if (raw.trimStart().startsWith(">")) return inline(raw.trimStart().removePrefix(">").trimStart(), LineKind.QUOTE)
        return inline(raw, LineKind.PLAIN)
    }

    private fun isUrlStart(src: String, i: Int): Boolean =
        (src.startsWith("https://", i) || src.startsWith("http://", i)) && (i == 0 || !src[i - 1].isLetterOrDigit())

    /** Parses **bold**, *italic* / _italic_, ~~strike~~, `code`, [text](url) and bare http(s) links. */
    fun inline(src: String, kind: LineKind = LineKind.PLAIN, marker: String = "", indent: Int = 0): Line {
        val sb = StringBuilder()
        val spans = ArrayList<Span>()
        var i = 0
        while (i < src.length) {
            val c = src[i]
            if (c == '\\' && i + 1 < src.length && src[i + 1] in "*_`[]~\\#|") { sb.append(src[i + 1]); i += 2; continue }
            if (c == '`') {
                val end = src.indexOf('`', i + 1)
                if (end > i) {
                    val s = sb.length; sb.append(src, i + 1, end); spans.add(Span(s, sb.length, Style.CODE)); i = end + 1; continue
                }
            }
            if (src.startsWith("**", i) || src.startsWith("__", i) || src.startsWith("~~", i)) {
                val tok = src.substring(i, i + 2)
                val end = src.indexOf(tok, i + 2)
                if (end > i + 2) {
                    val inner = inline(src.substring(i + 2, end))
                    val s = sb.length; sb.append(inner.text)
                    inner.spans.forEach { spans.add(it.copy(start = it.start + s, end = it.end + s)) }
                    spans.add(Span(s, sb.length, if (tok == "~~") Style.STRIKE else Style.BOLD)); i = end + 2; continue
                }
            }
            if ((c == '*' || c == '_') && i + 1 < src.length && !src[i + 1].isWhitespace() && src[i + 1] != c) {
                val end = src.indexOf(c, i + 1)
                val wordBoundaryOk = c == '*' || i == 0 || !src[i - 1].isLetterOrDigit()
                if (end > i + 1 && wordBoundaryOk && !src[end - 1].isWhitespace()) {
                    val s = sb.length; sb.append(src, i + 1, end); spans.add(Span(s, sb.length, Style.ITALIC)); i = end + 1; continue
                }
            }
            if (c == '[') {
                val close = src.indexOf("](", i + 1)
                val paren = if (close > 0) src.indexOf(')', close + 2) else -1
                if (close > i && paren > close) {
                    val s = sb.length; sb.append(src, i + 1, close)
                    spans.add(Span(s, sb.length, Style.LINK, src.substring(close + 2, paren).trim())); i = paren + 1; continue
                }
            }
            if (c == 'h' && isUrlStart(src, i)) {
                var end = i
                while (end < src.length && !src[end].isWhitespace() && src[end] != '<' && src[end] != '>') end++
                // trailing punctuation belongs to the sentence, not the URL
                while (end > i && src[end - 1] in ".,;:!?)]،؛»'\"") end--
                val url = src.substring(i, end)
                val s = sb.length; sb.append(url); spans.add(Span(s, sb.length, Style.LINK, url)); i = end; continue
            }
            sb.append(c); i++
        }
        return Line(kind, sb.toString(), spans, marker, indent)
    }

    private val INLINE_CODE = Regex("`[^`]*`")
    private val URL = Regex("https?://\\S+")

    /**
     * Direction of one Markdown line: true = right-to-left (Persian), false = left-to-right (English, code),
     * null = no letters (numbers, symbols, blank) so it follows its neighbour. Inline code and URLs are ignored,
     * and a Persian line with a few English terms stays RTL.
     */
    fun lineRtl(raw: String): Boolean? {
        val s = URL.replace(INLINE_CODE.replace(raw, " "), " ")
        var rtl = 0
        var ltr = 0
        for (c in s) {
            if (Bidi.isRtlChar(c)) rtl++ else if (Bidi.isLtrChar(c)) ltr++
        }
        if (rtl + ltr == 0) return null
        return rtl.toDouble() / (rtl + ltr) >= 0.3
    }

    /** Direction for every line; lines without letters take the previous line's (or [default] at the start). */
    fun directions(lines: List<String>, default: Boolean): BooleanArray {
        val out = BooleanArray(lines.size)
        var prev: Boolean? = null
        // a leading run of letter-less lines follows the first line that has letters
        val firstKnown = lines.firstNotNullOfOrNull { lineRtl(it) } ?: default
        for (i in lines.indices) {
            val d = lineRtl(lines[i]) ?: prev ?: firstKnown
            out[i] = d
            prev = d
        }
        return out
    }

    /** Direction of a whole table: RTL when its cells are mostly Persian. */
    /** 2.7: a table as plain lines ("a · b · c"), for places that show prose only (offline chat). */
    fun tableAsText(t: Segment.Table): String =
        (listOf("**" + t.header.joinToString(" · ") + "**") + t.rows.map { it.joinToString(" · ") }).joinToString("\n")

    fun tableRtl(t: Segment.Table): Boolean = lineRtl((t.header + t.rows.flatten()).joinToString(" ")) ?: false

    private val LANG_NAMES = mapOf(
        "kt" to "Kotlin", "kotlin" to "Kotlin", "kts" to "Kotlin", "java" to "Java", "js" to "JavaScript",
        "javascript" to "JavaScript", "jsx" to "JSX", "ts" to "TypeScript", "typescript" to "TypeScript", "tsx" to "TSX",
        "py" to "Python", "python" to "Python", "sh" to "Shell", "bash" to "Bash", "zsh" to "Zsh", "shell" to "Shell",
        "console" to "Terminal", "json" to "JSON", "yaml" to "YAML", "yml" to "YAML", "toml" to "TOML", "xml" to "XML",
        "html" to "HTML", "css" to "CSS", "scss" to "SCSS", "md" to "Markdown", "markdown" to "Markdown", "sql" to "SQL",
        "go" to "Go", "rs" to "Rust", "rust" to "Rust", "c" to "C", "cpp" to "C++", "c++" to "C++", "cs" to "C#",
        "csharp" to "C#", "rb" to "Ruby", "ruby" to "Ruby", "php" to "PHP", "swift" to "Swift", "dart" to "Dart",
        "diff" to "Diff", "patch" to "Diff", "dockerfile" to "Dockerfile", "gradle" to "Gradle", "groovy" to "Groovy",
        "lua" to "Lua", "text" to "Text", "txt" to "Text", "ini" to "INI", "env" to "env",
    )

    /** Human label for a fence language ("kt" → "Kotlin"); "code" when none was given. */
    fun langLabel(lang: String): String {
        val l = lang.trim().removePrefix("{").removeSuffix("}").removePrefix(".").lowercase()
        if (l.isEmpty()) return "code"
        return LANG_NAMES[l] ?: lang.trim()
    }
}
