package com.ayar.agent.chat

import com.ayar.agent.api.SessionInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.2: the unified history (online + offline, main folder + projects) in the Projects tab. */
class HistoryModelTest {
    private val online = listOf(
        SessionInfo("s1", "Main thread", "/root/projects", 500),
        SessionInfo("s2", "Fix login", "/root/projects/site/", 900),
        SessionInfo("s3", "child", "/root/projects/site", 950, parentId = "s2"),
        SessionInfo("s4", "", null, 100),
    )
    private val offline = listOf(
        OfflineChatStore.Brief("c1", "سلام", 800, 2, "سلام! چه کمکی؟"),
        OfflineChatStore.Brief("c2", "یادداشت‌های انتشار", 700, 4, "آماده‌ام", "/root/projects/notes"),
        OfflineChatStore.Brief("s2", "duplicate id", 1, 1),
    )
    private fun merged() = HistoryModel.merge(online, offline, "New chat", "Offline chat")

    @Test fun one_list_newest_first_without_subchats_or_duplicates() {
        val l = merged()
        assertEquals(listOf("s2", "c1", "c2", "s1", "s4"), l.map { it.id })
        assertTrue(l.first { it.id == "s2" }.online)
        assertFalse(l.first { it.id == "c1" }.online)
    }

    @Test fun projects_are_badged_and_the_main_folder_is_not() {
        val l = merged().associateBy { it.id }
        assertEquals("site", l.getValue("s2").project)
        assertEquals("/root/projects/site", l.getValue("s2").projectDir)
        assertNull(l.getValue("s1").project)
        assertNull(l.getValue("s4").project)
        assertEquals("notes", l.getValue("c2").project)
        assertNull(l.getValue("c1").project)
        assertEquals("New chat", l.getValue("s4").title)
    }

    @Test fun search_folds_persian_letters_and_matches_project_and_last_line() {
        val l = merged()
        assertEquals(listOf("s2"), HistoryModel.search(l, "LOGIN").map { it.id })
        assertEquals(listOf("s2"), HistoryModel.search(l, "site").map { it.id })
        assertEquals(listOf("c1"), HistoryModel.search(l, "كمكي").map { it.id }) // Arabic ك/ي fold to Persian
        assertEquals(l, HistoryModel.search(l, "  "))
        assertTrue(HistoryModel.search(l, "nothing-like-this").isEmpty())
    }

    @Test fun pages_of_fifteen_with_a_count_of_the_rest() {
        val many = HistoryModel.merge((1..40).map { SessionInfo("x$it", "t$it", "/root/projects", it.toLong()) }, emptyList(), "n", "o")
        val p1 = HistoryModel.page(many, 1)
        assertEquals(HistoryModel.PAGE, p1.shown.size); assertEquals(40 - HistoryModel.PAGE, p1.more)
        assertEquals("x40", p1.shown.first().id)
        val p3 = HistoryModel.page(many, 3)
        assertEquals(40, p3.shown.size); assertEquals(0, p3.more)
        assertEquals(0, HistoryModel.page(emptyList(), 1).more)
    }

    @Test fun taps_go_to_the_right_chat() {
        val l = merged().associateBy { it.id }
        assertEquals(HistoryModel.Target.MAIN, HistoryModel.target(l.getValue("s1"), "s1", "c1"))
        assertEquals(HistoryModel.Target.MAIN, HistoryModel.target(l.getValue("c1"), "s1", "c1"))
        assertEquals(HistoryModel.Target.PROJECT, HistoryModel.target(l.getValue("s2"), "s1", "c1"))
        assertEquals(HistoryModel.Target.PROJECT, HistoryModel.target(l.getValue("c2"), "s1", "c1"))
        assertEquals(HistoryModel.Target.PAGE, HistoryModel.target(l.getValue("s4"), "s1", "c1"))
        // an offline id equal to the online main id is not the main thread
        assertFalse(HistoryModel.isMain(l.getValue("c1"), "c1", null))
    }

    @Test fun continue_as_main_only_for_plain_chats() {
        val l = merged().associateBy { it.id }
        assertTrue(HistoryModel.canContinueAsMain(l.getValue("s4"), "s1", "c1"))
        assertFalse(HistoryModel.canContinueAsMain(l.getValue("s1"), "s1", "c1"))
        assertFalse(HistoryModel.canContinueAsMain(l.getValue("s2"), "s1", "c1"))
        assertFalse(HistoryModel.canContinueAsMain(l.getValue("c2"), "s1", "c1"))
    }

    @Test fun rows_carry_the_mode_icon_kind() {
        val l = merged().associateBy { it.id }
        assertEquals(HomeModel.Kind.ONLINE, HistoryModel.conv(l.getValue("s2")).kind)
        assertEquals(HomeModel.Kind.OFFLINE, HistoryModel.conv(l.getValue("c2")).kind) // a project's offline chat keeps the phone icon
        assertEquals("notes", HistoryModel.conv(l.getValue("c2")).project)
    }

    @Test fun opencode2_stamp_titles_read_as_new_chat() {
        val l = HistoryModel.merge(listOf(SessionInfo("a", "New session - Fri 2026-12-25 1:22 AM (UTC+03:30)", "/root/projects", 1)), emptyList(), "New chat", "o")
        assertEquals("New chat", l.single().title)
        assertTrue(ChatTitles.hasRawStamp("New session - Fri 2026-12-25 1:22 AM (UTC+03:30)"))
        assertEquals("Fix login", ChatTitles.display("Fix login", "x"))
    }
}
