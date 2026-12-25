package com.ayar.agent.term

import android.content.Context
import com.ayar.agent.AgentService
import com.ayar.agent.App
import com.ayar.agent.runtime.LinuxRuntime
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient

/**
 * 2.4: the terminal tabs live here (process-wide), not in the screen, so leaving the terminal or rotating the phone
 * keeps every shell running. While at least one tab is open the app's foreground service stays up (Android may
 * otherwise freeze or kill the process in the background); closing the last tab lets it stop.
 */
object TermManager {
    val tabs = TabRegistry<TerminalSession>(max = 8)

    /** Tabs whose shell exited (kept so the last output stays readable until the tab is closed or restarted). */
    private val finished = HashSet<String>()
    private val startDirs = HashMap<String, String>()

    /** Linux folder the tab's shell started in. */
    fun startDir(s: TerminalSession): String? = startDirs[s.mHandle]

    /** The terminal screen while it is showing; every session reports to it through [client]. */
    @Volatile var ui: TerminalSessionClient? = null

    /** Scrollback lines kept per tab. */
    const val SCROLLBACK = 5000

    fun isFinished(s: TerminalSession) = s.mHandle in finished

    fun liveCount(): Int = tabs.all().count { it.item.mHandle !in finished }

    /** Starts a login shell in [guestCwd] inside the built-in Linux. Null when 8 tabs are already open. */
    fun open(ctx: Context, prefs: LinuxRuntime.Prefs, guestCwd: String): TerminalSession? {
        if (tabs.isFull) return null
        val spec = App.server.runtime.ptySpec(prefs, guestCwd)
        val s = TerminalSession(spec.executable, spec.hostCwd, spec.args.toTypedArray(), spec.env.toTypedArray(), SCROLLBACK, client)
        tabs.add(s)
        startDirs[s.mHandle] = guestCwd
        AgentService.refresh(ctx)
        return s
    }

    fun close(ctx: Context, s: TerminalSession) {
        runCatching { s.finishIfRunning() }
        finished.remove(s.mHandle)
        startDirs.remove(s.mHandle)
        tabs.remove(s)
        AgentService.refresh(ctx)
    }

    fun closeAll(ctx: Context) { tabs.all().forEach { close(ctx, it.item) } }

    /** Forwards to the screen when it is open; keeps the bookkeeping when it is not. */
    val client = object : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) { ui?.onTextChanged(changedSession) }
        override fun onTitleChanged(changedSession: TerminalSession) { ui?.onTitleChanged(changedSession) }
        override fun onSessionFinished(finishedSession: TerminalSession) {
            finished += finishedSession.mHandle
            AgentService.refresh(App.instance)
            ui?.onSessionFinished(finishedSession)
        }
        override fun onCopyTextToClipboard(session: TerminalSession, text: String?) { ui?.onCopyTextToClipboard(session, text) }
        override fun onPasteTextFromClipboard(session: TerminalSession?) { ui?.onPasteTextFromClipboard(session) }
        override fun onBell(session: TerminalSession) { ui?.onBell(session) }
        override fun onColorsChanged(session: TerminalSession) { ui?.onColorsChanged(session) }
        override fun onTerminalCursorStateChange(state: Boolean) { ui?.onTerminalCursorStateChange(state) }
        override fun getTerminalCursorStyle(): Int? = ui?.terminalCursorStyle
        override fun logError(tag: String?, message: String?) = Unit
        override fun logWarn(tag: String?, message: String?) = Unit
        override fun logInfo(tag: String?, message: String?) = Unit
        override fun logDebug(tag: String?, message: String?) = Unit
        override fun logVerbose(tag: String?, message: String?) = Unit
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) = Unit
        override fun logStackTrace(tag: String?, e: Exception?) = Unit
    }
}
