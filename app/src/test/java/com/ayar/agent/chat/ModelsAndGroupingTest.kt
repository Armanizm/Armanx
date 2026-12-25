package com.ayar.agent.chat

import com.ayar.agent.api.ModelInfo
import com.ayar.agent.api.ToolStatus
import com.ayar.agent.text.ShellCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {
    private val models = listOf(
        ModelInfo("anthropic", "claude-sonnet", "Claude Sonnet", "Anthropic", false, 200_000),
        ModelInfo("opencode", "big-pickle", "Big Pickle", "OpenCode Zen", true, 200_000),
        ModelInfo("opencode", "gpt-5-nano", "GPT-5 Nano", "OpenCode Zen", false, 400_000),
        ModelInfo("openrouter", "qwen-free", "Qwen3 Coder (free)", "OpenRouter", true, 262_000),
        ModelInfo("anthropic", "claude-haiku", "Claude Haiku", "Anthropic", false, 200_000),
    )
    private fun items(rows: List<ModelCatalog.Row>) = rows.filterIsInstance<ModelCatalog.Row.Item>()

    @Test fun free_filter_first_and_grouped() {
        assertEquals(ModelCatalog.Filter.FREE, ModelCatalog.defaultFilter(models))
        val rows = ModelCatalog.arrange(models, "", ModelCatalog.Filter.FREE, emptySet(), emptyList(), null)
        assertEquals(listOf("OpenCode Zen", "OpenRouter"), rows.filterIsInstance<ModelCatalog.Row.Header>().map { it.title })
        assertEquals(listOf("big-pickle", "qwen-free"), items(rows).map { it.model.modelId })
    }

    @Test fun all_filter_orders_opencode_first_free_first_in_group() {
        val rows = ModelCatalog.arrange(models, "", ModelCatalog.Filter.ALL, emptySet(), emptyList(), "anthropic/claude-haiku")
        assertEquals(listOf("big-pickle", "gpt-5-nano", "qwen-free", "claude-haiku", "claude-sonnet"), items(rows).map { it.model.modelId })
        assertTrue(items(rows).single { it.current }.model.modelId == "claude-haiku")
    }

    @Test fun recents_and_stars_on_top_and_search() {
        val fav = setOf("anthropic/claude-sonnet")
        val rows = ModelCatalog.arrange(models, "", ModelCatalog.Filter.ALL, fav, listOf("opencode/gpt-5-nano", "gone/x"), null)
        assertEquals(ModelCatalog.Section.RECENT, (rows[0] as ModelCatalog.Row.Header).section)
        assertEquals("gpt-5-nano", (rows[1] as ModelCatalog.Row.Item).model.modelId)
        assertEquals(ModelCatalog.Section.STARRED, (rows[2] as ModelCatalog.Row.Header).section)
        assertEquals("claude-sonnet", (rows[3] as ModelCatalog.Row.Item).model.modelId)
        assertTrue((rows[3] as ModelCatalog.Row.Item).starred)
        // ids stay unique even though a model appears in two sections
        assertEquals(rows.size, rows.map { it.id }.toSet().size)
        val found = ModelCatalog.arrange(models, "claude son", ModelCatalog.Filter.ALL, fav, listOf("anthropic/claude-sonnet"), null)
        assertEquals(listOf("claude-sonnet"), items(found).map { it.model.modelId })
        assertEquals(listOf("big-pickle", "qwen-free"), items(ModelCatalog.arrange(models, "رایگان", ModelCatalog.Filter.ALL, fav, emptyList(), null)).map { it.model.modelId })
        assertEquals(listOf("claude-sonnet"), items(ModelCatalog.arrange(models, "", ModelCatalog.Filter.STARRED, fav, emptyList(), null)).map { it.model.modelId })
    }

    @Test fun recent_list_and_star_toggle() {
        assertEquals(listOf("b", "a", "c"), ModelCatalog.pushRecent(listOf("a", "b", "c"), "b"))
        assertEquals(3, ModelCatalog.pushRecent(listOf("a", "b", "c"), "d", max = 3).size)
        assertEquals(setOf("x"), ModelCatalog.toggle(emptySet(), "x"))
        assertEquals(emptySet<String>(), ModelCatalog.toggle(setOf("x"), "x"))
    }
}

class ToolGroupingTest {
    private fun toolOnly(id: String, n: Int, status: ToolStatus = ToolStatus.COMPLETED) = ChatItem.Assistant("a-$id", id).also { a ->
        repeat(n) { i -> a.blocks.add(LiveBlock("tool:$id$i", LiveBlock.Kind.TOOL).also { it.toolName = "bash"; it.toolStatus = status }) }
    }
    private fun answer(id: String) = ChatItem.Assistant("a-$id", id).also { a ->
        a.blocks.add(LiveBlock("t0", LiveBlock.Kind.TEXT).also { it.text.append("done") })
    }

    @Test fun consecutive_tool_only_rows_fold_into_one_group() {
        val items = listOf(ChatItem.User("u1", "go"), toolOnly("m1", 2), toolOnly("m2", 3), toolOnly("m3", 1, ToolStatus.ERROR), answer("m4"))
        val rows = ToolGrouping.group(items)
        assertEquals(3, rows.size)
        val g = rows[1] as DisplayRow.ToolGroup
        assertEquals(listOf(1, 2, 3), g.indices)
        assertEquals(6, g.toolCount)
        assertEquals(1, g.errors)
        assertEquals("g-a-m1", g.id)
        assertEquals(DisplayRow.Single(4, "a-m4"), rows[2])
    }

    @Test fun single_tool_row_and_breaks_stay_separate() {
        val items = listOf(toolOnly("m1", 1), ChatItem.Notice("n", "x"), toolOnly("m2", 1, ToolStatus.RUNNING), toolOnly("m3", 1))
        val rows = ToolGrouping.group(items)
        assertEquals(DisplayRow.Single(0, "a-m1"), rows[0])
        assertEquals(DisplayRow.Single(1, "n"), rows[1])
        assertTrue((rows[2] as DisplayRow.ToolGroup).running)
        assertEquals(3, rows.size)
    }
}

class ShellCommandTest {
    @Test fun start_command_fills_and_quotes_password() {
        assertEquals(
            "export OPENCODE_PASSWORD=abc123 OPENCODE_SERVER_PASSWORD=abc123; setsid nohup opencode serve --port 4096 > ~/opencode.log 2>&1 &",
            ShellCommand.startInBackground("abc123"),
        )
        assertEquals("'it'\\''s me'", ShellCommand.quote("it's me"))
        assertEquals("'a\$b'", ShellCommand.quote("a\$b"))
        assertTrue(ShellCommand.startInBackground("", 5000).contains("=YOUR_PASSWORD ") && ShellCommand.startInBackground("", 5000).contains("--port 5000"))
        val masked = ShellCommand.masked("secret")
        assertTrue(!masked.contains("secret") && masked.contains("OPENCODE_PASSWORD=•••••• "))
    }
}
