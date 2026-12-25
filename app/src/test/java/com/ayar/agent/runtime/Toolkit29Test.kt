package com.ayar.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** 2.9: English Wikipedia files, multi-ZIM armanx-wiki, the memory item, and armanx-mem really run (python3 needed). */
class Toolkit29Test {
    private val hex64 = Regex("^[0-9a-f]{64}$")

    @Test fun englishWikipediaIsPinned() {
        val en = Toolkit.ZIMS.filter { Toolkit.zimLang(it) == "en" }
        assertEquals(listOf("wikipedia_en_top_mini_2026-09.zim", "wikipedia_en_top1m_mini_2026-11.zim", "wikipedia_en_all_mini_2026-09.zim",
            "wikipedia_en_top_nopic_2026-12.zim", "wikipedia_en_top1m_nopic_2026-11.zim"), en.map { it.fileName })
        assertEquals(296_858_160L, Toolkit.zim("zim-en-top-mini")!!.sizeBytes)
        assertEquals(5_217_311_577L, Toolkit.zim(Toolkit.RECOMMENDED_ZIM)!!.sizeBytes)
        assertEquals("9e75b5f03b4ff61864772d811bd9715c9cdc27a429229abb779aaa3cc3aa8e05", Toolkit.zim("zim-en-top-mini")!!.sha256)
        for (z in Toolkit.ZIMS) {
            assertTrue(hex64.matches(z.sha256))
            assertEquals("https://download.kiwix.org/zim/wikipedia/" + z.fileName, z.url(null, null))
            assertTrue(z.guestPath.startsWith(Toolkit.ZIM_DIR + "/"))
        }
        assertEquals("fa", Toolkit.zimLang(Toolkit.ZIMS[0])) // Persian stays first (2.8 order)
        val present = setOf(Toolkit.zim("zim-en-top-mini")!!.guestPath, Toolkit.ZIMS[0].guestPath)
        assertEquals(listOf("fa", "en"), Toolkit.wikiLangs { it in present })
        assertEquals(listOf("zim-en-top-mini"), Toolkit.plan(listOf(Toolkit.WIKI), "zim-en-top-mini") { false }.downloads.map { it.id })
    }

    @Test fun embeddingModelsArePinned() {
        for (e in Toolkit.EMBEDS) {
            assertTrue(hex64.matches(e.sha256))
            assertTrue(e.path.matches(Regex("^ggml-org/[^/]+/resolve/[0-9a-f]{40}/.+\\.gguf$")))
            assertTrue(e.guestPath.startsWith(Toolkit.EMBED_DIR + "/"))
        }
        assertEquals("https://hf-mirror.com/" + Toolkit.embed(Toolkit.DEFAULT_EMBED)!!.path, Toolkit.embed(Toolkit.DEFAULT_EMBED)!!.url(null, "https://hf-mirror.com/"))
        val plan = Toolkit.plan(listOf(Toolkit.MEMORY), Toolkit.DEFAULT_EMBED) { false }
        assertEquals(listOf(Toolkit.DEFAULT_EMBED), plan.downloads.map { it.id })
        assertTrue(plan.script.contains("cat > /usr/local/bin/armanx-mem <<'ARMANX_EOF'"))
        assertTrue(plan.script.contains("cat > ${Toolkit.MEM_PY} <<'ARMANX_PY'\n#!/usr/bin/env python3"))
        assertTrue(plan.script.contains("\nARMANX_PY\n"))
        assertFalse(ToolkitScripts.MEM_PY.contains("ARMANX_PY") || ToolkitScripts.MEM_PY.contains("ARMANX_EOF"))
        assertTrue(plan.script.indexOf("ARMANX_PY") < plan.script.indexOf("echo OK"))
    }

    @Test fun removingMemoryKeepsTheUsersData() {
        val s = Toolkit.uninstallScript(Toolkit.MEMORY, listOf(Toolkit.MEMORY))
        assertTrue(s.contains("rm -f /usr/local/bin/armanx-mem") && s.contains("rm -rf ${Toolkit.EMBED_DIR}"))
        assertFalse(s.contains(".armanx/memory"))
        assertFalse(s.contains("purge")) // python3 is kept
    }

    @Test fun agentTextMentionsWikiAndMemory() {
        val all = Toolkit.commands(Toolkit.ITEMS)
        assertTrue(all.contains("armanx-mem"))
        val sec = Toolkit.agentsSection(all)
        assertTrue(sec.contains("--lang fa|en|all") && sec.contains("armanx-mem search"))
        assertTrue(Toolkit.guidance(listOf("armanx-wiki")).contains("in English, then answer in Persian"))
        assertEquals("", Toolkit.guidance(listOf("armanx-ocr")))
        assertTrue(ToolkitScripts.WIKI_SCRIPT.contains("ls -S \"\$D\"/wikipedia_\"\$1\"_*.zim"))
        assertTrue(ToolkitScripts.WIKI_SCRIPT.contains("## [%s] %s"))
        assertTrue(ToolkitScripts.MEM_SCRIPT.contains("exec python3 ${Toolkit.MEM_PY} \"\$@\""))
    }

    // ---------------------------------------------------------------- real runs

    private fun has(cmd: String) = runCatching { ProcessBuilder("sh", "-c", "command -v $cmd").start().waitFor() == 0 }.getOrDefault(false)

    private fun run(dir: File, vararg args: String, stdin: String? = null): Pair<Int, String> {
        val pb = ProcessBuilder(listOf("python3", File(dir, "mem.py").path) + args).redirectErrorStream(false)
        pb.environment()["ARMANX_MEM_DIR"] = File(dir, "home").path
        pb.environment()["ARMANX_MEM_FAKE_EMBED"] = "1"
        val p = pb.start()
        if (stdin != null) p.outputStream.use { it.write(stdin.toByteArray()) } else p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(60, TimeUnit.SECONDS)
        return p.exitValue() to out
    }

    @Test fun memCliReallyWorks() {
        assumeTrue(has("python3"))
        val dir = createTempDir("armanx-mem")
        try {
            File(dir, "mem.py").writeText(ToolkitScripts.MEM_PY)
            fun j(vararg a: String, stdin: String? = null) = Memory.jsonOf(run(dir, "--json", *a, stdin = stdin).second)!!
            assertEquals(false, j("add", "--kind", "fact", "--", "اسم كاربر علي است و در تهران زندگی می‌کند").getBoolean("duplicate"))
            assertEquals(true, j("add", "--kind", "fact", "--", "اسم کاربر علی است و در تهران زندگی می‌کند").getBoolean("duplicate"))
            j("add", "--kind", "preference", "--pin", "--", "User prefers dark theme in every app")
            j("add", "--kind", "project", "--", "Armanx is an Android app written in Kotlin")
            val s = j("search", "--", "تهران")
            assertEquals("hybrid", s.getString("mode"))
            assertEquals(1L, Memory.items(s.getJSONArray("items"))[0].id)
            val r = Memory.parseRecall(run(dir, "--json", "recall", "--", "Kotlin app").second)!!
            assertTrue((r.pinned + r.items).any { it.id == 2L && it.pinned }) // pinned: always recalled (once)
            assertEquals((r.pinned + r.items).size, (r.pinned + r.items).map { it.id }.toSet().size)
            assertEquals(3L, r.items.maxByOrNull { it.score }!!.id)
            assertTrue(r.profile.contains("Persian"))
            assertTrue(Memory.promptBlock(r, 300)!!.contains("Armanx is an Android app"))
            val sc = j("summarize-chat", "-", "--chat-id", "c1", "--title", "trip", stdin =
                "{\"summary\":\"Planned a trip to Shiraz\",\"memories\":[{\"kind\":\"event\",\"text\":\"User goes to Shiraz in May\"},{\"kind\":\"fact\",\"text\":\"Armanx is an Android app written in Kotlin\"}]}")
            assertEquals(1, sc.getJSONArray("added").length()); assertEquals(1, sc.getJSONArray("duplicates").length())
            File(dir, "notes.md").writeText("Shopping list\nThe recipe needs saffron and rice.\n")
            assertEquals(1, j("index", File(dir, "notes.md").path).getJSONArray("indexed").length())
            assertTrue(j("search", "--all", "--", "saffron").getJSONArray("files").length() == 1)
            j("pin", "3"); j("forget", "1")
            val list = Memory.items(j("list").getJSONArray("items"))
            assertEquals(listOf(2L, 3L), list.filter { it.pinned }.map { it.id }.sorted())
            assertFalse(list.any { it.id == 1L })
            val zip = File(dir, "m.zip").path
            assertEquals(3, j("export", zip).getInt("items"))
            j("clear", "--yes")
            assertEquals(0, j("stats").getInt("items"))
            assertEquals(3, j("import", zip).getInt("added"))
            assertEquals(3, j("import", zip).getInt("duplicates"))
            assertEquals(1, j("stats").getInt("summaries"))
            assertTrue(j("add", "--", "").has("error"))
            assertEquals(1, run(dir, "clear").first) // needs --yes
        } finally { dir.deleteRecursively() }
    }

    @Test fun pythonAndKotlinNormalizeAlike() {
        assumeTrue(has("python3"))
        val dir = createTempDir("armanx-norm")
        try {
            File(dir, "mem.py").writeText(ToolkitScripts.MEM_PY)
            val samples = listOf("كتاب علي", "می‌خواهم ۱۲۳ تا", "خانۀ  بزرگ", "سَلامٌ Hello", "Ünïcode ـکشیده")
            val code = "import importlib.machinery as m, json, sys; x = m.SourceFileLoader('x', sys.argv[1]).load_module(); " +
                "print(json.dumps([x.normalize(s) for s in json.load(sys.stdin)]))"
            val p = ProcessBuilder("python3", "-c", code, File(dir, "mem.py").path).start()
            p.outputStream.use { it.write(org.json.JSONArray(samples).toString().toByteArray()) }
            val py = org.json.JSONArray(p.inputStream.bufferedReader().readText().trim())
            for (i in samples.indices) assertEquals(samples[i], py.getString(i), Memory.normalize(samples[i]))
        } finally { dir.deleteRecursively() }
    }

    @Test fun wikiScriptArguments() {
        assumeTrue(has("sh") && !File("/opt/armanx-toolkit/zim").exists())
        val f = File.createTempFile("armanx-wiki", ".sh"); f.writeText(ToolkitScripts.WIKI_SCRIPT)
        try {
            fun code(vararg a: String) = ProcessBuilder(listOf("sh", f.path) + a).start().let { it.waitFor(20, TimeUnit.SECONDS); it.exitValue() }
            assertEquals(2, code())
            assertEquals(2, code("q", "--lang", "de"))
            assertEquals(3, code("q", "--lang", "en"))
            assertEquals(3, code("q"))
        } finally { f.delete() }
    }
}
