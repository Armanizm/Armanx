package com.ayar.agent.chat

import com.ayar.agent.agent.AgentStep
import com.ayar.agent.agent.StepStatus
import com.ayar.agent.api.AgentEvent
import com.ayar.agent.api.ToolStatus
import com.ayar.agent.chat.StepTimeline.Entry
import com.ayar.agent.chat.StepTimeline.Kind
import com.ayar.agent.chat.StepTimeline.Piece
import com.ayar.agent.chat.StepTimeline.State
import com.ayar.agent.chat.StepTimeline.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.5 agent step timeline: grouping, narration, totals, Persian labels, online blocks and offline steps. */
class StepTimelineTest {
    private fun cmd(k: String, ms: Long = 1000, st: State = State.OK) = Piece.Tool(Step(k, Kind.COMMAND, "bash", "ls $k", st, ms))
    private fun edit(k: String, ms: Long = 500) = Piece.Tool(Step(k, Kind.EDIT, "edit_file", "a.kt", State.OK, ms))

    @Test fun kinds() {
        assertEquals(Kind.COMMAND, StepTimeline.kindOf("bash"))
        assertEquals(Kind.COMMAND, StepTimeline.kindOf("run_shell"))
        assertEquals(Kind.EDIT, StepTimeline.kindOf("edit_file"))
        assertEquals(Kind.READ, StepTimeline.kindOf("read"))
        assertEquals(Kind.SEARCH, StepTimeline.kindOf("search_code"))
        assertEquals(Kind.WEB, StepTimeline.kindOf("fetch_url"))
        assertEquals(Kind.MEMORY, StepTimeline.kindOf("memory_search"))
        assertEquals(Kind.SKILL, StepTimeline.kindOf("skill_load"))
        assertEquals(Kind.PHONE, StepTimeline.kindOf("phone_notify"))
        assertEquals(Kind.THINK, StepTimeline.kindOf(null))
        assertEquals(Kind.OTHER, StepTimeline.kindOf("todowrite"))
    }

    @Test fun consecutiveToolsGroupAndNarrationSplitsThem() {
        val e = StepTimeline.build(listOf(Piece.Say("a", "  I'll start   by running the tests. "), cmd("1"), cmd("2"),
            Piece.Say("b", "Two findings."), cmd("3"), edit("4"), Piece.Say("c", "   "), cmd("5")))
        assertEquals(listOf("n:a", "g:1", "n:b", "g:3"), e.map { it.key })
        assertEquals("I'll start by running the tests.", (e[0] as Entry.Narration).text)
        val g = e[3] as Entry.Group
        assertEquals(3, g.steps.size); assertEquals(2, g.commands); assertEquals(1, g.others); assertEquals(2500L, g.durationMs)
        val t = StepTimeline.totals(e)
        assertEquals(4, t.commands); assertEquals(1, t.others); assertEquals(4500L, t.durationMs); assertEquals(5, t.steps)
    }

    @Test fun headlineAndDurationsInPersian() {
        val pieces = (1..11).map { cmd("$it", 2427) } + listOf(edit("e1", 0), edit("e2", 0))
        val t = StepTimeline.totals(StepTimeline.build(pieces))
        assertEquals("۱۱ فرمان، ۲ مرحلهٔ دیگر", StepTimeline.headline(t, fa = true))
        assertEquals("11 commands · 2 other steps", StepTimeline.headline(t, fa = false))
        assertEquals("۲۶٫۷ث", StepTimeline.seconds(t.durationMs, fa = true))
        assertEquals("26.7s", StepTimeline.seconds(t.durationMs, fa = false))
        assertEquals("۱د ۵ث", StepTimeline.seconds(65_000, fa = true))
        assertEquals("", StepTimeline.seconds(0, fa = true))
        val onlyEdits = StepTimeline.totals(StepTimeline.build(listOf(edit("x"), edit("y"))))
        assertEquals("۲ مرحله", StepTimeline.headline(onlyEdits, true))
        val failed = StepTimeline.totals(StepTimeline.build(listOf(cmd("f", st = State.FAILED))))
        assertEquals("۱ فرمان، ۱ خطا", StepTimeline.headline(failed, true))
        assertEquals("در حال فکر", StepTimeline.headline(StepTimeline.totals(emptyList()), true))
        val g = StepTimeline.build(listOf(cmd("1"), edit("2"))).single() as Entry.Group
        assertEquals("۲ مرحله" to "اجرای فرمان، ویرایش فایل", StepTimeline.groupTitle(g, true))
        val g2 = StepTimeline.build(listOf(cmd("1"), cmd("2"))).single() as Entry.Group
        assertEquals("۲ فرمان", StepTimeline.groupTitle(g2, true).first)
    }

    @Test fun runningState() {
        val e = StepTimeline.build(listOf(cmd("1"), cmd("2", 0, State.RUNNING)))
        assertTrue(StepTimeline.totals(e).running)
    }

    @Test fun detailReadsTheUsefulArgument() {
        assertEquals("npm test", StepTimeline.detailOf("{\"command\":\"npm test\\nmore\",\"timeout\":5}"))
        assertEquals("/root/a.kt", StepTimeline.detailOf("{\"filePath\":\"/root/a.kt\"}"))
        assertEquals("ls -la", StepTimeline.detailOf("ls -la\nsecond"))
        assertEquals("", StepTimeline.detailOf(null))
        assertTrue(StepTimeline.detailOf("x".repeat(300)).length <= 90)
    }

    @Test fun onlineBlocksNarrationBeforeTheLastToolAnswerAfter() {
        val st = ChatState("s", clock = { 1000L })
        st.apply(AgentEvent.TextDelta("s", "m", "t0", "Let me look."))
        st.apply(AgentEvent.ToolUpdate("s", "m", "c1", "bash", ToolStatus.RUNNING, "{\"command\":\"ls\"}", null))
        st.apply(AgentEvent.ToolUpdate("s", "m", "c1", null, ToolStatus.COMPLETED, null, "a b"))
        st.apply(AgentEvent.TextDelta("s", "m", "t1", "Found two files."))
        st.apply(AgentEvent.ToolUpdate("s", "m", "c2", "read", ToolStatus.COMPLETED, "{\"filePath\":\"a\"}", "x"))
        st.apply(AgentEvent.TextDelta("s", "m", "t2", "Done: there are **2** files."))
        val a = st.items.last() as ChatItem.Assistant
        assertEquals("Done: there are **2** files.", a.shownAnswer)
        assertTrue(a.answerText.contains("Let me look.")) // the full text is still there (copy)
        val e = StepTimeline.build(StepTimeline.pieces(a.blocks))
        assertEquals(listOf("n:t0", "g:tool:c1", "n:t1", "g:tool:c2"), e.map { it.key })
        assertEquals("ls", (e[1] as Entry.Group).steps[0].detail)
        assertEquals(Kind.READ, (e[3] as Entry.Group).steps[0].kind)
        // a message with narration and tools only is folded with its neighbours like a tool-only one
        val st2 = ChatState("s")
        st2.apply(AgentEvent.TextDelta("s", "m1", "t0", "Checking."))
        st2.apply(AgentEvent.ToolUpdate("s", "m1", "c1", "bash", ToolStatus.COMPLETED, "ls", "ok"))
        st2.apply(AgentEvent.ToolUpdate("s", "m2", "c2", "bash", ToolStatus.COMPLETED, "pwd", "ok"))
        assertTrue(ToolGrouping.group(st2.items).any { it is DisplayRow.ToolGroup })
    }

    @Test fun liveToolsGetADuration() {
        var t = 10_000L
        val st = ChatState("s", clock = { t })
        st.apply(AgentEvent.ToolUpdate("s", "m", "c1", "bash", ToolStatus.RUNNING, "ls", null))
        t += 2400
        st.apply(AgentEvent.ToolUpdate("s", "m", "c1", null, ToolStatus.COMPLETED, null, "ok"))
        val b = (st.items.last() as ChatItem.Assistant).blocks.single()
        assertEquals(2400L, b.durationMs)
    }

    @Test fun offlineAgentStepsBecomeNarrationAndTools() {
        val steps = listOf(
            AgentStep(1, StepStatus.DONE, "اول فهرست فایل‌ها را می‌گیرم.", "list_dir", "{\"path\":\"/sdcard/Download\"}", "a\nb", durationMs = 1200),
            AgentStep(2, StepStatus.FAILED, "", "run_shell", "{\"command\":\"du -sh *\"}", "error", durationMs = 300),
            AgentStep(3, StepStatus.DENIED, "حذف لازم است.", "delete_path", "{\"path\":\"x\"}"),
            AgentStep(4, StepStatus.THINKING),
        )
        val e = StepTimeline.build(StepTimeline.fromAgentSteps(steps))
        assertEquals(listOf("n:t1", "g:s1", "n:t3", "g:s3"), e.map { it.key })
        val g1 = e[1] as Entry.Group
        assertEquals(listOf(Kind.READ, Kind.COMMAND), g1.steps.map { it.kind })
        assertEquals("/sdcard/Download", g1.steps[0].detail)
        assertEquals(1, g1.errors)
        val g2 = e[3] as Entry.Group
        assertEquals(listOf(State.DENIED, State.RUNNING), g2.steps.map { it.state })
        assertTrue(g2.running)
    }
}
