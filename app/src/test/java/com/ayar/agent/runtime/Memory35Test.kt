package com.ayar.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 3.5: keyword-only shared memory (no embedding model, as in the quick self-test on the phone). In 3.4 a search for
 * "armanx-selftest-<time>" right after adding it came back empty: the FTS row matched, but the keyword coverage split
 * the stored text on spaces only, so "armanx-selftest-1798…:" counted as one word and 2 of 3 query words "missed".
 */
class Memory35Test {
    private fun has(cmd: String) = runCatching { ProcessBuilder("sh", "-c", "command -v $cmd").start().waitFor() == 0 }.getOrDefault(false)

    private fun run(dir: File, vararg args: String): String {
        val pb = ProcessBuilder(listOf("python3", File(dir, "mem.py").path) + args)
        pb.environment()["ARMANX_MEM_DIR"] = File(dir, "home").path
        pb.environment()["ARMANX_EMBED_DIR"] = File(dir, "no-embed").path // keyword only, like the quick self-test
        pb.environment().remove("ARMANX_MEM_FAKE_EMBED")
        val p = pb.start(); p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(60, TimeUnit.SECONDS)
        return out
    }

    private fun ids(json: String): List<Long> = Memory.items(Memory.jsonOf(json)!!.getJSONArray("items")).map { it.id }

    @Test fun keywordSearchFindsWhatWasJustAdded() {
        assumeTrue(has("python3"))
        val dir = createTempDir("armanx-mem35")
        try {
            File(dir, "mem.py").writeText(ToolkitScripts.MEM_PY)
            val token = "armanx-selftest-1798144852645"
            val add = Memory.jsonOf(run(dir, "--json", "add", "--kind", "note", "--source", "selftest", "--", "$token: Armanx self-test entry (temporary)"))!!
            val id = add.getLong("id")
            val found = Memory.jsonOf(run(dir, "--json", "search", "-k", "50", "--", token))!!
            assertEquals("keyword", found.getString("mode"))
            assertEquals(listOf(id), ids(found.toString()))
            // Persian: Arabic ي / ك in the query, ZWNJ in the text, a word with a suffix
            val fa = Memory.jsonOf(run(dir, "--json", "add", "--kind", "fact", "--", "کاربر کتاب‌های علمی را دوست دارد"))!!.getLong("id")
            assertEquals(listOf(fa), ids(run(dir, "--json", "search", "--", "كتاب")))
            assertEquals(listOf(fa), ids(run(dir, "--json", "search", "--", "علمي")))
            assertEquals(listOf(fa), ids(run(dir, "--json", "search", "--", "کتاب‌ها")))
            assertEquals(listOf(id), ids(run(dir, "--json", "search", "--", "self-test")))
            // still no false hits
            assertTrue(ids(run(dir, "--json", "search", "--", "zebra")).isEmpty())
            // forget, then it is gone
            run(dir, "--json", "forget", id.toString())
            assertTrue(ids(run(dir, "--json", "search", "--", token)).isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun coverageCountsWordTokens() {
        assumeTrue(has("python3"))
        val dir = createTempDir("armanx-cov")
        try {
            File(dir, "mem.py").writeText(ToolkitScripts.MEM_PY)
            val code = "import importlib.machinery as m, sys; x = m.SourceFileLoader('x', sys.argv[1]).load_module(); " +
                "print(x.coverage(x.keywords('armanx-selftest-17'), x.normalize('armanx-selftest-17: entry')), x.coverage(x.keywords('می‌خواهم'), x.normalize('من می\u200cخواهم بروم')))"
            val p = ProcessBuilder("python3", "-c", code, File(dir, "mem.py").path).start()
            val out = p.inputStream.bufferedReader().readText().trim()
            p.waitFor(30, TimeUnit.SECONDS)
            assertEquals("1.0 1.0", out)
        } finally { dir.deleteRecursively() }
    }
}
