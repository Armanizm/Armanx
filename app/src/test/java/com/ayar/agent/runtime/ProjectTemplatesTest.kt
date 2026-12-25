package com.ayar.agent.runtime

import com.ayar.agent.runtime.ProjectTemplates.NameProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 2.5 «قالب آماده»: name checks, package derivation, expansion of the shipped assets, AGENTS.md content. */
class ProjectTemplatesTest {
    private val assets = File("src/main/assets/templates")
    private val reader: (String) -> ByteArray = { File(assets, it).readBytes() } // 2.6: path inside templates/
    private fun plan(t: ProjectTemplate, name: String = "notes", pkg: String? = "com.example.notes") =
        ProjectTemplates.plan(t, name, if (t.isAndroid) pkg else null, reader)

    // ------------------------------------------------------------ name validation

    @Test fun goodNames() {
        for (n in listOf("notes", "my-app", "my_app2", "v1.0", "یادداشت", "app٢", "A")) assertNull(n, ProjectTemplates.checkName(n, emptyList()))
        assertNull(ProjectTemplates.checkName("  notes  ", emptyList())) // trimmed
    }

    @Test fun badNames() {
        assertEquals(NameProblem.EMPTY, ProjectTemplates.checkName("   ", emptyList()))
        assertEquals(NameProblem.TOO_LONG, ProjectTemplates.checkName("a".repeat(65), emptyList()))
        assertNull(ProjectTemplates.checkName("a".repeat(64), emptyList()))
        for (n in listOf("my app", "a/b", "..", ".hidden", "-rf", "a\\b", "a'b", "a\$b", "a;b", "a\u0000b", "a*b", "پروژه من"))
            assertEquals(n, NameProblem.BAD_CHARS, ProjectTemplates.checkName(n, emptyList()))
        for (n in listOf("shared", "SHARED", "apk-out", "AGENTS.md"))
            assertEquals(n, NameProblem.RESERVED, ProjectTemplates.checkName(n, emptyList()))
    }

    @Test fun clashIsCaseInsensitive() {
        val existing = listOf("Notes", "game")
        assertEquals(NameProblem.EXISTS, ProjectTemplates.checkName("notes", existing))
        assertEquals(NameProblem.EXISTS, ProjectTemplates.checkName("game", existing))
        assertNull(ProjectTemplates.checkName("game2", existing))
    }

    @Test fun templateNamesAreAlsoValidForTheOldDialog() {
        for (n in listOf("notes", "my-app", "یادداشت")) assertTrue(GuestSetup.validProjectName(n))
    }

    // ------------------------------------------------------------ package derivation

    @Test fun derivePackage() {
        assertEquals("com.example.notes", ProjectTemplates.derivePackage("notes"))
        assertEquals("com.example.mynotes2", ProjectTemplates.derivePackage("My-Notes_2"))
        assertEquals("com.example.app", ProjectTemplates.derivePackage("یادداشت"))
        assertEquals("com.example.app2", ProjectTemplates.derivePackage("یادداشت2"))
        assertEquals("com.example.app2048", ProjectTemplates.derivePackage("2048"))
        assertEquals("com.example.app2048game", ProjectTemplates.derivePackage("2048-game"))
        assertEquals("com.example.appclass", ProjectTemplates.derivePackage("class"))
        assertEquals("com.example.appfun", ProjectTemplates.derivePackage("Fun"))
        assertEquals("com.example.v10", ProjectTemplates.derivePackage("v1.0"))
        assertEquals(40, ProjectTemplates.derivePackage("a".repeat(64)).removePrefix("com.example.").length)
    }

    @Test fun derivedPackagesAreAlwaysValid() {
        val names = listOf("notes", "My-Notes_2", "یادداشت", "2048", "class", "x", "Z9", "a.b.c", "___", "۱۲۳", "in", "is", "val", "a".repeat(64))
        for (n in names) assertTrue(n, ProjectTemplates.validPackage(ProjectTemplates.derivePackage(n)))
    }

    @Test fun validPackage() {
        for (p in listOf("com.example.app", "ir.ali.notes_2", "a.b")) assertTrue(p, ProjectTemplates.validPackage(p))
        for (p in listOf("", "app", "com.example.", ".com.x", "com..x", "Com.example.app", "com.example.2app", "com.class.app",
                "com.example.my-app", "com.example.یادداشت", "com.example.fun", "a." + "b".repeat(100)))
            assertFalse(p, ProjectTemplates.validPackage(p))
    }

    // ------------------------------------------------------------ template expansion

    @Test fun expandReplacesKnownPlaceholdersOnly() {
        val v = ProjectTemplates.vars("notes", "com.example.notes")
        assertEquals("notes / com.example.notes / {{OTHER}}", ProjectTemplates.expand("{{APP_NAME}} / {{PACKAGE}} / {{OTHER}}", v))
        assertEquals("com/example/notes/MainActivity.kt", ProjectTemplates.targetPath("PKGPATH/MainActivity.kt", "com.example.notes"))
        assertEquals("app/src/main/java/a/b/X.kt", ProjectTemplates.targetPath("app/src/main/java/PKGPATH/X.kt", "a.b"))
    }

    @Test fun indexListsEveryAssetAndNothingElse() {
        for (t in ProjectTemplate.entries.filter { it != ProjectTemplate.EMPTY }) {
            val dir = File(assets, t.id)
            val lines = ProjectTemplates.parseIndex(File(dir, ProjectTemplates.INDEX).readText())
            val listed = lines.filter { !it.startsWith("@") }.toSet()
            // 2.6: shared lines point at an existing file of another template, and no target is listed twice
            for (l in lines.filter { it.startsWith("@") }) assertTrue(l, File(assets, ProjectTemplates.source(t, l).first).isFile)
            val targets = lines.map { ProjectTemplates.source(t, it).second }
            assertEquals(t.id, targets.size, targets.toSet().size)
            val onDisk = dir.walk().filter { it.isFile && it.name != ProjectTemplates.INDEX }.map { it.relativeTo(dir).path }.toSet()
            assertEquals(t.id, onDisk, listed)
            // aapt drops dot-files and `_`-folders from assets: none may be needed
            assertTrue(t.id, targets.none { p -> p.split('/').any { it.startsWith(".") || it.startsWith("_") } })
            assertTrue(t.id, listed.contains("README.md"))
        }
    }

    @Test fun androidPlan() {
        val files = plan(ProjectTemplate.ANDROID, "notes", "ir.ali.notes").associateBy { it.path }
        val act = files["app/src/main/java/ir/ali/notes/MainActivity.kt"]
        assertNotNull(files.keys.toString(), act)
        assertTrue(act!!.text.startsWith("package ir.ali.notes\n"))
        val gradle = files.getValue("app/build.gradle").text
        assertTrue(gradle.contains("namespace 'ir.ali.notes'") && gradle.contains("applicationId 'ir.ali.notes'"))
        assertTrue(gradle.contains("buildToolsVersion '${Toolchain.BUILD_TOOLS_VERSION}'"))
        assertTrue(gradle.contains("compileSdk 35") && gradle.contains("targetSdk 35"))
        assertFalse("no Compose", gradle.contains("compose"))
        val root = files.getValue("build.gradle").text
        assertTrue(root.contains("'com.android.application' version '${ProjectTemplates.AGP_VERSION}'"))
        assertTrue(root.contains("'org.jetbrains.kotlin.android' version '${ProjectTemplates.KOTLIN_VERSION}'"))
        assertTrue(files.getValue("gradle/wrapper/gradle-wrapper.properties").text.contains("gradle-${Toolchain.GRADLE_VERSION}-bin.zip"))
        // wrapper URL must be the official one, so the toolchain's pre-cached distribution is reused
        assertTrue(files.getValue("gradle/wrapper/gradle-wrapper.properties").text.contains(Toolchain.GRADLE_DIST_URL.replace("https:", "https\\:")))
        assertTrue(files.getValue("settings.gradle").text.contains("rootProject.name = 'notes'"))
        assertTrue(files.getValue("app/src/main/res/values/strings.xml").text.contains("<string name=\"app_name\">notes</string>"))
        assertTrue(files.getValue("app/src/main/AndroidManifest.xml").text.contains("android:supportsRtl=\"true\""))
        val layout = files.getValue("app/src/main/res/layout/activity_main.xml").text
        assertFalse("RTL-ready layout", Regex("Left|Right").containsMatchIn(layout))
        assertEquals("sdk.dir=${Toolchain.SDK}\n", files.getValue("local.properties").text)
        assertTrue(files.getValue("gradlew").executable && files.getValue("build-apk.sh").executable)
        val build = files.getValue("build-apk.sh").text
        assertTrue(build.contains("assembleDebug") && build.contains("/root/armanx/APKs") && build.contains("notes-debug.apk"))
        // the wrapper jar is copied byte for byte
        assertTrue(files.getValue("gradle/wrapper/gradle-wrapper.jar").bytes.contentEquals(File(assets, "android/gradle/wrapper/gradle-wrapper.jar").readBytes()))
        for (f in files.values.filter { !ProjectTemplates.isBinary(it.path) }) assertFalse(f.path, f.text.contains("{{"))
        assertEquals("android\n", files.getValue(ProjectTemplates.MARKER).text)
        assertTrue(files.getValue(".gitignore").text.contains("/local.properties"))
    }

    @Test fun androidNeedsAValidPackage() {
        for (p in listOf(null, "", "notes", "com.example.My-App")) {
            try { plan(ProjectTemplate.ANDROID, "notes", p); fail("accepted $p") } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun badNameIsRefused() {
        try { plan(ProjectTemplate.WEB, "../x", null); fail() } catch (_: IllegalArgumentException) { }
        try { ProjectTemplates.plan(ProjectTemplate.EMPTY, "x", null) { ByteArray(0) }; fail() } catch (_: IllegalArgumentException) { }
    }

    @Test fun webAndPythonPlans() {
        val web = plan(ProjectTemplate.WEB, "site", null).associateBy { it.path }
        assertEquals(setOf("README.md", "app.js", "index.html", "style.css", "AGENTS.md", ".gitignore", ProjectTemplates.MARKER), web.keys)
        val html = web.getValue("index.html").text
        assertTrue(html.contains("<html lang=\"fa\" dir=\"rtl\">") && html.contains("<title>site</title>"))
        assertFalse("no CDN / network", Regex("https?://").containsMatchIn(html + web.getValue("style.css").text + web.getValue("app.js").text))
        assertTrue(web.getValue("style.css").text.contains("font-family: Vazirmatn,") && web.getValue("style.css").text.contains("sans-serif"))
        val py = plan(ProjectTemplate.PYTHON, "tool", null).associateBy { it.path }
        assertTrue(py.keys.containsAll(listOf("main.py", "requirements.txt", "README.md", "test_main.py", "AGENTS.md", ".gitignore")))
        assertTrue(py.getValue("main.py").text.contains("tool — برنامهٔ خط فرمان"))
        assertTrue(py.getValue(".gitignore").text.contains("__pycache__/"))
        assertFalse(py.containsKey("local.properties"))
    }

    @Test fun writeToCreatesFilesAndRefusesExistingFolders() {
        val root = Files.createTempDirectory("tpl").toFile()
        val dir = File(root, "notes")
        ProjectTemplates.writeTo(dir, plan(ProjectTemplate.ANDROID))
        assertTrue(File(dir, "app/src/main/java/com/example/notes/MainActivity.kt").isFile)
        assertTrue(File(dir, "gradlew").canExecute())
        assertEquals(ProjectTemplate.ANDROID, ProjectTemplates.detect(dir))
        try { ProjectTemplates.writeTo(dir, plan(ProjectTemplate.WEB)); fail() } catch (_: java.io.IOException) { }
        val bad = File(root, "bad")
        try { ProjectTemplates.writeTo(bad, listOf(ProjectTemplates.OutFile("../escape", ByteArray(1)))); fail() } catch (_: IllegalArgumentException) { }
        assertFalse(bad.exists()); assertFalse(File(root, "escape").exists())
        assertNull(ProjectTemplates.detect(root))
        // also leaves the generated projects for the sandbox build/run checks (build/template-out/<id>)
        val out = File("build/template-out").apply { deleteRecursively(); mkdirs() }
        ProjectTemplates.writeTo(File(out, "android"), plan(ProjectTemplate.ANDROID, "hello-armanx", "com.example.helloarmanx"))
        ProjectTemplates.writeTo(File(out, "web"), plan(ProjectTemplate.WEB, "my-site", null))
        ProjectTemplates.writeTo(File(out, "python"), plan(ProjectTemplate.PYTHON, "my-tool", null))
        // 2.6
        ProjectTemplates.writeTo(File(out, "android-tabs"), plan(ProjectTemplate.ANDROID_TABS, "tabs-demo", "com.example.tabsdemo"))
        ProjectTemplates.writeTo(File(out, "android-notes"), plan(ProjectTemplate.ANDROID_NOTES, "notes-demo", "com.example.notesdemo"))
        ProjectTemplates.writeTo(File(out, "android-settings"), plan(ProjectTemplate.ANDROID_SETTINGS, "settings-demo", "com.example.settingsdemo"))
        ProjectTemplates.writeTo(File(out, "web-game"), plan(ProjectTemplate.WEB_GAME, "snake", null))
    }

    // ------------------------------------------------------------ AGENTS.md

    @Test fun agentsMdTellsTheAgentHowToBuildRunTest() {
        val a = ProjectTemplates.agentsMd(ProjectTemplate.ANDROID, "notes", "com.example.notes")
        assertTrue(a.startsWith("# notes\n"))
        for (s in listOf("Views + AppCompat", "no Jetpack Compose", "`com.example.notes`", "Gradle ${Toolchain.GRADLE_VERSION}",
                "Android Gradle Plugin ${ProjectTemplates.AGP_VERSION}", "Kotlin ${ProjectTemplates.KOTLIN_VERSION}",
                "buildToolsVersion \"${Toolchain.BUILD_TOOLS_VERSION}\"", "JDK 17", "./build-apk.sh", "${SharedLayout.GUEST_APKS}/notes-debug.apk",
                "testDebugUnitTest", "supportsRtl"))
            assertTrue(s, a.contains(s))
        val w = ProjectTemplates.agentsMd(ProjectTemplate.WEB, "site", null)
        for (s in listOf("Static website", "no CDN", "dir=\"rtl\"", "Vazirmatn", "python3 -m http.server")) assertTrue(s, w.contains(s))
        val p = ProjectTemplates.agentsMd(ProjectTemplate.PYTHON, "tool", null)
        for (s in listOf("python3 main.py", "python3 -m unittest", "requirements.txt", "venv")) assertTrue(s, p.contains(s))
        for (x in listOf(a, w, p)) { assertTrue(x.contains("## Build / run / test")); assertTrue(x.contains("git repository")) }
        assertEquals(a, String(plan(ProjectTemplate.ANDROID).first { it.path == "AGENTS.md" }.bytes))
    }

    // ------------------------------------------------------------ quick run / git

    @Test fun quickRunCommands() {
        assertEquals("./build-apk.sh", ProjectTemplates.quickRunCommand(ProjectTemplate.ANDROID))
        assertTrue(ProjectTemplates.quickRunCommand(ProjectTemplate.PYTHON)!!.endsWith("&& python3 main.py"))
        assertTrue(ProjectTemplates.quickRunCommand(ProjectTemplate.WEB, 8123)!!.endsWith("python3 -m http.server 8123 --bind 127.0.0.1"))
        assertNull(ProjectTemplates.quickRunCommand(ProjectTemplate.EMPTY))
        try { ProjectTemplates.quickRunCommand(ProjectTemplate.WEB, 80); fail() } catch (_: IllegalArgumentException) { }
        assertEquals(ProjectTemplate.WEB, ProjectTemplate.byId(" web\n"))
        assertNull(ProjectTemplate.byId("node"))
    }

    @Test fun gitInitIsQuotedAndOptional() {
        val c = ProjectTemplates.gitInitCommand("/root/projects/my app's")
        assertTrue(c.startsWith("cd '/root/projects/my app'\\''s' && if command -v git"))
        assertTrue(c.contains("git init -q") && c.contains("commit -q") && c.endsWith("echo OK"))
    }

    // ------------------------------------------------------------ 2.6: more templates

    private val newAndroid = listOf(ProjectTemplate.ANDROID_TABS, ProjectTemplate.ANDROID_NOTES, ProjectTemplate.ANDROID_SETTINGS)

    @Test fun familiesAndIds() {
        assertEquals(8, ProjectTemplate.entries.size)
        assertEquals(ProjectTemplate.entries.size, ProjectTemplate.entries.map { it.id }.toSet().size)
        assertEquals(listOf(ProjectTemplate.ANDROID) + newAndroid, ProjectTemplate.entries.filter { it.isAndroid })
        assertEquals(listOf(ProjectTemplate.WEB, ProjectTemplate.WEB_GAME), ProjectTemplate.entries.filter { it.family == ProjectTemplate.Family.WEB })
        for (t in ProjectTemplate.entries) assertEquals(t, ProjectTemplate.byId(t.id))
        assertEquals(ProjectTemplate.ANDROID_NOTES, ProjectTemplate.byId("android-notes\n"))
        // every family has a picker section (see NewProjectActivity.SECTIONS)
        assertEquals(ProjectTemplate.Family.entries.toSet(), ProjectTemplate.entries.map { it.family }.toSet())
    }

    @Test fun sharedLinesAreChecked() {
        assertEquals("web-game/index.html" to "index.html", ProjectTemplates.source(ProjectTemplate.WEB_GAME, "index.html"))
        assertEquals("android/gradlew" to "gradlew", ProjectTemplates.source(ProjectTemplate.ANDROID_NOTES, "@android/gradlew"))
        assertEquals("android/gradle/wrapper/gradle-wrapper.jar" to "gradle/wrapper/gradle-wrapper.jar",
            ProjectTemplates.source(ProjectTemplate.ANDROID_TABS, "@android/gradle/wrapper/gradle-wrapper.jar"))
        for (bad in listOf("@node/x", "@empty/x", "@android/", "@android", "@android-notes/README.md"))
            try { ProjectTemplates.source(ProjectTemplate.ANDROID_NOTES, bad); fail(bad) } catch (_: IllegalArgumentException) { }
    }

    @Test fun everyTemplateExpandsCompletely() {
        for (t in ProjectTemplate.entries.filter { it != ProjectTemplate.EMPTY }) {
            val files = plan(t, "demo", "com.example.demo")
            assertEquals(t.id, files.size, files.map { it.path }.toSet().size)
            for (f in files.filter { !ProjectTemplates.isBinary(it.path) }) assertFalse(t.id + ":" + f.path, f.text.contains("{{"))
            assertEquals(t.id + "\n", files.first { it.path == ProjectTemplates.MARKER }.text)
            assertTrue(files.first { it.path == "README.md" }.text.startsWith("# demo\n"))
            assertEquals(t.isAndroid, files.any { it.path == "local.properties" })
            assertEquals(ProjectTemplates.gitignore(t), files.first { it.path == ".gitignore" }.text)
        }
    }

    @Test fun newAndroidTemplatesShareTheToolchainFiles() {
        val base = plan(ProjectTemplate.ANDROID).associateBy { it.path }
        for (t in newAndroid) {
            val files = plan(t, "notes", "ir.ali.notes").associateBy { it.path }
            for (p in listOf("gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties", "gradlew", "build-apk.sh",
                    "build.gradle", "settings.gradle", "gradle.properties", "app/src/main/res/values/colors.xml",
                    "app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml", "app/src/main/res/drawable/ic_launcher_fg.xml", "local.properties"))
                assertEquals(t.id + ":" + p, base.getValue(p), files.getValue(p))
            assertTrue(files.getValue("gradlew").executable && files.getValue("build-apk.sh").executable)
            assertTrue(files.getValue("build-apk.sh").text.contains("notes-debug.apk"))
            val gradle = files.getValue("app/build.gradle").text
            for (s in listOf("namespace 'ir.ali.notes'", "applicationId 'ir.ali.notes'", "compileSdk 35", "targetSdk 35", "minSdk 24",
                    "buildToolsVersion '${Toolchain.BUILD_TOOLS_VERSION}'", "androidx.appcompat:appcompat:1.7.0", "com.google.android.material:material:1.12.0"))
                assertTrue(t.id + ": " + s, gradle.contains(s))
            for (s in listOf("compose", "kapt", "ksp", "room", "navigation")) assertFalse(t.id + ": " + s, gradle.lowercase().contains(s))
            val manifest = files.getValue("app/src/main/AndroidManifest.xml").text
            assertTrue(manifest.contains("android:supportsRtl=\"true\"") && manifest.contains("android:name=\".MainActivity\""))
            assertTrue(files.getValue("app/src/main/res/values/themes.xml").text.contains("Theme.Material3.DayNight"))
            assertTrue(files.getValue("app/src/main/res/values/strings.xml").text.contains("<string name=\"app_name\">notes</string>"))
            val kotlin = files.values.filter { it.path.endsWith(".kt") }
            assertTrue(t.id, kotlin.isNotEmpty() && kotlin.all { it.path.startsWith("app/src/main/java/ir/ali/notes/") && it.text.startsWith("package ir.ali.notes\n") })
            val layouts = files.values.filter { it.path.startsWith("app/src/main/res/layout/") }
            assertFalse(t.id, layouts.any { Regex("Left|Right").containsMatchIn(it.text) })
            assertTrue(t.id, files.getValue("app/src/main/res/layout/activity_main.xml").text.contains("android:layoutDirection=\"rtl\""))
        }
    }

    @Test fun tabsTemplate() {
        val f = plan(ProjectTemplate.ANDROID_TABS).associateBy { it.path }
        val src = "app/src/main/java/com/example/notes/"
        for (k in listOf("MainActivity", "HomeFragment", "ListFragment", "AboutFragment")) assertTrue(k, f.containsKey("$src$k.kt"))
        val menu = f.getValue("app/src/main/res/menu/bottom_nav.xml").text
        assertEquals(3, Regex("<item").findAll(menu).count())
        val strings = f.getValue("app/src/main/res/values/strings.xml").text
        for (s in listOf("خانه", "فهرست", "درباره")) assertTrue(s, strings.contains(s))
        assertTrue(f.getValue("app/src/main/res/layout/activity_main.xml").text.contains("BottomNavigationView"))
        assertTrue(f.getValue("${src}MainActivity.kt").text.contains("supportFragmentManager"))
    }

    @Test fun notesTemplate() {
        val f = plan(ProjectTemplate.ANDROID_NOTES).associateBy { it.path }
        val src = "app/src/main/java/com/example/notes/"
        val db = f.getValue("${src}NotesDb.kt").text
        assertTrue(db.contains("SQLiteOpenHelper") && db.contains("CREATE TABLE notes"))
        val main = f.getValue("${src}MainActivity.kt").text
        for (s in listOf("ItemTouchHelper", "confirmDelete", "setDone", "db.add", "db.setText", "db.delete")) assertTrue(s, main.contains(s))
        assertTrue(f.getValue("${src}NotesAdapter.kt").text.contains("setOnLongClickListener"))
        assertTrue(f.getValue("app/build.gradle").text.contains("androidx.recyclerview:recyclerview"))
        assertTrue(f.getValue("app/src/main/res/values/strings.xml").text.contains("هنوز یادداشتی نیست"))
    }

    @Test fun settingsTemplate() {
        val f = plan(ProjectTemplate.ANDROID_SETTINGS).associateBy { it.path }
        val src = "app/src/main/java/com/example/notes/"
        assertTrue(f.getValue("app/build.gradle").text.contains("androidx.preference:preference-ktx"))
        val prefs = f.getValue("app/src/main/res/xml/preferences.xml").text
        for (k in listOf("app:key=\"theme\"", "app:key=\"name\"", "app:key=\"text_size\"")) assertTrue(k, prefs.contains(k))
        val strings = f.getValue("app/src/main/res/values/strings.xml").text
        for (s in listOf("روشن", "تاریک", "پیروی از سیستم")) assertTrue(s, strings.contains(s))
        val p = f.getValue("${src}Prefs.kt").text
        for (s in listOf("MODE_NIGHT_NO", "MODE_NIGHT_YES", "MODE_NIGHT_FOLLOW_SYSTEM", "setDefaultNightMode")) assertTrue(s, p.contains(s))
        assertTrue(f.getValue("${src}App.kt").text.contains("Prefs.applyTheme"))
        val manifest = f.getValue("app/src/main/AndroidManifest.xml").text
        assertTrue(manifest.contains("android:name=\".App\"") && manifest.contains("android:name=\".SettingsActivity\""))
        assertTrue(f.getValue("${src}SettingsActivity.kt").text.contains("PreferenceFragmentCompat"))
    }

    @Test fun webGameTemplate() {
        val f = plan(ProjectTemplate.WEB_GAME, "snake", null).associateBy { it.path }
        assertEquals(setOf("README.md", "game.js", "index.html", "style.css", "AGENTS.md", ".gitignore", ProjectTemplates.MARKER), f.keys)
        val html = f.getValue("index.html").text
        assertTrue(html.contains("<html lang=\"fa\" dir=\"rtl\">") && html.contains("<title>snake</title>") && html.contains("src=\"game.js\""))
        val js = f.getValue("game.js").text
        assertTrue(js.contains("localStorage") && js.contains("'snake.best'") && js.contains("pointerdown"))
        assertFalse("no CDN / network", Regex("https?://").containsMatchIn(html + f.getValue("style.css").text + js))
        assertTrue(f.getValue("style.css").text.contains("touch-action: none"))
        assertEquals(ProjectTemplates.gitignore(ProjectTemplate.WEB), f.getValue(".gitignore").text)
    }

    @Test fun agentsMdForNewTemplates() {
        for (t in newAndroid) {
            val a = ProjectTemplates.agentsMd(t, "notes", "com.example.notes")
            for (s in listOf("«${t.id}» template", "Views + AppCompat", "no Jetpack Compose", "`com.example.notes`", "Gradle ${Toolchain.GRADLE_VERSION}",
                    "Android Gradle Plugin ${ProjectTemplates.AGP_VERSION}", "Kotlin ${ProjectTemplates.KOTLIN_VERSION}", "JDK 17", "minSdk 24",
                    "./build-apk.sh", "${SharedLayout.GUEST_APKS}/notes-debug.apk", "## Structure", "app/src/main/java/com/example/notes/MainActivity.kt",
                    "## Build / run / test", "git repository", "supportsRtl"))
                assertTrue(t.id + ": " + s, a.contains(s))
            assertFalse(t.id, a.contains("SRC/"))
            assertEquals(a, String(plan(t).first { it.path == "AGENTS.md" }.bytes))
        }
        assertTrue(ProjectTemplates.agentsMd(ProjectTemplate.ANDROID_NOTES, "n", "a.b").contains("SQLiteOpenHelper"))
        assertTrue(ProjectTemplates.agentsMd(ProjectTemplate.ANDROID_TABS, "n", "a.b").contains("FragmentManager"))
        assertTrue(ProjectTemplates.agentsMd(ProjectTemplate.ANDROID_SETTINGS, "n", "a.b").contains("AppCompatDelegate"))
        val g = ProjectTemplates.agentsMd(ProjectTemplate.WEB_GAME, "snake", null)
        for (s in listOf("game.js", "localStorage", "`snake.best`", "no CDN", "dir=\"rtl\"", "python3 -m http.server", "touch")) assertTrue(s, g.contains(s))
    }

    @Test fun quickRunByFamily() {
        for (t in newAndroid) assertEquals("./build-apk.sh", ProjectTemplates.quickRunCommand(t))
        assertEquals(ProjectTemplates.quickRunCommand(ProjectTemplate.WEB, 8090), ProjectTemplates.quickRunCommand(ProjectTemplate.WEB_GAME, 8090))
        for (t in newAndroid) {
            try { plan(t, "notes", "notes"); fail(t.id) } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun detectNewMarkers() {
        val root = Files.createTempDirectory("tpl26").toFile()
        for (t in listOf(ProjectTemplate.ANDROID_SETTINGS, ProjectTemplate.WEB_GAME)) {
            val dir = File(root, t.id)
            ProjectTemplates.writeTo(dir, plan(t))
            assertEquals(t, ProjectTemplates.detect(dir))
        }
        assertTrue(File(root, "android-settings/gradle/wrapper/gradle-wrapper.jar").length() > 40_000)
        assertTrue(File(root, "android-settings/gradlew").canExecute())
    }
}
