package com.ayar.agent.ui

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import android.widget.Toast
import com.ayar.agent.chat.SessionFilter
import com.ayar.agent.AgentHub
import com.ayar.agent.R
import com.ayar.agent.api.AgentEvent
import com.ayar.agent.api.SessionInfo
import com.ayar.agent.text.Bidi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Launcher screen: session list for the chosen project folder; create / rename / delete. */
class SessionsActivity : BaseActivity() {
    private val allSessions = ArrayList<SessionInfo>()
    private val sessions = ArrayList<SessionInfo>()
    private var query = ""
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var search: EditText
    private lateinit var unreachable: UnreachableCard
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var linkText: TextView
    private lateinit var dirText: TextView
    private lateinit var progress: View
    private val adapter = Adapter()

    private val onEvent: (AgentEvent) -> Unit = { ev ->
        when (ev) {
            is AgentEvent.SessionsChanged -> load(quiet = true)
            is AgentEvent.Renamed -> {
                val j = allSessions.indexOfFirst { it.id == ev.sessionId }
                if (j >= 0) allSessions[j] = allSessions[j].copy(title = ev.title)
                val i = sessions.indexOfFirst { it.id == ev.sessionId }
                if (i >= 0) { sessions[i] = sessions[i].copy(title = ev.title); adapter.notifyItemChanged(i) }
            }
            is AgentEvent.Busy, is AgentEvent.Idle -> {
                val i = sessions.indexOfFirst { it.id == ev.sessionId }
                if (i >= 0) adapter.notifyItemChanged(i)
            }
            else -> Unit
        }
    }
    private var lastLink: AgentHub.Link? = null
    private val onLink: (AgentHub.Link) -> Unit = { l ->
        val prev = lastLink
        showLink(l)
        unreachable.onLink(l)
        if (l == AgentHub.Link.CONNECTED && prev != null && prev != AgentHub.Link.CONNECTED) load(quiet = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 2.0 routing: first run → wizard; built-in mode without an installed system → wizard (install page)
        val st = hub.settings
        val server = com.ayar.agent.App.server
        if (st.mode == com.ayar.agent.data.ServerMode.BUILTIN && (!st.onboardingDone || !server.runtime.isInstalled)) {
            startActivity(Intent(this, OnboardingActivity::class.java)); finish(); return
        }
        if (st.mode == com.ayar.agent.data.ServerMode.EXTERNAL && !st.configured) {
            startActivity(Intent(this, ConnectActivity::class.java)); finish(); return
        }
        title = getString(R.string.sessions)
        val root = vertical(this)

        linkText = textView("", 12f, R.color.muted).apply { setPadding(dp(16), dp(6), dp(16), 0) }
        root.addView(linkText, matchWrap())
        unreachable = UnreachableCard(this, hub)
        root.addView(unreachable.view, matchWrap().apply { setMargins(dp(12), dp(6), dp(12), dp(2)) })

        val dirRow = horizontal(this).apply { setPadding(dp(16), dp(4), dp(8), dp(4)) }
        dirRow.addView(textView(getString(R.string.project_dir) + ": ", 14f, R.color.muted))
        dirText = textView("", 14f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.START }
        dirRow.addView(dirText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        dirRow.addView(smallButton(getString(R.string.change)) { chooseDirectory() })
        root.addView(dirRow, matchWrap())
        // 2.6.1: one tap to every project (the folder dialog under «تغییر» stays for custom paths)
        val projectsRow = horizontal(this).apply { setPadding(dp(12), 0, dp(12), 0) }
        projectsRow.addView(chip("📂  " + getString(R.string.my_projects)) { openProjects() }.apply {
            contentDescription = getString(R.string.my_projects)
            setTextColor(color(R.color.accent)); setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, wrapWrap())
        root.addView(projectsRow, matchWrap())

        val newBtn = mainAction("＋  " + getString(R.string.new_session)) { createSession() }
        root.addView(newBtn, matchWrap().apply { setMargins(dp(16), dp(6), dp(16), dp(8)) })

        search = EditText(this).apply {
            hint = "🔍 " + getString(R.string.search_sessions)
            setSingleLine()
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            textAlignment = View.TEXT_ALIGNMENT_TEXT_START
            background = rounded(color(R.color.composer_bg), 999, color(R.color.composer_stroke)) // 3.1 pill search
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14.5f)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(e: android.text.Editable?) { query = e?.toString() ?: ""; applyFilter() }
            })
        }
        root.addView(search, matchWrap().apply { setMargins(dp(16), dp(2), dp(16), dp(6)) })

        val frame = FrameLayout(this)
        list = RecyclerView(this).apply { layoutManager = LinearLayoutManager(this@SessionsActivity); adapter = this@SessionsActivity.adapter }
        empty = textView(getString(R.string.no_sessions), 15f, R.color.muted).apply {
            textAlignment = View.TEXT_ALIGNMENT_CENTER; setPadding(dp(24), dp(36), dp(24), 0); visibility = View.GONE
            // 2.3: friendly picture above the "no chats yet" line
            getDrawable(R.drawable.ill_chat_empty)?.let { d ->
                d.setBounds(0, 0, dp(176), dp(132)); setCompoundDrawablesRelative(null, d, null, null); compoundDrawablePadding = dp(10)
            }
        }
        progress = ShimmerView(this).apply { visibility = View.GONE } // 2.3: skeleton rows instead of a spinner
        swipe = SwipeRefreshLayout(this).apply {
            setColorSchemeColors(color(R.color.accent))
            setProgressBackgroundColorSchemeColor(color(R.color.surface))
            setOnRefreshListener { load(quiet = true) }
            addView(list, ViewGroup.LayoutParams(-1, -1))
        }
        frame.addView(swipe, FrameLayout.LayoutParams(-1, -1))
        frame.addView(empty, FrameLayout.LayoutParams(-1, -2))
        frame.addView(progress, FrameLayout.LayoutParams(-1, -2, android.view.Gravity.TOP))
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        showDir()
        askNotificationPermission()
        // 3.5: Home «گفتگوها» is the entry now; this screen manages the online chats of one folder (no auto-open)
    }

    override fun onStart() {
        super.onStart()
        hub.addListener(onEvent); hub.addLinkListener(onLink)
        showDir() // 2.6.1: the folder may have changed elsewhere (new project, quick run, «پروژه‌های من»)
        showLink(hub.link)
        unreachable.start()
        if (hub.api == null && !hub.settings.autoConnect) {
            // auto-connect is off: wait for the user (pull down or "refresh" connects)
            empty.visibility = if (sessions.isEmpty()) View.VISIBLE else View.GONE
            empty.text = getString(R.string.auto_connect_off_hint)
            return
        }
        if (hub.settings.mode == com.ayar.agent.data.ServerMode.BUILTIN) {
            val server = com.ayar.agent.App.server
            if (hub.settings.autoStartServer && !server.isRunning && !server.shouldKeepService) server.startAsync()
            if (!batteryAsked) { batteryAsked = true; askBatteryExemption() }
        }
        if (hub.api == null) hub.autoConnect()
        else if (hub.connectedDirectory != hub.settings.activeDirectory.ifBlank { null }) {
            // 2.6.1: connected for another folder (e.g. set by «اجرای سریع» without a reconnect): v1 scopes events by folder
            setDirectory(hub.settings.activeDirectory); return
        }
        load(quiet = false)
    }

    override fun onStop() {
        super.onStop()
        hub.removeListener(onEvent); hub.removeLinkListener(onLink)
        unreachable.stop()
    }

    private fun applyFilter() {
        sessions.clear()
        sessions.addAll(SessionFilter.filter(allSessions, query))
        adapter.notifyDataSetChanged()
        empty.text = getString(if (allSessions.isNotEmpty() && sessions.isEmpty()) R.string.no_search_results else R.string.no_sessions)
        empty.visibility = if (sessions.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private fun showLink(l: AgentHub.Link) {
        lastLink = l
        val api = hub.api
        val v = if (api != null) " · API v" + (if (api.version == com.ayar.agent.api.ApiVersion.V2) "2" else "1") else ""
        linkText.setLabel(when (l) {
            AgentHub.Link.CONNECTED -> getString(R.string.link_connected)
            AgentHub.Link.CONNECTING -> getString(R.string.link_connecting)
            AgentHub.Link.RECONNECTING -> getString(R.string.link_reconnecting)
            AgentHub.Link.DISCONNECTED -> getString(R.string.link_disconnected)
        } + v + " · " + if (hub.settings.mode == com.ayar.agent.data.ServerMode.BUILTIN) getString(R.string.mode_builtin_short)
            else Bidi.ltr(hub.settings.host + ":" + hub.settings.port))
    }

    private fun showDir() {
        val d = hub.settings.activeDirectory
        dirText.text = if (d.isBlank()) getString(R.string.project_default) else Bidi.ltr(d)
    }

    private fun load(quiet: Boolean) {
        if (!quiet) progress.visibility = View.VISIBLE
        hub.scope.launch {
            try {
                val api = hub.ensure()
                val result = api.listSessions(hub.settings.activeDirectory.ifBlank { null })
                allSessions.clear(); allSessions.addAll(result.sortedByDescending { it.updated })
                applyFilter()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // server not up yet: keep retrying quietly, the status line says so
                if (e is com.ayar.agent.api.ApiException && e.kind == com.ayar.agent.api.FailureKind.UNREACHABLE) hub.autoConnect()
                else if (!quiet) showError(e)
                empty.visibility = if (sessions.isEmpty()) View.VISIBLE else View.GONE
            } finally {
                progress.visibility = View.GONE
                swipe.isRefreshing = false
            }
        }
    }

    private fun createSession() {
        hub.scope.launch {
            try {
                val s = hub.ensure().createSession(hub.settings.activeDirectory.ifBlank { null })
                open(s)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showError(e)
            }
        }
    }

    private fun open(s: SessionInfo) {
        startActivity(Intent(this, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_SESSION, s.id).putExtra(ChatActivity.EXTRA_TITLE, s.title))
    }

    private fun chooseDirectory() {
        hub.scope.launch {
            val projects = try { hub.ensure().projects() } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            val labels = ArrayList<String>()
            labels.add(getString(R.string.project_default))
            projects.forEach { labels.add((it.name?.let { n -> "$n — " } ?: "") + it.directory) }
            val input = EditText(this@SessionsActivity).apply {
                hint = getString(R.string.custom_dir_hint); setSingleLine()
                textDirection = View.TEXT_DIRECTION_LTR; layoutDirection = View.LAYOUT_DIRECTION_LTR
                setText(hub.settings.activeDirectory)
            }
            val box = vertical(this@SessionsActivity, 16).apply { addView(input, matchWrap()) }
            val builtin = hub.settings.mode == com.ayar.agent.data.ServerMode.BUILTIN
            val local = if (builtin) localProjects().filter { d -> projects.none { it.directory == d } } else emptyList()
            val dirs = ArrayList<String>()
            if (builtin) { labels[0] = com.ayar.agent.runtime.GuestSetup.PROJECTS }
            projects.forEach { dirs += it.directory }
            local.forEach { labels.add("📁 " + it); dirs += it }
            val b = AlertDialog.Builder(this@SessionsActivity)
                .setTitle(R.string.choose_project)
                .setItems(labels.toTypedArray()) { _, which ->
                    setDirectory(if (which == 0) (if (builtin) com.ayar.agent.runtime.GuestSetup.PROJECTS else "") else dirs[which - 1])
                }
                .setView(box)
                .setPositiveButton(R.string.ok) { _, _ -> setDirectory(input.text.toString().trim()) }
                .setNegativeButton(R.string.cancel, null)
            if (builtin) b.setNeutralButton(R.string.proj_new) { _, _ -> newProject() }
            b.show()
        }
    }

    /** Folders under /root/projects of the built-in Linux (read straight from the rootfs). */
    private fun localProjects(): List<String> =
        com.ayar.agent.App.server.runtime.guest(com.ayar.agent.runtime.GuestSetup.PROJECTS).listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }?.map { com.ayar.agent.runtime.GuestSetup.PROJECTS + "/" + it.name }?.sorted()
            ?: emptyList()

    private fun openProjects() = startActivity(Intent(this, ProjectsActivity::class.java))

    /** «پروژهٔ جدید»: 2.5 template picker (empty = the old mkdir / git clone, under «پیشرفته»). */
    private fun newProject() {
        startActivity(Intent(this, NewProjectActivity::class.java))
    }

    private fun setDirectory(d: String) {
        hub.settings.activeDirectory = d
        showDir()
        // v1 scopes its event stream to a directory: reconnect with the new folder
        hub.scope.launch {
            try { hub.connect() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
            load(quiet = false)
        }
    }

    private fun rename(s: SessionInfo) {
        val input = EditText(this).apply { setText(s.title); setSingleLine(); textDirection = View.TEXT_DIRECTION_FIRST_STRONG }
        AlertDialog.Builder(this).setTitle(R.string.rename).setView(vertical(this, 16).apply { addView(input, matchWrap()) })
            .setPositiveButton(R.string.ok) { _, _ ->
                val t = input.text.toString().trim()
                if (t.isNotEmpty()) hub.scope.launch {
                    try { hub.ensure().renameSession(s.id, t); load(quiet = true) } catch (e: CancellationException) { throw e } catch (e: Exception) { showError(e) }
                }
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun delete(s: SessionInfo) {
        AlertDialog.Builder(this).setMessage(getString(R.string.delete_confirm, com.ayar.agent.chat.ChatTitles.display(s.title, getString(R.string.new_chat_title))))
            .setPositiveButton(R.string.delete) { _, _ ->
                hub.scope.launch {
                    try {
                        hub.ensure().deleteSession(s.id)
                        if (hub.settings.lastSessionId == s.id) hub.settings.lastSessionId = null
                        load(quiet = true)
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { showError(e) }
                }
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun fork(s: SessionInfo) {
        hub.scope.launch {
            try {
                val f = hub.ensure().forkSession(s.id)
                Toast.makeText(this@SessionsActivity, R.string.fork_done, Toast.LENGTH_SHORT).show()
                load(quiet = true)
                open(f)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { showError(e) }
        }
    }

    private fun share(s: SessionInfo) {
        hub.scope.launch {
            try {
                val url = hub.ensure().shareSession(s.id)
                if (url.isNullOrBlank()) { Toast.makeText(this@SessionsActivity, R.string.share_no_url, Toast.LENGTH_LONG).show(); return@launch }
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, s.title).putExtra(Intent.EXTRA_TEXT, url)
                startActivity(Intent.createChooser(send, getString(R.string.share_session)))
            } catch (e: CancellationException) { throw e } catch (e: Exception) { showError(e) }
        }
    }

    /** Long-press menu: rename, fork, share (OpenCode 1.x only), delete (with confirmation). */
    private fun actions(s: SessionInfo) {
        val canShare = hub.api?.canShare == true
        val items = ArrayList<Pair<String, () -> Unit>>()
        items.add(getString(R.string.rename) to { rename(s) })
        items.add(getString(R.string.fork_session) to { fork(s) })
        if (canShare) items.add(getString(R.string.share_session) to { share(s) })
        items.add(getString(R.string.copy_path) to { copyToClipboard(s.directory ?: s.id) })
        items.add(getString(R.string.delete) to { delete(s) })
        AlertDialog.Builder(this).setTitle(com.ayar.agent.chat.ChatTitles.display(s.title, getString(R.string.new_chat_title)))
            .setItems(items.map { it.first }.toTypedArray()) { _, w -> items[w].second() }
            .show()
    }

    /** 3.5: categories instead of a flat list. */
    override fun menuBranches() = listOf(
        Branch(R.string.mn_pages, R.drawable.ic_l_layers, listOf(12, 14, 10, 4)),
        Branch(R.string.set_diag, R.drawable.ic_l_stethoscope, listOf(13, 11)),
    )

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        // 2.2: the essentials only; everything else is one tap away under «ابزارها» (refresh = pull the list down)
        menu.add(0, 12, 0, R.string.goals_title) // 3.2 «اهداف»
        menu.add(0, 10, 0, R.string.menu_tools)
        menu.add(0, 4, 0, R.string.app_settings)
        menu.add(0, 14, 0, R.string.sk_title) // 3.4 «مهارت‌ها»
        menu.add(0, 11, 0, R.string.crash_reports) // 3.0.1 «گزارش خطاها»
        menu.add(0, 13, 0, R.string.st_title) // 3.4 «خودآزمایی»
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> load(quiet = false)
            4 -> startActivity(Intent(this, SettingsActivity::class.java))
            10 -> startActivity(Intent(this, ToolsActivity::class.java))
            11 -> startActivity(Intent(this, CrashReportsActivity::class.java))
            12 -> startActivity(Intent(this, GoalsActivity::class.java)) // 3.2
            13 -> startActivity(Intent(this, SelfTestActivity::class.java)) // 3.4
            14 -> startActivity(Intent(this, SkillsActivity::class.java)) // 3.4
            5 -> startActivity(Intent(this, RuntimeActivity::class.java))
            6 -> startActivity(Intent(this, TerminalActivity::class.java))
            7 -> startActivity(Intent(this, AutomationActivity::class.java))
            8 -> startActivity(Intent(this, ApkActivity::class.java))
            9 -> startActivity(Intent(this, ToolchainActivity::class.java))
            2 -> startActivity(Intent(this, ConnectActivity::class.java))
            3 -> { hub.settings.language = if (hub.settings.language == "fa") "en" else "fa"; recreate() }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    companion object {
        /** Auto-open of the last chat happens once per process. */
        @Volatile private var autoOpened = false
        @Volatile private var batteryAsked = false
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = sessions.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val ctx = parent.context
            // 2.3: borderless rounded card with a colourful initial, like a messenger
            val box = horizontal(ctx).apply {
                setPadding(ctx.dp(14), ctx.dp(12), ctx.dp(16), ctx.dp(12))
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(ctx.dp(12), ctx.dp(5), ctx.dp(12), ctx.dp(5)) }
                background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(ctx.color(R.color.accent_soft)), ctx.rounded(ctx.color(R.color.bubble_agent), 22, ctx.color(R.color.bubble_agent_border)), null) // 3.1 frosted card
                elevation = 0f
                isClickable = true; isFocusable = true
            }
            box.addView(ctx.textView("", 18f, bold = true).apply {
                tag = "a"; gravity = android.view.Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER
                setTextColor(android.graphics.Color.WHITE)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ctx.dp(44), ctx.dp(44)).apply { marginEnd = ctx.dp(12) })
            val texts = vertical(ctx)
            box.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            texts.addView(ctx.textView("", 16f, bold = true).apply { maxLines = 2; tag = "t" })
            texts.addView(ctx.textView("", 12.5f, R.color.muted).apply { tag = "s"; maxLines = 1 })
            texts.addView(ctx.textView("", 12f, R.color.muted).apply {
                tag = "d"; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.START
                textDirection = View.TEXT_DIRECTION_LTR
            })
            return object : RecyclerView.ViewHolder(box) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val s = sessions[position]
            val v = holder.itemView
            val title = com.ayar.agent.chat.ChatTitles.display(s.title, getString(R.string.new_chat_title))
            v.findViewWithTag<TextView>("t").text = title
            v.findViewWithTag<TextView>("a").apply {
                setLabel(title.trim().firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "✦")
                background = gradientOval(com.ayar.agent.data.Look.avatarGradient(s.id))
            }
            val ago = if (s.updated > 0) DateUtils.getRelativeTimeSpanString(s.updated, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS) else ""
            val time = if (s.updated > 0) DateUtils.formatDateTime(this@SessionsActivity, s.updated,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH) else ""
            val busy = if (s.id in hub.busySessions) "● " + getString(R.string.running_badge) + " · " else ""
            val folder = SessionFilter.folderName(s.directory)
            v.findViewWithTag<TextView>("s").setLabel(busy + listOf(ago.toString(), time).filter { it.isNotEmpty() }.joinToString(" · ") +
                (folder?.let { " · 📁 " + Bidi.ltr(it) } ?: ""))
            val d = v.findViewWithTag<TextView>("d")
            d.text = s.directory ?: ""
            d.visibility = if (s.directory.isNullOrBlank()) View.GONE else View.VISIBLE
            v.setOnClickListener { open(s) }
            v.setOnLongClickListener { actions(s); true }
        }
    }
}
