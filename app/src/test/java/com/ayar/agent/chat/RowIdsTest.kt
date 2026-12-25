package com.ayar.agent.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.0.1: chat list ids. The 3.0 crash on the phone: "IllegalArgumentException: Called attach on a child which is not
 * detached" (RecyclerView ChildHelper, ChatActivity, streaming an online answer) — ids were `row.id.hashCode()`, so the
 * «@typing» / «@working» rows that come and go reused the id of a holder that was still animating out.
 */
class RowIdsTest {
    @Test fun idsAreUniqueInOneList() {
        val ids = RowIds().assign(listOf("1|a", "1|b", "6|@typing", "0|u"))
        assertEquals(4, ids.toSet().size)
    }

    @Test fun duplicateKeysStillGetDistinctIds() {
        val ids = RowIds().assign(listOf("1|a", "1|a", "1|a"))
        assertEquals(3, ids.toSet().size)
    }

    @Test fun idsStayWhileTheRowStays() {
        val r = RowIds()
        val a = r.assign(listOf("0|u1", "1|a1"))
        val b = r.assign(listOf("0|u1", "1|a1", "6|@typing"))
        assertEquals(a[0], b[0]); assertEquals(a[1], b[1])
    }

    @Test fun aRowThatLeavesAndComesBackGetsAFreshId() {
        val r = RowIds()
        val first = r.assign(listOf("0|u1", "6|@typing"))[1]
        r.assign(listOf("0|u1", "7|@working"))           // typing dots gone, live tool card shown
        val again = r.assign(listOf("0|u1", "6|@typing"))[1] // typing dots back while the old holder may still fade out
        assertNotEquals(first, again)
    }

    @Test fun manyRefreshesNeverReuseAnId() {
        val r = RowIds()
        val seen = HashMap<Long, String>()
        for (i in 0 until 500) {
            val keys = listOf("0|u1", "1|a$i", if (i % 2 == 0) "6|@typing" else "7|@working")
            for ((k, id) in keys.zip(r.assign(keys).toList())) {
                val prev = seen.put(id, k)
                assertTrue("id $id was $prev, now $k", prev == null || prev == k)
            }
        }
    }

    @Test fun viewTypeIsPartOfTheKey() {
        assertNotEquals(RowIds.key(ChatRows.ASSISTANT, "a-1"), RowIds.key(ChatRows.GROUP, "a-1"))
    }

    @Test fun snapshotDoesNotFollowLaterChanges() {
        val items = ArrayList<ChatItem>()
        items += ChatItem.User("u-1", "سلام")
        items += ChatItem.Notice("n-1", "hi")
        val snap = ChatRows.snapshot(items, busy = false)
        items.clear() // the live list changes before the next layout pass
        items += ChatItem.Notice("n-2", "x")
        assertEquals(2, snap.items.size)
        assertEquals(listOf(ChatRows.USER, ChatRows.NOTICE), snap.types.toList())
        assertEquals(listOf("0|u-1", "4|n-1"), snap.keys)
    }

    @Test fun busySnapshotAddsTypingWithItsOwnType() {
        val items = listOf<ChatItem>(ChatItem.User("u-1", "hi"))
        val snap = ChatRows.snapshot(items, busy = true)
        assertEquals(ChatRows.TYPING, snap.types.last())
        assertEquals(snap.rows.size, snap.keys.toSet().size)
    }

    @Test fun outOfRangeIndexIsNotACrash() {
        assertEquals(ChatRows.NOTICE, ChatRows.viewType(DisplayRow.Single(5, "x"), emptyList()))
    }
}
