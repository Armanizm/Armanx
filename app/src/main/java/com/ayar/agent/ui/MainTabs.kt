package com.ayar.agent.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.api.SessionInfo
import com.ayar.agent.chat.ChatMode
import com.ayar.agent.chat.HomeModel
import com.ayar.agent.chat.OfflineChatStore
import com.ayar.agent.chat.SessionFilter
import com.ayar.agent.chat.TabNav
import com.ayar.agent.chat.TabNav.Tab
import com.ayar.agent.runtime.MemoryBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 4.0 main screen: the app opens straight on the chat. The main chat activity of the current mode (ChatActivity online,
 * OfflineChatActivity offline, started with [EXTRA_MAIN]) is the one host: the action bar holds the settings gear and
 * the tabs «چت» · «پروژه‌ها» (4.1: no «ابزارها» tab: the agent opens tools from the chat with in-chat buttons, and the
 * full list stays in Settings → «پیشرفته»). The tabs swap views inside one frame (no new activity, so switching is
 * instant and the chat keeps its scroll, draft and streaming answer). «پروژه‌ها» is the [ProjectsList] plus the history
 * of past chats of every folder ([HistoryList]); tapping a project opens its own chat ([ProjectChat]), never the main
 * one. Back on Projects returns to Chat; Back on Chat leaves the app ([TabNav]). The online/offline switch is a chip in the chat's header row and only
 * the user flips it ([switchMode]); it replaces the host with the other mode's main chat, without animation.
 */
class MainTabs(private val a: BaseActivity, val mode: ChatMode) {
    val nav = TabNav(Tab.of(a.intent.getStringExtra(EXTRA_TAB)))
    private lateinit var frame: FrameLayout
    private var chat: View? = null
    private var projectsPanel: View? = null
    private var projects: ProjectsList? = null
    private var history: HistoryList? = null
    private val tabLabels = HashMap<Tab, TextView>()
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { if (nav.back()) apply() }
    }

    /** The tab bar (goes into the action bar). */
    val bar: View = buildBar()

    init { a.onBackPressedDispatcher.addCallback(a, back) }

    private fun buildBar(): View = with(a) {
        val outer = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(Tok.GAP_L), dp(6), dp(Tok.GAP_L), dp(6)); tag = "main-tabs" }
        val seg = horizontal(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = rounded(color(R.color.chip_bg), Tok.PILL, outline())
        }
        for ((t, label) in listOf(Tab.CHAT to R.string.tab_chat, Tab.PROJECTS to R.string.tab_projects)) {
            val tv = textView(getString(label), 15f).apply {
                medium(); gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                textAlignment = View.TEXT_ALIGNMENT_CENTER // 4.0.1: textView() sets TEXT_START, which beat gravity
                setPadding(dp(8), dp(8), dp(8), dp(8)); minHeight = dp(40)
                isClickable = true; isFocusable = true; tag = "tab-" + t.key
                setOnClickListener { select(t) }
            }
            tabLabels[t] = tv
            seg.addView(tv, LinearLayout.LayoutParams(0, -2, 1f))
        }
        // 4.0.1: settings gear at the top (start side: right in Persian, left in English)
        val gear = android.widget.FrameLayout(this).apply {
            tag = "tab-settings"; isClickable = true; isFocusable = true
            contentDescription = getString(R.string.settings)
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)),
                rounded(color(R.color.chip_bg), Tok.PILL, outline()), null)
            addView(lucide(R.drawable.ic_l_settings, 20), android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            setOnClickListener { startActivity(android.content.Intent(this@with, SettingsActivity::class.java)) }
        }
        outer.addView(gear, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(8) })
        outer.addView(seg, LinearLayout.LayoutParams(0, -2, 1f))
        styleTabs()
        outer
    }

    private fun styleTabs() = with(a) {
        for ((t, tv) in tabLabels) {
            val on = t == nav.current
            tv.background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)),
                if (on) rounded(color(R.color.home_card), Tok.PILL, outline()) else null, rounded(android.graphics.Color.WHITE, Tok.PILL))
            tv.setTextColor(color(if (on) R.color.text else R.color.muted))
            tv.isSelected = on
            tv.contentDescription = tv.text.toString() + if (on) ", " + getString(R.string.tab_selected) else ""
        }
    }

    /** The screen's content: [chatRoot] plus the lazily built Projects panel, in one frame. */
    fun wrap(chatRoot: View): View {
        frame = FrameLayout(a).apply { tag = "main-frame" }
        frame.addView(chatRoot, FrameLayout.LayoutParams(-1, -1))
        chat = chatRoot
        if (nav.current != Tab.CHAT) frame.post { apply() }
        return frame
    }

    fun select(t: Tab) { if (nav.select(t)) apply() }

    /** Shows the current tab: swaps visibility (instant), refreshes the panel, keeps Back and the ⋮ in step. */
    private fun apply() {
        if (!::frame.isInitialized) return
        val t = nav.current
        a.intent.putExtra(EXTRA_TAB, t.key) // a theme / language rebuild comes back on the same tab
        if (t == Tab.PROJECTS) ensureProjects()
        chat?.visibility = if (t == Tab.CHAT) View.VISIBLE else View.GONE
        projectsPanel?.visibility = if (t == Tab.PROJECTS) View.VISIBLE else View.GONE
        if (t != Tab.CHAT) {
            (a.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)?.hideSoftInputFromWindow(frame.windowToken, 0)
            refresh()
        }
        back.isEnabled = nav.handlesBack
        styleTabs()
        a.invalidateOptionsMenu()
    }

    /** True while the chat's ⋮ menu belongs on screen. */
    val chatShowing: Boolean get() = nav.current == Tab.CHAT

    /** Screen came back (onStart): the visible panel re-reads its data. */
    fun refresh() {
        when (nav.current) {
            Tab.PROJECTS -> { projects?.reload(); history?.reload() }
            Tab.CHAT -> Unit
        }
    }

    private fun ensureProjects() {
        if (projectsPanel != null) return
        with(a) {
            val root = vertical(this, 16)
            root.addView(sectionLabel(getString(R.string.my_projects)), matchWrap())
            val p = ProjectsList(a) { }
            projects = p
            root.addView(p.view, matchWrap())
            root.addView(sectionLabel(getString(R.string.tab_history)).apply { tag = "sec-history" }, matchWrap().apply { topMargin = dp(18) })
            val h = HistoryList(a, mode) { select(Tab.CHAT) }
            history = h
            root.addView(h.view, matchWrap())
            val sv = ScrollView(this).apply { addView(root); clipToPadding = false; tag = "tab-projects-panel"; visibility = View.GONE }
            projectsPanel = sv
            frame.addView(sv, FrameLayout.LayoutParams(-1, -1))
        }
    }

    /** «☁ آنلاین» / «📱 آفلاین» in the chat's header row; a tap switches the main chat to the other mode. */
    fun modeChip(): View = with(a) {
        val online = mode == ChatMode.ONLINE
        horizontal(this).apply {
            tag = "mode-chip"
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(12), dp(6))
            minimumHeight = dp(40)
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)),
                rounded(color(R.color.chip_bg), Tok.PILL, outline()), null)
            isClickable = true; isFocusable = true
            addView(lucide(if (online) R.drawable.ic_l_cloud else R.drawable.ic_l_smartphone, 16, color(if (online) R.color.proj_1 else R.color.tag_green)),
                LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(6) })
            addView(textView(getString(if (online) R.string.mode_online else R.string.mode_offline), 13.5f).apply { medium(); maxLines = 1 })
            contentDescription = getString(R.string.mode_switch_desc, getString(if (online) R.string.mode_online else R.string.mode_offline),
                getString(if (online) R.string.mode_offline else R.string.mode_online))
            setOnClickListener { switchMode(a) }
        }
    }

    companion object {
        /** The main chat of its mode (tabs, one ongoing thread). */
        const val EXTRA_MAIN = "main_chat"
        const val EXTRA_TAB = "main_tab"

        fun isMain(a: Activity) = a.intent?.getBooleanExtra(EXTRA_MAIN, false) == true

        /** The main chat of [mode]. */
        fun intent(ctx: Context, mode: ChatMode = App.hub.settings.chatMode): Intent =
            if (mode == ChatMode.OFFLINE) Intent(ctx, OfflineChatActivity::class.java).putExtra(EXTRA_MAIN, true)
            else Intent(ctx, ChatActivity::class.java).putExtra(EXTRA_MAIN, true)

        /** Opens the main chat as the only screen of the task (app entry, after onboarding, «ادامه در چت اصلی»). */
        fun openMain(a: Activity, tab: Tab = Tab.CHAT) {
            a.startActivity(intent(a).putExtra(EXTRA_TAB, tab.key).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            a.finish()
            @Suppress("DEPRECATION") a.overridePendingTransition(0, 0)
        }

        /** The user flipped the online/offline chip: remember it and show the other mode's main chat (never automatic). */
        fun switchMode(a: Activity) {
            val s = App.hub.settings
            s.chatMode = s.chatMode.other
            openMain(a)
        }

        /** App-entry duties that the 3.5 Home did on create: notification permission and the daily update check. */
        fun entryCreate(a: BaseActivity) {
            if (Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                a.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            }
            com.ayar.agent.update.AppUpdater.autoCheck(a) // 3.8
        }

        @Volatile private var batteryAsked = false

        /** App-entry duties that the 3.5 Home did on start: start the built-in server, ask about battery, connect. */
        fun entryStart(a: BaseActivity) {
            val hub = App.hub
            if (hub.settings.mode == com.ayar.agent.data.ServerMode.BUILTIN && App.server.runtime.isInstalled) {
                val server = App.server
                com.ayar.agent.runtime.OpenCodeUpdates.maybeRun(a) // 4.1: 1.x → 2.x at once, then a quiet weekly check
                if (hub.settings.autoStartServer && !server.isRunning && !server.shouldKeepService && !server.installing) server.startAsync()
                if (!batteryAsked) { batteryAsked = true; a.askBatteryExemption() }
            }
            if (hub.api == null && hub.settings.autoConnect) hub.autoConnect()
        }
    }
}

/**
 * 4.0 «گفتگوهای قبلی» in the «پروژه‌ها» tab: the newest past chats of both modes (offline chats and top-level OpenCode
 * sessions), drawn with the Home rows ([HomeRows]). Tap opens the chat on its own screen (the main thread itself just
 * switches to «چت»); long-press offers «ادامه در چت اصلی» (make it the main thread) and «همهٔ گفتگوها».
 */
class HistoryList(private val a: BaseActivity, private val mode: ChatMode, private val showMain: () -> Unit) {
    private val hub get() = a.hub
    val view: LinearLayout = vertical(a)
    private val box: LinearLayout = vertical(a)
    private var online: List<SessionInfo> = emptyList()
    private var offline: List<OfflineChatStore.Brief> = emptyList()

    init {
        with(a) {
            view.addView(box, matchWrap())
            view.addView(filterChip(getString(R.string.h_all) + " ›", null, caret = false) {
                startActivity(Intent(this, HomeActivity::class.java).putExtra(HomeActivity.EXTRA_ALL, true))
            }.apply { tag = "history-all" }, wrapWrap().apply { topMargin = dp(10) })
        }
    }

    fun reload() {
        hub.scope.launch {
            offline = withContext(Dispatchers.IO) {
                runCatching { OfflineChatStore.briefs(File(a.filesDir, OfflineChatActivity.CHATS_DIR)) }.getOrDefault(emptyList())
            }
            render()
            val api = hub.api
            if (api != null) try {
                // 4.1: chats of every folder (the main folder and each project), not only the one connected now
                val dirs = withContext(Dispatchers.IO) { historyDirs() }
                val all = LinkedHashMap<String, SessionInfo>()
                for (d in dirs) {
                    val list = try { api.listSessions(d) } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
                    for (si in list) if (si.parentId == null && si.id !in all) all[si.id] = if (si.directory.isNullOrBlank() && d != null) si.copy(directory = d) else si
                }
                online = all.values.toList()
                render()
            } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
    }

    /** The main folder plus every project folder on this phone (at most [MAX_DIRS], newest first). */
    private fun historyDirs(): List<String?> {
        val s = hub.settings
        val out = ArrayList<String?>()
        if (s.mode == com.ayar.agent.data.ServerMode.BUILTIN && App.server.runtime.isInstalled) {
            out += com.ayar.agent.runtime.GuestSetup.PROJECTS
            runCatching { com.ayar.agent.runtime.ProjectList.scan(App.server.runtime.guest(com.ayar.agent.runtime.GuestSetup.PROJECTS)) }.getOrDefault(emptyList())
                .sortedByDescending { it.modified }.take(MAX_DIRS).forEach { out += com.ayar.agent.runtime.GuestSetup.projectPath(it.name) }
        } else out += s.mainSessionDir.ifBlank { null }
        return out.distinct()
    }

    private fun convs(): List<HomeModel.Conv> {
        val out = ArrayList<HomeModel.Conv>()
        for (c in offline) {
            val proj = c.project.takeIf { it.isNotBlank() }?.substringAfterLast('/')
            out += HomeModel.Conv(c.id, if (proj != null) HomeModel.Kind.PROJECT else HomeModel.Kind.OFFLINE,
                com.ayar.agent.chat.ChatTitles.display(c.title, a.getString(R.string.h_untitled_offline)), proj, c.lastLine, c.updated)
        }
        val defaultDir = com.ayar.agent.runtime.GuestSetup.PROJECTS
        for (s in online) {
            val dir = s.directory?.trimEnd('/')
            val proj = if (dir.isNullOrBlank() || dir == defaultDir) null else SessionFilter.folderName(dir)
            out += HomeModel.Conv(s.id, HomeModel.Kind.ONLINE, com.ayar.agent.chat.ChatTitles.display(s.title, a.getString(R.string.new_chat_title)), proj, "", s.updated)
        }
        return out.sortedByDescending { it.updated }.take(MAX)
    }

    private fun isMainThread(c: HomeModel.Conv): Boolean = when (c.kind) {
        HomeModel.Kind.ONLINE -> mode == ChatMode.ONLINE && c.id == hub.settings.mainSessionId
        HomeModel.Kind.OFFLINE, HomeModel.Kind.PROJECT -> mode == ChatMode.OFFLINE && c.id == hub.settings.mainOfflineChatId
        else -> false
    }

    private fun render(): Unit = with(a) {
        box.removeAllViews()
        val list = convs()
        if (list.isEmpty()) { box.addView(hint(getString(R.string.tab_history_empty)).apply { setPadding(dp(6), dp(4), dp(6), dp(4)) }, matchWrap()); return }
        val fa = hub.settings.language == "fa"
        box.addView(HomeRows.card(this, list) { c -> HomeRows.row(this, c, fa, { open(c) }, { actions(c) }) { _, _ -> } }, matchWrap())
    }

    private fun open(c: HomeModel.Conv) {
        if (isMainThread(c)) { showMain(); return }
        when (c.kind) {
            HomeModel.Kind.ONLINE -> {
                // 4.1: a project's chat opens as that project's chat (in its folder); others on their own screen
                val dir = online.firstOrNull { it.id == c.id }?.directory?.trimEnd('/')
                if (dir != null && com.ayar.agent.chat.ThreadMemory.isProjectDir(dir)) ProjectChat.open(a, dir, c.id, mode = ChatMode.ONLINE)
                else a.startActivity(Intent(a, ChatPageActivity::class.java).putExtra(ChatActivity.EXTRA_SESSION, c.id).putExtra(ChatActivity.EXTRA_TITLE, c.title)
                    .apply { if (dir != null) putExtra(ChatActivity.EXTRA_DIRECTORY, dir) })
            }
            HomeModel.Kind.OFFLINE, HomeModel.Kind.PROJECT -> {
                val proj = offline.firstOrNull { it.id == c.id }?.project?.takeIf { it.isNotBlank() }
                if (proj != null) ProjectChat.open(a, proj, c.id, mode = ChatMode.OFFLINE)
                else a.startActivity(Intent(a, OfflineChatActivity::class.java).putExtra(OfflineChatActivity.EXTRA_CHAT_ID, c.id))
            }
            HomeModel.Kind.GOAL -> a.startActivity(Intent(a, GoalsActivity::class.java))
        }
    }

    private fun actions(c: HomeModel.Conv) {
        val nodes = ArrayList<MenuNode>()
        nodes += MenuNode(a.getString(R.string.h_open), R.drawable.ic_l_message_square) { open(c) }
        if (!isMainThread(c) && (c.kind == HomeModel.Kind.ONLINE && c.project == null || c.kind == HomeModel.Kind.OFFLINE)) { // 4.1: never a project's chat
            nodes += MenuNode(a.getString(R.string.tab_continue_main), R.drawable.ic_l_message_square, a.getString(R.string.tab_continue_main_sub)) { continueAsMain(c) }
        }
        nodes += MenuNode(a.getString(R.string.h_all), R.drawable.ic_l_layers) {
            a.startActivity(Intent(a, HomeActivity::class.java).putExtra(HomeActivity.EXTRA_ALL, true))
        }
        BranchMenu.show(a, c.title, nodes)
    }

    /** «ادامه در چت اصلی»: the chosen thread becomes the main chat of its mode (the old one stays in the history). */
    private fun continueAsMain(c: HomeModel.Conv) {
        val s = hub.settings
        if (c.kind == HomeModel.Kind.ONLINE) {
            s.mainSessionId = c.id
            if (s.mode != com.ayar.agent.data.ServerMode.BUILTIN) s.mainSessionDir = s.activeDirectory.takeUnless { com.ayar.agent.chat.ThreadMemory.isProjectDir(it) }.orEmpty()
            s.chatMode = ChatMode.ONLINE
        } else {
            s.mainOfflineChatId = c.id
            s.chatMode = ChatMode.OFFLINE
        }
        MemoryBridge.clearRolling() // another topic: the old rolling summary does not belong to it
        MainTabs.openMain(a)
    }

    companion object { const val MAX = 15; const val MAX_DIRS = 12 }
}
