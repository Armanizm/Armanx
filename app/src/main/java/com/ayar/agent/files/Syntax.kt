package com.ayar.agent.files

/**
 * 2.4 editor syntax colouring: a small single-pass scanner per language family (no regex backtracking, linear time),
 * good enough to colour keywords, strings, numbers, comments, annotations, tags and keys. Pure, unit-tested.
 */
object Syntax {
    enum class Kind { KEYWORD, TYPE, STRING, NUMBER, COMMENT, META, TAG, ATTR, KEY, HEADING }

    data class Token(val start: Int, val end: Int, val kind: Kind)

    enum class Family { C_LIKE, PYTHON, SHELL, MARKUP, JSON, YAML, CSS, MARKDOWN, SQL, PLAIN }

    data class Lang(
        val name: String,
        val family: Family,
        val keywords: Set<String> = emptySet(),
        val lineComment: String? = null,
        val blockComment: Pair<String, String>? = null,
        val quotes: String = "\"'",
    )

    private fun kw(s: String) = s.split(' ').filter { it.isNotEmpty() }.toSet()

    private val KOTLIN = kw("package import class interface object fun val var if else when for while do return break continue " +
        "try catch finally throw is in as null true false this super override private public protected internal open abstract " +
        "data enum sealed companion lateinit const suspend inline typealias by init constructor vararg operator get set where")
    private val JAVA = kw("package import class interface enum extends implements new return if else for while do switch case default " +
        "break continue try catch finally throw throws null true false this super public private protected static final abstract " +
        "void int long short byte char boolean float double var record synchronized volatile transient instanceof native")
    private val JS = kw("import export from default function return if else for while do switch case break continue try catch " +
        "finally throw new class extends const let var null undefined true false this super typeof instanceof in of async await " +
        "yield delete void interface type enum implements public private protected readonly as static get set")
    private val C = kw("int long short char unsigned signed float double void bool struct union enum typedef const static extern " +
        "return if else for while do switch case default break continue goto sizeof include define ifdef ifndef endif pragma " +
        "class public private protected virtual template typename namespace using new delete nullptr true false auto this")
    private val GO = kw("package import func return if else for range switch case default break continue go defer select chan " +
        "map struct interface type var const nil true false")
    private val RUST = kw("fn let mut pub use mod struct enum impl trait for in if else match loop while return break continue " +
        "self Self super crate as where const static ref move async await dyn true false unsafe")
    private val PY = kw("def class return if elif else for while in not and or is None True False import from as try except " +
        "finally raise with lambda yield pass break continue global nonlocal async await assert del")
    private val SH = kw("if then else elif fi for in do done while until case esac function return local export readonly " +
        "set unset source echo exit cd shift true false")
    private val SQL = kw("select from where insert into values update set delete create table drop alter index primary key " +
        "foreign references not null and or join left right inner outer on group by order having limit as distinct")
    private val DART = kw("import class extends implements with return if else for while do switch case break continue try " +
        "catch finally throw new const final var void null true false this super async await static")

    private val BY_EXT: Map<String, Lang> = buildMap {
        val k = Lang("Kotlin", Family.C_LIKE, KOTLIN, "//", "/*" to "*/")
        listOf("kt", "kts", "gradle").forEach { put(it, k) }
        put("java", Lang("Java", Family.C_LIKE, JAVA, "//", "/*" to "*/"))
        val js = Lang("JavaScript", Family.C_LIKE, JS, "//", "/*" to "*/", "\"'`")
        listOf("js", "mjs", "cjs", "jsx", "ts", "tsx", "vue", "svelte").forEach { put(it, js) }
        val c = Lang("C/C++", Family.C_LIKE, C, "//", "/*" to "*/")
        listOf("c", "h", "cc", "cpp", "hpp").forEach { put(it, c) }
        put("go", Lang("Go", Family.C_LIKE, GO, "//", "/*" to "*/", "\"'`"))
        put("rs", Lang("Rust", Family.C_LIKE, RUST, "//", "/*" to "*/", "\""))
        put("swift", Lang("Swift", Family.C_LIKE, KOTLIN, "//", "/*" to "*/", "\""))
        put("dart", Lang("Dart", Family.C_LIKE, DART, "//", "/*" to "*/"))
        put("php", Lang("PHP", Family.C_LIKE, JS, "//", "/*" to "*/"))
        put("py", Lang("Python", Family.PYTHON, PY, "#"))
        val sh = Lang("Shell", Family.SHELL, SH, "#")
        listOf("sh", "bash", "zsh", "env", "properties", "conf", "cfg", "ini", "toml", "mk").forEach { put(it, sh) }
        put("rb", Lang("Ruby", Family.SHELL, PY, "#"))
        val xml = Lang("XML", Family.MARKUP, emptySet(), null, "<!--" to "-->")
        listOf("xml", "html", "htm", "svg").forEach { put(it, xml) }
        put("json", Lang("JSON", Family.JSON, kw("true false null"), null, null, "\""))
        val yaml = Lang("YAML", Family.YAML, kw("true false null yes no"), "#")
        listOf("yml", "yaml").forEach { put(it, yaml) }
        val css = Lang("CSS", Family.CSS, emptySet(), null, "/*" to "*/")
        listOf("css", "scss").forEach { put(it, css) }
        listOf("md", "markdown").forEach { put(it, Lang("Markdown", Family.MARKDOWN)) }
        put("sql", Lang("SQL", Family.SQL, SQL, "--", "/*" to "*/"))
        put("lua", Lang("Lua", Family.SHELL, kw("local function end if then else elseif for in do while return nil true false and or not"), "--"))
    }

    private val BY_NAME = mapOf(
        "makefile" to Lang("Make", Family.SHELL, SH, "#"),
        "dockerfile" to Lang("Docker", Family.SHELL, kw("FROM RUN CMD COPY ADD ENV WORKDIR EXPOSE ENTRYPOINT ARG USER VOLUME"), "#"),
        ".bashrc" to Lang("Shell", Family.SHELL, SH, "#"),
        ".profile" to Lang("Shell", Family.SHELL, SH, "#"),
        "gradlew" to Lang("Shell", Family.SHELL, SH, "#"),
    )

    val PLAIN = Lang("Text", Family.PLAIN)

    fun langFor(fileName: String): Lang {
        val n = fileName.lowercase()
        BY_NAME[n]?.let { return it }
        return BY_EXT[n.substringAfterLast('.', "")] ?: PLAIN
    }

    fun tokenize(text: CharSequence, lang: Lang): List<Token> = when (lang.family) {
        Family.PLAIN -> emptyList()
        Family.MARKUP -> markup(text)
        Family.MARKDOWN -> markdown(text)
        else -> code(text, lang)
    }

    private fun isIdStart(c: Char) = c.isLetter() || c == '_' || c == '$'
    private fun isId(c: Char) = c.isLetterOrDigit() || c == '_' || c == '$'

    private fun CharSequence.startsAt(i: Int, s: String): Boolean = i + s.length <= length && regionMatches(i, s, 0, s.length)

    private fun code(t: CharSequence, lang: Lang): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        val n = t.length
        var lineStart = true
        while (i < n) {
            val c = t[i]
            if (c == '\n') { i++; lineStart = true; continue }
            if (c == ' ' || c == '\t') { i++; continue }
            val atLineStart = lineStart
            lineStart = false
            // comments
            val lc = lang.lineComment
            if (lc != null && t.startsAt(i, lc) && !(lang.family == Family.SHELL && c == '#' && i > 0 && !t[i - 1].isWhitespace() && t[i - 1] != ';')) {
                val e = t.indexOf('\n', i).let { if (it < 0) n else it }
                out += Token(i, e, Kind.COMMENT); i = e; continue
            }
            val bc = lang.blockComment
            if (bc != null && t.startsAt(i, bc.first)) {
                val e = t.indexOf(bc.second, i + bc.first.length).let { if (it < 0) n else it + bc.second.length }
                out += Token(i, e, Kind.COMMENT); i = e; continue
            }
            // python triple-quoted strings
            if (lang.family == Family.PYTHON && (t.startsAt(i, "\"\"\"") || t.startsAt(i, "'''"))) {
                val q = t.substring(i, i + 3)
                val e = t.indexOf(q, i + 3).let { if (it < 0) n else it + 3 }
                out += Token(i, e, Kind.STRING); i = e; continue
            }
            if (c in lang.quotes) {
                val multi = c == '`'
                var j = i + 1
                while (j < n && t[j] != c && (multi || t[j] != '\n')) { if (t[j] == '\\') j++; j++ }
                val e = minOf(n, j + 1)
                // JSON / YAML: a string followed by ':' is a key
                var k = e; while (k < n && (t[k] == ' ' || t[k] == '\t')) k++
                val key = (lang.family == Family.JSON || lang.family == Family.YAML) && k < n && t[k] == ':'
                out += Token(i, e, if (key) Kind.KEY else Kind.STRING); i = e; continue
            }
            if (c.isDigit() || (c == '.' && i + 1 < n && t[i + 1].isDigit())) {
                if (i > 0 && isId(t[i - 1])) { i++; continue }
                var j = i + 1
                while (j < n && (t[j].isLetterOrDigit() || t[j] == '.' || t[j] == '_')) j++
                out += Token(i, j, Kind.NUMBER); i = j; continue
            }
            if (c == '@' && lang.family == Family.C_LIKE || c == '@' && lang.family == Family.PYTHON) {
                var j = i + 1; while (j < n && (isId(t[j]) || t[j] == '.')) j++
                out += Token(i, j, Kind.META); i = j; continue
            }
            if (c == '#' && lang.family == Family.C_LIKE && atLineStart) { // C preprocessor
                var j = i + 1; while (j < n && isId(t[j])) j++
                out += Token(i, j, Kind.META); i = j; continue
            }
            if (c == '$' && lang.family == Family.SHELL) {
                var j = i + 1
                if (j < n && t[j] == '{') { while (j < n && t[j] != '}' && t[j] != '\n') j++; j++ } else while (j < n && isId(t[j])) j++
                out += Token(i, minOf(j, n), Kind.META); i = minOf(j, n); continue
            }
            if (isIdStart(c)) {
                var j = i + 1; while (j < n && isId(t[j])) j++
                val w = t.substring(i, j)
                when {
                    lang.family == Family.YAML && atLineStart && j < n && t[j] == ':' -> out += Token(i, j, Kind.KEY)
                    lang.family == Family.YAML && j < n && t[j] == ':' && (j + 1 >= n || t[j + 1] == ' ' || t[j + 1] == '\n') -> out += Token(i, j, Kind.KEY)
                    lang.family == Family.CSS && j < n && t[j] == ':' -> out += Token(i, j, Kind.ATTR)
                    w in lang.keywords || (lang.family == Family.SQL && w.lowercase() in lang.keywords) -> out += Token(i, j, Kind.KEYWORD)
                    lang.family == Family.C_LIKE && w[0].isUpperCase() && w.length > 1 -> out += Token(i, j, Kind.TYPE)
                }
                i = j; continue
            }
            if (lang.family == Family.CSS && (c == '.' || c == '#') && i + 1 < n && isIdStart(t[i + 1])) {
                var j = i + 1; while (j < n && (isId(t[j]) || t[j] == '-')) j++
                out += Token(i, j, Kind.TAG); i = j; continue
            }
            i++
        }
        return out
    }

    private fun markup(t: CharSequence): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        val n = t.length
        while (i < n) {
            if (t.startsAt(i, "<!--")) {
                val e = t.indexOf("-->", i + 4).let { if (it < 0) n else it + 3 }
                out += Token(i, e, Kind.COMMENT); i = e; continue
            }
            if (t[i] == '<') {
                var j = i + 1
                if (j < n && (t[j] == '/' || t[j] == '?' || t[j] == '!')) j++
                val ns = j
                while (j < n && (isId(t[j]) || t[j] == ':' || t[j] == '-' || t[j] == '.')) j++
                if (j > ns) out += Token(i, j, Kind.TAG)
                // attributes until '>'
                while (j < n && t[j] != '>') {
                    val c = t[j]
                    if (c == '"' || c == '\'') {
                        val e = t.indexOf(c, j + 1).let { if (it < 0) n else it + 1 }
                        out += Token(j, e, Kind.STRING); j = e; continue
                    }
                    if (isIdStart(c)) {
                        val s = j; while (j < n && (isId(t[j]) || t[j] == ':' || t[j] == '-')) j++
                        out += Token(s, j, Kind.ATTR); continue
                    }
                    j++
                }
                i = minOf(n, j + 1); continue
            }
            i++
        }
        return out
    }

    private fun markdown(t: CharSequence): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        val n = t.length
        var inFence = false
        while (i < n) {
            val e = t.indexOf('\n', i).let { if (it < 0) n else it }
            val line = t.subSequence(i, e)
            val trimmed = line.trimStart()
            when {
                trimmed.startsWith("```") -> { out += Token(i, e, Kind.META); inFence = !inFence }
                inFence -> out += Token(i, e, Kind.STRING)
                trimmed.startsWith("#") -> out += Token(i, e, Kind.HEADING)
                trimmed.startsWith(">") -> out += Token(i, e, Kind.COMMENT)
                else -> {
                    // inline `code`
                    var j = 0
                    while (j < line.length) {
                        if (line[j] == '`') {
                            val k = line.indexOf('`', j + 1)
                            if (k > j) { out += Token(i + j, i + k + 1, Kind.STRING); j = k + 1; continue }
                        }
                        j++
                    }
                }
            }
            i = e + 1
        }
        return out
    }
}
