package com.ayar.agent.project

import org.json.JSONObject
import java.io.File
import java.util.Locale

/*
 * 3.4 «حالت پروژهٔ سورس»: a compact picture of a source project for an 8k-context offline model. Pure JVM, unit tested
 * in ProjectCoreTest. Everything here reads files only; edits live in CodeEdit, undo in ProjectHistory.
 */

/** Which files a project walk skips: build outputs, VCS, dependencies, our own history. */
object ProjectFiles {
    val SKIP_DIRS = setOf(".git", ".svn", ".hg", ".gradle", ".idea", ".vscode", "build", "out", "dist", "target", "node_modules", "__pycache__",
        ".venv", "venv", ".dart_tool", ".next", ".cache", "Pods", "DerivedData", ".armanx", ".cxx", ".externalNativeBuild")
    const val MAX_FILES = 8000
    const val MAX_TEXT = 1024L * 1024 // a source file bigger than this is not searched or summarised

    private val BIN_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "jar", "aar", "apk", "aab", "so", "dex", "class", "o", "a",
        "zip", "gz", "tgz", "xz", "7z", "rar", "pdf", "ttf", "otf", "woff", "woff2", "mp3", "mp4", "wav", "ogg", "keystore", "jks", "bin", "db", "sqlite")

    fun skipDir(name: String) = name in SKIP_DIRS
    fun binaryName(name: String) = name.substringAfterLast('.', "").lowercase(Locale.ROOT) in BIN_EXT

    /** Relative paths of all files under [root] (sorted, skipping [SKIP_DIRS] and symlinks), at most [MAX_FILES]. */
    fun walk(root: File, max: Int = MAX_FILES): List<String> {
        val out = ArrayList<String>()
        fun rec(d: File, rel: String) {
            val kids = d.listFiles()?.sortedBy { it.name } ?: return
            for (k in kids) {
                if (out.size >= max) return
                if (java.nio.file.Files.isSymbolicLink(k.toPath())) continue
                val r = if (rel.isEmpty()) k.name else "$rel/${k.name}"
                if (k.isDirectory) { if (!skipDir(k.name)) rec(k, r) } else out += r
            }
        }
        rec(root, "")
        return out
    }

    /** True when the start of [f] looks like text (no NUL, mostly printable). */
    fun isText(f: File): Boolean {
        if (binaryName(f.name) || f.length() > MAX_TEXT) return false
        val head = runCatching { f.inputStream().use { s -> val b = ByteArray(4096); val n = s.read(b); if (n <= 0) ByteArray(0) else b.copyOf(n) } }.getOrNull() ?: return false
        return com.ayar.agent.files.FileKinds.looksLikeText(head, head.size)
    }
}

object ProjectIndex {
    val LANGS = linkedMapOf(
        "kt" to "Kotlin", "kts" to "Kotlin", "java" to "Java", "py" to "Python", "js" to "JavaScript", "mjs" to "JavaScript", "jsx" to "JavaScript",
        "ts" to "TypeScript", "tsx" to "TypeScript", "go" to "Go", "rs" to "Rust", "c" to "C", "h" to "C/C++", "cc" to "C++", "cpp" to "C++", "hpp" to "C++",
        "cs" to "C#", "swift" to "Swift", "dart" to "Dart", "php" to "PHP", "rb" to "Ruby", "sh" to "Shell", "html" to "HTML", "css" to "CSS",
        "scss" to "CSS", "vue" to "Vue", "svelte" to "Svelte", "xml" to "XML", "gradle" to "Gradle", "lua" to "Lua", "sql" to "SQL", "md" to "Markdown",
    )
    val BUILD_FILES = setOf("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts", "gradle.properties", "package.json", "pyproject.toml",
        "requirements.txt", "setup.py", "setup.cfg", "Cargo.toml", "go.mod", "pom.xml", "CMakeLists.txt", "Makefile", "AndroidManifest.xml",
        "composer.json", "Gemfile", "pubspec.yaml", "tsconfig.json", "vite.config.js", "vite.config.ts", "webpack.config.js", "Dockerfile")
    private val ENTRY_NAMES = setOf("main.py", "app.py", "__main__.py", "manage.py", "index.js", "index.ts", "main.js", "main.ts", "server.js", "app.js",
        "main.go", "main.rs", "lib.rs", "main.c", "main.cpp", "Program.cs", "main.dart", "index.html", "App.kt", "MainActivity.kt", "MainActivity.java",
        "Application.kt", "App.java", "App.tsx", "App.jsx", "App.vue")

    fun lang(path: String): String? = LANGS[path.substringAfterLast('.', "").lowercase(Locale.ROOT)]

    /** Declarations found by regex (no parser): kind, name, 1-based line. */
    data class Symbol(val kind: String, val name: String, val line: Int)

    private val SYMBOL_RES = listOf(
        Regex("^\\s*(?:(?:public|private|internal|protected|open|abstract|sealed|data|enum|annotation|inner|final|static|export|default)\\s+)*(class|interface|object|enum|struct|trait|record)\\s+([A-Za-z_][A-Za-z0-9_]*)"),
        Regex("^\\s*(?:(?:public|private|internal|protected|open|override|suspend|inline|operator|abstract|static|final|async|export|default|pub(?:\\([a-z]+\\))?)\\s+)*(fun|def|function|fn|func)\\s+(?:<[^>]*>\\s*)?(?:[A-Za-z_][A-Za-z0-9_<>, ?]*\\.)?([A-Za-z_][A-Za-z0-9_]*)"),
        Regex("^\\s*(?:export\\s+)?(?:const|let)\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*(?:async\\s*)?(?:\\([^)]*\\)|[A-Za-z_][A-Za-z0-9_]*)\\s*=>"),
        Regex("^\\s*(?:public|private|protected|static|final|synchronized|abstract|\\s)*[A-Za-z_][A-Za-z0-9_<>\\[\\], ]*\\s+([a-z][A-Za-z0-9_]*)\\s*\\([^;]*\\)\\s*(?:throws [A-Za-z0-9_., ]+)?\\s*\\{\\s*$"),
    )
    private val JAVA_NOT = setOf("if", "for", "while", "switch", "catch", "return", "new", "else", "synchronized")

    fun symbols(text: String, path: String, max: Int = 200): List<Symbol> {
        val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext in setOf("md", "txt", "json", "xml", "html", "css", "yml", "yaml", "properties", "toml", "lock")) return emptyList()
        val out = ArrayList<Symbol>()
        for ((i, line) in text.lineSequence().withIndex()) {
            if (out.size >= max) break
            if (line.length > 400) continue
            SYMBOL_RES[0].find(line)?.let { out += Symbol(it.groupValues[1], it.groupValues[2], i + 1); return@let }
                ?: SYMBOL_RES[1].find(line)?.let { out += Symbol("fun", it.groupValues[2], i + 1) }
                ?: SYMBOL_RES[2].find(line)?.let { out += Symbol("fun", it.groupValues[1], i + 1) }
                ?: (if (ext == "java" || ext == "cs" || ext == "c" || ext == "cpp") SYMBOL_RES[3].find(line)?.takeIf { it.groupValues[1] !in JAVA_NOT }?.let { out += Symbol("fun", it.groupValues[1], i + 1) } else null)
        }
        return out
    }

    /** One line (≤ 100 chars) saying what a file is: its doc comment, or its main declarations, or its first real line. */
    fun summary(text: String, path: String): String {
        val name = path.substringAfterLast('/')
        val lines = text.lineSequence().take(80).map { it.trim() }.toList()
        // a leading comment / docstring that says something
        val doc = lines.firstOrNull { l ->
            (l.startsWith("/**") || l.startsWith("/*") || l.startsWith("* ") || l.startsWith("//") || l.startsWith("#") && !l.startsWith("#!") && !l.startsWith("#include") && !l.startsWith("#import") ||
                l.startsWith("\"\"\"") || l.startsWith("<!--")) &&
                l.trimStart('/', '*', '#', '"', '<', '!', '-', ' ').length >= 12 && !l.contains("Copyright", true) && !l.contains("License", true) && !l.contains("SPDX")
        }?.trimStart('/', '*', '#', '"', '<', '!', '-', ' ')?.removeSuffix("*/")?.removeSuffix("\"\"\"")?.removeSuffix("-->")?.trim()
        if (name.equals("package.json", true)) runCatching { val o = JSONObject(text); return cut("npm package ${o.optString("name")}: ${o.optString("description")}".trim().trimEnd(':')) }
        if (name.equals("AndroidManifest.xml", true)) {
            val pkg = Regex("package=\"([^\"]+)\"").find(text)?.groupValues?.get(1)
            val acts = Regex("<activity[^>]*android:name=\"([^\"]+)\"").findAll(text).map { it.groupValues[1].substringAfterLast('.') }.toList()
            return cut("Android manifest" + (pkg?.let { " $it" } ?: "") + (if (acts.isNotEmpty()) ", activities: " + acts.take(6).joinToString(", ") else ""))
        }
        if (doc != null && doc.isNotBlank()) return cut(doc)
        val sy = symbols(text, path, 6)
        if (sy.isNotEmpty()) return cut(sy.joinToString(", ") { "${it.kind} ${it.name}" })
        val first = lines.firstOrNull { it.isNotBlank() && !it.startsWith("package ") && !it.startsWith("import ") && !it.startsWith("#!") } ?: return "(empty)"
        return cut(first)
    }

    private fun cut(s: String) = s.replace(Regex("\\s+"), " ").let { if (it.length > 100) it.take(97) + "…" else it }

    data class FileInfo(val path: String, val size: Long, val mtime: Long, val summary: String, val symbols: List<Symbol>)

    data class Index(
        val root: String,
        val files: List<String>,
        val langs: List<Pair<String, Int>>,
        val buildFiles: List<String>,
        val entryPoints: List<String>,
        val infos: Map<String, FileInfo>,
    )

    /**
     * Builds the index; per-file summaries/symbols are cached in [cache] (path → size+mtime), so a second open only reads
     * changed files.
     */
    fun build(root: File, cache: File? = null, maxSummaries: Int = 1500): Index {
        val files = ProjectFiles.walk(root)
        val old = HashMap<String, FileInfo>()
        if (cache != null && cache.isFile) runCatching { loadCache(cache.readText()).forEach { old[it.path] = it } }
        val infos = LinkedHashMap<String, FileInfo>()
        var made = 0
        for (rel in files) {
            val f = File(root, rel)
            val o = old[rel]
            if (o != null && o.size == f.length() && o.mtime == f.lastModified()) { infos[rel] = o; continue }
            if (made >= maxSummaries || !ProjectFiles.isText(f)) continue
            val t = runCatching { f.readText() }.getOrNull() ?: continue
            infos[rel] = FileInfo(rel, f.length(), f.lastModified(), summary(t, rel), symbols(t, rel)); made++
        }
        val langs = files.mapNotNull { lang(it) }.filter { it != "Markdown" && it != "XML" }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key to it.value }
        val build = files.filter { it.substringAfterLast('/') in BUILD_FILES }.sortedBy { it.count { c -> c == '/' } }
        val entries = files.filter { it.substringAfterLast('/') in ENTRY_NAMES || isLauncher(root, it) }.take(12)
        if (cache != null) runCatching { cache.parentFile?.mkdirs(); cache.writeText(saveCache(infos.values)) }
        return Index(root.name, files, langs, build, entries, infos)
    }

    private fun isLauncher(root: File, rel: String): Boolean {
        if (!rel.endsWith("AndroidManifest.xml")) return false
        return runCatching { File(root, rel).readText().contains("android.intent.category.LAUNCHER") }.getOrDefault(false)
    }

    fun saveCache(infos: Collection<FileInfo>): String = JSONObject().put("v", 1).put("files", org.json.JSONArray().apply {
        for (i in infos) put(JSONObject().put("p", i.path).put("s", i.size).put("m", i.mtime).put("d", i.summary)
            .put("y", i.symbols.joinToString(";") { "${it.kind},${it.name},${it.line}" }))
    }).toString()

    fun loadCache(json: String): List<FileInfo> {
        val a = JSONObject(json).optJSONArray("files") ?: return emptyList()
        return (0 until a.length()).mapNotNull { k ->
            val o = a.optJSONObject(k) ?: return@mapNotNull null
            val sy = o.optString("y").split(';').filter { it.isNotBlank() }.mapNotNull { s ->
                val p = s.split(','); if (p.size < 3) null else Symbol(p[0], p[1], p[2].toIntOrNull() ?: 0)
            }
            FileInfo(o.optString("p"), o.optLong("s"), o.optLong("m"), o.optString("d"), sy)
        }
    }

    /**
     * The block for the system prompt, at most [maxChars] (≈ maxChars/3 tokens): languages, build files, entry points, a
     * folder tree with file counts, then one line per file (summary) in importance order until the budget is used; the
     * rest is named by folder so the model knows to use search_code / list_dir.
     */
    fun block(ix: Index, maxChars: Int = 3600): String {
        val sb = StringBuilder()
        sb.append("PROJECT ").append(ix.root).append(": ").append(ix.files.size).append(" files")
        if (ix.langs.isNotEmpty()) sb.append("; languages ").append(ix.langs.take(5).joinToString(", ") { "${it.first} ${it.second}" })
        sb.append('\n')
        if (ix.buildFiles.isNotEmpty()) sb.append("build files: ").append(ix.buildFiles.take(8).joinToString(", ")).append('\n')
        if (ix.entryPoints.isNotEmpty()) sb.append("entry points: ").append(ix.entryPoints.take(6).joinToString(", ")).append('\n')
        val dirs = ix.files.map { it.substringBeforeLast('/', ".") }.groupingBy { it }.eachCount()
        val top = dirs.entries.sortedByDescending { it.value }.take(14).sortedBy { it.key }
        sb.append("folders: ").append(top.joinToString(", ") { "${it.key}/ (${it.value})" }).append('\n')
        sb.append("files (path — what it is):\n")
        val order = ix.files.sortedWith(compareBy({ rank(it, ix) }, { it.count { c -> c == '/' } }, { it }))
        var shown = 0
        for (p in order) {
            val line = p + " — " + (ix.infos[p]?.summary ?: if (ProjectFiles.binaryName(p)) "binary" else "")
            if (sb.length + line.length + 60 > maxChars) break
            sb.append(line.trimEnd(' ', '—')).append('\n'); shown++
        }
        if (shown < ix.files.size) sb.append("… ").append(ix.files.size - shown).append(" more files (use list_dir / search_code)\n")
        return sb.toString()
    }

    private fun rank(p: String, ix: Index): Int {
        val base = p.substringAfterLast('/')
        return when {
            base.startsWith("README", true) -> 0
            p in ix.buildFiles -> 1
            p in ix.entryPoints -> 2
            lang(p) != null && lang(p) != "Markdown" && lang(p) != "XML" && !p.contains("/test", true) -> 3
            p.contains("/res/") || ProjectFiles.binaryName(p) -> 6
            p.contains("/test", true) -> 5
            else -> 4
        }
    }

    /** Symbol list (`path:line kind name`) for the files whose name or symbols contain [query] (blank = all), capped. */
    fun symbolList(ix: Index, query: String = "", max: Int = 120): String {
        val q = query.trim().lowercase(Locale.ROOT)
        val out = ArrayList<String>()
        for ((p, i) in ix.infos) for (s in i.symbols) {
            if (q.isNotEmpty() && !s.name.lowercase(Locale.ROOT).contains(q) && !p.lowercase(Locale.ROOT).contains(q)) continue
            out += "$p:${s.line} ${s.kind} ${s.name}"
            if (out.size >= max) return out.joinToString("\n") + "\n… (more; narrow the query)"
        }
        return if (out.isEmpty()) "(no symbols)" else out.joinToString("\n")
    }
}

/** search_code: grep (plain text or regex) over the project's text files. */
object CodeSearch {
    data class Hit(val path: String, val line: Int, val text: String)

    fun search(root: File, query: String, regex: Boolean = false, glob: String = "", ignoreCase: Boolean = true, max: Int = 80): Pair<List<Hit>, Boolean> {
        if (query.isEmpty()) return emptyList<Hit>() to false
        val re = try {
            if (regex) Regex(query, if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet())
            else Regex(Regex.escape(query), if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet())
        } catch (e: Exception) { throw IllegalArgumentException("bad regex: ${e.message}") }
        val g = globRegex(glob)
        val out = ArrayList<Hit>()
        for (rel in ProjectFiles.walk(root)) {
            if (g != null && !g.matches(rel) && !g.matches(rel.substringAfterLast('/'))) continue
            val f = File(root, rel)
            if (!ProjectFiles.isText(f)) continue
            var n = 0
            runCatching {
                f.bufferedReader().useLines { seq ->
                    for (l in seq) {
                        n++
                        if (l.length > 2000) continue
                        if (re.containsMatchIn(l)) { out += Hit(rel, n, l.trim().take(200)); if (out.size >= max) return out to true }
                    }
                }
            }
        }
        return out to false
    }

    /** `*.kt`, `src/**/*.java`, `*.{kt,java}` → regex (null for blank). */
    fun globRegex(glob: String): Regex? {
        val gl = glob.trim(); if (gl.isEmpty()) return null
        val sb = StringBuilder(); var i = 0; var brace = false
        while (i < gl.length) {
            val c = gl[i]
            when {
                c == '*' && i + 1 < gl.length && gl[i + 1] == '*' -> { sb.append(".*"); i++; if (i + 1 < gl.length && gl[i + 1] == '/') i++ }
                c == '*' -> sb.append("[^/]*")
                c == '?' -> sb.append("[^/]")
                c == '{' -> { sb.append("(?:"); brace = true }
                c == '}' && brace -> { sb.append(")"); brace = false }
                c == ',' && brace -> sb.append("|")
                else -> sb.append(Regex.escape(c.toString()))
            }
            i++
        }
        return Regex(sb.toString())
    }

    fun format(hits: List<Hit>, more: Boolean): String =
        if (hits.isEmpty()) "(no matches)" else hits.joinToString("\n") { "${it.path}:${it.line}: ${it.text}" } + if (more) "\n… more matches; narrow the query or add glob" else ""
}
