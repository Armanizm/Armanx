package com.ayar.agent.ui

import android.app.Activity
import android.content.Intent
import com.ayar.agent.App
import com.ayar.agent.chat.ChatMode

/**
 * 4.1: a project is its own place. Opening one (Projects tab, an agent's «باز کردن پروژه» chip, a new project) shows
 * that project's ONE continuous chat on its own screen, in the mode the user is in: online = an OpenCode session in
 * the project folder (remembered per folder), offline = an offline chat with the project attached. The main chat is
 * never switched into a project; Back from the project chat returns to it (and it goes back to /root/projects).
 */
object ProjectChat {
    const val EXTRA_PROJECT = "project_dir"

    fun open(a: Activity, dir: String, sessionId: String? = null, draft: String? = null, mode: ChatMode = App.hub.settings.chatMode) {
        val d = dir.trimEnd('/')
        val s = App.hub.settings
        if (mode == ChatMode.OFFLINE) {
            if (sessionId != null) s.setProjectOfflineChat(d, sessionId)
            a.startActivity(Intent(a, OfflineChatActivity::class.java).putExtra(EXTRA_PROJECT, d).apply {
                (sessionId ?: s.projectOfflineChat(d))?.let { putExtra(OfflineChatActivity.EXTRA_CHAT_ID, it) }
                if (draft != null) putExtra(OfflineChatActivity.EXTRA_DRAFT, draft)
            })
        } else {
            if (sessionId != null) s.setProjectSession(d, sessionId)
            a.startActivity(Intent(a, ChatPageActivity::class.java).putExtra(EXTRA_PROJECT, d).putExtra(ChatActivity.EXTRA_DIRECTORY, d).apply {
                (sessionId ?: s.projectSession(d))?.let { putExtra(ChatActivity.EXTRA_SESSION, it) }
                if (draft != null) putExtra(ChatActivity.EXTRA_DRAFT, draft)
            })
        }
    }

    /** Folder name shown in the project chat's header. */
    fun name(dir: String): String = dir.trimEnd('/').substringAfterLast('/')
}
