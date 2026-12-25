package com.ayar.agent.chat

import com.ayar.agent.api.ToolStatus

/**
 * Display rows over [ChatState.items]: a run of consecutive assistant rows that only ran tools (no answer
 * text) folds into one expandable group, so long agent loops do not flood the chat. Pure, unit tested.
 */
sealed class DisplayRow {
    abstract val id: String

    data class Single(val index: Int, override val id: String) : DisplayRow()

    data class ToolGroup(
        override val id: String,
        val indices: List<Int>,
        val toolCount: Int,
        val running: Boolean,
        val errors: Int,
    ) : DisplayRow()

    /** 2.1: three animated dots while the agent thinks (appended by [ChatLook.rows]). */
    data class Typing(override val id: String = "@typing") : DisplayRow()

    /** 2.1: live work card for the tool running now. */
    data class Working(val key: String, val kind: ChatLook.WorkKind, val detail: String?, override val id: String = "@working") : DisplayRow()
}

object ToolGrouping {
    const val MIN_RUN = 2

    fun isToolOnly(item: ChatItem): Boolean =
        item is ChatItem.Assistant && item.steps.isNotEmpty() && item.shownAnswer.isEmpty() // 3.5: narration-only text folds too

    fun toolCount(a: ChatItem.Assistant): Int = a.blocks.count { it.kind == LiveBlock.Kind.TOOL }

    fun isRunning(b: LiveBlock) = b.kind == LiveBlock.Kind.TOOL && (b.toolStatus == ToolStatus.RUNNING || b.toolStatus == ToolStatus.PENDING)

    fun group(items: List<ChatItem>, minRun: Int = MIN_RUN): List<DisplayRow> {
        val out = ArrayList<DisplayRow>()
        var i = 0
        while (i < items.size) {
            if (isToolOnly(items[i])) {
                var j = i
                while (j < items.size && isToolOnly(items[j])) j++
                if (j - i >= minRun) {
                    val run = (i until j).toList()
                    val blocks = run.flatMap { (items[it] as ChatItem.Assistant).blocks }
                    out.add(DisplayRow.ToolGroup(
                        "g-" + items[i].stableId,
                        run,
                        blocks.count { it.kind == LiveBlock.Kind.TOOL },
                        blocks.any { isRunning(it) },
                        blocks.count { it.kind == LiveBlock.Kind.TOOL && it.toolStatus == ToolStatus.ERROR },
                    ))
                    i = j
                    continue
                }
            }
            out.add(DisplayRow.Single(i, items[i].stableId))
            i++
        }
        return out
    }
}
