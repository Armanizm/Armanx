package com.ayar.agent.chat


/** Folder labels for chats (pure, unit tested). 4.2: search moved to [HistoryModel.search]. */
object SessionFilter {
    /** Last folder name of a project path ("/root/projects/app/" → "app"); null when there is none. */
    fun folderName(dir: String?): String? {
        val d = dir?.trim()?.trimEnd('/', '\\') ?: return null
        if (d.isEmpty()) return null
        return d.substringAfterLast('/').substringAfterLast('\\').ifEmpty { d }
    }
}
