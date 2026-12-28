package com.ayar.agent.chat

import com.ayar.agent.api.HiddenContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.0: memory query building, summary scheduling, the main thread's window and rolling summary, «یادت باشه», notes. */
class ThreadMemoryTest {
    private fun roles(vararg r: String) = r.toList()

    // ---------------------------------------------------------------- query

    @Test fun queryStartsWithTheMessageAndAddsTheTopic() {
        val hist = listOf(
            "user" to "گوشی سامسونگ A55 خوبه؟",
            "assistant" to "A55 گوشی میان‌رده‌ای است با باتری خوب و دوربین قابل قبول…",
            "user" to "دوربینش در شب چطوره؟",
            "assistant" to "در نور کم متوسط است.",
        )
        val q = ThreadMemory.buildQuery("و قیمتش؟", hist)
        val lines = q.lines()
        assertEquals("و قیمتش؟", lines[0])
        assertTrue("previous user turns give the topic", q.contains("A55") && q.contains("دوربینش"))
        assertTrue("start of the last answer", q.contains("در نور کم"))
    }

    @Test fun queryDropsDuplicatesAndIsCapped() {
        val hist = listOf("user" to "hello world", "assistant" to "hi", "user" to "Hello   World")
        val q = ThreadMemory.buildQuery("hello world", hist)
        assertEquals(1, q.lines().count { it.equals("hello world", ignoreCase = true) })
        val long = ThreadMemory.buildQuery("x".repeat(5000), listOf("user" to "y".repeat(5000)))
        assertTrue(long.length <= ThreadMemory.QUERY_MAX_CHARS)
        assertEquals("", ThreadMemory.buildQuery("  ", emptyList()))
    }

    // ---------------------------------------------------------------- scheduling

    @Test fun summariesEveryThreeTurnsAndOnLeaving() {
        assertEquals(3, ThreadMemory.SUMMARY_EVERY)
        assertFalse(ThreadMemory.shouldSummarize(2, 0, leaving = false))
        assertTrue(ThreadMemory.shouldSummarize(3, 0, leaving = false))
        assertFalse(ThreadMemory.shouldSummarize(5, 3, leaving = false))
        assertTrue(ThreadMemory.shouldSummarize(6, 3, leaving = false))
        assertFalse(ThreadMemory.shouldSummarize(3, 3, leaving = true))
        assertTrue(ThreadMemory.shouldSummarize(4, 3, leaving = true))
    }

    @Test fun compactionEverySixTurnsOrAtTheTokenCeiling() {
        // 5.3: every 6 turns (was 12), or sooner when the measured context passes the ceiling
        assertEquals(6, ThreadMemory.COMPACT_EVERY)
        assertFalse(ThreadMemory.shouldCompact(5, 0))
        assertTrue(ThreadMemory.shouldCompact(6, 0))
        assertFalse(ThreadMemory.shouldCompact(11, 6))
        assertTrue(ThreadMemory.shouldCompact(12, 6))
        assertTrue(ThreadMemory.shouldCompact(3, 0, ThreadMemory.COMPACT_TOKENS))
        assertTrue(ThreadMemory.shouldCompact(3, 0, 66_700)) // the screenshot that started this
        assertFalse(ThreadMemory.shouldCompact(3, 0, ThreadMemory.COMPACT_TOKENS - 1))
        assertFalse(ThreadMemory.shouldCompact(3, 3, 66_700)) // just compacted: nothing new to fold
        assertFalse(ThreadMemory.shouldCompact(3, 0, null)) // server does not report usage: turn counter only
    }

    @Test fun onlineContextBudgetsAreHalved() {
        // 5.3: the block is stored in the history and re-read every call, so it stays small
        assertEquals(300, ThreadMemory.ONLINE_MEMORY_BUDGET)
        val rolling = (1..200).joinToString("\n") { "line $it of the rolling summary" }
        val b = ThreadMemory.contextBlock(null, rolling, null)!!
        assertTrue(ThreadMemory.tokens(b) <= 300)
    }

    // ---------------------------------------------------------------- window

    @Test fun windowKeepsTheNewestUserTurns() {
        val r = roles("user", "assistant", "user", "assistant", "user", "assistant")
        assertEquals(2, ThreadMemory.windowStart(r, 2))
        assertEquals(4, ThreadMemory.windowStart(r, 1))
        assertEquals(0, ThreadMemory.windowStart(r, 6)) // fewer turns than kept: everything
        assertEquals(r.size, ThreadMemory.windowStart(r, 0))
        assertEquals(0, ThreadMemory.windowStart(emptyList(), 3))
    }

    @Test fun sendFromNeverDropsAnUnsummarisedTurn() {
        // 10 exchanges
        val r = (1..10).flatMap { listOf("user", "assistant") }
        // all summarised up to turn 9: keep the newest 6
        assertEquals(ThreadMemory.windowStart(r, 6), ThreadMemory.sendFrom(r, 9, 6))
        assertEquals(8, ThreadMemory.sendFrom(r, 9, 6))
        // only 2 summarised: turns 3..10 are not in the rolling summary yet, so they all go
        assertEquals(4, ThreadMemory.sendFrom(r, 2, 6))
        // nothing summarised: everything goes
        assertEquals(0, ThreadMemory.sendFrom(r, 0, 6))
    }

    // ---------------------------------------------------------------- summaries

    @Test fun plainNoteKeepsQuestionAndAnswer() {
        val n = ThreadMemory.plainNote(listOf("user" to "پایتخت فرانسه؟", "assistant" to "پاریس.", "user" to "و آلمان؟"))
        assertEquals("User asked: پایتخت فرانسه؟ → Answer: پاریس.\nUser asked: و آلمان؟", n)
        val long = ThreadMemory.plainNote((1..40).flatMap { listOf("user" to "question $it " + "x".repeat(100), "assistant" to "answer $it") }, 600)
        assertTrue(long.length <= 600)
        assertTrue("newest exchanges are kept", long.contains("question 40"))
        assertEquals("", ThreadMemory.plainNote(emptyList()))
    }

    @Test fun rollingSummaryDropsTheOldestLines() {
        var r = ""
        for (i in 1..50) r = ThreadMemory.appendRolling(r, "piece number $i " + "y".repeat(60), 500)
        assertTrue(r.length <= 500)
        assertTrue(r.contains("piece number 50"))
        assertFalse(r.contains("piece number 1 "))
        assertEquals("a", ThreadMemory.appendRolling("a", "  "))
        assertEquals("a\nb", ThreadMemory.appendRolling("a", "b"))
    }

    // ---------------------------------------------------------------- «یادت باشه»

    @Test fun rememberRequests() {
        assertEquals("فردا ساعت ۹ جلسه دارم", ThreadMemory.rememberRequest("یادت باشه که فردا ساعت ۹ جلسه دارم"))
        assertEquals("من گیاهخوارم", ThreadMemory.rememberRequest("یادت باشه: من گیاهخوارم."))
        assertEquals("تولد مادرم ۱۲ اسفند است", ThreadMemory.rememberRequest("لطفاً به خاطر بسپار تولد مادرم ۱۲ اسفند است"))
        assertEquals("اسم سگم پاپی است", ThreadMemory.rememberRequest("اسم سگم پاپی است، یادت باشه"))
        assertEquals("I prefer short answers", ThreadMemory.rememberRequest("Remember that I prefer short answers"))
        assertEquals("my build server is pi4", ThreadMemory.rememberRequest("please remember: my build server is pi4"))
        assertNull(ThreadMemory.rememberRequest("Remember when we went to Shiraz?"))
        assertNull(ThreadMemory.rememberRequest("یادت هست دیروز چی گفتم؟"))
        assertNull("no secrets", ThreadMemory.rememberRequest("یادت باشه رمز وای‌فای 12345678 است"))
        assertNull("nothing left", ThreadMemory.rememberRequest("یادت باشه"))
        assertNull(ThreadMemory.rememberRequest(""))
    }

    // ---------------------------------------------------------------- context block

    @Test fun contextBlockJoinsWhatThereIs() {
        assertNull(ThreadMemory.contextBlock(null, " ", null))
        val b = ThreadMemory.contextBlock("[Long-term memory, private to this user]\nAbout the user:\nArman", "older summary", "- 2026-12-26 · online · built it", "app")
        assertNotNull(b)
        assertTrue(b!!.startsWith("[Long-term memory"))
        assertTrue(b.contains("[Earlier in this conversation"))
        assertTrue(b.contains("older summary"))
        assertTrue(b.contains("[Project notes — app"))
        val onlyRolling = ThreadMemory.contextBlock(null, (1..200).joinToString("\n") { "line $it of the rolling summary" }, null, rollingTokens = 80)!!
        assertTrue("the newest part of the rolling summary is kept", onlyRolling.contains("line 200"))
        assertFalse(onlyRolling.contains("line 1 of"))
    }

    // ---------------------------------------------------------------- project notes

    @Test fun projectNotes() {
        assertTrue(ThreadMemory.isProjectDir("/root/projects/app"))
        assertTrue(ThreadMemory.isProjectDir("/root/projects/app/"))
        assertFalse(ThreadMemory.isProjectDir("/root/projects"))
        assertFalse(ThreadMemory.isProjectDir("/root/projects/"))
        assertFalse(ThreadMemory.isProjectDir(""))
        assertFalse(ThreadMemory.isProjectDir(null))
        assertFalse(ThreadMemory.isProjectDir("/sdcard/x"))
        val line = ThreadMemory.notesLine(0L, "online", "fix\nthe   build " + "z".repeat(300))
        assertTrue(line.startsWith("- 19") || line.startsWith("- 20"))
        assertTrue(line.contains(" · online · fix the build "))
        assertFalse(line.contains("\n"))
        assertTrue(line.endsWith("…"))
        val notes = ThreadMemory.NOTES_HEADER + (1..200).joinToString("\n") { "- line $it" }
        val tail = ThreadMemory.notesTail(notes, 300)!!
        assertTrue(tail.length <= 300)
        assertTrue(tail.endsWith("- line 200"))
        assertTrue("whole lines only", tail.startsWith("- line"))
        assertNull(ThreadMemory.notesTail("  "))
    }

    // ---------------------------------------------------------------- OpenCode 2 hidden context

    @Test fun hiddenContextRoundTrip() {
        val w = HiddenContext.wrap("memory block", "سلام")
        assertTrue(w.startsWith(HiddenContext.START))
        assertEquals("سلام", HiddenContext.strip(w))
        assertEquals("سلام", HiddenContext.wrap(null, "سلام"))
        assertEquals("plain", HiddenContext.strip("plain"))
    }
}
