package com.ayar.agent.chat

import com.ayar.agent.api.PermissionReq
import com.ayar.agent.api.ToolStatus
import com.ayar.agent.chat.ChatLook.Side
import com.ayar.agent.chat.ChatLook.WorkKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatLookTest {
    private fun user(id: String) = ChatItem.User("u-$id", "hi $id")
    private fun answer(id: String, text: String = "ok") = ChatItem.Assistant("a-$id", id).also { a ->
        a.blocks.add(LiveBlock("t", LiveBlock.Kind.TEXT).also { it.text.append(text) })
    }
    private fun tool(id: String, name: String, status: ToolStatus, input: String? = null) = ChatItem.Assistant("a-$id", id).also { a ->
        a.blocks.add(LiveBlock("tool:$id", LiveBlock.Kind.TOOL).also { it.toolName = name; it.toolStatus = status; it.toolInput = input })
    }

    @Test fun groupsRunsBySide() {
        val items = listOf(user("1"), user("2"), answer("3"), answer("4"), ChatItem.Notice("n", "x"), answer("5"))
        val rows = ToolGrouping.group(items)
        val looks = ChatLook.looks(rows, items)
        assertEquals(listOf(Side.USER, Side.USER, Side.AGENT, Side.AGENT, Side.SYSTEM, Side.AGENT), looks.map { it.side })
        assertEquals(listOf(true, false, true, false, true, true), looks.map { it.first })
        assertEquals(listOf(false, true, false, true, true, true), looks.map { it.last })
        // avatar only on the first agent bubble of a run; time only under the last bubble of a run
        assertEquals(listOf(false, false, true, false, false, true), looks.map { it.avatar })
        assertEquals(listOf(false, true, false, true, false, true), looks.map { it.time })
    }

    @Test fun typingWhileBusyBeforeText() {
        val items = listOf(user("1"))
        assertEquals(DisplayRow.Typing(), ChatLook.rows(items, busy = true).last())
        assertEquals(1, ChatLook.rows(items, busy = false).size)
        // streaming answer text: no dots
        val streaming = listOf(user("1"), answer("2", "partial"))
        assertFalse(ChatLook.rows(streaming, busy = true).any { it is DisplayRow.Typing })
    }

    @Test fun workingCardForRunningTool() {
        val items = listOf(user("1"), tool("2", "bash", ToolStatus.RUNNING, """{"command":"apt-get install -y nodejs"}"""))
        val last = ChatLook.rows(items, busy = true).last()
        assertTrue(last is DisplayRow.Working)
        last as DisplayRow.Working
        assertEquals(WorkKind.INSTALL, last.kind)
        assertEquals("apt-get install -y nodejs", last.detail)
        assertEquals("tool:2", last.key)
        // finished tool: back to typing dots (the summary row stays)
        val done = listOf(user("1"), tool("2", "bash", ToolStatus.COMPLETED))
        assertTrue(ChatLook.rows(done, busy = true).last() is DisplayRow.Typing)
        assertFalse(ChatLook.rows(done, busy = false).any { it is DisplayRow.Working || it is DisplayRow.Typing })
    }

    @Test fun noAliveRowWhileWaitingForPermission() {
        val p = ChatItem.Permission("p", PermissionReq("r1", "s", "bash", emptyList(), "run"))
        val rows = ChatLook.rows(listOf(user("1"), p), busy = true)
        assertTrue(rows.last() is DisplayRow.Single)
    }

    @Test fun workKinds() {
        assertEquals(WorkKind.BUILD, ChatLook.workKind("bash", "cd app && ./gradlew assembleDebug"))
        assertEquals(WorkKind.INSTALL, ChatLook.workKind("bash", "pip install requests"))
        assertEquals(WorkKind.COMMAND, ChatLook.workKind("bash", "ls -la"))
        assertEquals(WorkKind.EDIT, ChatLook.workKind("edit", null))
        assertEquals(WorkKind.EDIT, ChatLook.workKind("write", null))
        assertEquals(WorkKind.READ, ChatLook.workKind("read", null))
        assertEquals(WorkKind.SEARCH, ChatLook.workKind("grep", null))
        assertEquals(WorkKind.WEB, ChatLook.workKind("webfetch", null))
        assertEquals(WorkKind.TODO, ChatLook.workKind("todowrite", null))
        assertEquals(WorkKind.TASK, ChatLook.workKind("task", null))
        assertEquals(WorkKind.OTHER, ChatLook.workKind("mystery", null))
    }

    @Test fun detailShortensAndReadsJson() {
        val b = LiveBlock("k", LiveBlock.Kind.TOOL).also { it.toolInput = """{"filePath":"/root/projects/app/src/Main.kt","content":"x"}""" }
        assertEquals("/root/projects/app/src/Main.kt", ChatLook.detail(b))
        val long = LiveBlock("k", LiveBlock.Kind.TOOL).also { it.toolInput = "echo " + "a".repeat(200) }
        assertEquals(70, ChatLook.detail(long)!!.length)
        assertNull(ChatLook.detail(LiveBlock("k", LiveBlock.Kind.TOOL)))
    }

    @Test fun elapsedFormat() {
        assertEquals("0:00", ChatLook.elapsed(0))
        assertEquals("0:09", ChatLook.elapsed(9_400))
        assertEquals("2:05", ChatLook.elapsed(125_000))
        assertEquals("1:01:01", ChatLook.elapsed(3_661_000))
        assertEquals("0:00", ChatLook.elapsed(-5))
    }

    @Test fun bubbleCorners() {
        val big = 20f; val s = 6f
        // user on the right: single bubble = big everywhere except the bottom-right "tail"
        assertArrayEquals(floatArrayOf(big, big, big, big, s, s, big, big), ChatLook.radii(Side.USER, false, true, true, big, s), 0f)
        // middle of a user run: both right corners small
        assertArrayEquals(floatArrayOf(big, big, s, s, s, s, big, big), ChatLook.radii(Side.USER, false, false, false, big, s), 0f)
        // agent on the left: tail bottom-left
        assertArrayEquals(floatArrayOf(big, big, big, big, big, big, s, s), ChatLook.radii(Side.AGENT, false, true, true, big, s), 0f)
        // in an RTL layout the sides swap
        assertArrayEquals(ChatLook.radii(Side.AGENT, false, true, true, big, s), ChatLook.radii(Side.USER, true, true, true, big, s), 0f)
        assertTrue(ChatLook.radii(Side.SYSTEM, false, true, true, big, s).all { it == big })
    }

    @Test fun timesRecordedOnLocalMessages() {
        val st = ChatState("s") { 1_700_000_000_000L }
        st.addLocalUser("hello")
        assertEquals(1_700_000_000_000L, st.items.last().time)
        st.apply(com.ayar.agent.api.AgentEvent.TextDelta("s", "m1", "p1", "hi"))
        assertEquals(1_700_000_000_000L, st.items.last().time)
        // time is not part of equality
        assertEquals(ChatItem.User("x", "t"), ChatItem.User("x", "t").also { it.time = 5 })
    }
}
