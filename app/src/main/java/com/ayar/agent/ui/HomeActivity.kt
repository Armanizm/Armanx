package com.ayar.agent.ui

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.agent.AgentRunner
import com.ayar.agent.agent.Decision
import com.ayar.agent.api.AgentEvent
import com.ayar.agent.api.PermissionDecision
import com.ayar.agent.api.SessionInfo
import com.ayar.agent.chat.HomeModel
import com.ayar.agent.chat.OfflineChatStore
import com.ayar.agent.chat.SessionFilter
import com.ayar.agent.goals.Goal
import com.ayar.agent.goals.GoalEngine
import com.ayar.agent.goals.GoalState
import com.ayar.agent.text.Bidi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 3.5 Home «گفتگوها» (the app's entry): large title with search and settings, filter chips (place ▾ · projects ▾ ·
 * «در حال اجرا · N»), «همین حالا» (running work and approvals with inline «اجازهٔ یک‌بار» / «رد») and «اخیر», then
 * «همهٔ گفتگوها · N ›» and the round ＋. With [EXTRA_ALL] the same screen lists everything. Plain LinearLayouts
 * (the lists are short), so nothing here touches RecyclerView.
 */
class HomeActivity : BaseActivity() {
    private lateinit var content: LinearLayout
    private lateinit var chipsRow: LinearLayout
    private lateinit var searchBox: EditText
    private lateinit var linkLine: TextView
    private var allPill: LinearLayout? = null
    private var showAll = false

    private var online: List<SessionInfo> = emptyList()
    private var offline: List<OfflineChatStore.Brief> = emptyList()
    private var goals: List<Goal> = emptyList()
    private var loaded = false

    private val onEvent: (AgentEvent) -> Unit = { ev ->
        when (ev) {
            is AgentEvent.SessionsChanged, is AgentEvent.Renamed -> load()
            is AgentEvent.Busy, is AgentEvent.Idle, is AgentEvent.PermissionAsked, is AgentEvent.PermissionReplied -> render()
            else -> Unit
        }
    }
    private val onLink: (com.ayar.agent.AgentHub.Link) -> Unit = { l ->
        showLink(l)
        if (l == com.ayar.agent.AgentHub.Link.CONNECTED) load()
    }
    private val onAgent: () -> Unit = { render() }
    private val onGoals: () -> Unit = { load() }
    private val tick = object : Runnable {
        override fun run() { if (loaded) render(); content.postDelayed(this, 30_000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showAll = intent.getBooleanExtra(EXTRA_ALL, false)
        if (!showAll) {
            // routing kept from the 2.x session list: first run → wizard; external server not set up → connect
            val st = hub.settings
            val server = App.server
            if (st.mode == com.ayar.agent.data.ServerMode.BUILTIN && (!st.onboardingDone || !server.runtime.isInstalled)) {
                startActivity(Intent(this, OnboardingActivity::class.java)); finish(); return
            }
            if (st.mode == com.ayar.agent.data.ServerMode.EXTERNAL && !st.configured) {
                startActivity(Intent(this, ConnectActivity::class.java)); finish(); return
            }
            // 4.0: the app opens straight on the chat (tabs «چت · ابزارها · پروژه‌ها»); this list stays reachable from
            // «پروژه‌ها» → «همهٔ گفتگوها»
            if (intent.action == Intent.ACTION_MAIN) { MainTabs.openMain(this); return }
        }
        actionBar?.hide()
        title = getString(if (showAll) R.string.h_all else R.string.h_title)
        build()
        if (!showAll) askNotificationPermission()
        if (!showAll) com.ayar.agent.update.AppUpdater.autoCheck(this) // 3.8
    }

    // ------------------------------------------------------------------------------------------ layout

    private fun build() {
        val frame = FrameLayout(this)
        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false; tag = "home-scroll"; isVerticalScrollBarEnabled = false }
        val root = vertical(this).apply { setPadding(dp(Tok.GAP_L), dp(12), dp(Tok.GAP_L), dp(if (showAll) 24 else 112)) }
        scroll.addView(root)

        // title row: large title (or back + title in «همهٔ گفتگوها»), search, settings
        val top = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), dp(8), 0, dp(4)) }
        if (showAll) top.addView(iconButton(R.drawable.ic_l_arrow_left, getString(R.string.mn_back)) { finish() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        top.addView(textView(title, if (showAll) 26f else 32f).apply { medium(); maxLines = 1; ellipsize = TextUtils.TruncateAt.END; tag = "home-title" },
            LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(iconButton(R.drawable.ic_l_search, getString(R.string.h_search)) { toggleSearch() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        if (!showAll) top.addView(iconButton(R.drawable.ic_l_settings, getString(R.string.h_settings)) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(top, matchWrap())

        searchBox = EditText(this).apply {
            hint = getString(R.string.h_search_hint)
            setSingleLine()
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            background = rounded(color(R.color.composer_bg), 999, color(R.color.composer_stroke))
            setPadding(dp(18), dp(10), dp(18), dp(10))
            textSize = 15f
            setText(filter.query)
            visibility = if (filter.query.isEmpty()) View.GONE else View.VISIBLE
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(e: android.text.Editable?) { val q = e?.toString().orEmpty(); if (q != filter.query) { filter = filter.copy(query = q); render() } }
            })
        }
        root.addView(searchBox, matchWrap().apply { setMargins(0, dp(4), 0, dp(4)) })

        chipsRow = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, dp(2)) }
        root.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chipsRow) }, matchWrap())

        linkLine = textView("", 12.5f, R.color.muted).apply { setPadding(dp(6), dp(6), dp(6), 0); visibility = View.GONE }
        root.addView(linkLine, matchWrap())

        content = vertical(this).apply { tag = "home-content" }
        root.addView(content, matchWrap())
        frame.addView(scroll, FrameLayout.LayoutParams(-1, -1))

        if (!showAll) {
            // bottom: «همهٔ گفتگوها · N ›» pill + round ＋
            val bar = horizontal(this).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(dp(Tok.GAP_L), dp(24), dp(Tok.GAP_L), dp(Tok.GAP_L)); tag = "home-bar"
                // 3.5.1: rows fade out under the floating bar instead of being cut by a hard edge
                val c = color(R.color.bg_bottom)
                background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(c and 0x00FFFFFF, Brand.withAlpha(c, 0xE6), c))
                clipToPadding = false; clipChildren = false
            }
            val pill = horizontal(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(22), 0, dp(16), 0)
                minimumHeight = dp(60)
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)),
                    raisedSurface(Tok.PILL), null)
                raise(Tok.ELEV_RAISED)
                isClickable = true; isFocusable = true
                setOnClickListener { startActivity(Intent(this@HomeActivity, HomeActivity::class.java).putExtra(EXTRA_ALL, true)) }
                addView(textView(getString(R.string.h_all), 16f).apply { medium() }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(textView("", 15f, R.color.muted).apply { tag = "count" }, wrapWrap())
                addView(lucide(R.drawable.ic_l_chevron_right, 18, color(R.color.muted)), LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(8) })
            }
            allPill = pill
            bar.addView(pill, LinearLayout.LayoutParams(0, -2, 1f))
            bar.addView(roundFab(R.drawable.ic_l_plus, getString(R.string.h_new)) { newChat() }.apply {
                tag = "home-fab"
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x40FFFFFF), gradientOval(), null)
                imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
            },
                LinearLayout.LayoutParams(dp(60), dp(60)).apply { marginStart = dp(12) })
            frame.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            // 3.5.1: the list ends above the floating bar whatever its real height (font size, display size): bottom
            // padding = bar height + 16dp. The navigation bar / IME inset is already on the frame (BaseActivity).
            bar.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (bottom - top != oldBottom - oldTop) {
                    val want = (bottom - top) + dp(Tok.GAP_L)
                    if (root.paddingBottom != want) root.post { root.setPadding(root.paddingLeft, root.paddingTop, root.paddingRight, want) }
                }
            }
        }
        setContentView(frame)
        // the bottom bar keeps clear of the navigation bar (BaseActivity pads the frame)
        render()
    }

    private fun toggleSearch() {
        val show = searchBox.visibility != View.VISIBLE
        searchBox.visibility = if (show) View.VISIBLE else View.GONE
        if (show) { searchBox.requestFocus(); (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)?.showSoftInput(searchBox, 0) }
        else { searchBox.setText(""); (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)?.hideSoftInputFromWindow(searchBox.windowToken, 0) }
    }

    // ------------------------------------------------------------------------------------------ lifecycle & data

    override fun onStart() {
        super.onStart()
        hub.addListener(onEvent); hub.addLinkListener(onLink)
        AgentRunner.addListener(onAgent); GoalEngine.addListener(onGoals)
        showLink(hub.link)
        if (!showAll && hub.settings.mode == com.ayar.agent.data.ServerMode.BUILTIN) {
            val server = App.server
            if (hub.settings.autoStartServer && !server.isRunning && !server.shouldKeepService) server.startAsync()
            if (!batteryAsked) { batteryAsked = true; askBatteryExemption() }
        }
        if (hub.api == null && hub.settings.autoConnect) hub.autoConnect()
        load()
        content.removeCallbacks(tick); content.postDelayed(tick, 30_000)
    }

    override fun onStop() {
        super.onStop()
        hub.removeListener(onEvent); hub.removeLinkListener(onLink)
        AgentRunner.removeListener(onAgent); GoalEngine.removeListener(onGoals)
        content.removeCallbacks(tick)
    }

    private fun showLink(l: com.ayar.agent.AgentHub.Link) {
        // only when the online side is not connected (a calm home says nothing when all is well)
        val txt = when (l) {
            com.ayar.agent.AgentHub.Link.CONNECTED -> null
            com.ayar.agent.AgentHub.Link.CONNECTING -> getString(R.string.link_connecting)
            com.ayar.agent.AgentHub.Link.RECONNECTING -> getString(R.string.link_reconnecting)
            com.ayar.agent.AgentHub.Link.DISCONNECTED -> if (hub.settings.autoConnect) getString(R.string.link_disconnected) else getString(R.string.auto_connect_off_hint)
        }
        linkLine.visibility = if (txt == null) View.GONE else View.VISIBLE
        linkLine.text = txt?.let { getString(R.string.h_online_status, it) }
    }

    /** Screenshots / tests: keep the data given to [showForTest]. */
    private var frozen = false

    private fun load() {
        if (frozen) return
        hub.scope.launch {
            val (off, gl) = withContext(Dispatchers.IO) {
                val o = runCatching { OfflineChatStore.briefs(File(filesDir, OfflineChatActivity.CHATS_DIR)) }.getOrDefault(emptyList())
                val g = runCatching { GoalEngine.store(this@HomeActivity).all().filter { !it.id.startsWith(com.ayar.agent.selftest.SelfTestChecks.GOAL_PREFIX) } }.getOrDefault(emptyList())
                o to g
            }
            if (frozen) return@launch
            offline = off; goals = gl; loaded = true
            render()
            val api = hub.api
            if (api != null) try {
                online = api.listSessions(hub.settings.activeDirectory.ifBlank { null }).filter { it.parentId == null }
                render()
            } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
    }

    /** Everything the lists show, with live state read now (agent run, goals, OpenCode busy/permissions). */
    private fun convs(): List<HomeModel.Conv> {
        val run = AgentRunner.current?.takeIf { it.state == AgentRunner.State.RUNNING }
        val out = ArrayList<HomeModel.Conv>()
        for (g in goals) {
            val liveRun = run?.takeIf { it.goalId == g.id }
            val needs = g.state == GoalState.WAITING_APPROVAL || liveRun?.pending != null
            val live = when { needs -> HomeModel.Live.NEEDS_YOU; g.state == GoalState.RUNNING -> HomeModel.Live.WORKING; else -> null }
            val askText = liveRun?.pending?.let { it.call.name + " " + com.ayar.agent.chat.StepTimeline.detailOf(com.ayar.agent.agent.AgentLoop.argsText(it.call)) }
                ?: g.pending?.let { it.tool + " " + com.ayar.agent.chat.StepTimeline.detailOf(it.args) }
            val line = when (g.state) {
                GoalState.DONE -> getString(R.string.goal_done_plain)
                else -> g.description
            }
            out += HomeModel.Conv(g.id, HomeModel.Kind.GOAL, g.title.ifBlank { getString(R.string.h_kind_goal) }, null, HomeModel.lastLine(line),
                g.updatedAt.takeIf { it > 0 } ?: g.createdAt, live, if (needs && askText != null) HomeModel.Ask.Goal(g.id, askText) else null, g.model.online)
        }
        val chatRun = run?.takeIf { it.goalId == null }
        val briefs = offline.toMutableList()
        if (chatRun != null && briefs.none { it.id == chatRun.chat.id }) briefs.add(0, OfflineChatStore.Brief(chatRun.chat.id, chatRun.chat.title, System.currentTimeMillis(),
            chatRun.chat.messages.size, HomeModel.lastLine(chatRun.task), chatRun.chat.project))
        for (c in briefs) {
            val mine = chatRun?.takeIf { it.chat.id == c.id }
            val live = when { mine == null -> null; mine.pending != null -> HomeModel.Live.NEEDS_YOU; else -> HomeModel.Live.WORKING }
            val ask = mine?.pending?.let { HomeModel.Ask.Agent(it.call.name + " " + com.ayar.agent.chat.StepTimeline.detailOf(com.ayar.agent.agent.AgentLoop.argsText(it.call))) }
            val proj = c.project.takeIf { it.isNotBlank() }?.substringAfterLast('/')
            out += HomeModel.Conv(c.id, if (proj != null) HomeModel.Kind.PROJECT else HomeModel.Kind.OFFLINE,
                com.ayar.agent.chat.ChatTitles.display(c.title, getString(R.string.h_untitled_offline)), proj, c.lastLine, c.updated, live, ask)
        }
        val defaultDir = com.ayar.agent.runtime.GuestSetup.PROJECTS
        for (s in online) {
            val perm = hub.pendingPermissions.values.firstOrNull { it.sessionId == s.id }
            val live = when { perm != null -> HomeModel.Live.NEEDS_YOU; s.id in hub.busySessions -> HomeModel.Live.WORKING; else -> null }
            val dir = s.directory?.trimEnd('/')
            val proj = if (dir.isNullOrBlank() || dir == defaultDir) null else SessionFilter.folderName(dir)
            val ask = perm?.let { p -> HomeModel.Ask.Online(p.id, (p.message ?: (listOf(p.action) + p.resources).filter { it.isNotBlank() }.joinToString(" ")).take(140)) }
            out += HomeModel.Conv(s.id, HomeModel.Kind.ONLINE, com.ayar.agent.chat.ChatTitles.display(s.title, getString(R.string.new_chat_title)), proj, "", s.updated, live, ask)
        }
        return out
    }

    // ------------------------------------------------------------------------------------------ drawing

    private fun render() {
        if (!::content.isInitialized) return
        val all = convs()
        val sec = HomeModel.sections(all, filter)
        renderChips(sec)
        content.removeAllViews()
        allPill?.findViewWithTag<TextView>("count")?.text = Bidi.toPersianDigitsIf(sec.total.toString(), hub.settings.language == "fa")
        if (showAll) {
            val list = HomeModel.everything(all, filter).take(300)
            if (list.isEmpty()) { content.addView(emptyLine(all.isEmpty())); return }
            content.addView(sectionLabel(getString(R.string.h_all) + " (" + Bidi.toPersianDigitsIf(list.size.toString(), hub.settings.language == "fa") + ")"))
            content.addView(card(list), matchWrap())
            return
        }
        if (sec.now.isEmpty() && sec.recent.isEmpty()) { content.addView(emptyLine(all.isEmpty())); return }
        if (sec.now.isNotEmpty()) {
            content.addView(sectionLabel(getString(R.string.h_now)).apply { tag = "sec-now" })
            content.addView(card(sec.now), matchWrap())
        }
        if (sec.recent.isNotEmpty()) {
            content.addView(sectionLabel(getString(R.string.h_recent)).apply { tag = "sec-recent" })
            content.addView(card(sec.recent), matchWrap())
        }
    }

    private fun emptyLine(nothing: Boolean): View =
        emptyState(R.drawable.ill_chat_empty, getString(if (nothing) R.string.h_empty else R.string.h_empty_filter), null, 140)

    private fun renderChips(sec: HomeModel.Sections) {
        chipsRow.removeAllViews()
        val placeLabel = getString(when (filter.place) {
            HomeModel.Place.ALL -> R.string.h_place_all; HomeModel.Place.ONLINE -> R.string.h_place_online; HomeModel.Place.OFFLINE -> R.string.h_place_offline
        })
        val placeDot = when (filter.place) {
            HomeModel.Place.ALL -> color(R.color.accent); HomeModel.Place.ONLINE -> color(R.color.proj_1); HomeModel.Place.OFFLINE -> color(R.color.tag_green)
        }
        chipsRow.addView(filterChip(placeLabel, placeDot, selected = filter.place != HomeModel.Place.ALL) { pickPlace() }.apply { tag = "chip-place" },
            wrapWrap().apply { marginEnd = dp(8) })
        chipsRow.addView(View(this).apply { setBackgroundColor(color(R.color.divider)) }, LinearLayout.LayoutParams(dp(1), dp(28)).apply { marginEnd = dp(8) })
        val p = filter.project
        chipsRow.addView(filterChip(p ?: getString(R.string.h_projects_all), p?.let { projectColor(it) }, selected = p != null) { pickProject(sec.projects) }.apply { tag = "chip-project" },
            wrapWrap().apply { marginEnd = dp(8) })
        val fa = hub.settings.language == "fa"
        chipsRow.addView(filterChip(getString(R.string.h_running, Bidi.toPersianDigitsIf(sec.running.toString(), fa)), null, caret = false, selected = filter.runningOnly) {
            filter = filter.copy(runningOnly = !filter.runningOnly); render()
        }.apply { tag = "chip-running" }, wrapWrap())
    }

    private fun card(list: List<HomeModel.Conv>): LinearLayout {
        val card = groupCard()
        list.forEachIndexed { i, c ->
            if (i > 0) card.addView(divider(62))
            card.addView(row(c), matchWrap())
        }
        return card
    }

    private fun row(c: HomeModel.Conv): View = HomeRows.row(this, c, hub.settings.language == "fa", { open(c) }, { actions(c) }) { ask, allow -> answer(ask, allow) }

    // ------------------------------------------------------------------------------------------ actions

    private fun answer(ask: HomeModel.Ask, allow: Boolean) {
        when (ask) {
            is HomeModel.Ask.Online -> hub.pendingPermissions[ask.requestId]?.let { req ->
                hub.reply(req, if (allow) PermissionDecision.ONCE else PermissionDecision.REJECT) { e -> runOnUiThread { showError(e) } }
                hub.pendingPermissions.remove(ask.requestId)
            }
            is HomeModel.Ask.Agent -> AgentRunner.decide(Decision(allow, reason = if (allow) "" else "denied"))
            is HomeModel.Ask.Goal -> GoalEngine.answer(this, ask.goalId, allow)
        }
        Toast.makeText(this, R.string.h_answered, Toast.LENGTH_SHORT).show()
        content.postDelayed({ render() }, 300)
    }

    private fun open(c: HomeModel.Conv) {
        when (c.kind) {
            HomeModel.Kind.ONLINE -> startActivity(Intent(this, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_SESSION, c.id).putExtra(ChatActivity.EXTRA_TITLE, c.title))
            HomeModel.Kind.OFFLINE, HomeModel.Kind.PROJECT -> startActivity(Intent(this, OfflineChatActivity::class.java).putExtra(OfflineChatActivity.EXTRA_CHAT_ID, c.id))
            HomeModel.Kind.GOAL -> startActivity(Intent(this, GoalsActivity::class.java))
        }
    }

    private fun actions(c: HomeModel.Conv) {
        val nodes = ArrayList<MenuNode>()
        nodes += MenuNode(getString(R.string.h_open), R.drawable.ic_l_message_square) { open(c) }
        when (c.kind) {
            HomeModel.Kind.ONLINE -> {
                nodes += MenuNode(getString(R.string.rename), R.drawable.ic_l_square_pen) { renameOnline(c) }
                nodes += MenuNode(getString(R.string.h_manage_online), R.drawable.ic_l_folder_open) { startActivity(Intent(this, SessionsActivity::class.java)) }
                nodes += MenuNode(getString(R.string.delete), R.drawable.ic_l_trash) { confirmDelete(c) }
            }
            HomeModel.Kind.OFFLINE, HomeModel.Kind.PROJECT -> nodes += MenuNode(getString(R.string.delete), R.drawable.ic_l_trash) { confirmDelete(c) }
            HomeModel.Kind.GOAL -> nodes += MenuNode(getString(R.string.h_goal_open), R.drawable.ic_l_target) { open(c) }
        }
        BranchMenu.show(this, c.title, nodes)
    }

    private fun renameOnline(c: HomeModel.Conv) {
        val input = EditText(this).apply { setText(c.title); setSingleLine(); textDirection = View.TEXT_DIRECTION_FIRST_STRONG }
        AlertDialog.Builder(this).setTitle(R.string.rename).setView(vertical(this, 16).apply { addView(input, matchWrap()) })
            .setPositiveButton(R.string.ok) { _, _ ->
                val t = input.text.toString().trim()
                if (t.isNotEmpty()) hub.scope.launch {
                    try { hub.ensure().renameSession(c.id, t); load() } catch (e: CancellationException) { throw e } catch (e: Exception) { showError(e) }
                }
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun confirmDelete(c: HomeModel.Conv) {
        AlertDialog.Builder(this).setMessage(getString(R.string.h_delete_q, c.title))
            .setPositiveButton(R.string.delete) { _, _ ->
                hub.scope.launch {
                    try {
                        if (c.kind == HomeModel.Kind.ONLINE) {
                            hub.ensure().deleteSession(c.id)
                            if (hub.settings.lastSessionId == c.id) hub.settings.lastSessionId = null
                        } else withContext(Dispatchers.IO) {
                            if (AgentRunner.current?.chat?.id == c.id && AgentRunner.active) return@withContext
                            OfflineChatStore.delete(File(filesDir, OfflineChatActivity.CHATS_DIR), c.id)
                            OfflineChatStore.imagesDir(filesDir, c.id).deleteRecursively()
                        }
                        load()
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { showError(e) }
                }
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun pickPlace() {
        fun n(label: Int, icon: Int, p: HomeModel.Place) = MenuNode(getString(label), icon, checked = filter.place == p) { filter = filter.copy(place = p); render() }
        BranchMenu.show(this, getString(R.string.h_place_title), listOf(
            n(R.string.h_place_all, R.drawable.ic_l_layers, HomeModel.Place.ALL),
            n(R.string.h_place_online, R.drawable.ic_l_cloud, HomeModel.Place.ONLINE),
            n(R.string.h_place_offline, R.drawable.ic_l_smartphone, HomeModel.Place.OFFLINE),
        ))
    }

    private fun pickProject(projects: List<String>) {
        val nodes = ArrayList<MenuNode>()
        nodes += MenuNode(getString(R.string.h_projects_all), R.drawable.ic_l_layers, checked = filter.project == null) { filter = filter.copy(project = null); render() }
        projects.forEach { p -> nodes += MenuNode(p, R.drawable.ic_l_folder_git_2, checked = filter.project == p) { filter = filter.copy(project = p); render() } }
        nodes += MenuNode(getString(R.string.my_projects), R.drawable.ic_l_folder_open, if (projects.isEmpty()) getString(R.string.h_projects_none) else null) {
            startActivity(Intent(this, ProjectsActivity::class.java))
        }
        BranchMenu.show(this, getString(R.string.h_projects_all), nodes)
    }

    /** ＋: online, offline, in a project, or a goal. */
    private fun newChat() {
        BranchMenu.show(this, getString(R.string.h_new), listOf(
            MenuNode(getString(R.string.h_new_online), R.drawable.ic_l_cloud, getString(R.string.h_new_online_sub)) { newOnline() },
            MenuNode(getString(R.string.h_new_offline), R.drawable.ic_l_smartphone, getString(R.string.h_new_offline_sub)) {
                startActivity(Intent(this, OfflineChatActivity::class.java).putExtra(OfflineChatActivity.EXTRA_NEW_CHAT, true))
            },
            MenuNode(getString(R.string.h_new_project), R.drawable.ic_l_folder_git_2, getString(R.string.h_new_project_sub)) {
                startActivity(Intent(this, ProjectsActivity::class.java))
            },
            MenuNode(getString(R.string.h_new_goal), R.drawable.ic_l_target, getString(R.string.h_new_goal_sub)) {
                startActivity(Intent(this, GoalEditActivity::class.java))
            },
        ))
    }

    private fun newOnline() {
        hub.scope.launch {
            try {
                val s = hub.ensure().createSession(hub.settings.activeDirectory.ifBlank { null })
                startActivity(Intent(this@HomeActivity, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_SESSION, s.id).putExtra(ChatActivity.EXTRA_TITLE, s.title))
            } catch (e: CancellationException) { throw e } catch (e: Exception) { showError(e) }
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    /** For tests and screenshots: show these conversations without loading anything. */
    internal fun showForTest(sessions: List<SessionInfo>, chats: List<OfflineChatStore.Brief>, goalList: List<Goal>) {
        frozen = true; online = sessions; offline = chats; goals = goalList; loaded = true; render()
    }

    companion object {
        const val EXTRA_ALL = "home_all"
        /** The filter survives leaving Home (one process). */
        @Volatile var filter = HomeModel.Filter()
        @Volatile private var batteryAsked = false
    }
}

/** 3.5: one Home row (also drawn by the self-test and the screenshots). */
object HomeRows {
    fun iconFor(k: HomeModel.Kind) = when (k) {
        HomeModel.Kind.ONLINE -> R.drawable.ic_l_cloud
        HomeModel.Kind.OFFLINE -> R.drawable.ic_l_smartphone
        HomeModel.Kind.GOAL -> R.drawable.ic_l_target
        HomeModel.Kind.PROJECT -> R.drawable.ic_l_folder_git_2
    }

    fun row(ctx: android.content.Context, c: HomeModel.Conv, fa: Boolean, onOpen: () -> Unit, onLong: () -> Unit, onAnswer: (HomeModel.Ask, Boolean) -> Unit): View = with(ctx) {
        val row = horizontal(this).apply {
            gravity = Gravity.TOP
            setPadding(dp(14), dp(14), dp(16), dp(14))
            isClickable = true; isFocusable = true
            background = rowRipple()
            setOnClickListener { onOpen() }
            setOnLongClickListener { onLong(); true }
            tag = "conv-" + c.kind.name.lowercase()
        }
        val ic = lucide(iconFor(c.kind), 26, color(if (c.live == HomeModel.Live.WORKING) R.color.accent else R.color.icon))
        row.addView(ic, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(14); topMargin = dp(2) })
        val mid = vertical(this)
        // titles and lines keep their own direction (English stays LTR) but all sit on the screen's start side
        mid.addView(textView(c.title, 16.5f).apply { medium(); maxLines = 1; ellipsize = TextUtils.TruncateAt.END; textDirection = View.TEXT_DIRECTION_FIRST_STRONG; textAlignment = View.TEXT_ALIGNMENT_VIEW_START })
        val sub = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, 0) }
        if (c.project != null) sub.addView(dot(projectColor(c.project), 8), LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(7) })
        // project (LTR isolate) · last line (its own direction), in the screen's direction
        val subText = listOfNotNull(c.project?.takeIf { it.isNotBlank() }?.let { Bidi.ltr(it) }, c.lastLine.takeIf { it.isNotBlank() }?.let { Bidi.isolate(it).toString() })
            .joinToString(" · ").ifEmpty { getString(when (c.kind) {
            HomeModel.Kind.ONLINE -> R.string.h_kind_online; HomeModel.Kind.OFFLINE -> R.string.h_kind_offline
            HomeModel.Kind.GOAL -> R.string.h_kind_goal; HomeModel.Kind.PROJECT -> R.string.h_kind_project
        }) }
        sub.addView(textView(subText, 13.5f, R.color.muted).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END; textDirection = View.TEXT_DIRECTION_LOCALE; textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }, LinearLayout.LayoutParams(0, -2, 1f))
        mid.addView(sub, matchWrap())
        c.ask?.let { ask ->
            mid.addView(textView(getString(R.string.h_asks, Bidi.ltr(ask.text)), 13.5f, R.color.muted).apply {
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(3), 0, 0)
            }, matchWrap())
            val btns = horizontal(this).apply { setPadding(0, dp(10), 0, dp(2)) }
            btns.addView(pillButton(getString(R.string.h_allow_once), primary = true) { onAnswer(ask, true) }.apply { tag = "allow" }, wrapWrap().apply { marginEnd = dp(10) })
            btns.addView(pillButton(getString(R.string.h_deny), primary = false) { onAnswer(ask, false) }.apply { tag = "deny" }, wrapWrap())
            mid.addView(btns, matchWrap())
        }
        row.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
        val end = vertical(this).apply { gravity = Gravity.END }
        end.addView(textView(HomeModel.ago(c.updated, System.currentTimeMillis(), fa), 13.5f, R.color.muted).apply { maxLines = 1; gravity = Gravity.END },
            LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
        c.live?.let { end.addView(statusTag(it), LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END; topMargin = dp(6) }) }
        row.addView(end, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
        row.contentDescription = listOfNotNull(c.title, subText, c.live?.let { getString(if (it == HomeModel.Live.NEEDS_YOU) R.string.h_needs_you else R.string.h_working) },
            HomeModel.ago(c.updated, System.currentTimeMillis(), fa)).joinToString(", ")
        row
    }

    fun android.content.Context.pillButton(label: String, primary: Boolean, onClick: () -> Unit): TextView = textView(label, 15f, if (primary) R.color.pill_on_text else R.color.text).apply {
        medium()
        gravity = Gravity.CENTER
        setPadding(dp(22), dp(11), dp(22), dp(11))
        minHeight = dp(46)
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)),
            rounded(color(if (primary) R.color.accent else R.color.chip_bg), 16), null)
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
    }


    /** A card of rows with hairline dividers. */
    fun card(ctx: android.content.Context, list: List<HomeModel.Conv>, row: (HomeModel.Conv) -> View): LinearLayout = with(ctx) {
        val card = groupCard()
        list.forEachIndexed { i, c ->
            if (i > 0) card.addView(divider(62))
            card.addView(row(c), matchWrap())
        }
        card
    }
}
