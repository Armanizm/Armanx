package com.ayar.agent.chat

import com.ayar.agent.chat.ChatChrome.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 3.1: the chip row moved into the top ⋮ menu; the model lives in the header chip. */
class ChatChromeTest {
    @Test fun menu_starts_with_model_and_new_chat() {
        val idle = ChatChrome.onlineMenu(busy = false)
        assertEquals(listOf(Entry.MODEL, Entry.NEW_CHAT, Entry.MORE, Entry.RENAME, Entry.SESSIONS, Entry.SETTINGS), idle)
    }

    @Test fun stop_only_while_working_right_after_new_chat() {
        assertFalse(Entry.STOP in ChatChrome.onlineMenu(busy = false))
        val busy = ChatChrome.onlineMenu(busy = true)
        assertEquals(Entry.STOP, busy[2])
        assertEquals(7, busy.size)
    }

    @Test fun every_former_chip_has_a_menu_home() {
        // 3.0.1 chip row: model, stop, «گفتگوی تازه», «⋯ بیشتر»
        val all = ChatChrome.onlineMenu(busy = true).toSet()
        assertTrue(all.containsAll(listOf(Entry.MODEL, Entry.STOP, Entry.NEW_CHAT, Entry.MORE)))
    }

    @Test fun chip_label_drops_provider_and_keeps_short_names() {
        assertEquals("deepseek-chat", ChatChrome.chipLabel("deepseek/deepseek-chat"))
        assertEquals("Qwen3.5 4B", ChatChrome.chipLabel("  Qwen3.5 4B "))
        assertEquals("a/", ChatChrome.chipLabel("a/")) // trailing slash: nothing after it, keep as is
    }

    @Test fun chip_label_shortens_in_the_middle() {
        val long = "openrouter/qwen3.5-4b-instruct-2507-ud-q4_k_xl-gguf"
        val s = ChatChrome.chipLabel(long, 24)
        assertEquals(24, s.length)
        assertTrue(s.startsWith("qwen3.5-4b"))
        assertTrue(s.endsWith("xl-gguf"))
        assertTrue("…" in s)
        assertEquals("abcdef", ChatChrome.chipLabel("abcdef", 3)) // nonsense limits never crash
    }

    @Test fun chat_screen_has_no_bottom_chip_row() {
        val f = listOf(File("src/main/java/com/ayar/agent/ui/ChatActivity.kt"), File("app/src/main/java/com/ayar/agent/ui/ChatActivity.kt")).first { it.exists() }
        val src = f.readText()
        assertFalse("chip row helper is back", "addChip(" in src)
        // 3.5: the model chip lives inside the composer card (spec of 3.5), never in a separate chip row
        assertTrue("model chip only inside the composer card", "Composer35.card(this, input, attachBtn, sh.view, modelChip, micBtn, sendBtn)" in src)
        assertFalse("a second model chip view", Regex("addView\\(modelChip").containsMatchIn(src))
        assertTrue("⋮ menu uses ChatChrome", "ChatChrome.onlineMenu" in src)
    }
}
