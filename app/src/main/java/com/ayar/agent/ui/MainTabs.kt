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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.api.SessionInfo
import com.ayar.agent.chat.ChatMode
import com.ayar.agent.chat.HistoryModel
import com.ayar.agent.chat.OfflineChatStore
import com.ayar.agent.chat.TabNav
import com.ayar.agent.chat.TabNav.Tab
import com.ayar.agent.runtime.MemoryBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Main chat host: the app opens straight on Chat. The main chat activity of the current mode (ChatActivity online,
 * OfflineChatActivity offline, started with [EXTRA_MAIN]) keeps the conversation as the primary surface. The left
 * three-dot button opens chat-specific actions; Nova's centered owl opens quota, online/offline and Projects, while
 * the dedicated gear on the right opens Settings.
 * Projects swaps into [ProjectsList] and [HistoryList] inside the same frame, so the chat keeps its scroll, draft and
 * streaming answer. Tapping a project opens its own chat ([ProjectChat]), never the main one. Back on Projects
 * returns to Chat; Back on Chat leaves the app ([TabNav]).
 */
class MainTabs(private val a: BaseActivity, val mode: ChatMode) {
    val nav = TabNav(Tab.of(a.intent.getStringExtra(EXTRA_TAB)))
    private lateinit var frame: FrameLayout
    private var chat: View? = null
    private var projectsPanel: View? = null
    private var projects: ProjectsList? = null
    private var history: HistoryList? = null
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { if (nav.back()) apply() }
    }

    /** Nova is the control centre; the physical left button owns chat-specific actions. */
    val nova: NovaView = NovaView(a, circular = true).apply {
        tag = "header-nova-menu"
        setOnClickListener { showMainMenu() }
        contentDescription = a.getString(R.string.app_name)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private var openModel: (() -> Unit)? = null
    private var openQuota: (() -> Unit)? = null

    private var currentModelLabel: String = ""

    fun configureOwlActions(modelLabel: String, onModel: () -> Unit, onQuota: (() -> Unit)?) {
        currentModelLabel = modelLabel
        openModel = onModel
        openQuota = onQuota
    }

    fun setNovaState(state: NovaState) { if (nova.state != state) nova.setState(state) }

    /** Physical LTR row: ⋮ left, Nova centered, Settings gear right, including in Persian RTL. */
    val bar: View = buildBar()

    init { a.onBackPressedDispatcher.addCallback(a, back) }

    private fun buildBar(): View = LinearLayout(a).apply {
        tag = "main-chat-header"
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        setPadding(a.dp(12), a.dp(4), a.dp(12), a.dp(4))
        val chatMenu = android.widget.FrameLayout(a).apply {
            tag = "chat-options-menu"
            isClickable = true; isFocusable = true
            contentDescription = a.getString(R.string.mn_desc)
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(a.color(R.color.accent_soft)), null, null)
            addView(a.lucide(R.drawable.ic_l_ellipsis_vertical, 22, a.color(R.color.icon)),
                FrameLayout.LayoutParams(a.dp(24), a.dp(24), Gravity.CENTER))
            setOnClickListener {
                if (a.showBranchMenu() == null) {
                    a.invalidateOptionsMenu()
                    post { a.showBranchMenu() }
                }
            }
        }
        addView(chatMenu, LinearLayout.LayoutParams(a.dp(48), a.dp(48)))
        val owlSlot = FrameLayout(a).apply {
            tag = "centered-nova-slot"
            addView(nova, FrameLayout.LayoutParams(a.dp(48), a.dp(48), Gravity.CENTER))
        }
        addView(owlSlot, LinearLayout.LayoutParams(0, a.dp(48), 1f))
        val settings = android.widget.FrameLayout(a).apply {
            tag = "header-settings"
            isClickable = true; isFocusable = true
            contentDescription = a.getString(R.string.app_settings)
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(a.color(R.color.accent_soft)), null, null)
            addView(a.lucide(R.drawable.ic_l_settings, 22, a.color(R.color.icon)).apply {
                // The gear glyph has a slightly top-heavy optical box; correct it against the other two icons.
                translationY = a.dp(2).toFloat()
            }, FrameLayout.LayoutParams(a.dp(24), a.dp(24), Gravity.CENTER))
            setOnClickListener { a.startActivity(Intent(a, SettingsActivity::class.java)) }
        }
        addView(settings, LinearLayout.LayoutParams(a.dp(48), a.dp(48)))
    }

    /** Nova menu: quota, online/offline mode and app-wide destinations. Chat model controls live in ⋮. */
    private fun showMainMenu() = with(a) {
        val popup = android.widget.PopupMenu(this, nova)
        val current = if (mode == ChatMode.ONLINE) R.string.mode_online else R.string.mode_offline
        val other = if (mode == ChatMode.ONLINE) R.string.mode_offline else R.string.mode_online
        if (openQuota != null) popup.menu.add(0, MENU_QUOTA, 0, getString(R.string.usage_details_title))
        popup.menu.add(0, MENU_SWITCH_MODE, 1, getString(R.string.mode_switch_desc, getString(current), getString(other)))
        popup.menu.add(0, MENU_PROJECTS, 2, getString(R.string.tab_projects))
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_QUOTA -> { openQuota?.invoke(); true }
                MENU_SWITCH_MODE -> { switchMode(this); true }
                else -> handleMainMenuSelection(item.itemId)
            }
        }
        popup.show()
    }

    /** Keep menu routing in one testable place so every destination stays reachable from Nova. */
    internal fun handleMainMenuSelection(itemId: Int): Boolean = with(a) {
        when (itemId) {
            MENU_PROJECTS -> { select(Tab.PROJECTS); true }
            else -> false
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

    fun select(t: Tab) {
        if (!::frame.isInitialized) { openMain(a, t); return }
        if (nav.select(t)) apply()
    }

    /** Shows the selected destination: swaps visibility (instant), refreshes Projects, and updates Back handling. */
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
        a.invalidateOptionsMenu()
    }

    /** True while the main conversation is the visible destination. */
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
            root.addView(filterChip(getString(R.string.tab_chat), null, caret = false) { select(Tab.CHAT) }.apply { tag = "projects-back-to-chat" }, wrapWrap().apply { bottomMargin = dp(10) })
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
            // 5.25: «راه دور» badge while the remote server is the one in use
            addView(textView(
                getString(if (online) R.string.mode_online else R.string.mode_offline) +
                    if (online && App.hub.remoteInUse) " · " + getString(R.string.remote_badge) else "",
                13.5f).apply { medium(); maxLines = 1; tag = "mode-chip-text" })
            contentDescription = getString(R.string.mode_switch_desc, getString(if (online) R.string.mode_online else R.string.mode_offline),
                getString(if (online) R.string.mode_offline else R.string.mode_online))
            setOnClickListener { switchMode(a) }
        }
    }

    companion object {
        /** 5.7: Nova's frame in the main header (84dp in 5.6); larger, with the artwork inset inside her full dark circle so her ears survive the clip. */
        internal const val MENU_PROJECTS = 1
        internal const val MENU_MODE_INFO = 4
        internal const val MENU_MODEL_INFO = 5
        internal const val MENU_MODEL = 6
        internal const val MENU_QUOTA = 7
        internal const val MENU_SWITCH_MODE = 8

        /** Retained for callers that previously positioned the mascot in the tab strip. */
        const val NOVA_HEADER_DP = 44

        /** The main chat of its mode (one ongoing thread with secondary destinations behind Nova). */
        const val EXTRA_MAIN = "main_chat"
        const val EXTRA_TAB = "main_tab"

        fun isMain(a: Activity) = a.intent?.getBooleanExtra(EXTRA_MAIN, false) == true

        /** The main chat of [mode]. */
        fun intent(ctx: Context, mode: ChatMode = App.hub.settings.chatMode): Intent =
            if (mode == ChatMode.OFFLINE) Intent(ctx, OfflineChatActivity::class.java).putExtra(EXTRA_MAIN, true)
            else Intent(ctx, ChatActivity::class.java).putExtra(EXTRA_MAIN, true)

        /** Opens the main chat as the only screen of the task (app entry, after onboarding, «ادامه در چت اصلی»). */
        fun openMain(a: Activity, tab: Tab = Tab.CHAT) {
            // 5.15: a share that arrived before setup is delivered to the chat now that setup is done
            val pending = runCatching { SharePending.deliverIntent(a) }.getOrNull()
            a.startActivity((pending ?: intent(a)).putExtra(EXTRA_TAB, tab.key).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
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
            com.ayar.agent.runtime.ProviderStatus.maybeRefresh(App.hub.settings) // 5.13: daily, cached, never blocks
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
 * 4.2 «گفتگوهای قبلی» in the «پروژه‌ها» tab: ONE list of every past chat ([HistoryModel]): online OpenCode sessions of
 * the main folder and every project folder plus the offline chats, newest first, each with its mode icon (cloud /
 * phone) and project badge; a search field and «بیشتر» paging. Tap: the main thread → «چت» tab (switching mode when it
 * is the other mode's), a project's chat → that project's chat ([ProjectChat]), any other → its own chat page.
 * Long-press: open, «ادامه در چت اصلی» (plain chats), delete (with confirm). Replaces the 3.5 Home list and the 2.x
 * session list.
 */
class HistoryList(private val a: BaseActivity, private val mode: ChatMode, private val showMain: () -> Unit) {
    private val hub get() = a.hub
    val view: LinearLayout = vertical(a)
    private val box: LinearLayout = vertical(a)
    private val search: android.widget.EditText
    private val more: View
    private var online: List<SessionInfo> = emptyList()
    private var offline: List<OfflineChatStore.Brief> = emptyList()
    private var pages = 1
    private var frozen = false

    init {
        with(a) {
            search = android.widget.EditText(this).apply {
                tag = "history-search"
                hint = getString(R.string.history_search_hint)
                setSingleLine(); textSize = 15f
                textDirection = View.TEXT_DIRECTION_FIRST_STRONG
                background = rounded(color(R.color.composer_bg), 999, color(R.color.composer_stroke))
                setPadding(dp(18), dp(10), dp(18), dp(10))
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, aa: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) = Unit
                    override fun afterTextChanged(e: android.text.Editable?) { pages = 1; render() }
                })
            }
            view.addView(search, matchWrap().apply { bottomMargin = dp(10) })
            view.addView(box, matchWrap())
            more = filterChip(getString(R.string.history_more), null, caret = false) { pages++; render() }.apply { tag = "history-more"; visibility = View.GONE }
            view.addView(more, wrapWrap().apply { topMargin = dp(10); gravity = Gravity.CENTER_HORIZONTAL })
        }
    }

    fun reload() {
        if (frozen) return
        hub.scope.launch {
            val off = withContext(Dispatchers.IO) {
                runCatching { OfflineChatStore.briefs(File(a.filesDir, OfflineChatActivity.CHATS_DIR)) }.getOrDefault(emptyList())
            }
            if (frozen) return@launch
            offline = off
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
                if (frozen) return@launch
                online = all.values.toList()
                render()
            } catch (e: CancellationException) { throw e } catch (_: Exception) { /* server not reachable: the list keeps what it showed; next refresh retries */ }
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

    private fun items(): List<HistoryModel.Item> =
        HistoryModel.merge(online, offline, a.getString(R.string.new_chat_title), a.getString(R.string.h_untitled_offline), com.ayar.agent.runtime.GuestSetup.PROJECTS)

    private val mainOnline get() = hub.settings.mainSessionId
    private val mainOffline get() = hub.settings.mainOfflineChatId

    private fun render(): Unit = with(a) {
        box.removeAllViews()
        val all = items()
        val found = HistoryModel.search(all, search.text?.toString().orEmpty())
        val page = HistoryModel.page(found, pages)
        more.visibility = if (page.more > 0) View.VISIBLE else View.GONE
        (more as? LinearLayout)?.findViewWithTag<TextView>("label")?.text =
            getString(R.string.history_more) + " (" + com.ayar.agent.text.Bidi.toPersianDigitsIf(page.more.toString(), hub.settings.language == "fa") + ")"
        search.visibility = if (all.isEmpty()) View.GONE else View.VISIBLE
        if (page.shown.isEmpty()) {
            box.addView(hint(getString(if (all.isEmpty()) R.string.tab_history_empty else R.string.history_no_match)).apply {
                tag = "history-empty"; setPadding(dp(6), dp(4), dp(6), dp(4)) }, matchWrap())
            return
        }
        val fa = hub.settings.language == "fa"
        val byId = page.shown.associateBy { it.id }
        box.addView(HomeRows.card(this, page.shown.map { HistoryModel.conv(it) }) { c ->
            val item = byId.getValue(c.id)
            HomeRows.row(this, c, fa, { open(item) }, { actions(item) }) { _, _ -> }
        }, matchWrap())
    }

    private fun open(i: HistoryModel.Item) {
        when (HistoryModel.target(i, mainOnline, mainOffline)) {
            HistoryModel.Target.MAIN -> {
                val itsMode = if (i.online) ChatMode.ONLINE else ChatMode.OFFLINE
                if (itsMode == mode) showMain() else { hub.settings.chatMode = itsMode; MainTabs.openMain(a) }
            }
            HistoryModel.Target.PROJECT -> ProjectChat.open(a, i.projectDir!!, i.id, mode = if (i.online) ChatMode.ONLINE else ChatMode.OFFLINE)
            HistoryModel.Target.PAGE ->
                if (i.online) a.startActivity(Intent(a, ChatPageActivity::class.java).putExtra(ChatActivity.EXTRA_SESSION, i.id).putExtra(ChatActivity.EXTRA_TITLE, i.title)
                    .apply { online.firstOrNull { it.id == i.id }?.directory?.trimEnd('/')?.let { putExtra(ChatActivity.EXTRA_DIRECTORY, it) } })
                else a.startActivity(Intent(a, OfflineChatActivity::class.java).putExtra(OfflineChatActivity.EXTRA_CHAT_ID, i.id))
        }
    }

    private fun actions(i: HistoryModel.Item) {
        val nodes = ArrayList<MenuNode>()
        nodes += MenuNode(a.getString(R.string.h_open), R.drawable.ic_l_message_square) { open(i) }
        if (HistoryModel.canContinueAsMain(i, mainOnline, mainOffline)) {
            nodes += MenuNode(a.getString(R.string.tab_continue_main), R.drawable.ic_l_square_pen, a.getString(R.string.tab_continue_main_sub)) { continueAsMain(i) }
        }
        nodes += MenuNode(a.getString(R.string.delete), R.drawable.ic_l_trash) { confirmDelete(i) }
        BranchMenu.show(a, i.title, nodes)
    }

    /** «ادامه در چت اصلی»: the chosen thread becomes the main chat of its mode (the old one stays in the history). */
    private fun continueAsMain(i: HistoryModel.Item) {
        val s = hub.settings
        if (i.online) {
            s.mainSessionId = i.id
            if (s.mode != com.ayar.agent.data.ServerMode.BUILTIN) s.mainSessionDir = s.activeDirectory.takeUnless { com.ayar.agent.chat.ThreadMemory.isProjectDir(it) }.orEmpty()
            s.chatMode = ChatMode.ONLINE
        } else {
            s.mainOfflineChatId = i.id
            s.chatMode = ChatMode.OFFLINE
        }
        MemoryBridge.clearRolling() // another topic: the old rolling summary does not belong to it
        MainTabs.openMain(a)
    }

    private fun confirmDelete(i: HistoryModel.Item) {
        android.app.AlertDialog.Builder(a).setMessage(a.getString(R.string.h_delete_q, i.title))
            .setPositiveButton(R.string.delete) { _, _ -> delete(i) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun delete(i: HistoryModel.Item) {
        val s = hub.settings
        val wasMain = HistoryModel.isMain(i, mainOnline, mainOffline)
        hub.scope.launch {
            try {
                if (i.online) {
                    hub.ensure().deleteSession(i.id)
                    if (s.mainSessionId == i.id) s.mainSessionId = null
                    if (s.lastSessionId == i.id) s.lastSessionId = null
                    i.projectDir?.let { d -> if (s.projectSession(d) == i.id) s.setProjectSession(d, null) }
                    online = online.filter { it.id != i.id }
                } else {
                    val running = com.ayar.agent.agent.AgentRunner.let { it.active && it.current?.chat?.id == i.id }
                    if (running) { android.widget.Toast.makeText(a, R.string.ochat_busy, android.widget.Toast.LENGTH_SHORT).show(); return@launch }
                    withContext(Dispatchers.IO) {
                        OfflineChatStore.delete(File(a.filesDir, OfflineChatActivity.CHATS_DIR), i.id)
                        OfflineChatStore.imagesDir(a.filesDir, i.id).deleteRecursively()
                    }
                    if (s.mainOfflineChatId == i.id) s.mainOfflineChatId = null
                    i.projectDir?.let { d -> if (s.projectOfflineChat(d) == i.id) s.setProjectOfflineChat(d, null) }
                    offline = offline.filter { it.id != i.id }
                }
                render()
                // the main chat on screen was this one: start it again fresh, staying on «پروژه‌ها»
                if (wasMain && (if (i.online) ChatMode.ONLINE else ChatMode.OFFLINE) == mode) MainTabs.openMain(a, com.ayar.agent.chat.TabNav.Tab.PROJECTS)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { a.showError(e) }
        }
    }

    /** Tests and screenshots: show these chats without loading anything. */
    internal fun showForTest(sessions: List<SessionInfo>, chats: List<OfflineChatStore.Brief>) {
        frozen = true; online = sessions; offline = chats; pages = 1; render()
    }

    companion object { const val MAX_DIRS = 12 }
}
