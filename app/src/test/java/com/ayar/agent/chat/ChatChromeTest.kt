package com.ayar.agent.chat

import com.ayar.agent.chat.ChatChrome.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Chat actions remain in the left menu; model selection is owned by Nova, not the composer. */
class ChatChromeTest {
    private val on = ChatChrome.MenuCtx(online = true, busy = false, agents = true)
    private val off = ChatChrome.MenuCtx(online = false, busy = false, thinking = true, memory = true)

    @Test fun top_level_is_short_and_the_same_in_both_modes() {
        val o = ChatChrome.topLevel(on).map { it.first }
        val f = ChatChrome.topLevel(off).map { it.first }
        assertEquals(listOf(ChatChrome.Slot.NEW_CHAT, ChatChrome.Slot.MODEL, ChatChrome.Slot.IMAGE_STUDIO, ChatChrome.Slot.THIS_CHAT, ChatChrome.Slot.MORE), o)
        assertEquals("4.2: same order online and offline", o, f)
        assertTrue(ChatChrome.topLevel(on.copy(busy = true)).size <= 6)
        assertTrue(ChatChrome.topLevel(off.copy(busy = true)).size <= 6)
    }

    @Test fun stop_only_while_working_right_after_new_chat() {
        assertFalse(Entry.STOP in ChatChrome.onlineMenu(busy = false))
        for (c in listOf(on, off)) {
            val busy = ChatChrome.topLevel(c.copy(busy = true)).map { it.first }
            assertEquals(ChatChrome.Slot.STOP, busy[1])
        }
    }

    @Test fun branches_stay_short_and_shared_entries_keep_their_order() {
        for (c in listOf(on, off, on.copy(busy = true), off.copy(busy = true))) for ((_, es) in ChatChrome.topLevel(c)) assertTrue(es.size <= 7)
        val shared = listOf(Entry.NEW_CHAT, Entry.MODEL, Entry.RENAME, Entry.SHARE, Entry.DELETE, Entry.HELP)
        assertEquals(shared, ChatChrome.visible(on).filter { it in shared })
        assertEquals(shared, ChatChrome.visible(off).filter { it in shared })
    }

    @Test fun mode_specific_entries_only_where_they_work() {
        val o = ChatChrome.visible(on); val f = ChatChrome.visible(off)
        assertTrue(o.containsAll(listOf(Entry.UNDO, Entry.COMPACT, Entry.FILES, Entry.AGENT, Entry.REFRESH)))
        assertFalse(o.any { it in listOf(Entry.PERSONA, Entry.AGENT_MODE, Entry.THINKING, Entry.PRIVATE, Entry.AGENT_RUNS) })
        assertTrue(f.containsAll(listOf(Entry.PERSONA, Entry.AGENT_MODE, Entry.THINKING, Entry.PRIVATE, Entry.AGENT_RUNS)))
        assertFalse(f.any { it in listOf(Entry.UNDO, Entry.COMPACT, Entry.FILES, Entry.AGENT, Entry.REFRESH) })
        assertFalse(Entry.AGENT in ChatChrome.visible(on.copy(agents = false)))
        assertFalse(Entry.THINKING in ChatChrome.visible(off.copy(thinking = false)))
        assertFalse(Entry.PRIVATE in ChatChrome.visible(off.copy(memory = false)))
    }

    @Test fun private_mode_is_online_only_under_this_chat() {
        // 4.3 «حالت خصوصی»: OpenCode's folder rules, so only in the online chat, in «این گفتگو»
        assertTrue(Entry.PRIVATE_MODE in ChatChrome.Slot.THIS_CHAT.entries)
        assertTrue(Entry.PRIVATE_MODE in ChatChrome.visible(on))
        assertFalse(Entry.PRIVATE_MODE in ChatChrome.visible(off))
    }

    @Test fun no_menu_entries_for_screens_the_tabs_or_the_agent_open() {
        // 4.2: past chats are the «پروژه‌ها» tab; goals, skills, phone, memory, crash reports are in Settings → «پیشرفته»
        val names = Entry.entries.map { it.name }
        for (gone in listOf("SESSIONS", "MORE", "SAVED", "GOALS", "SKILLS", "PHONE", "MEMORY", "CRASH_REPORTS", "PROJECT", "COMMANDS", "COPY", "OFFLINE_CHAT", "SETTINGS"))
            assertFalse(gone, gone in names)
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
        // The unified composer keeps model selection out of the input row and exposes inline dictation.
        assertTrue("unified composer signature", "Composer35.card(this, input, attachBtn, sh.view, sendBtn, micBtn)" in src)
        assertFalse("model chip is not wired into the composer", "modelChip" in src)
        assertTrue("inline dictation is tagged for UI verification", "tag = \"composer-mic\"" in src)
        assertTrue("⋮ menu uses ChatChrome", "ChatChrome.MenuCtx" in src)
    }
}
