package com.ayar.agent.chat

import com.ayar.agent.data.LangSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.5.1: friendly chat titles, short model names for the composer chip, language sync decisions. */
class Titles351Test {
    @Test fun opencode_placeholders_are_detected() {
        for (t in listOf("New session - 2026-12-24T21:52:58.210Z", "Child session - 2026-01-02T03:04:05Z", "2026-12-24T21:52:58.210Z",
                "", "  ", "New session", "new session — 2026-12-24 21:52", "Untitled"))
            assertTrue(t, ChatTitles.isPlaceholder(t))
        for (t in listOf("Fix the login bug", "اجرای آزمون‌ها", "Release 2026 plan", "Session notes"))
            assertFalse(t, ChatTitles.isPlaceholder(t))
    }

    @Test fun display_never_returns_a_raw_stamp() {
        assertEquals("New chat", ChatTitles.display("New session - 2026-12-24T21:52:58.210Z", "New chat"))
        assertEquals("گفتگوی تازه", ChatTitles.display(null, "گفتگوی تازه"))
        assertEquals("یه اپ اندروید ساده بساز", ChatTitles.display("New session - 2026-12-24T21:52:58.210Z", "x", "یه اپ اندروید ساده بساز"))
        assertEquals("Build a simple Android app", ChatTitles.display("", "x", "Build a simple Android app"))
        assertEquals("Build a simple Android app for…", ChatTitles.display("", "x", "Build a simple Android app for my notes please"))
        assertEquals("Deploy notes", ChatTitles.display("Deploy notes - 2026-12-24T21:52:58Z", "x"))
        assertEquals("Fix the login bug", ChatTitles.display("Fix the login bug", "x", "something else"))
        for (raw in listOf("New session - 2026-12-24T21:52:58.210Z", "Report 2026-12-24T21:52:58.210Z", "2026-12-24T21:52:58Z"))
            assertFalse(raw, ChatTitles.hasRawStamp(ChatTitles.display(raw, "New chat")))
    }

    @Test fun first_words_are_short_and_end_once() {
        assertEquals(null, ChatTitles.firstWords("   "))
        assertEquals("hi", ChatTitles.firstWords("hi"))
        val long = ChatTitles.firstWords("x".repeat(80))!!
        assertTrue(long.length <= 41 && long.count { it == '…' } == 1)
    }

    @Test fun model_chip_names_are_short_without_free_or_stamps() {
        assertEquals("DeepSeek V3.1", ChatChrome.shortModelName("DeepSeek: DeepSeek V3.1 Terminus (free) h 1214 Free"))
        assertEquals("deepseek-chat", ChatChrome.shortModelName("deepseek/deepseek-chat"))
        assertEquals("Qwen3.5 4B", ChatChrome.shortModelName("Qwen3.5 4B · آفلاین"))
        assertEquals("Qwen3.5-4B-Instruct", ChatChrome.shortModelName("Qwen3.5-4B-Instruct-Q4_K_M.gguf"))
        assertEquals("Claude Sonnet 4.5", ChatChrome.shortModelName("Claude Sonnet 4.5 (20250929)"))
        assertEquals("Big Pickle", ChatChrome.shortModelName("Big Pickle Free"))
        for (n in listOf("DeepSeek: DeepSeek V3.1 Terminus (free) h 1214 Free", "qwen/qwen3-coder-480b-a35b-instruct:free", "GPT-5 Codex 2025-11-01")) {
            val s = ChatChrome.shortModelName(n)
            assertFalse(n, s.contains("…") || s.contains("free", true) || s.isBlank())
        }
        assertTrue(ChatChrome.looksFree("qwen/qwen3-coder:free") && ChatChrome.looksFree("Grok Code Fast 1 Free") && !ChatChrome.looksFree("Freedom 7B"))
    }

    @Test fun language_choice_is_kept_and_mirrored() {
        // the user picked English in the app: kept, and written to the system per-app language
        assertEquals(LangSync.Action.PushToSystem("en"), LangSync.decide("en", "", null))
        assertEquals(LangSync.Action.None, LangSync.decide("en", "en", "en"))
        assertEquals(LangSync.Action.None, LangSync.decide("fa", "fa-IR", "fa"))
        // changed later in Android's app-language settings: adopted
        assertEquals(LangSync.Action.AdoptFromSystem("fa"), LangSync.decide("en", "fa", "en"))
        // an old system value we never wrote does not override the in-app choice
        assertEquals(LangSync.Action.PushToSystem("en"), LangSync.decide("en", "fa", null))
        assertEquals(LangSync.Action.PushToSystem("fa"), LangSync.decide("fa", "de", "fa"))
    }
}
