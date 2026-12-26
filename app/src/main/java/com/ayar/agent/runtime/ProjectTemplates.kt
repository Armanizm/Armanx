package com.ayar.agent.runtime

/**
 * 2.5 «قالب آماده»: ready-made starting points for a new project in the built-in Linux.
 *
 * Template files ship as APK assets under `assets/templates/<id>/` (listed in `files.txt`, because aapt drops files
 * whose names start with a dot and folders that start with `_`). A line `@<other>/<path>` takes `<path>` from template
 * `<other>` (2.6: the Android variants reuse the base template's wrapper jar and build scripts instead of copies). Text files get `{{APP_NAME}}`, `{{PROJECT}}`,
 * `{{PACKAGE}}` replaced; the path segment `PKGPATH` becomes the package as folders. README.md is an asset;
 * AGENTS.md, .gitignore and the template marker are written by [plan]. Everything here is pure (unit-tested);
 * the screen writes the planned files into the rootfs and runs `git init` + the first commit inside Linux.
 */
enum class ProjectTemplate(val id: String, val family: Family) {
    EMPTY("empty", Family.EMPTY),
    ANDROID("android", Family.ANDROID),
    // 2.6: three more Android starting points (share the Gradle/wrapper/build files of «android» via `@android/` lines)
    ANDROID_TABS("android-tabs", Family.ANDROID),
    ANDROID_NOTES("android-notes", Family.ANDROID),
    ANDROID_SETTINGS("android-settings", Family.ANDROID),
    WEB("web", Family.WEB),
    WEB_GAME("web-game", Family.WEB), // 2.6
    PYTHON("python", Family.PYTHON),
    // 3.9 «یادگیری»: a course folder with SenPai Academy's teaching instructions (Apache-2.0); the agent becomes a tutor
    ACADEMY("academy", Family.LEARN);

    /** How a template is built and run: decides package box, .gitignore, local.properties and «اجرای سریع». */
    enum class Family { EMPTY, ANDROID, WEB, PYTHON, LEARN }

    val isAndroid: Boolean get() = family == Family.ANDROID

    companion object {
        fun byId(id: String?): ProjectTemplate? = entries.firstOrNull { it.id == id?.trim() }
    }
}

object ProjectTemplates {
    /** One-line file in the project root naming its template (lets «اجرای سریع» find the right command later). */
    const val MARKER = ".armanx-template"
    const val ASSET_DIR = "templates"
    const val INDEX = "files.txt"
    const val PKG_SEGMENT = "PKGPATH"
    const val DEFAULT_PACKAGE_PREFIX = "com.example"

    enum class NameProblem { EMPTY, TOO_LONG, BAD_CHARS, RESERVED, EXISTS }

    /** Names in /root/projects that belong to the app (shared folder, APK output, global agent guide). */
    private val RESERVED = setOf("shared", "apk-out", "agents.md")

    /**
     * Safe folder name for a new project: letters (any script) or digits, `-`, `_`, `.`; not starting with `.` or `-`;
     * ≤ 64 chars; not a reserved name; no clash (case-insensitive) with anything already in /root/projects.
     */
    fun checkName(raw: String, existing: Collection<String>): NameProblem? {
        val n = raw.trim()
        if (n.isEmpty()) return NameProblem.EMPTY
        if (n.length > 64) return NameProblem.TOO_LONG
        if (n.startsWith(".") || n.startsWith("-") || !n.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' })
            return NameProblem.BAD_CHARS
        if (n.lowercase() in RESERVED) return NameProblem.RESERVED
        if (existing.any { it.equals(n, ignoreCase = true) }) return NameProblem.EXISTS
        return null
    }

    private val JAVA_KEYWORDS = setOf(
        "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue",
        "default", "do", "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if",
        "implements", "import", "instanceof", "int", "interface", "long", "native", "new", "package", "private",
        "protected", "public", "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
        "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false", "null",
        // Kotlin hard keywords
        "as", "fun", "in", "is", "object", "typealias", "typeof", "val", "var", "when",
    )

    private val SEGMENT = Regex("[a-z][a-z0-9_]*")

    /** Android application id / Kotlin package: ≥ 2 lowercase ASCII segments, no keywords, ≤ 100 chars. */
    fun validPackage(p: String): Boolean {
        val s = p.trim()
        if (s.isEmpty() || s.length > 100) return false
        val parts = s.split('.')
        return parts.size >= 2 && parts.all { SEGMENT.matches(it) && it !in JAVA_KEYWORDS }
    }

    /**
     * Package derived from the project name: ASCII letters and digits only, lowercase (`My-Notes_2` →
     * `com.example.mynotes2`). A name with no ASCII letters (e.g. Persian) gets `com.example.app`; one that would
     * start with a digit or be a keyword gets an `app` prefix.
     */
    fun derivePackage(name: String): String {
        var seg = name.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }
        if (seg.none { it in 'a'..'z' }) seg = "app" + seg
        if (seg.first() in '0'..'9' || seg in JAVA_KEYWORDS) seg = "app$seg"
        return "$DEFAULT_PACKAGE_PREFIX.${seg.take(40)}"
    }

    /** `{{KEY}}` → value, for every key in [vars]. Unknown placeholders stay as they are. */
    fun expand(text: String, vars: Map<String, String>): String {
        var out = text
        for ((k, v) in vars) out = out.replace("{{$k}}", v)
        return out
    }

    fun vars(name: String, pkg: String?): Map<String, String> = buildMap {
        put("APP_NAME", name.trim())
        put("PROJECT", name.trim())
        if (pkg != null) put("PACKAGE", pkg.trim())
    }

    /** Template-relative path → project-relative path (`PKGPATH` → `com/example/app`). */
    fun targetPath(path: String, pkg: String?): String =
        path.split('/').joinToString("/") { if (it == PKG_SEGMENT && pkg != null) pkg.trim().replace('.', '/') else it }

    private val BINARY_EXT = setOf("jar", "png", "webp", "jpg", "ico", "woff", "woff2")
    fun isBinary(path: String) = path.substringAfterLast('.', "").lowercase() in BINARY_EXT
    private val EXECUTABLE = setOf("gradlew", "build-apk.sh", "run.sh")
    fun isExecutable(path: String) = path.substringAfterLast('/') in EXECUTABLE

    data class OutFile(val path: String, val bytes: ByteArray, val executable: Boolean = false) {
        val text: String get() = String(bytes, Charsets.UTF_8)
        override fun equals(other: Any?) = other is OutFile && other.path == path && other.bytes.contentEquals(bytes) && other.executable == executable
        override fun hashCode() = path.hashCode()
    }

    /** Entries of a template's `files.txt` (blank lines and `#` comments skipped). */
    fun parseIndex(index: String): List<String> =
        index.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

    /**
     * Where an index line's bytes come from (path inside `templates/`) and where they go in the project.
     * `@<id>/<path>` = shared file of another template; anything else is the template's own file.
     */
    fun source(t: ProjectTemplate, line: String): Pair<String, String> {
        if (!line.startsWith("@")) return "${t.id}/$line" to line
        val other = line.drop(1).substringBefore('/')
        val rest = line.substringAfter('/', "")
        require(ProjectTemplate.byId(other).let { it != null && it != ProjectTemplate.EMPTY && it != t } && rest.isNotEmpty()) { "bad shared line $line" }
        return "$other/$rest" to rest
    }

    /**
     * Every file of a new project from template [t] (not [ProjectTemplate.EMPTY]). [read] returns an asset's bytes by
     * its path inside `templates/` (e.g. `web/index.html`). Android also gets `local.properties` pointing at the in-app SDK.
     */
    fun plan(t: ProjectTemplate, name: String, pkg: String?, read: (String) -> ByteArray): List<OutFile> {
        require(t != ProjectTemplate.EMPTY) { "empty has no files" }
        require(checkName(name, emptyList()) == null) { "bad name" }
        val p = if (t.isAndroid) requireNotNull(pkg?.trim()?.takeIf { validPackage(it) }) { "bad package" } else null
        val v = vars(name, p)
        val files = ArrayList<OutFile>()
        for (line in parseIndex(String(read("${t.id}/$INDEX"), Charsets.UTF_8))) {
            val (src, dest) = source(t, line)
            val raw = read(src)
            val bytes = if (isBinary(dest)) raw else expand(String(raw, Charsets.UTF_8), v).toByteArray(Charsets.UTF_8)
            files += OutFile(targetPath(dest, p), bytes, isExecutable(dest))
        }
        // 3.9: the academy ships its own AGENTS.md (the tutor's instructions); never overwrite it
        if (t.family != ProjectTemplate.Family.LEARN) files += OutFile("AGENTS.md", agentsMd(t, name.trim(), p).toByteArray())
        files += OutFile(".gitignore", gitignore(t).toByteArray())
        files += OutFile(MARKER, (t.id + "\n").toByteArray())
        if (t.isAndroid) files += OutFile("local.properties", "sdk.dir=${Toolchain.SDK}\n".toByteArray())
        return files
    }

    fun gitignore(t: ProjectTemplate): String = when (t.family) {
        ProjectTemplate.Family.ANDROID -> "*.iml\n.gradle/\n.kotlin/\n/local.properties\n/build/\n/app/build/\n/captures/\n.idea/\n*.apk\n*.aab\n*.jks\n*.keystore\n"
        ProjectTemplate.Family.PYTHON -> "__pycache__/\n*.py[cod]\n.venv/\nvenv/\n.pytest_cache/\n*.egg-info/\ndist/\nbuild/\n"
        ProjectTemplate.Family.WEB -> ".DS_Store\nnode_modules/\ndist/\n*.log\n"
        ProjectTemplate.Family.EMPTY -> ""
        ProjectTemplate.Family.LEARN -> ".obsidian/workspace*.json\n.trash/\n"
    }

    /** Per-project guide for the agent: what this project is and exactly how to build, run and test it here. */
    fun agentsMd(t: ProjectTemplate, name: String, pkg: String?): String = buildString {
        appendLine("# $name")
        appendLine()
        appendLine("## Project type (created from the Armanx «${t.id}» template)")
        appendLine()
        when (t.family) {
            ProjectTemplate.Family.ANDROID -> {
                appendLine(ANDROID_INTRO.getValue(t))
                appendLine("Package / applicationId: `$pkg`. UI strings are Persian in `app/src/main/res/values/strings.xml`;")
                appendLine("the layout is RTL-ready (`android:supportsRtl=\"true\"`, start/end instead of left/right) — keep it that way.")
                appendLine()
                appendLine("Versions (match the phone's in-app toolchain; do not upgrade): Gradle ${Toolchain.GRADLE_VERSION} (wrapper),")
                appendLine("Android Gradle Plugin $AGP_VERSION, Kotlin $KOTLIN_VERSION, compileSdk 35, targetSdk 35, minSdk 24,")
                appendLine("`buildToolsVersion \"${Toolchain.BUILD_TOOLS_VERSION}\"`, JDK 17. ${ANDROID_DEPS.getValue(t)}")
                appendLine("No kapt/KSP or other annotation processors: they slow the phone build down and need extra downloads.")
                appendLine()
                appendLine("## Structure")
                appendLine()
                val src = "app/src/main/java/${pkg?.replace('.', '/')}"
                for (line in ANDROID_FILES.getValue(t)) appendLine("- " + line.replace("SRC", src))
                appendLine()
                appendLine("## Build / run / test")
                appendLine()
                appendLine("- Build the debug APK: `./build-apk.sh` (runs `./gradlew assembleDebug --console=plain` and copies the APK to")
                appendLine("  `${SharedLayout.GUEST_APKS}/$name-debug.apk`, i.e. the phone's Download/Armanx/APKs, or `${Toolchain.LOCAL_APK_DIR}/`).")
                appendLine("- The user installs it from Armanx «APKهای ساخته‌شده» (Built APKs; link: armanx://open/apk). There is no emulator or device: you cannot run the app.")
                appendLine("- Unit tests: `./gradlew testDebugUnitTest --console=plain` (add JUnit to the build file when you write some).")
                appendLine("- Needs the APK toolchain (Armanx › Settings › Advanced › APK build tools; link: armanx://open/toolchain). First build downloads dependencies (5–15 min).")
                appendLine("- If Gradle dies (\"Daemon disappeared\", OutOfMemory): `./gradlew --stop` and retry.")
            }
            ProjectTemplate.Family.WEB -> {
                if (t == ProjectTemplate.WEB_GAME) {
                    appendLine("Static browser game (snake), played by touch (swipe or the on-screen arrows) or the keyboard: `index.html`,")
                    appendLine("`style.css`, `game.js` (game loop on a `<canvas>`, score, best score in `localStorage` key `$name.best`).")
                } else {
                    appendLine("Static website: `index.html`, `style.css`, `app.js`.")
                }
                appendLine("No build step, no npm, no CDN: everything must work offline.")
                appendLine("Persian, right-to-left (`<html lang=\"fa\" dir=\"rtl\">`); font stack starts with Vazirmatn and falls back to system fonts.")
                if (t == ProjectTemplate.WEB_GAME) appendLine("Keep it playable on a phone screen: touch controls, `touch-action: none` on the board, no hover-only UI.")
                appendLine()
                appendLine("## Build / run / test")
                appendLine()
                appendLine("- Run: `python3 -m http.server 8080 --bind 127.0.0.1` in this folder, then open http://127.0.0.1:8080")
                appendLine("  (install python3 first if missing: `apt-get install -y python3`). Use a port above 1024.")
                appendLine("- No test framework; check pages by fetching them (`curl -s http://127.0.0.1:8080/`) and keep HTML valid.")
                if (t == ProjectTemplate.WEB_GAME) appendLine("- Logic that can be checked without a browser (collisions, food placement) lives in plain functions at the top of `game.js`.")
            }
            ProjectTemplate.Family.PYTHON -> {
                appendLine("Small Python 3 command-line program: `main.py` (entry point, argparse), `test_main.py` (unittest),")
                appendLine("`requirements.txt` (empty for now; standard library only). Runs with `python3` of the Ubuntu system.")
                appendLine()
                appendLine("## Build / run / test")
                appendLine()
                appendLine("- Run: `python3 main.py` (help: `python3 main.py --help`). Install python3 if missing: `apt-get install -y python3`.")
                appendLine("- Test: `python3 -m unittest -v`.")
                appendLine("- Dependencies: add them to `requirements.txt`, then `python3 -m venv .venv && . .venv/bin/activate && pip install -r requirements.txt`")
                appendLine("  (`apt-get install -y python3-venv` first). Never `pip install` into the system Python.")
            }
            ProjectTemplate.Family.EMPTY -> appendLine("Empty project.")
            ProjectTemplate.Family.LEARN -> appendLine("Learning course (SenPai Academy). Follow AGENTS.md.")
        }
        appendLine()
        appendLine("## Notes")
        appendLine()
        appendLine("- README.md is in Persian for the user; keep it up to date when you change how to run or build.")
        appendLine("- This is a git repository; commit meaningful steps. The user reviews your changes in Armanx before accepting them.")
    }

    private val ANDROID_INTRO = mapOf(
        ProjectTemplate.ANDROID to "Minimal Android app in Kotlin with Android Views + AppCompat (no Jetpack Compose).",
        ProjectTemplate.ANDROID_TABS to "Android app in Kotlin with Android Views + AppCompat (no Jetpack Compose): a toolbar and a bottom navigation\n" +
            "bar switching three Fragments (Home, List with search, About) with the plain FragmentManager (no Navigation component).",
        ProjectTemplate.ANDROID_NOTES to "Notes / to-do Android app in Kotlin with Android Views + AppCompat (no Jetpack Compose): a RecyclerView list stored\n" +
            "in a local SQLite database (plain `SQLiteOpenHelper`, no Room). Add, edit, mark done, delete (swipe or long-press, with confirm).",
        ProjectTemplate.ANDROID_SETTINGS to "Android app in Kotlin with Android Views + AppCompat (no Jetpack Compose) and a settings screen (AndroidX Preference):\n" +
            "theme light/dark/system applied with `AppCompatDelegate.setDefaultNightMode` (in `App.onCreate` and on change), a name and a text size.",
    )

    private const val DEPS_BASE = "Dependencies: androidx.appcompat"
    private val ANDROID_DEPS = mapOf(
        ProjectTemplate.ANDROID to "Only dependency: androidx.appcompat.",
        ProjectTemplate.ANDROID_TABS to "$DEPS_BASE, com.google.android.material (BottomNavigationView, MaterialToolbar).",
        ProjectTemplate.ANDROID_NOTES to "$DEPS_BASE, androidx.recyclerview, com.google.android.material (FAB, dialogs).",
        ProjectTemplate.ANDROID_SETTINGS to "$DEPS_BASE, com.google.android.material, androidx.preference:preference-ktx.",
    )

    private val ANDROID_FILES = mapOf(
        ProjectTemplate.ANDROID to listOf("`SRC/MainActivity.kt` — the only screen", "`app/src/main/res/layout/activity_main.xml` — its layout"),
        ProjectTemplate.ANDROID_TABS to listOf(
            "`SRC/MainActivity.kt` — toolbar + bottom navigation; shows one Fragment at a time (tags `home`, `list`, `about`, kept on rotation)",
            "`SRC/HomeFragment.kt`, `SRC/ListFragment.kt` (search box filtering a simple list), `SRC/AboutFragment.kt`",
            "`app/src/main/res/menu/bottom_nav.xml` — the three tabs; `res/drawable/ic_tab_*.xml` — their icons",
            "`app/src/main/res/layout/` — `activity_main.xml` and one `fragment_*.xml` per screen"),
        ProjectTemplate.ANDROID_NOTES to listOf(
            "`SRC/NotesDb.kt` — `SQLiteOpenHelper` (table `notes`: id, text, done, created); bump `VERSION` and migrate in `onUpgrade` when the schema changes",
            "`SRC/NotesAdapter.kt` — RecyclerView adapter (`ListAdapter` + DiffUtil)",
            "`SRC/MainActivity.kt` — list, empty-state text, FAB to add, tap to edit, checkbox for done, swipe or long-press to delete (with confirm)",
            "`app/src/main/res/layout/` — `activity_main.xml`, `item_note.xml`, `dialog_note.xml`",
            "Database work is small and runs on the main thread for simplicity; move it to a background thread if lists grow large."),
        ProjectTemplate.ANDROID_SETTINGS to listOf(
            "`SRC/App.kt` — `Application` that applies the saved theme before any screen opens",
            "`SRC/Prefs.kt` — keys and helpers (`theme`: light/dark/system, `name`, `text_size`)",
            "`SRC/MainActivity.kt` — greeting that uses the name and text size; toolbar menu opens the settings",
            "`SRC/SettingsActivity.kt` + `SettingsFragment` — `PreferenceFragmentCompat` from `app/src/main/res/xml/preferences.xml`",
            "`app/src/main/res/values/themes.xml` — `Theme.Material3.DayNight.NoActionBar` based theme (dark colours come from DayNight)"),
    )

    /** Command typed into a new terminal tab by «اجرای سریع» (null: nothing cheap to run). [port] only for web. */
    fun quickRunCommand(t: ProjectTemplate, port: Int = 8080): String? = when (t.family) {
        ProjectTemplate.Family.ANDROID -> "./build-apk.sh"
        ProjectTemplate.Family.PYTHON -> "$ENSURE_PYTHON && python3 main.py"
        ProjectTemplate.Family.WEB -> {
            require(port in 1025..65535) { "port" }
            "$ENSURE_PYTHON && python3 -m http.server $port --bind 127.0.0.1"
        }
        ProjectTemplate.Family.EMPTY -> null
        ProjectTemplate.Family.LEARN -> null
    }

    /** python3 is not in the base system; the first quick run installs it (about 30 MB). */
    const val ENSURE_PYTHON = "{ command -v python3 >/dev/null || { apt-get update && apt-get install -y --no-install-recommends python3; }; }"

    /** git init + first commit inside Linux; silently skipped when git is missing. Run in the project folder. */
    fun gitInitCommand(dir: String): String =
        "cd ${GuestSetup.q(dir)} && if command -v git >/dev/null 2>&1; then git init -q && git add -A && " +
            "git -c user.name=Armanx -c user.email=armanx@localhost commit -q -m 'پروژهٔ تازه از قالب آرمانکس' >/dev/null 2>&1 || true; fi; echo OK"

    /**
     * Writes [files] into the new folder [dir] (which must not exist yet). Paths with `..`, absolute paths or empty
     * segments are refused. On any failure the half-written folder is removed.
     */
    fun writeTo(dir: java.io.File, files: List<OutFile>) {
        if (dir.exists()) throw java.io.IOException("exists: ${dir.name}")
        for (f in files) require(f.path.isNotEmpty() && !f.path.startsWith("/") && f.path.split('/').none { it.isEmpty() || it == "." || it == ".." }) { "bad path ${f.path}" }
        try {
            dir.mkdirs() || throw java.io.IOException("mkdir ${dir.name}")
            for (f in files) {
                val out = java.io.File(dir, f.path)
                out.parentFile?.mkdirs()
                out.writeBytes(f.bytes)
                if (f.executable) out.setExecutable(true, false)
            }
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
    }

    /** Template of an existing project folder (its marker file), or null. */
    fun detect(dir: java.io.File): ProjectTemplate? =
        runCatching { java.io.File(dir, MARKER).takeIf { it.isFile && it.length() < 64 }?.readText() }.getOrNull()
            ?.let { ProjectTemplate.byId(it) }?.takeIf { it != ProjectTemplate.EMPTY }

    const val AGP_VERSION = "8.7.3"
    const val KOTLIN_VERSION = "2.0.21"
}
