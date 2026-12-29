package com.ayar.agent.ui

import android.content.Context
import android.content.Intent
import com.ayar.agent.App
import com.ayar.agent.chat.ChatMode
import com.ayar.agent.data.ServerMode
import com.ayar.agent.share.ShareIntake
import java.io.File
import java.time.LocalDate

/**
 * 5.15 «اشتراک با نوا» before setup: shared content is never lost because Linux is not installed yet. Files wait in
 * the app-private share-pending folder and the draft (with {{pending:<name>}} markers) in settings; once setup is
 * done the files move into the guest inbox and the draft reaches the chat composer. Nothing is sent by itself.
 */
object SharePending {
    fun dir(ctx: Context): File = File(ctx.filesDir, "share-pending").apply { mkdirs() }

    /** True when a shared draft can go straight to a chat: setup finished (built-in) or an external server set up.
     *  A draft still carrying {{pending:…}} markers waits in [deliverIntent] until the guest inbox exists. */
    fun ready(ctx: Context): Boolean {
        val st = App.hub.settings
        return when (st.mode) {
            ServerMode.BUILTIN -> st.onboardingDone
            ServerMode.EXTERNAL -> st.configured
        }
    }

    /**
     * If a pending share exists and setup is now done, move its files into the guest inbox and return the chat intent
     * carrying the finished draft; otherwise null. Clears the pending state only when delivered.
     */
    fun deliverIntent(ctx: Context): Intent? {
        val st = App.hub.settings
        val draft = st.pendingShareDraft ?: return null
        if (!ready(ctx)) return null
        val paths = HashMap<String, String>()
        val pending = dir(ctx).listFiles()?.filter { it.isFile }.orEmpty()
        if (pending.isNotEmpty()) {
            if (!App.server.runtime.isInstalled) return null // external server: files stay until the guest exists
            val dirPath = ShareIntake.inboxDir(LocalDate.now())
            val inbox = App.server.runtime.guest(dirPath).apply { mkdirs() }
            for (f in pending) {
                val name = ShareIntake.unique(f.name) { File(inbox, it).exists() }
                runCatching { f.copyTo(File(inbox, name), overwrite = false); f.delete() }
                    .onSuccess { paths[f.name] = "$dirPath/$name" }
            }
        }
        val mode = if (st.pendingShareOffline) ChatMode.OFFLINE else ChatMode.ONLINE
        val text = ShareIntake.fillPending(draft, paths)
        st.pendingShareDraft = null
        val i = MainTabs.intent(ctx, mode)
        if (mode == ChatMode.OFFLINE) {
            if (st.pendingShareNewChat) i.putExtra(OfflineChatActivity.EXTRA_NEW_CHAT, true)
            i.putExtra(OfflineChatActivity.EXTRA_DRAFT, text)
        } else {
            if (st.pendingShareNewChat) i.putExtra(ChatActivity.EXTRA_NEW_CHAT, true)
            i.putExtra(ChatActivity.EXTRA_DRAFT, text)
        }
        return i
    }
}
