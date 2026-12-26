package com.ayar.agent.chat

import com.ayar.agent.chat.TabNav.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.0: the main screen's top tabs and Back. */
class TabNavTest {
    @Test fun startsOnChatAndBackLeaves() {
        val n = TabNav()
        assertEquals(Tab.CHAT, n.current)
        assertFalse(n.handlesBack)
        assertFalse("Back on Chat leaves the app", n.back())
        assertEquals(Tab.CHAT, n.current)
    }

    @Test fun backFromProjectsReturnsToChat() {
        val n = TabNav()
        assertTrue(n.select(Tab.PROJECTS))
        assertTrue(n.handlesBack)
        assertTrue(n.back())
        assertEquals(Tab.CHAT, n.current)
        assertFalse(n.back())
    }

    @Test fun onlyChatAndProjects() { // 4.1: no Tools tab; an old "tools" key falls back to Chat
        assertEquals(listOf(Tab.CHAT, Tab.PROJECTS), Tab.entries.toList())
        assertEquals(Tab.CHAT, Tab.of("tools"))
    }

    @Test fun selectingTheSameTabChangesNothing() {
        val n = TabNav(Tab.PROJECTS)
        assertFalse(n.select(Tab.PROJECTS))
        assertTrue(n.select(Tab.CHAT))
        assertFalse(n.select(Tab.CHAT))
    }

    @Test fun keysRoundTrip() {
        Tab.entries.forEach { assertEquals(it, Tab.of(it.key)) }
        assertEquals(Tab.CHAT, Tab.of(null))
        assertEquals(Tab.CHAT, Tab.of("nonsense"))
        assertEquals(ChatMode.ONLINE, ChatMode.of(null))
        assertEquals(ChatMode.OFFLINE, ChatMode.of("offline"))
        assertEquals(ChatMode.ONLINE, ChatMode.OFFLINE.other)
        assertEquals(ChatMode.OFFLINE, ChatMode.ONLINE.other)
    }
}
