package com.ayar.agent.text

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.3 Markdown: tables, strike, bare links, nested / task lists, per-line direction, language labels. */
class MarkdownV13Test {
    @Test fun pipe_table_is_its_own_segment() {
        val seg = Markdown.segments("جدول:\n| نام | مقدار |\n|:---|---:|\n| a | `1` |\n| b \\| c | 2 |\nپایان")
        assertEquals(3, seg.size)
        val t = seg[1] as Markdown.Segment.Table
        assertEquals(listOf("نام", "مقدار"), t.header)
        assertEquals(listOf(listOf("a", "`1`"), listOf("b | c", "2")), t.rows)
        assertEquals(listOf(Markdown.Align.START, Markdown.Align.END), t.aligns)
        assertTrue(Markdown.tableRtl(t))
        assertEquals(Markdown.Segment.Prose("پایان"), seg[2])
    }

    @Test fun short_rows_are_padded_and_non_tables_stay_prose() {
        val t = Markdown.segments("|a|b|c|\n|---|---|---|\n|1|\n")[0] as Markdown.Segment.Table
        assertEquals(listOf("1", "", ""), t.rows[0])
        assertFalse(Markdown.tableRtl(t))
        // a lone pipe in a sentence is not a table
        assertEquals(1, Markdown.segments("a | b\nnext line").size)
        assertTrue(Markdown.segments("a | b\nnext line")[0] is Markdown.Segment.Prose)
    }

    @Test fun fence_with_info_string_and_blank_first_line() {
        val seg = Markdown.segments("```python title=\"x.py\"\n\nprint(1)\n```")
        assertEquals(Markdown.Segment.Code("python", "\nprint(1)", true), seg[0])
    }

    @Test fun strike_bare_links_and_escapes() {
        val l = Markdown.inline("~~old~~ see https://opencode.ai/docs. and \\*not italic\\*")
        assertEquals("old see https://opencode.ai/docs. and *not italic*", l.text)
        assertTrue(l.spans.any { it.style == Markdown.Style.STRIKE && l.text.substring(it.start, it.end) == "old" })
        val link = l.spans.first { it.style == Markdown.Style.LINK }
        assertEquals("https://opencode.ai/docs", link.url) // trailing period is not part of the URL
        assertFalse(l.spans.any { it.style == Markdown.Style.ITALIC })
    }

    @Test fun link_inside_persian_sentence() {
        val l = Markdown.inline("مستندات را در https://opencode.ai ببینید،")
        assertEquals("https://opencode.ai", l.spans.single().url)
    }

    @Test fun nested_and_task_lists() {
        val a = Markdown.parseLine("    - زیرمورد")
        assertEquals(Markdown.LineKind.BULLET, a.kind); assertEquals(2, a.indent)
        val t = Markdown.parseLine("- [x] انجام شد")
        assertEquals(Markdown.LineKind.TASK, t.kind); assertEquals("☑", t.marker); assertEquals("انجام شد", t.text)
        assertEquals("☐", Markdown.parseLine("* [ ] todo").marker)
        val n = Markdown.parseLine("  3) third")
        assertEquals(Markdown.LineKind.NUMBERED, n.kind); assertEquals("3.", n.marker); assertEquals(1, n.indent)
        assertEquals("Title", Markdown.parseLine("### Title ###").text)
    }

    @Test fun line_direction() {
        assertEquals(true, Markdown.lineRtl("فایل `src/main/App.kt` را باز کن"))
        assertEquals(false, Markdown.lineRtl("Run the tests with gradle"))
        assertEquals(true, Markdown.lineRtl("Python یک زبان برنامه‌نویسی است"))
        assertEquals(true, Markdown.lineRtl("`npm install` را اجرا کن"))
        assertNull(Markdown.lineRtl("1. 2. 3."))
        assertEquals(false, Markdown.lineRtl("see https://فارسی.example for docs"))
    }

    @Test fun directions_inherit_for_letterless_lines() {
        val d = Markdown.directions(listOf("123", "سلام", "---", "Hello world", "42"), default = false)
        assertArrayEquals(booleanArrayOf(true, true, true, false, false), d)
        assertArrayEquals(booleanArrayOf(true), Markdown.directions(listOf("***"), default = true))
    }

    @Test fun language_labels() {
        assertEquals("Kotlin", Markdown.langLabel("kt"))
        assertEquals("Bash", Markdown.langLabel("bash"))
        assertEquals("code", Markdown.langLabel(""))
        assertEquals("elixir", Markdown.langLabel("elixir"))
        assertEquals("Python", Markdown.langLabel("{.py}"))
    }
}

class SpeechTextTest {
    @Test fun inserts_with_spacing() {
        assertEquals(SpeechText.Result("سلام دنیا", 9), SpeechText.insert("سلام", 4, 4, "دنیا"))
        assertEquals(SpeechText.Result("fix the bug now", 11), SpeechText.insert("fix now", 4, 4, "the bug"))
        assertEquals(SpeechText.Result("hello.", 5), SpeechText.insert(".", 0, 0, " hello "))
        assertEquals(SpeechText.Result("abc", 3), SpeechText.insert("abc", 3, 3, "  "))
        // a selection is replaced; out-of-range cursors are clamped
        assertEquals(SpeechText.Result("a new c", 5), SpeechText.insert("a old c", 2, 5, "new"))
        assertEquals("x y", SpeechText.insert("x", 99, 99, "y").text)
    }
}
