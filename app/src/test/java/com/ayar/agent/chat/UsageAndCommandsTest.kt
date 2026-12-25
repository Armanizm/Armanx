package com.ayar.agent.chat

import com.ayar.agent.api.AgentEvent
import com.ayar.agent.api.CommandInfo
import com.ayar.agent.api.ContextUsage
import com.ayar.agent.api.HistoryItem
import com.ayar.agent.api.MessageUsage
import com.ayar.agent.api.QuotaInfo
import com.ayar.agent.api.QuotaMeter
import com.ayar.agent.api.ServerError
import com.ayar.agent.api.TokenUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageBarTest {
    @Test fun percent_rounds_and_clamps() {
        assertEquals(31, UsageMath.percent(40_000, 128_000))
        assertEquals(100, UsageMath.percent(300_000, 128_000))
        assertEquals(0, UsageMath.percent(-5, 100))
        assertNull(UsageMath.percent(10, 0))
    }

    @Test fun token_and_cost_formatting() {
        assertEquals("950", UsageMath.formatTokens(950))
        assertEquals("12.3K", UsageMath.formatTokens(12_300))
        assertEquals("1K", UsageMath.formatTokens(1_000))
        assertEquals("128K", UsageMath.formatTokens(128_000))
        assertEquals("1M", UsageMath.formatTokens(1_000_000))
        assertEquals("1.5M", UsageMath.formatTokens(1_500_000))
        assertEquals("", UsageMath.formatCost(0.0))
        assertEquals("$0.0042", UsageMath.formatCost(0.0042))
        assertEquals("$1.25", UsageMath.formatCost(1.25))
    }

    @Test fun context_percent_from_last_message_tokens() {
        val t = TokenUsage(input = 30_000, output = 2_000, reasoning = 0, cacheRead = 70_000, cacheWrite = 0)
        assertEquals(102_000L, t.contextTokens)
        val s = UsageBar.compute(null, null, t.contextTokens, 128_000, t, 0.0, null)
        assertEquals(UsageBar.Kind.CONTEXT, s.kind)
        assertEquals(80, s.percent)
        assertFalse(s.suggestCompact) // exactly 80 is not "above 80"
        val s2 = UsageBar.compute(null, null, 110_000, 128_000, t, 0.0, null)
        assertEquals(86, s2.percent)
        assertTrue(s2.suggestCompact)
    }

    @Test fun server_measurement_wins_over_estimate() {
        val s = UsageBar.compute(null, ContextUsage(50_000, 200_000), 999_999, 128_000, TokenUsage(), 0.0, null)
        assertEquals(25, s.contextPercent)
        assertEquals(200_000L, s.contextLimit)
    }

    @Test fun real_quota_shows_worst_meter_and_error_turns_red() {
        val q = QuotaInfo(listOf(QuotaMeter("rolling", 12.0, false, 0), QuotaMeter("weekly", 64.4, false, 0)), null)
        val s = UsageBar.compute(q, null, 1_000, 100_000, TokenUsage(), 0.0, null)
        assertEquals(UsageBar.Kind.QUOTA, s.kind)
        assertEquals(64, s.percent)
        assertEquals("weekly", s.quota?.id)
        assertEquals(1, s.contextPercent)
        val err = ServerError("APIError", "FreeUsageLimitError: rate limited", 429)
        val e = UsageBar.compute(q, null, 0, 0, TokenUsage(), 0.0, err)
        assertEquals(UsageBar.Kind.QUOTA_ERROR, e.kind)
        assertEquals(100, e.percent)
    }

    @Test fun unknown_limit_shows_label_only_or_hidden() {
        assertEquals(UsageBar.Kind.HIDDEN, UsageBar.compute(null, null, 0, 0, TokenUsage(), 0.0, null).kind)
        val s = UsageBar.compute(null, null, 5_000, 0, TokenUsage(input = 5_000), 0.01, null)
        assertEquals(UsageBar.Kind.CONTEXT, s.kind)
        assertNull(s.percent)
        assertEquals(5_000L, s.totalTokens)
        assertTrue(UsageBar.compute(null, null, 0, 0, TokenUsage(), 0.0, null, contextOverflow = true).suggestCompact)
    }

    @Test fun chat_state_tracks_usage_quota_and_last_answer() {
        val s = ChatState("ses_1")
        s.loadHistory(listOf(
            HistoryItem.User("msg_1", "hi"),
            HistoryItem.Assistant("msg_2", listOf(com.ayar.agent.api.Block.Text("t0", "answer")), null,
                MessageUsage(TokenUsage(input = 1000, output = 200), 0.002, "opencode", "big-pickle")),
        ))
        assertEquals(1200L, s.lastContextTokens)
        assertEquals("big-pickle", s.lastModelId)
        assertEquals("answer", s.lastAnswer())
        // v2 steps accumulate per message; context = latest step
        s.apply(AgentEvent.Usage("ses_1", "msg_3", MessageUsage(TokenUsage(input = 2000, output = 100), 0.0, null, null), accumulate = true))
        s.apply(AgentEvent.Usage("ses_1", "msg_3", MessageUsage(TokenUsage(input = 2500, output = 50), 0.0, null, null), accumulate = true))
        assertEquals(2550L, s.lastContextTokens)
        assertEquals(1000L + 2000 + 2500, s.totals().input)
        assertEquals(0.002, s.totalCost(), 1e-9)
        s.apply(AgentEvent.Failed("ses_1", ServerError("APIError", "Rate limit exceeded", 429)))
        assertTrue(s.quotaError != null)
        s.addLocalUser("again")
        assertNull(s.quotaError)
        assertEquals("msg_1", ChatState.lastUserMessageId(listOf(HistoryItem.User("msg_1", "a"), HistoryItem.Assistant("msg_2", emptyList(), null))))
    }
}

class SlashCommandsTest {
    private val server = listOf(CommandInfo("init", "create AGENTS.md"), CommandInfo("review", null), CommandInfo("new", "dup"))

    @Test fun parses_builtins_aliases_and_args() {
        assertEquals(SlashCommands.Parsed.Local(SlashCommands.Builtin.NEW, ""), SlashCommands.parse("/new"))
        assertEquals(SlashCommands.Parsed.Local(SlashCommands.Builtin.MODELS, "gpt 5"), SlashCommands.parse("  /model   gpt 5 "))
        assertEquals(SlashCommands.Parsed.Local(SlashCommands.Builtin.COMPACT, ""), SlashCommands.parse("/summarize"))
        assertEquals(SlashCommands.Parsed.Local(SlashCommands.Builtin.UNDO, ""), SlashCommands.parse("/UNDO"))
    }

    @Test fun server_unknown_and_plain_text() {
        assertEquals(SlashCommands.Parsed.Server("review", "src/app"), SlashCommands.parse("/review src/app", server.map { it.name }))
        assertEquals(SlashCommands.Parsed.Unknown("foo", ""), SlashCommands.parse("/foo", server.map { it.name }))
        assertNull(SlashCommands.parse("hello /new"))
        assertNull(SlashCommands.parse("/"))
        assertNull(SlashCommands.parse("/root/projects/app را ببین"))
        assertEquals(SlashCommands.Parsed.Local(SlashCommands.Builtin.NEW, "x"), SlashCommands.parse("/new x", server.map { it.name }))
    }

    @Test fun suggestions_filter_by_prefix_and_dedupe() {
        val all = SlashCommands.suggestions("/", server).map { it.name }
        assertEquals(listOf("new", "models", "agent", "compact", "undo", "files", "help", "init", "review"), all)
        assertEquals(listOf("models", "agent"), SlashCommands.suggestions("/mo", server).map { it.name })
        assertEquals(listOf("undo", "review"), SlashCommands.suggestions("/rev", server).map { it.name })
        assertEquals(listOf("undo"), SlashCommands.suggestions("/rever", server).map { it.name }) // alias of undo
        assertTrue(SlashCommands.suggestions("/new ", server).isEmpty())
        assertTrue(SlashCommands.suggestions("hi", server).isEmpty())
        assertTrue(SlashCommands.suggestions("/root/x", server).isEmpty())
    }
}
