package com.ayar.agent.chat

import com.ayar.agent.api.ToolStatus
import com.ayar.agent.text.Bidi

/**
 * 3.5: the agent's work as a calm timeline instead of a wall of step cards (idea from opencode-mobile-next, MIT; our own
 * code). Tool steps that follow each other form a group ("۲ فرمان · ۴٫۸ث"), short narration lines between them are
 * dots on the line, and the whole run folds into one header ("۱۱ فرمان · ۲ مرحلهٔ دیگر · ۲۶٫۷ث"). Pure (no Android), so
 * online OpenCode blocks and offline agent steps share it and it is unit tested.
 */
object StepTimeline {
    enum class Kind { COMMAND, EDIT, READ, SEARCH, WEB, MEMORY, PHONE, SKILL, THINK, OTHER }
    enum class State { RUNNING, OK, FAILED, WAITING, DENIED }

    data class Step(val key: String, val kind: Kind, val name: String, val detail: String, val state: State, val durationMs: Long = 0L)

    sealed class Piece {
        data class Tool(val step: Step) : Piece()
        data class Say(val key: String, val text: String) : Piece()
    }

    sealed class Entry {
        abstract val key: String
        data class Group(override val key: String, val steps: List<Step>) : Entry() {
            val commands get() = steps.count { it.kind == Kind.COMMAND }
            val others get() = steps.size - commands
            val durationMs get() = steps.sumOf { it.durationMs }
            val running get() = steps.any { it.state == State.RUNNING || it.state == State.WAITING }
            val errors get() = steps.count { it.state == State.FAILED }
        }
        data class Narration(override val key: String, val text: String) : Entry()
    }

    data class Totals(val commands: Int, val others: Int, val durationMs: Long, val running: Boolean, val errors: Int) {
        val steps get() = commands + others
    }

    const val NARRATION_MAX = 240

    fun kindOf(tool: String?): Kind {
        val t = tool.orEmpty().lowercase()
        return when {
            t.isEmpty() -> Kind.THINK
            t in setOf("bash", "shell", "run_shell", "python", "run_python", "exec", "terminal") -> Kind.COMMAND
            t in setOf("edit", "write", "patch", "multiedit", "edit_file", "write_file", "move_path", "copy_path", "delete_path", "make_dir", "mkdir") -> Kind.EDIT
            t in setOf("read", "read_file", "list", "ls", "list_dir", "list_files", "zip_list", "zip_read", "file_info") -> Kind.READ
            t in setOf("grep", "glob", "search", "search_code", "search_files", "find", "codesearch") -> Kind.SEARCH
            t in setOf("webfetch", "websearch", "fetch_url", "wiki", "wiki_search", "wiki_read", "web") -> Kind.WEB
            t.startsWith("memory") || t.startsWith("mem_") -> Kind.MEMORY
            t.startsWith("skill") -> Kind.SKILL
            t.startsWith("phone_") || t.startsWith("screen_") -> Kind.PHONE
            else -> Kind.OTHER
        }
    }

    fun state(s: ToolStatus): State = when (s) {
        ToolStatus.PENDING, ToolStatus.RUNNING -> State.RUNNING
        ToolStatus.COMPLETED -> State.OK
        ToolStatus.ERROR -> State.FAILED
    }

    /** One readable line of a tool's input: the command / path / query rather than raw JSON. */
    fun detailOf(input: String?): String {
        val s = input?.trim().orEmpty()
        if (s.isEmpty()) return ""
        if (s.startsWith("{")) {
            val o = runCatching { org.json.JSONObject(s) }.getOrNull()
            if (o != null) {
                for (k in listOf("command", "cmd", "code", "path", "filePath", "file_path", "file", "pattern", "query", "url", "q", "name", "description")) {
                    val v = o.optString(k, "")
                    if (v.isNotBlank()) return oneLine(v)
                }
                o.keys().asSequence().firstOrNull()?.let { k -> o.optString(k, "").takeIf { it.isNotBlank() }?.let { return oneLine(it) } }
            }
        }
        return oneLine(s)
    }

    private fun oneLine(s: String, max: Int = 90): String {
        val l = s.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        return if (l.length <= max) l else l.take(max - 1).trimEnd() + "…"
    }

    fun narration(text: String): String {
        val t = text.replace(Regex("\\s+"), " ").trim()
        return if (t.length <= NARRATION_MAX) t else t.take(NARRATION_MAX - 1).trimEnd() + "…"
    }

    /** Consecutive tools → one group; a narration line ends the group before it. Blank narration is dropped. */
    fun build(pieces: List<Piece>): List<Entry> {
        val out = ArrayList<Entry>()
        var cur = ArrayList<Step>()
        fun flush() { if (cur.isNotEmpty()) { out += Entry.Group("g:" + cur.first().key, cur); cur = ArrayList() } }
        for (p in pieces) when (p) {
            is Piece.Tool -> cur.add(p.step)
            is Piece.Say -> {
                val t = narration(p.text)
                if (t.isEmpty()) continue
                flush(); out += Entry.Narration("n:" + p.key, t)
            }
        }
        flush()
        return out
    }

    fun totals(entries: List<Entry>): Totals {
        val g = entries.filterIsInstance<Entry.Group>()
        return Totals(g.sumOf { it.commands }, g.sumOf { it.others }, g.sumOf { it.durationMs }, g.any { it.running }, g.sumOf { it.errors })
    }

    // ------------------------------------------------------------------ online (OpenCode) blocks

    /**
     * An assistant message's blocks: text before the last tool is narration, text after it is the answer.
     * Reasoning is not narration (it can be long); it stays behind the step list's «فکر» entries.
     */
    fun pieces(blocks: List<LiveBlock>): List<Piece> {
        val lastTool = blocks.indexOfLast { it.kind == LiveBlock.Kind.TOOL }
        val out = ArrayList<Piece>()
        blocks.forEachIndexed { i, b ->
            when {
                b.kind == LiveBlock.Kind.TOOL -> out += Piece.Tool(Step(b.key, kindOf(b.toolName), b.toolName ?: "tool", detailOf(b.toolInput), state(b.toolStatus), b.durationMs))
                b.kind == LiveBlock.Kind.TEXT && i < lastTool -> out += Piece.Say(b.key, b.text.toString())
                else -> Unit
            }
        }
        return out
    }

    /** The answer of an assistant message: its text after the last tool (all text when it ran none). */
    fun answer(blocks: List<LiveBlock>): String {
        val lastTool = blocks.indexOfLast { it.kind == LiveBlock.Kind.TOOL }
        return blocks.withIndex().filter { it.value.kind == LiveBlock.Kind.TEXT && it.index > lastTool }
            .joinToString("\n\n") { it.value.text.toString() }.trim()
    }

    // ------------------------------------------------------------------ labels (fa / en)

    fun digits(s: String, fa: Boolean) = if (fa) Bidi.toPersianDigits(s) else s

    /** "۲٫۴ث" / "2.4s"; under a minute with one decimal, then "۱د ۵ث". */
    fun seconds(ms: Long, fa: Boolean): String {
        if (ms <= 0) return ""
        val s = ms / 1000.0
        return if (s < 60) {
            val t = String.format(java.util.Locale.US, "%.1f", s)
            if (fa) Bidi.toPersianDigits(t).replace('.', '٫') + "ث" else t + "s"
        } else {
            val m = (ms / 60_000).toInt(); val r = ((ms / 1000) % 60).toInt()
            if (fa) Bidi.toPersianDigits("$m") + "د " + Bidi.toPersianDigits("$r") + "ث" else "${m}m ${r}s"
        }
    }

    fun kindLabel(k: Kind, fa: Boolean): String = if (fa) when (k) {
        Kind.COMMAND -> "اجرای فرمان"; Kind.EDIT -> "ویرایش فایل"; Kind.READ -> "خواندن"; Kind.SEARCH -> "جست‌وجو"
        Kind.WEB -> "وب و ویکی"; Kind.MEMORY -> "حافظه"; Kind.PHONE -> "گوشی"; Kind.SKILL -> "مهارت"; Kind.THINK -> "فکر"; Kind.OTHER -> "ابزار"
    } else when (k) {
        Kind.COMMAND -> "Ran a command"; Kind.EDIT -> "Edited a file"; Kind.READ -> "Read"; Kind.SEARCH -> "Searched"
        Kind.WEB -> "Web / wiki"; Kind.MEMORY -> "Memory"; Kind.PHONE -> "Phone"; Kind.SKILL -> "Skill"; Kind.THINK -> "Thinking"; Kind.OTHER -> "Tool"
    }

    /** "۱۱ فرمان · ۲ مرحلهٔ دیگر · ۲۶٫۷ث" (no part that is zero; "۱ خطا" when something failed). */
    fun headline(t: Totals, fa: Boolean): String {
        val parts = ArrayList<String>()
        if (t.commands > 0) parts += digits("${t.commands}", fa) + if (fa) " فرمان" else if (t.commands == 1) " command" else " commands"
        if (t.others > 0) parts += digits("${t.others}", fa) + if (fa) (if (t.commands > 0) " مرحلهٔ دیگر" else " مرحله") else
            (if (t.commands > 0) " other step" else " step") + (if (t.others == 1) "" else "s")
        if (t.errors > 0) parts += digits("${t.errors}", fa) + if (fa) " خطا" else if (t.errors == 1) " error" else " errors"
        if (parts.isEmpty()) parts += if (fa) "در حال فکر" else "Thinking"
        // Persian: «،» (a «·» beside a Persian digit reads like «۰»)
        return parts.joinToString(if (fa) "، " else " · ")
    }

    /** A group's own title: "۲ فرمان" or "۳ مرحله", and up to two distinct step labels after it. */
    fun groupTitle(g: Entry.Group, fa: Boolean): Pair<String, String> {
        val main = if (g.commands == g.steps.size) digits("${g.commands}", fa) + (if (fa) " فرمان" else if (g.commands == 1) " command" else " commands")
            else digits("${g.steps.size}", fa) + (if (fa) " مرحله" else if (g.steps.size == 1) " step" else " steps")
        val sub = g.steps.map { kindLabel(it.kind, fa) }.distinct().take(2).joinToString(if (fa) "، " else " · ")
        return main to sub
    }
}

/** 3.5: the offline agent's steps (thought → tool) as timeline pieces. */
fun StepTimeline.fromAgentSteps(steps: List<com.ayar.agent.agent.AgentStep>): List<StepTimeline.Piece> {
    val out = ArrayList<StepTimeline.Piece>()
    for (s in steps) {
        if (s.thought.isNotBlank()) out += StepTimeline.Piece.Say("t" + s.index, s.thought)
        val tool = s.tool ?: if (s.status == com.ayar.agent.agent.StepStatus.THINKING) "" else null
        if (tool != null) {
            val st = when (s.status) {
                com.ayar.agent.agent.StepStatus.THINKING, com.ayar.agent.agent.StepStatus.RUNNING -> StepTimeline.State.RUNNING
                com.ayar.agent.agent.StepStatus.WAITING -> StepTimeline.State.WAITING
                com.ayar.agent.agent.StepStatus.DONE -> StepTimeline.State.OK
                com.ayar.agent.agent.StepStatus.FAILED -> StepTimeline.State.FAILED
                com.ayar.agent.agent.StepStatus.DENIED, com.ayar.agent.agent.StepStatus.SKIPPED -> StepTimeline.State.DENIED
            }
            out += StepTimeline.Piece.Tool(StepTimeline.Step("s" + s.index, StepTimeline.kindOf(tool.ifEmpty { null }), tool.ifEmpty { "…" },
                StepTimeline.detailOf(s.args), st, s.durationMs))
        }
    }
    return out
}
