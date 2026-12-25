package com.ayar.agent.chat

import com.ayar.agent.api.SessionInfo
import com.ayar.agent.text.Bidi

/** Session list search and labels (pure, unit tested). */
object SessionFilter {
    private fun norm(s: String): String =
        Bidi.toAsciiDigits(s).lowercase().replace('ي', 'ی').replace('ك', 'ک').replace("\u200C", " ").trim()

    /** Sessions whose title, folder or id contains every word of [query] (case/digit/Arabic-letter insensitive). */
    fun filter(sessions: List<SessionInfo>, query: String): List<SessionInfo> {
        val words = norm(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return sessions
        return sessions.filter { s ->
            val hay = norm(s.title + " " + (s.directory ?: "") + " " + s.id)
            words.all { hay.contains(it) }
        }
    }

    /** Last folder name of a project path ("/root/projects/app/" → "app"); null when there is none. */
    fun folderName(dir: String?): String? {
        val d = dir?.trim()?.trimEnd('/', '\\') ?: return null
        if (d.isEmpty()) return null
        return d.substringAfterLast('/').substringAfterLast('\\').ifEmpty { d }
    }
}
