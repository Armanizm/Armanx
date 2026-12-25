package com.ayar.agent.chat

import com.ayar.agent.api.CommandInfo

/** Commands typed in the composer as `/name args`. Built-ins run in the app; others go to the server. */
object SlashCommands {
    enum class Builtin(val word: String, vararg val aliases: String) {
        NEW("new", "clear"),
        MODELS("models", "model"),
        AGENT("agent", "mode", "agents"),
        COMPACT("compact", "summarize"),
        UNDO("undo", "revert"),
        FILES("files", "diff", "changes"),
        HELP("help");

        fun matches(w: String) = w == word || w in aliases
    }

    sealed class Parsed {
        abstract val args: String
        data class Local(val cmd: Builtin, override val args: String) : Parsed()
        data class Server(val name: String, override val args: String) : Parsed()
        data class Unknown(val name: String, override val args: String) : Parsed()
    }

    data class Suggestion(val name: String, val description: String?, val builtin: Builtin?)

    private val NAME = Regex("^[\\p{L}\\p{N}_.:-]+$")

    /**
     * `/new`, `/models gpt`, `/review src/` → a command; plain text, a lone `/`, or a path such as
     * `/root/app` → null (sent as a normal message).
     */
    fun parse(text: String, serverCommands: Collection<String> = emptyList()): Parsed? {
        val t = text.trim()
        if (t.length < 2 || t[0] != '/') return null
        val space = t.indexOfFirst { it.isWhitespace() }
        val name = (if (space < 0) t.substring(1) else t.substring(1, space))
        if (!NAME.matches(name)) return null
        val args = if (space < 0) "" else t.substring(space).trim()
        val lower = name.lowercase()
        Builtin.entries.firstOrNull { it.matches(lower) }?.let { return Parsed.Local(it, args) }
        serverCommands.firstOrNull { it.equals(name, ignoreCase = true) }?.let { return Parsed.Server(it, args) }
        return Parsed.Unknown(name, args)
    }

    /** True while the composer holds just `/word` (no space yet): the popup should be open. */
    fun isTypingCommand(text: String): Boolean =
        text.startsWith("/") && text.none { it.isWhitespace() } && text.drop(1).none { it == '/' }

    /** Popup entries for what is typed so far: built-ins first, then the server's own (prefix matches before contains). */
    fun suggestions(text: String, server: List<CommandInfo>): List<Suggestion> {
        if (!isTypingCommand(text)) return emptyList()
        val q = text.drop(1).lowercase()
        val builtins = Builtin.entries.filter { b -> q.isEmpty() || b.word.startsWith(q) || b.aliases.any { it.startsWith(q) } }
            .map { Suggestion(it.word, null, it) }
        val taken = Builtin.entries.flatMap { listOf(it.word) + it.aliases }.toSet()
        val srv = server.filter { it.name.lowercase() !in taken }
            .filter { q.isEmpty() || it.name.lowercase().contains(q) }
            .sortedWith(compareByDescending<CommandInfo> { it.name.lowercase().startsWith(q) }.thenBy { it.name.lowercase() })
            .distinctBy { it.name.lowercase() }
            .map { Suggestion(it.name, it.description, null) }
        return builtins + srv
    }
}
