package com.ayar.agent.chat

import com.ayar.agent.api.SessionInfo

/**
 * 4.2 «گفتگوهای قبلی» (Projects tab): ONE list of every past chat, online (OpenCode sessions of the main folder and of
 * each project folder) and offline (chats on this phone), newest first, searchable, shown a page at a time («بیشتر»).
 * Pure (no Android) and unit tested; [com.ayar.agent.ui.HistoryList] only draws it.
 */
object HistoryModel {
    const val PAGE = 15

    data class Item(
        val id: String,
        val online: Boolean,
        val title: String,
        /** Project folder (guest path) when the chat belongs to a project, else null. */
        val projectDir: String?,
        val lastLine: String,
        val updated: Long,
    ) {
        val project: String? get() = projectDir?.let { SessionFilter.folderName(it) }
    }

    /** Where a tap goes. */
    enum class Target { MAIN, PROJECT, PAGE }

    /**
     * Online + offline as one list, newest first, each id once. A session in [root] itself (or with no folder) is a
     * plain chat; one in a folder under [root] is that project's chat. Offline chats carry their project path.
     */
    fun merge(online: List<SessionInfo>, offline: List<OfflineChatStore.Brief>, untitledOnline: String, untitledOffline: String,
              root: String = "/root/projects"): List<Item> {
        val out = LinkedHashMap<String, Item>()
        for (s in online) {
            if (s.parentId != null || s.id in out) continue
            val dir = s.directory?.trim()?.trimEnd('/')
            out[s.id] = Item(s.id, true, ChatTitles.display(s.title, untitledOnline),
                dir?.takeIf { ThreadMemory.isProjectDir(it, root) }, "", s.updated)
        }
        for (c in offline) {
            if (c.id in out) continue
            val p = c.project.trim().trimEnd('/').takeIf { it.isNotBlank() }
            out[c.id] = Item(c.id, false, ChatTitles.display(c.title, untitledOffline), p, c.lastLine, c.updated)
        }
        return out.values.sortedByDescending { it.updated }
    }

    /** Items whose title, project or last line hold every word of [query] (Persian/Arabic letters and digits folded). */
    fun search(items: List<Item>, query: String): List<Item> {
        val words = HomeModel.norm(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return items
        return items.filter { i ->
            val hay = HomeModel.norm(i.title + " " + (i.project ?: "") + " " + i.lastLine)
            words.all { hay.contains(it) }
        }
    }

    data class Page(val shown: List<Item>, val more: Int)

    /** The first [pages] pages of [items] and how many are left behind «بیشتر». */
    fun page(items: List<Item>, pages: Int): Page {
        val n = (pages.coerceAtLeast(1) * PAGE).coerceAtMost(items.size)
        return Page(items.take(n), items.size - n)
    }

    /** True when [i] is the main thread of its mode. */
    fun isMain(i: Item, mainOnline: String?, mainOffline: String?): Boolean =
        if (i.online) i.id == mainOnline else i.id == mainOffline

    /** Main thread → «چت» tab; a project's chat → that project's chat screen; anything else → its own chat page. */
    fun target(i: Item, mainOnline: String?, mainOffline: String?): Target = when {
        isMain(i, mainOnline, mainOffline) -> Target.MAIN
        i.projectDir != null -> Target.PROJECT
        else -> Target.PAGE
    }

    /** «ادامه در چت اصلی» is offered for plain chats only (never a project's chat, never the main thread itself). */
    fun canContinueAsMain(i: Item, mainOnline: String?, mainOffline: String?): Boolean =
        i.projectDir == null && !isMain(i, mainOnline, mainOffline)

    /** For drawing with the Home rows: the mode is the icon (cloud / phone), the project is the badge. */
    fun conv(i: Item): HomeModel.Conv =
        HomeModel.Conv(i.id, if (i.online) HomeModel.Kind.ONLINE else HomeModel.Kind.OFFLINE, i.title, i.project, i.lastLine, i.updated)
}
