package com.ayar.agent.project

import com.ayar.agent.agent.AgentTools
import com.ayar.agent.agent.Approval
import com.ayar.agent.agent.ApprovalLevel
import com.ayar.agent.agent.AgentPrompt
import com.ayar.agent.agent.ToolCall
import com.ayar.agent.agent.ToolEnv
import com.ayar.agent.chat.OfflineAttachment
import com.ayar.agent.chat.OfflineChat
import com.ayar.agent.chat.OfflineChatStore
import com.ayar.agent.chat.OfflineFiles
import com.ayar.agent.chat.OfflineMessage
import com.ayar.agent.files.ZipInspect
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 3.4: zip guards and reading, project index, search_code, edit_file (find/replace + diff), undo, export, tool gating. */
class ProjectCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private var seq = 0
    private fun zip(name: String, entries: List<Pair<String, ByteArray>>, method: Int = ZipEntry.DEFLATED): File {
        val f = File(tmp.newFolder("z${seq++}"), name)
        ZipOutputStream(f.outputStream()).use { z ->
            z.setMethod(method)
            for ((n, b) in entries) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() }
        }
        return f
    }

    private fun t(vararg e: Pair<String, String>) = e.map { it.first to it.second.toByteArray() }

    private fun demo(): File = zip("demo.zip", t(
        "notes/README.md" to "# Notes app\nA small Android notes app.\n",
        "notes/app/build.gradle" to "plugins { id 'com.android.application' }\nandroid { namespace 'com.demo.notes' }\n",
        "notes/app/src/main/AndroidManifest.xml" to "<manifest package=\"com.demo.notes\"><application><activity android:name=\".MainActivity\"><intent-filter><category android:name=\"android.intent.category.LAUNCHER\"/></intent-filter></activity></application></manifest>\n",
        "notes/app/src/main/java/com/demo/notes/MainActivity.kt" to "package com.demo.notes\n\n/** The home screen: the list of notes. */\nclass MainActivity : Activity() {\n    fun onCreate() {\n        title = \"Notes\"\n        load()\n    }\n\n    private fun load() {\n        println(\"loading\")\n    }\n}\n",
        "notes/app/src/main/java/com/demo/notes/Store.kt" to "package com.demo.notes\n\nobject Store {\n    fun save(text: String) { println(text) }\n    fun load(): List<String> = emptyList()\n}\n",
        "notes/app/build/intermediates/junk.txt" to "build output\n",
    ))

    // ------------------------------------------------------------------ zip guards

    @Test fun zip_lists_and_flags_nothing_for_a_normal_project() {
        val l = ZipInspect.list(demo())
        assertTrue(l.ok); assertEquals(6, l.files.size); assertFalse(l.encrypted)
        assertTrue(ZipInspect.tree(l).startsWith("6 files"))
    }

    @Test fun zip_refuses_dotdot_and_absolute_paths() {
        assertFalse(ZipInspect.safePath("../evil.sh")); assertFalse(ZipInspect.safePath("a/../../b"))
        assertFalse(ZipInspect.safePath("/etc/passwd")); assertFalse(ZipInspect.safePath("C:/x")); assertTrue(ZipInspect.safePath("a/b..c/d"))
        val l = ZipInspect.list(zip("evil.zip", t("ok.txt" to "x", "../../evil.sh" to "rm -rf /")))
        assertEquals(ZipInspect.Problem.UNSAFE_PATH, l.problem)
        assertTrue(ZipInspect.persian(l.problem!!, l.detail).contains("مسیر ناامن"))
        try { ZipInspect.extract(zip("evil2.zip", t("../x" to "y")), File(tmp.root, "out")); fail() } catch (e: ZipInspect.ZipGuardException) {
            assertEquals(ZipInspect.Problem.UNSAFE_PATH, e.problem) }
        assertFalse(File(tmp.root, "x").exists()); assertFalse(File(tmp.root, "out").exists())
    }

    @Test fun zip_bomb_by_ratio_is_refused() {
        val l = ZipInspect.list(zip("bomb.zip", listOf("zeros.bin" to ByteArray(5_000_000))))
        assertEquals(ZipInspect.Problem.BOMB, l.problem)
        assertTrue(ZipInspect.persian(ZipInspect.Problem.BOMB).contains("بمب زیپ"))
    }

    @Test fun zip_too_many_entries_and_too_big() {
        val items = List(ZipInspect.MAX_ENTRIES + 1) { ZipInspect.Item("f$it", 1, 1, 0, false, false) }
        assertEquals(ZipInspect.Problem.TOO_MANY, ZipInspect.check(items).first().first)
        val big = listOf(ZipInspect.Item("a", ZipInspect.MAX_ENTRY + 1, ZipInspect.MAX_ENTRY, 0, false, false))
        assertEquals(ZipInspect.Problem.TOO_BIG, ZipInspect.check(big).first().first)
    }

    @Test fun encrypted_flag_is_read_from_the_central_directory_with_a_persian_message() {
        val f = zip("enc.zip", t("secret.txt" to "hello"))
        val b = f.readBytes()
        for (i in 0 until b.size - 4) if (b[i] == 0x50.toByte() && b[i + 1] == 0x4b.toByte() && b[i + 2] == 0x01.toByte() && b[i + 3] == 0x02.toByte()) b[i + 8] = (b[i + 8].toInt() or 1).toByte()
        f.writeBytes(b)
        val l = ZipInspect.list(f)
        assertTrue(l.encrypted); assertEquals(ZipInspect.Problem.ENCRYPTED, l.problem)
        assertTrue(ZipInspect.persian(ZipInspect.Problem.ENCRYPTED).contains("رمز"))
        assertTrue(ZipInspect.readEntry(f, "secret.txt").startsWith("Error:"))
    }

    @Test fun not_a_zip() {
        val f = tmp.newFile("x.zip").apply { writeText("hello, not a zip") }
        assertEquals(ZipInspect.Problem.NOT_ZIP, ZipInspect.list(f).problem)
    }

    @Test fun kinds_jar_is_binary_zip_is_nested() {
        assertEquals(ZipInspect.Kind.BINARY, ZipInspect.kind("lib/a.jar"))
        assertEquals(ZipInspect.Kind.ZIP, ZipInspect.kind("inner.zip"))
        assertEquals(ZipInspect.Kind.TEXT, ZipInspect.kind("src/Main.kt"))
        assertEquals(ZipInspect.Kind.TEXT, ZipInspect.kind("Makefile"))
        assertEquals(ZipInspect.Kind.PDF, ZipInspect.kind("doc/a.PDF"))
        assertEquals(ZipInspect.Kind.IMAGE, ZipInspect.kind("res/icon.png"))
    }

    @Test fun context_is_budgeted_readme_and_build_first_with_cut_markers() {
        val z = demo()
        val c = ZipInspect.context(z, "demo.zip", 1200)
        assertTrue(c.text.length <= 1200)
        assertTrue(c.text.startsWith("📦 ZIP demo.zip"))
        val readme = c.text.indexOf("--- notes/README.md"); val build = c.text.indexOf("--- notes/app/build.gradle")
        assertTrue(readme in 0 until build)
        val big = ZipInspect.context(z, "demo.zip", 50_000, query = "Store")
        assertEquals(6, big.files); assertTrue(big.text.contains("object Store"))
        // the matching file comes before other source files
        assertTrue(big.text.indexOf("--- notes/app/src/main/java/com/demo/notes/Store.kt") < big.text.indexOf("--- notes/app/src/main/java/com/demo/notes/MainActivity.kt"))
    }

    @Test fun nested_zip_and_pdf_hook() {
        val inner = java.io.ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> z.putNextEntry(ZipEntry("in.txt")); z.write("inner text".toByteArray()); z.closeEntry() } }.toByteArray()
        val z = zip("outer.zip", listOf("a/inner.zip" to inner, "a/doc.pdf" to "%PDF-fake".toByteArray()))
        val c = ZipInspect.context(z, "outer.zip", 20_000, pdf = { "PDF TEXT" })
        assertTrue(c.text.contains("nested zip")); assertTrue(c.text.contains("inner text")); assertTrue(c.text.contains("PDF TEXT"))
        assertTrue(ZipInspect.readEntry(z, "a/inner.zip").contains("in.txt"))
    }

    @Test fun read_entry_pages_by_lines() {
        val body = (1..300).joinToString("\n") { "line $it" }
        val z = zip("p.zip", t("big.txt" to body))
        val first = ZipInspect.readEntry(z, "big.txt", 0, 300)
        assertTrue(first.startsWith("line 1\n")); assertTrue(first.contains("zip_read with offset="))
        val off = Regex("offset=(\\d+)").find(first)!!.groupValues[1].toInt()
        assertTrue(ZipInspect.readEntry(z, "big.txt", off, 300).startsWith("line ${off + 1}\n"))
        assertTrue(ZipInspect.readEntry(z, "nope.txt").startsWith("Error: no entry"))
    }

    @Test fun extract_flattens_single_top_folder_and_is_atomic() {
        val dest = File(tmp.root, "projects/notes")
        val r = ZipInspect.extract(demo(), dest)
        assertEquals(6, r.files)
        assertTrue(File(dest, "app/build.gradle").isFile)
        assertTrue(File(dest, "README.md").isFile)
        assertEquals(listOf("notes"), File(tmp.root, "projects").list()!!.toList()) // no temp folder left
    }

    @Test fun stopped_extraction_leaves_nothing_behind() {
        val dest = File(tmp.root, "projects/stop")
        var calls = 0
        try { ZipInspect.extract(demo(), dest, cancelled = { ++calls > 3 }); fail() } catch (_: ZipInspect.StoppedException) {}
        assertFalse(dest.exists())
        assertTrue(File(tmp.root, "projects").list()!!.isEmpty())
    }

    @Test fun extraction_byte_budget_stops_a_lying_header() {
        val dest = File(tmp.root, "projects/big")
        try { ZipInspect.extract(zip("b.zip", listOf("a.txt" to ByteArray(10_000) { 'a'.code.toByte() })), dest, maxTotal = 5_000); fail() } catch (e: ZipInspect.ZipGuardException) {
            assertEquals(ZipInspect.Problem.TOO_BIG, e.problem) }
        assertFalse(dest.exists())
    }

    // ------------------------------------------------------------------ open + index

    private fun opened(): File = ProjectOpen.open(demo(), "Notes App-main.zip", File(tmp.root, "projects"), now = 1000)

    @Test fun open_names_and_meta() {
        assertEquals("Notes-App", ProjectOpen.nameFor("Notes App-main.zip"))
        assertEquals("برنامه-من", ProjectOpen.nameFor("برنامه من.zip"))
        assertEquals("project", ProjectOpen.nameFor("!!!.zip"))
        val a = opened(); val b = ProjectOpen.open(demo(), "Notes App-main.zip", File(tmp.root, "projects"))
        assertEquals("Notes-App", a.name); assertEquals("Notes-App-2", b.name)
        val m = ProjectMeta.load(a)!!
        assertEquals("notes/", m.strip); assertEquals(1000L, m.opened)
    }

    @Test fun index_finds_languages_build_files_entry_points_and_skips_build_outputs() {
        val root = opened()
        val ix = ProjectIndex.build(root, File(root, ".armanx/index.json"))
        assertFalse(ix.files.any { it.contains("/build/") }) // app/build/intermediates skipped
        assertFalse(ix.files.any { it.startsWith(".armanx") })
        assertEquals("Kotlin", ix.langs.first().first)
        assertTrue("app/build.gradle" in ix.buildFiles)
        assertTrue(ix.entryPoints.any { it.endsWith("MainActivity.kt") })
        assertTrue(ix.entryPoints.any { it.endsWith("AndroidManifest.xml") })
        assertEquals("The home screen: the list of notes.", ix.infos["app/src/main/java/com/demo/notes/MainActivity.kt"]!!.summary)
        assertTrue(ix.infos["app/src/main/java/com/demo/notes/Store.kt"]!!.summary.contains("object Store"))
        assertTrue(ix.infos["app/src/main/AndroidManifest.xml"]!!.summary.contains("MainActivity"))
        val block = ProjectIndex.block(ix, 3600)
        assertTrue(block.startsWith("PROJECT Notes-App: 5 files"))
        val list = block.substringAfter("files (path")
        assertTrue(list.indexOf("README.md") in 0 until list.indexOf("MainActivity.kt"))
        // cache: a second build reuses unchanged summaries and notices a changed file
        assertTrue(File(root, ".armanx/index.json").isFile)
        val f = File(root, "app/src/main/java/com/demo/notes/Store.kt")
        f.writeText("/** Saves notes to disk. */\nobject Store {}\n"); f.setLastModified(f.lastModified() + 5000)
        assertEquals("Saves notes to disk.", ProjectIndex.build(root, File(root, ".armanx/index.json")).infos["app/src/main/java/com/demo/notes/Store.kt"]!!.summary)
    }

    @Test fun index_block_stays_within_budget_for_big_projects() {
        val root = File(tmp.root, "big").apply { mkdirs() }
        for (i in 0 until 400) File(root, "src/pkg${i % 20}/File$i.kt").apply { parentFile.mkdirs(); writeText("/** File number $i does a thing with a long description to fill the line. */\nclass File$i\n") }
        val ix = ProjectIndex.build(root)
        for (max in listOf(1800, 3600, 9000)) {
            val b = ProjectIndex.block(ix, max)
            assertTrue("${b.length} > $max", b.length <= max)
            assertTrue(b.contains("more files (use list_dir / search_code)"))
        }
        assertEquals(1800, ProjectPrompt.indexChars(2048)); assertEquals(3440, ProjectPrompt.indexChars(8192)); assertEquals(9000, ProjectPrompt.indexChars(65536))
    }

    @Test fun regex_symbols_for_several_languages() {
        fun names(text: String, path: String) = ProjectIndex.symbols(text, path).map { "${it.kind} ${it.name}@${it.line}" }
        assertEquals(listOf("class A@1", "fun go@2", "object B@4"), names("data class A(val x: Int) {\n    suspend fun go() {}\n}\nobject B", "a.kt"))
        assertEquals(listOf("class C@1", "fun f@2", "fun g@3"), names("class C:\n    def f(self):\n  async def g():\n", "a.py"))
        assertEquals(listOf("fun h@1", "fun k@2", "class Z@3"), names("export function h() {}\nconst k = async (a) => 1\nexport default class Z {}", "a.ts"))
        assertEquals(listOf("class Main@1", "fun run@2"), names("public class Main {\n    public static void run(String[] a) {\n        if (x) {\n", "Main.java"))
        assertTrue(names("# hello\n## fun x", "README.md").isEmpty())
        val root = opened()
        assertTrue(ProjectIndex.symbolList(ProjectIndex.build(root), "load").contains("Store.kt:5 fun load"))
    }

    @Test fun search_code_text_regex_and_glob() {
        val root = opened()
        val (hits, more) = CodeSearch.search(root, "println")
        assertFalse(more); assertEquals(2, hits.size)
        assertTrue(hits.any { it.path.endsWith("MainActivity.kt") && it.line == 11 })
        assertEquals(2, CodeSearch.search(root, "fun (save|load)\\(\\)", regex = true).first.size)
        assertEquals(0, CodeSearch.search(root, "println", glob = "*.gradle").first.size)
        assertEquals(1, CodeSearch.search(root, "println", glob = "**/Store.kt").first.size)
        assertTrue(CodeSearch.globRegex("*.{kt,java}")!!.matches("A.java"))
        assertEquals(0, CodeSearch.search(root, "build output").first.size) // build/ is skipped
        try { CodeSearch.search(root, "(", regex = true); fail() } catch (e: IllegalArgumentException) { assertTrue(e.message!!.startsWith("bad regex")) }
        assertEquals("(no matches)", CodeSearch.format(emptyList(), false))
    }

    // ------------------------------------------------------------------ edit_file

    private val SRC = "class A {\n    fun a() {\n        println(\"a\")\n    }\n\n    fun b() {\n        println(\"b\")\n    }\n}\n"

    @Test fun replace_exact_unique() {
        val r = CodeEdit.replace(SRC, "println(\"a\")", "println(\"A\")", path = "A.kt")
        assertEquals(SRC.replace("\"a\"", "\"A\""), r.text)
        assertEquals(1, r.added); assertEquals(1, r.removed)
        assertTrue(r.diff.contains("-        println(\"a\")")); assertTrue(r.diff.contains("+++ b/A.kt"))
    }

    @Test fun replace_ambiguous_and_missing_explain_themselves() {
        try { CodeEdit.replace(SRC, "println", "log"); fail() } catch (e: CodeEdit.EditException) { assertTrue(e.message!!.contains("2 times (lines 3, 7)")) }
        assertEquals(2, CodeEdit.replace(SRC, "println", "log", all = true).count)
        try { CodeEdit.replace(SRC, "fun c() {", "x"); fail() } catch (e: CodeEdit.EditException) { assertTrue(e.message!!.contains("not found")); assertTrue(e.message!!.contains("Closest line")) }
        try { CodeEdit.replace(SRC, "", "x"); fail() } catch (e: CodeEdit.EditException) {}
    }

    @Test fun replace_tolerates_indentation_and_keeps_crlf() {
        val r = CodeEdit.replace(SRC, "fun b() {\n  println(\"b\")\n}", "fun b() {\n  println(\"B\")\n  println(\"!\")\n}")
        assertTrue(r.text.contains("    fun b() {\n        println(\"B\")\n        println(\"!\")\n    }"))
        val crlf = SRC.replace("\n", "\r\n")
        val r2 = CodeEdit.replace(crlf, "println(\"a\")", "println(\"x\")")
        assertTrue(r2.text.contains("println(\"x\")\r\n")); assertFalse(r2.text.replace("\r\n", "").contains("\n"))
    }

    @Test fun unified_patch_applies_even_with_wrong_line_numbers() {
        val p = "--- a/A.kt\n+++ b/A.kt\n@@ -20,3 +20,4 @@\n     fun b() {\n-        println(\"b\")\n+        println(\"B\")\n+        println(\"!\")\n     }\n"
        val r = CodeEdit.applyPatch(SRC, p, "A.kt")
        assertTrue(r.text.contains("        println(\"B\")\n        println(\"!\")\n    }\n}\n"))
        assertTrue(r.text.endsWith("}\n"))
        // two hunks
        val two = "@@ -2,3 +2,3 @@\n     fun a() {\n-        println(\"a\")\n+        println(\"1\")\n     }\n@@ -6,3 +6,3 @@\n     fun b() {\n-        println(\"b\")\n+        println(\"2\")\n     }\n"
        val r2 = CodeEdit.applyPatch(SRC, two)
        assertEquals(SRC.replace("\"a\"", "\"1\"").replace("\"b\"", "\"2\""), r2.text); assertEquals(2, r2.count)
        // our own diff round-trips
        val target = SRC.replace("fun a()", "fun first()").replace("    fun b() {\n", "    // b\n    fun b() {\n")
        val d = com.ayar.agent.files.TextDiff.unified("a/A.kt", "b/A.kt", SRC, target)
        assertEquals(target, CodeEdit.applyPatch(SRC, d).text)
    }

    @Test fun patch_that_does_not_match_is_refused_whole() {
        val bad = "@@ -2,3 +2,3 @@\n     fun a() {\n-        println(\"a\")\n+        x\n     }\n@@ -6,2 +6,2 @@\n-        nothing like this\n+        y\n"
        try { CodeEdit.applyPatch(SRC, bad); fail() } catch (e: CodeEdit.EditException) { assertTrue(e.message!!.startsWith("hunk 2")) }
        try { CodeEdit.applyPatch(SRC, "just text"); fail() } catch (e: CodeEdit.EditException) { assertTrue(e.message!!.contains("no @@ hunks")) }
        assertEquals("a\nb\n", CodeEdit.applyPatch("", "@@ -0,0 +1,2 @@\n+a\n+b\n").text)
    }

    // ------------------------------------------------------------------ undo

    @Test fun history_undo_restores_modified_created_and_deleted_files() {
        val root = opened()
        val h = ProjectHistory(root)
        val main = File(root, "app/src/main/java/com/demo/notes/MainActivity.kt"); val before = main.readText()
        val n1 = h.begin("edit_file MainActivity.kt"); h.record(n1, "app/src/main/java/com/demo/notes/MainActivity.kt"); h.record(n1, "app/src/main/java/com/demo/notes/MainActivity.kt")
        main.writeText(CodeEdit.replace(before, "\"Notes\"", "\"یادداشت‌ها\"").text)
        val n2 = h.begin("write_file new/Util.kt"); h.record(n2, "new/Util.kt")
        File(root, "new/Util.kt").apply { parentFile.mkdirs(); writeText("object Util") }
        val n3 = h.begin("delete_path README.md"); h.record(n3, "README.md"); File(root, "README.md").delete()
        val n4 = h.begin("edit_file nothing"); h.record(n4, "app/build.gradle"); h.dropIfUnchanged(n4) // failed edit: no step
        assertEquals(listOf(n1, n2, n3), h.steps().map { it.n })
        assertEquals(listOf("app/src/main/java/com/demo/notes/MainActivity.kt"), h.steps().first().files)
        assertEquals("delete_path README.md", h.undo()!!.label); assertTrue(File(root, "README.md").isFile)
        h.undo(); assertFalse(File(root, "new").exists()) // created file and its empty folder removed
        h.undo(); assertEquals(before, main.readText())
        assertNull(h.undo())
    }

    @Test fun history_records_whole_folders_and_prunes_old_steps() {
        val root = opened()
        val h = ProjectHistory(root, maxSteps = 3)
        val n = h.begin("delete_path app/src"); h.record(n, "app/src")
        assertEquals(3, h.steps().single().files.size)
        File(root, "app/src").deleteRecursively()
        h.undo(); assertTrue(File(root, "app/src/main/java/com/demo/notes/Store.kt").isFile)
        repeat(5) { h.begin("s$it") }
        assertEquals(listOf("s2", "s3", "s4"), h.steps().map { it.label })
    }

    // ------------------------------------------------------------------ export

    @Test fun export_zips_project_with_changes_and_patch() {
        val root = opened()
        val main = File(root, "app/src/main/java/com/demo/notes/MainActivity.kt")
        main.writeText(main.readText().replace("\"Notes\"", "\"یادداشت‌ها\""))
        File(root, "app/src/main/java/com/demo/notes/New.kt").writeText("class New\n")
        File(root, "README.md").delete()
        val out = File(tmp.root, "exports/out.zip")
        val s = ProjectExport.export(root, out, "2026-12-24 23:00")
        val kinds = s.changes.associate { it.path to it.kind }
        assertEquals(ProjectExport.Change.Kind.MODIFIED, kinds["app/src/main/java/com/demo/notes/MainActivity.kt"])
        assertEquals(ProjectExport.Change.Kind.ADDED, kinds["app/src/main/java/com/demo/notes/New.kt"])
        assertEquals(ProjectExport.Change.Kind.DELETED, kinds["README.md"])
        assertEquals(3, s.changes.size) // build/ output of the original zip is not a "deletion"
        assertTrue(s.patch.contains("+        title = \"یادداشت‌ها\""))
        val names = java.util.zip.ZipFile(out).use { z -> z.entries().asSequence().map { it.name }.toList() }
        assertTrue("ARMANX-CHANGES.md" in names); assertTrue("armanx-changes.patch" in names)
        assertTrue("Notes-App/app/src/main/java/com/demo/notes/New.kt" in names)
        assertFalse(names.any { it.contains(".armanx/") })
        val md = java.util.zip.ZipFile(out).use { z -> z.getInputStream(z.getEntry("ARMANX-CHANGES.md")).readBytes().toString(Charsets.UTF_8) }
        assertTrue(md.contains("فایل تغییر کرد")); assertTrue(md.contains("`README.md` | حذف"))
        assertFalse(File(tmp.root, "exports/.out.zip.part").exists())
        // the patch applies to the original sources
        val orig = demo().let { z -> java.util.zip.ZipFile(z).use { it.getInputStream(it.getEntry("notes/app/src/main/java/com/demo/notes/MainActivity.kt")).readBytes().toString(Charsets.UTF_8) } }
        val hunk = s.patch.substringAfter("--- a/app/src/main/java/com/demo/notes/MainActivity.kt").substringBefore("--- ")
        assertEquals(main.readText(), CodeEdit.applyPatch(orig, hunk).text)
    }

    @Test fun export_without_original_zip_lists_no_changes() {
        val root = opened()
        File(ProjectMeta.load(root)!!.sourceZip).delete()
        val s = ProjectExport.export(root, File(tmp.root, "o.zip"), "d")
        assertTrue(s.changes.isEmpty())
        assertTrue(ProjectExport.changesMarkdown("x", s, "d").contains("هیچ تغییری"))
    }

    // ------------------------------------------------------------------ tools, approvals, prompt, chat

    @Test fun project_and_zip_tools_are_only_shown_when_useful() {
        val names = { e: ToolEnv -> AgentTools.available(e).map { it.name }.toSet() }
        assertTrue(names(ToolEnv()).intersect(AgentTools.PROJECT_TOOLS + AgentTools.ZIP_TOOLS).isEmpty())
        assertEquals(AgentTools.ZIP_TOOLS, names(ToolEnv(zips = true)).intersect(AgentTools.PROJECT_TOOLS + AgentTools.ZIP_TOOLS))
        assertEquals(AgentTools.PROJECT_TOOLS + AgentTools.ZIP_TOOLS, names(ToolEnv(project = true)).intersect(AgentTools.PROJECT_TOOLS + AgentTools.ZIP_TOOLS))
        assertTrue(AgentTools.spec(AgentTools.ZIP_READ)!!.readOnly); assertTrue(AgentTools.spec(AgentTools.SEARCH_CODE)!!.readOnly)
        assertFalse(AgentTools.spec(AgentTools.EDIT_FILE)!!.readOnly)
    }

    @Test fun edit_file_asks_with_sensitive_and_never_touches_skills() {
        val ws = "/root/projects/notes"
        fun risk(path: String) = Approval.classify(ToolCall("1", AgentTools.EDIT_FILE, JSONObject().put("path", path).put("find", "a").put("replace", "b")),
            { com.ayar.agent.agent.AgentPaths.under(it, ws) }, { true })
        val r = risk("app/Main.kt")
        assertTrue(r.sensitive); assertFalse(r.always)
        assertTrue(Approval.needsApproval(ApprovalLevel.SENSITIVE, r, false)); assertFalse(Approval.needsApproval(ApprovalLevel.AUTO, r, false))
        assertEquals("edit outside the project/workspace", risk("/etc/hosts").reason)
        assertTrue(risk("/root/.armanx/skills/x/SKILL.md").always)
        assertFalse(Approval.classify(ToolCall("2", AgentTools.ZIP_READ, JSONObject().put("path", "a.zip").put("entry", "x")), { true }, { true }).sensitive)
    }

    @Test fun project_prompt_block() {
        val sys = AgentPrompt.system(AgentTools.available(ToolEnv(project = true)), "/root/projects/notes", 15, null, project = "PROJECT notes: 3 files")
        assertTrue(sys.contains("Your workspace is /root/projects/notes"))
        assertTrue(sys.contains("SOURCE PROJECT MODE")); assertTrue(sys.contains("PROJECT notes: 3 files"))
        assertFalse(AgentPrompt.system(AgentTools.available(ToolEnv()), "/root/armanx-agent", 15, null).contains("SOURCE PROJECT MODE"))
    }

    @Test fun zip_attachment_and_project_survive_save_and_load() {
        val c = OfflineChat.new(1)
        c.project = "/root/projects/notes"
        val a = OfflineAttachment("notes.zip", OfflineAttachment.Kind.ZIP, "📦 ZIP notes.zip — 6 files", 4096, true, zip = "/data/x/notes.zip", zipFiles = 6)
        c.messages += OfflineMessage("user", "content", "این برنامه چه می‌کند؟", listOf(a), 2)
        val back = OfflineChatStore.parse(OfflineChatStore.toJson(c))!!
        assertEquals("/root/projects/notes", back.project)
        val b = back.messages.single().files.single()
        assertEquals(OfflineAttachment.Kind.ZIP, b.kind); assertEquals("/data/x/notes.zip", b.zip); assertEquals(6, b.zipFiles)
        // a hand-edited chat file cannot point the agent outside /root/projects
        val evil = JSONObject(OfflineChatStore.toJson(c)).put("project", "/etc").toString()
        assertEquals("", OfflineChatStore.parse(evil)!!.project)
        assertEquals("زیپ · ۱۲ فایل", OfflineFiles.zipLabel(12, fa = true))
        assertEquals("📦 \u2066notes.zip\u2069  ·  زیپ · ۶ فایل  ·  \u20664 KB\u2069", OfflineFiles.shown("", listOf(a), fa = true))
        assertTrue(OfflineFiles.block(a, a.text, null).startsWith("📦 ZIP: notes.zip"))
        assertTrue(OfflineFiles.isZip("A.ZIP", null)); assertTrue(OfflineFiles.isZip("x", "application/zip")); assertFalse(OfflineFiles.isZip("a.kt", "text/plain"))
        assertNotNull(OfflineFiles.compose("q", listOf(a), 400) { n, p -> "$n $p" })
    }
}
