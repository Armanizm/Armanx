package com.ayar.agent.runtime

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.9 «حافظهٔ مشترک»: normalisation, duplicates, prompt budget, summary parsing, CLI commands. */
class MemoryTest {
    @Test fun normalizesPersianAndArabicForms() {
        assertEquals(Memory.normalize("كتاب علي"), Memory.normalize("کتاب علی"))
        assertEquals("می خواهم 123", Memory.normalize("می‌خواهم  ۱۲۳"))
        assertEquals(listOf("hello", "دنیا"), Memory.tokens("Hello, دنیا!"))
        assertEquals("سلام", Memory.normalize("سَلامٌ")) // diacritics go
    }

    @Test fun duplicatesAndSecrets() {
        assertTrue(Memory.similar("اسم كاربر علي است", "اسم کاربر علی است"))
        assertTrue(Memory.similar("User prefers dark theme", "user prefers dark theme in all apps"))
        assertFalse(Memory.similar("User has a cat", "User has a dog named Pashmak"))
        val out = Memory.dedupe(listOf(
            Memory.Candidate("fact", "User lives in Tehran"),
            Memory.Candidate("fact", "user lives in tehran"),
            Memory.Candidate("preference", "Likes bitter coffee without sugar"),
            Memory.Candidate("weird", "Works on the Armanx Android app"),
            Memory.Candidate("fact", "My password is hunter2"),
            Memory.Candidate("fact", "رمز وای‌فای 12345678 است"),
            Memory.Candidate("fact", "card 4111111111111111"),
            Memory.Candidate("fact", "ok"),
        ), known = listOf("Likes bitter coffee without sugar."))
        assertEquals(listOf("User lives in Tehran", "Works on the Armanx Android app"), out.map { it.text })
        assertEquals("fact", out[1].kind) // unknown kind → fact
        assertTrue(Memory.looksSecret("api key sk-abcdefghijklmnop"))
        assertFalse(Memory.looksSecret("User likes tea"))
    }

    private val profile = "# Profile\n<!-- comment -->\n- Name: Ali\n- Language: Persian (فارسی)\n- Job:\n"

    @Test fun profileCleaning() {
        assertEquals("- Name: Ali\n- Language: Persian (فارسی)", Memory.cleanProfile(profile))
        assertNull(Memory.cleanProfile("# Profile\n<!-- x -->\n- Name:\n"))
        assertTrue(Memory.profileBlock(profile)!!.startsWith("About the user"))
        val big = "- " + "word ".repeat(3000)
        assertTrue(LocalLlm.estimateTokens(Memory.profileBlock(big)!!) < 430)
    }

    @Test fun promptBlockStaysInBudget() {
        val items = (1..40).map { Memory.Item(it.toLong(), "fact", "Memory number $it about something the user said once " + "x".repeat(it * 3), score = 1.0 / it) }
        val r = Memory.Recall(profile, listOf(Memory.Item(100, "preference", "Answer in Persian", pinned = true)), items,
            listOf("Earlier chat about a trip to Shiraz"), listOf("/root/a/notes.md" to "chunk text"))
        for (budget in listOf(150, 300, 700)) {
            val b = Memory.promptBlock(r, budget)!!
            assertTrue("$budget: ${LocalLlm.estimateTokens(b)}", LocalLlm.estimateTokens(b) <= budget)
            assertTrue(b.contains("Name: Ali"))
            assertTrue(b.contains("Answer in Persian")) // pinned first
        }
        val small = Memory.promptBlock(r, 150)!!
        assertFalse(small.contains("Memory number 40"))
        assertTrue(Memory.promptBlock(r, 700)!!.indexOf("Memory number 1 ") < Memory.promptBlock(r, 700)!!.indexOf("Memory number 2 "))
        assertNull(Memory.promptBlock(Memory.Recall("", emptyList(), emptyList()), 300))
        assertEquals("sys", Memory.withMemory("sys", null))
        assertEquals("sys\n\nM", Memory.withMemory("sys", "M"))
        assertEquals(150, Memory.budget(512)); assertEquals(512, Memory.budget(4096)); assertEquals(700, Memory.budget(32768))
    }

    @Test fun parsesSummaryAnswers() {
        val a = Memory.parseSummary("<think>hmm</think>\n```json\n{\"summary\": \"Trip plan\", \"memories\": [{\"kind\": \"Event\", \"text\": \"Goes to Shiraz in May\"}, \"Likes tea\"]}\n```")!!
        assertEquals("Trip plan", a.summary)
        assertEquals(listOf("event" to "Goes to Shiraz in May", "fact" to "Likes tea"), a.memories.map { it.kind to it.text })
        assertNotNull(Memory.parseSummary("Sure! {\"summary\":\"x\",\"memories\":[]} done"))
        assertNull(Memory.parseSummary("no json here"))
        assertNull(Memory.parseSummary("{\"summary\":\"\",\"memories\":[]}"))
        val back = JSONObject(Memory.summaryJson(a))
        assertEquals(2, back.getJSONArray("memories").length())
    }

    @Test fun recallJsonAfterWarnings() {
        val out = "armanx-mem: embeddings off (x); keyword search only\n" +
            "{\"mode\": \"keyword\", \"profile\": \"- Name: Ali\", \"pinned\": [{\"id\": 3, \"kind\": \"preference\", \"text\": \"Persian\", \"pinned\": true}], " +
            "\"items\": [{\"id\": 1, \"kind\": \"fact\", \"text\": \"Tehran\", \"score\": 0.03}], \"summaries\": [{\"summary\": \"s1\"}], \"files\": [{\"path\": \"/a/b.md\", \"text\": \"t\"}]}"
        val r = Memory.parseRecall(out)!!
        assertEquals("keyword", r.mode)
        assertEquals(listOf(3L), r.pinned.map { it.id })
        assertEquals(0.03, r.items[0].score, 1e-9)
        assertEquals(listOf("s1"), r.summaries)
        assertEquals("/a/b.md" to "t", r.files[0])
        assertNull(Memory.parseRecall("{\"error\": \"x\"}"))
        assertNull(Memory.parseRecall(null))
    }

    @Test fun commandsAreQuoted() {
        assertEquals("'it'\"'\"'s'", Memory.q("it's"))
        assertTrue(Memory.recallCommand("a'b; rm -rf /").endsWith("-- 'a'\"'\"'b; rm -rf /'"))
        assertEquals("armanx-mem --json add --kind fact --source 'app' --pin -- 'x'", Memory.addCommand("x", "fact", pinned = true))
        assertTrue(Memory.listCommand(null).contains(" list "))
        assertTrue(Memory.listCommand("tea").contains(" search "))
        assertEquals("armanx-mem --json forget 1 2", Memory.forgetCommand(listOf(1, 2)))
    }

    @Test fun summaryTiming() {
        // 4.0: every 3 user turns (was 6), and on leaving with one new turn (was 2)
        assertFalse(Memory.shouldSummarize(2, 0, leaving = false))
        assertTrue(Memory.shouldSummarize(3, 0, leaving = false))
        assertFalse(Memory.shouldSummarize(6, 6, leaving = true))
        assertTrue(Memory.shouldSummarize(7, 6, leaving = true))
        val t = Memory.transcript((1..200).map { (if (it % 2 == 1) "user" else "assistant") to "message $it " + "y".repeat(200) }, 500)
        assertTrue(t.contains("message 200") && !t.contains("message 1 "))
        assertTrue(LocalLlm.estimateTokens(t) < 560)
    }

    @Test fun offlineAgentsGetTheProfile() {
        val p = LocalLlm.offlinePrompt(listOf("armanx-wiki", "armanx-mem"), profile)
        assertTrue(p.startsWith(LocalLlm.SHORT_PROMPT))
        assertTrue(p.contains("armanx-mem search") && p.contains("search in English") && p.contains("Name: Ali"))
        assertEquals(LocalLlm.SHORT_PROMPT, LocalLlm.offlinePrompt(emptyList(), ""))
    }
}
