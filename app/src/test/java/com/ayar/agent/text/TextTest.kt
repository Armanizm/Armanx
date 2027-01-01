package com.ayar.agent.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BidiTest {
    @Test fun first_strong() {
        assertEquals(true, Bidi.firstStrongRtl("سلام world"))
        assertEquals(false, Bidi.firstStrongRtl("hello دنیا"))
        assertEquals(true, Bidi.firstStrongRtl("123 فایل"))
        assertNull(Bidi.firstStrongRtl("123 !?"))
        // inline code is skipped when deciding direction
        assertEquals(true, Bidi.firstStrongRtl("`npm install` را اجرا کن"))
    }

    @Test fun mostly_rtl() {
        assertTrue(Bidi.isMostlyRtl("فایل main.kt را باز کن"))
        assertFalse(Bidi.isMostlyRtl("Open the file main.kt please"))
        assertFalse(Bidi.isMostlyRtl("1234"))
        assertTrue(Bidi.isMostlyRtl("fix bug در صفحهٔ ورود کاربر"))
    }

    @Test fun isolates() {
        assertEquals("\u2068abc\u2069", Bidi.isolate("abc"))
        assertEquals("\u2066a/b\u2069", Bidi.ltr("a/b"))
        assertEquals("x", Bidi.stripControls("\u2066x\u2069\u200f"))
    }

    @Test fun isolate_latin_runs_only_in_rtl_paragraphs() {
        val s = Bidi.isolateLatinRuns("فایل src/main.kt را ویرایش کن.")
        assertEquals("فایل \u2066src/main.kt\u2069 را ویرایش کن.", s)
        assertEquals("edit src/main.kt now", Bidi.isolateLatinRuns("edit src/main.kt now"))
        assertEquals("با \u2066git push --force\u2069 نه!", Bidi.isolateLatinRuns("با git push --force نه!"))
    }

    @Test fun digits() {
        assertEquals("۴۰۹۶", Bidi.toPersianDigits("4096"))
        assertEquals("4096", Bidi.toAsciiDigits("۴۰۹۶"))
        assertEquals("49374", Bidi.toAsciiDigits("٤٩٣٧٤"))
    }
}

class MarkdownTest {
    @Test fun splits_fenced_code() {
        val seg = Markdown.segments("متن اول\n```kotlin\nfun a() = 1\n```\nبعد")
        assertEquals(3, seg.size)
        assertEquals(Markdown.Segment.Prose("متن اول"), seg[0])
        assertEquals(Markdown.Segment.Code("kotlin", "fun a() = 1", true), seg[1])
        assertEquals(Markdown.Segment.Prose("بعد"), seg[2])
    }

    @Test fun unclosed_fence_while_streaming() {
        val seg = Markdown.segments("hi\n```py\nprint(1)")
        assertEquals(Markdown.Segment.Code("py", "print(1)", false), seg[1])
    }

    @Test fun inline_styles() {
        val l = Markdown.inline("run `ls -la` then **build** and *test* [docs](https://opencode.ai)")
        assertEquals("run ls -la then build and test docs", l.text)
        val styles = l.spans.map { it.style to l.text.substring(it.start, it.end) }
        assertTrue(Markdown.Style.CODE to "ls -la" in styles)
        assertTrue(Markdown.Style.BOLD to "build" in styles)
        assertTrue(Markdown.Style.ITALIC to "test" in styles)
        assertEquals("https://opencode.ai", l.spans.first { it.style == Markdown.Style.LINK }.url)
    }

    @Test fun snake_case_is_not_italic() {
        assertEquals("my_var_name", Markdown.inline("my_var_name").text)
    }

    @Test fun line_kinds() {
        assertEquals(Markdown.LineKind.H2, Markdown.parseLine("## عنوان").kind)
        assertEquals("عنوان", Markdown.parseLine("## عنوان").text)
        assertEquals(Markdown.LineKind.BULLET, Markdown.parseLine("- مورد").kind)
        val n = Markdown.parseLine("2. دوم")
        assertEquals(Markdown.LineKind.NUMBERED, n.kind); assertEquals("2.", n.marker)
        assertEquals(Markdown.LineKind.QUOTE, Markdown.parseLine("> نقل").kind)
        assertEquals(Markdown.LineKind.RULE, Markdown.parseLine("---").kind)
    }
}


class SpeechTextTest {
    @Test fun inserts_at_selection_without_losing_surrounding_text() {
        val result = SpeechText.insert("hello world", 6, 11, "Nova assistant")
        assertEquals("hello Nova assistant", result.text)
        assertEquals(20, result.cursor)
    }

    @Test fun inserts_persian_speech_with_spacing_and_cursor() {
        val result = SpeechText.insert("سلامدنیا", 4, 8, "خوبی")
        assertEquals("سلام خوبی", result.text)
        assertEquals(9, result.cursor)
    }

    @Test fun empty_recognition_does_not_change_draft() {
        val result = SpeechText.insert("draft", 2, 2, "  ")
        assertEquals("draft", result.text)
        assertEquals(2, result.cursor)
    }
}
