package com.ayar.agent.chat

/**
 * 2.1 "alive" chat: pure decisions behind the messenger look (who a row belongs to, bubble grouping, avatar and
 * timestamp placement, typing indicator vs. live work card, what the current tool is doing). Unit tested.
 */
object ChatLook {
    enum class Side { USER, AGENT, SYSTEM }

    /** What the agent is doing right now, phrased for the live work card. */
    enum class WorkKind { COMMAND, BUILD, INSTALL, EDIT, READ, SEARCH, WEB, TODO, TASK, OTHER }

    data class RowLook(val side: Side, val first: Boolean, val last: Boolean) {
        /** The Armanx avatar sits next to the first bubble of an agent run. */
        val avatar: Boolean get() = side == Side.AGENT && first
        /** A small time under the last bubble of each run. */
        val time: Boolean get() = side != Side.SYSTEM && last
    }

    fun side(row: DisplayRow, items: List<ChatItem>): Side = when (row) {
        is DisplayRow.ToolGroup, is DisplayRow.Typing, is DisplayRow.Working -> Side.AGENT
        is DisplayRow.Single -> when (items.getOrNull(row.index)) {
            is ChatItem.User -> Side.USER
            is ChatItem.Assistant -> Side.AGENT
            else -> Side.SYSTEM
        }
    }

    /** Consecutive rows from the same side form one group (like a messenger); system rows always stand alone. */
    fun looks(rows: List<DisplayRow>, items: List<ChatItem>): List<RowLook> {
        val sides = rows.map { side(it, items) }
        return sides.mapIndexed { i, s ->
            val prev = sides.getOrNull(i - 1)
            val next = sides.getOrNull(i + 1)
            RowLook(s, s == Side.SYSTEM || prev != s, s == Side.SYSTEM || next != s)
        }
    }

    /** The tool currently running in the trailing agent turn (newest first), if any. */
    fun runningTool(items: List<ChatItem>): LiveBlock? {
        for (i in items.indices.reversed()) {
            val a = items[i] as? ChatItem.Assistant ?: return null
            a.blocks.lastOrNull { ToolGrouping.isRunning(it) }?.let { return it }
        }
        return null
    }

    /** True while the newest agent message is streaming its answer text (then no typing dots). */
    fun streamingText(items: List<ChatItem>): Boolean {
        val a = items.lastOrNull() as? ChatItem.Assistant ?: return false
        return a.blocks.lastOrNull()?.kind == LiveBlock.Kind.TEXT && a.blocks.last().text.isNotBlank()
    }

    /**
     * Display rows plus the trailing "alive" row: a live work card while a tool runs, otherwise typing dots while
     * the agent is busy and not yet streaming text.
     */
    fun rows(items: List<ChatItem>, busy: Boolean): List<DisplayRow> {
        val base = ToolGrouping.group(items)
        if (!busy) return base
        val tool = runningTool(items)
        return when {
            tool != null -> base + DisplayRow.Working(tool.key, workKind(tool.toolName, tool.toolInput), detail(tool))
            items.lastOrNull() is ChatItem.Permission -> base
            !streamingText(items) -> base + DisplayRow.Typing()
            else -> base
        }
    }

    private val INSTALL = Regex("""\b(apt(-get)?\s+install|pip3?\s+install|npm\s+(i|install|ci)\b|yarn\s+add|pnpm\s+add|sdkmanager\s)""")
    private val BUILD = Regex("""(gradlew|\bgradle\s|assemble(Debug|Release)|\bmake\b|cargo\s+build|npm\s+run\s+build|\bgo\s+build)""")

    fun workKind(toolName: String?, input: String?): WorkKind {
        val n = toolName?.lowercase().orEmpty()
        val i = input.orEmpty()
        return when {
            n == "bash" || n == "shell" || n == "run" || n.endsWith("_bash") -> when {
                INSTALL.containsMatchIn(i) -> WorkKind.INSTALL
                BUILD.containsMatchIn(i) -> WorkKind.BUILD
                else -> WorkKind.COMMAND
            }
            n in setOf("edit", "write", "patch", "multiedit", "apply_patch") -> WorkKind.EDIT
            n in setOf("read", "view", "list", "ls") -> WorkKind.READ
            n in setOf("grep", "glob", "find", "search", "codesearch") -> WorkKind.SEARCH
            n in setOf("webfetch", "websearch", "fetch") -> WorkKind.WEB
            n.startsWith("todo") -> WorkKind.TODO
            n == "task" || n == "agent" -> WorkKind.TASK
            else -> WorkKind.OTHER
        }
    }

    /** Short LTR detail under the step title: the command, file or URL (first line, ≤ 70 chars). */
    fun detail(b: LiveBlock): String? {
        val raw = b.toolInput?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        // tool inputs are often JSON: pull the most telling field
        val fromJson = Regex(""""(command|filePath|file_path|path|url|pattern|query|description)"\s*:\s*"((?:\\.|[^"\\])*)"""").find(raw)
            ?.groupValues?.get(2)?.replace("\\n", " ")?.replace("\\\"", "\"")
        val line = (fromJson ?: raw).lineSequence().first().trim()
        return if (line.length > 70) line.take(69) + "…" else line
    }

    /** `m:ss` (or `h:mm:ss`) for the live card's elapsed time. */
    fun elapsed(ms: Long): String {
        val s = (ms.coerceAtLeast(0) / 1000)
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    /**
     * Corner radii (TL, TR, BR, BL pairs, as GradientDrawable wants) for a bubble. The corner on the sender's side
     * shrinks where the bubble touches its neighbour in the same group, so a run reads as one stack.
     * [rtl] = layout direction (the user's side is the *end*: left in RTL, right in LTR).
     */
    fun radii(side: Side, rtl: Boolean, first: Boolean, last: Boolean, big: Float, small: Float): FloatArray {
        val senderOnRight = when (side) {
            Side.USER -> !rtl
            Side.AGENT -> rtl
            Side.SYSTEM -> return FloatArray(8) { big }
        }
        val top = if (first) big else small
        var tl = big; var tr = big; var br = big; var bl = big
        // the sender-side bottom corner is always the small "tail"; the top one only shrinks inside a run
        if (senderOnRight) { tr = top; br = small } else { tl = top; bl = small }
        return floatArrayOf(tl, tl, tr, tr, br, br, bl, bl)
    }
}
