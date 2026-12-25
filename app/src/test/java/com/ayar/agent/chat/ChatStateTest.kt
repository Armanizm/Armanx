package com.ayar.agent.chat

import com.ayar.agent.api.AgentEvent
import com.ayar.agent.api.Block
import com.ayar.agent.api.HistoryItem
import com.ayar.agent.api.PermissionDecision
import com.ayar.agent.api.PermissionReq
import com.ayar.agent.api.ServerError
import com.ayar.agent.api.ToolStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatStateTest {
    @Test fun streaming_builds_one_assistant_row() {
        val s = ChatState("ses_1")
        s.addLocalUser("سلام")
        assertTrue(s.busy)
        assertEquals(ChatState.Change.Inserted(1), s.apply(AgentEvent.TextDelta("ses_1", "msg_2", "t0", "Hello ")))
        assertEquals(ChatState.Change.Updated(1), s.apply(AgentEvent.TextDelta("ses_1", "msg_2", "t0", "دنیا")))
        s.apply(AgentEvent.ToolUpdate("ses_1", "msg_2", "c1", "bash", ToolStatus.RUNNING, "command: ls", null))
        s.apply(AgentEvent.ToolUpdate("ses_1", "msg_2", "c1", null, ToolStatus.COMPLETED, null, "ok"))
        val a = s.items[1] as ChatItem.Assistant
        assertEquals("Hello دنیا", a.answerText)
        val tool = a.steps.single()
        assertEquals("bash", tool.toolName); assertEquals(ToolStatus.COMPLETED, tool.toolStatus)
        assertEquals("command: ls", tool.toolInput); assertEquals("ok", tool.toolOutput)
        s.apply(AgentEvent.TextSet("ses_1", "msg_2", "t0", "final"))
        assertEquals("final", a.answerText)
        s.apply(AgentEvent.Idle("ses_1"))
        assertFalse(s.busy)
    }

    @Test fun other_sessions_are_ignored() {
        val s = ChatState("ses_1")
        assertEquals(ChatState.Change.None, s.apply(AgentEvent.TextDelta("ses_2", "m", "t0", "x")))
        assertTrue(s.items.isEmpty())
    }

    @Test fun permission_flow_and_dedupe() {
        val s = ChatState("ses_1")
        val req = PermissionReq("per_1", "ses_1", "bash", listOf("rm x"), null)
        assertEquals(ChatState.Change.Inserted(0), s.apply(AgentEvent.PermissionAsked(req)))
        assertEquals(ChatState.Change.None, s.apply(AgentEvent.PermissionAsked(req)))
        assertEquals(ChatState.Change.Updated(0), s.answerPermission("per_1", PermissionDecision.ALWAYS))
        assertEquals(PermissionDecision.ALWAYS, (s.items[0] as ChatItem.Permission).answered)
        // a later "replied" event does not overwrite the user's choice
        assertEquals(ChatState.Change.None, s.apply(AgentEvent.PermissionReplied("ses_1", "per_1")))
    }

    @Test fun errors_shown_once_and_interrupt_notice() {
        val s = ChatState("ses_1")
        val e = ServerError("RateLimitError", "quota exceeded", 429)
        s.apply(AgentEvent.Failed("ses_1", e))
        s.apply(AgentEvent.Failed("ses_1", e))
        assertEquals(1, s.items.size)
        assertTrue((s.items[0] as ChatItem.Error).error.isQuota)
        s.apply(AgentEvent.Idle("ses_1", interrupted = true))
        assertEquals(ChatState.INTERRUPTED, (s.items[1] as ChatItem.Notice).text)
    }

    @Test fun history_load() {
        val s = ChatState("ses_1")
        s.loadHistory(listOf(
            HistoryItem.User("m1", "do it"),
            HistoryItem.Assistant("m2", listOf(Block.Reasoning("r0", "hmm"), Block.Text("t0", "done")), ServerError("x", "boom")),
            HistoryItem.Assistant("m3", emptyList(), null),
        ))
        assertEquals(3, s.items.size)
        val a = s.items[1] as ChatItem.Assistant
        assertEquals("done", a.answerText); assertEquals(1, a.steps.size)
        assertTrue(s.items[2] is ChatItem.Error)
    }

    @Test fun retry_message_cleared_on_idle() {
        val s = ChatState("ses_1")
        s.apply(AgentEvent.Retry("ses_1", "overloaded"))
        assertEquals("overloaded", s.retryMessage)
        s.apply(AgentEvent.Idle("ses_1"))
        assertEquals(null, s.retryMessage)
    }
}
