package com.ayar.agent.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.FontSize
import com.ayar.agent.data.ServerMode
import com.ayar.agent.data.ThemeMode
import com.ayar.agent.data.VoiceLang
import com.ayar.agent.runtime.ToolchainInstaller
import kotlinx.coroutines.launch

/**
 * 3.5: a root of categories (مدل‌ها، عامل و تأییدها، مهارت‌ها، اهداف، توانایی‌های گوشی، حافظه، فایل‌ها و لینوکس، ظاهر،
 * خودآزمایی و گزارش خطاها، درباره), each opening its own page ([EXTRA_BRANCH]); nothing was removed, only regrouped.
 * Before: 2.2 settings, simplified: what people change (look, language, notifications, asking before actions, the offline
 * model) is visible; everything technical (where the agent runs, start-up behaviour, emulation switches, download
 * sources and proxy, storage, battery) sits in one collapsed «پیشرفته» section.
 */
class SettingsActivity : BaseActivity() {
    companion object {
        const val EXTRA_BRANCH = "settings_branch"
        const val B_MODELS = "models"; const val B_AGENT = "agent"; const val B_FILES = "files"
        const val B_LOOK = "look"; const val B_DIAG = "diag"; const val B_ABOUT = "about"
    }

    private var saveMirrors: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val branch = intent.getStringExtra(EXTRA_BRANCH)
        val root = vertical(this, 16).apply { tag = "settings-" + (branch ?: "root") }
        when (branch) {
            null -> buildRoot(root)
            B_MODELS -> { title = getString(R.string.set_models); buildModels(root) }
            B_AGENT -> { title = getString(R.string.set_agent); buildAgent(root) }
            B_FILES -> { title = getString(R.string.set_files); buildFiles(root) }
            B_LOOK -> { title = getString(R.string.set_look); buildLook(root) }
            B_DIAG -> { title = getString(R.string.set_diag); buildDiag(root) }
            B_ABOUT -> { title = getString(R.string.set_about); buildAbout(root) }
            else -> buildRoot(root)
        }
        setContentView(ScrollView(this).apply { addView(root); isFillViewport = true })
    }

    // ---- 3.5 root: categories, each opening its own page --------------------------------------------------------

    private fun open(branch: String) = startActivity(Intent(this, SettingsActivity::class.java).putExtra(EXTRA_BRANCH, branch))
    private fun open(cls: Class<*>) = startActivity(Intent(this, cls))

    private fun cards(root: LinearLayout, vararg groups: List<Triple<Int, Pair<Int, CharSequence>, () -> Unit>>) {
        for ((gi, g) in groups.withIndex()) {
            val card = groupCard()
            g.forEachIndexed { i, (icon, ts, go) ->
                if (i > 0) card.addView(divider())
                card.addView(categoryRow(icon, getString(ts.first), ts.second) { go() }.apply { tag = "cat-" + ts.first }, matchWrap())
            }
            root.addView(card, matchWrap().apply { topMargin = dp(if (gi == 0) 4 else 14) })
        }
    }

    private fun buildRoot(root: LinearLayout) {
        title = getString(R.string.app_settings)
        cards(root,
            listOf(
                Triple(R.drawable.ic_l_cpu, R.string.set_models to getString(R.string.set_models_sub)) { open(B_MODELS) },
                Triple(R.drawable.ic_l_shield_check, R.string.set_agent to getString(R.string.set_agent_sub)) { open(B_AGENT) },
                Triple(R.drawable.ic_l_book_open_check, R.string.sk_title to getString(R.string.sk_sub)) { open(SkillsActivity::class.java) },
                Triple(R.drawable.ic_l_target, R.string.goals_title to getString(R.string.set_goals_sub)) { open(GoalsActivity::class.java) },
            ),
            listOf(
                Triple(R.drawable.ic_l_smartphone, R.string.ph_title to getString(R.string.ph_sub)) { open(PhoneAbilitiesActivity::class.java) },
                Triple(R.drawable.ic_l_brain, R.string.mem_title to getString(R.string.set_memory_sub)) { open(MemoryActivity::class.java) },
                Triple(R.drawable.ic_l_folder_open, R.string.set_files to getString(R.string.set_files_sub)) { open(B_FILES) },
            ),
            listOf(
                Triple(R.drawable.ic_l_palette, R.string.set_look to getString(R.string.set_look_sub)) { open(B_LOOK) },
                Triple(R.drawable.ic_l_stethoscope, R.string.set_diag to getString(R.string.set_diag_sub)) { open(B_DIAG) },
                Triple(R.drawable.ic_l_info, R.string.set_about to getString(R.string.set_about_sub, versionName())) { open(B_ABOUT) },
            ),
        )
    }

    private fun linkCard(root: LinearLayout, rows: List<Triple<Int, Pair<CharSequence, CharSequence?>, () -> Unit>>) {
        val card = groupCard()
        rows.forEachIndexed { i, (icon, ts, go) ->
            if (i > 0) card.addView(divider())
            card.addView(categoryRow(icon, ts.first, ts.second) { go() }, matchWrap())
        }
        root.addView(card, matchWrap().apply { topMargin = dp(6) })
    }

    // ---- «مدل‌ها» ----
    private fun buildModels(root: LinearLayout) {
        val s = hub.settings
        linkCard(root, listOf(Triple(R.drawable.ic_l_smartphone, getString(R.string.llm_title) as CharSequence to getString(R.string.tools_llm_sub) as CharSequence?) {
            open(OfflineModelActivity::class.java) }))
        root.addView(section(R.string.set_online))
        addConnection(root)
        root.addView(section(R.string.pref_voice))
        root.addView(radios(listOf(R.string.lang_fa, R.string.lang_en), VoiceLang.entries.indexOf(s.voiceLang)) { i -> s.voiceLang = VoiceLang.entries[i] })
        root.addView(hint(getString(R.string.pref_voice_hint)), matchWrap())
    }

    // ---- «عامل و تأییدها» ----
    private fun buildAgent(root: LinearLayout) {
        val s = hub.settings
        val server = App.server
        root.addView(section(R.string.set_offline_agent))
        linkCard(root, listOf(Triple(R.drawable.ic_l_shield_check, getString(R.string.agent_settings) as CharSequence to getString(R.string.set_offline_agent_sub) as CharSequence?) {
            AgentPanel.settingsDialog(this) }))
        root.addView(section(R.string.set_online_agent))
        root.addView(switchRow(getString(R.string.pref_auto_approve), getString(R.string.pref_auto_approve_hint), s.autoApprove) { on ->
            fun apply() {
                s.autoApprove = on
                if (server.runtime.isInstalled) {
                    runCatching { server.installer.writeOpenCodeConfig(on) }
                    if (server.isRunning) hub.scope.launch { server.restart() }
                }
            }
            if (on) android.app.AlertDialog.Builder(this).setTitle(R.string.pref_auto_approve).setMessage(R.string.auto_approve_warning)
                .setPositiveButton(R.string.ok) { _, _ -> apply() }.setNegativeButton(R.string.cancel) { _, _ -> recreate() }.show()
            else apply()
        })
        root.addView(section(R.string.tools_title))
        linkCard(root, listOf(
            Triple(R.drawable.ic_l_wrench, getString(R.string.tools_title) as CharSequence to getString(R.string.tools_intro) as CharSequence?) { open(ToolsActivity::class.java) },
            Triple(R.drawable.ic_l_clock, getString(R.string.auto_title) as CharSequence to getString(R.string.tools_auto_sub) as CharSequence?) { open(AutomationActivity::class.java) },
        ))
        root.addView(switchRow(getString(R.string.pref_wakelock), getString(R.string.pref_wakelock_hint), s.wakeLock) {
            s.wakeLock = it; com.ayar.agent.AgentService.refresh(this)
        })
    }

    // ---- «فایل‌ها و لینوکس» ----
    private fun buildFiles(root: LinearLayout) {
        val builtin = hub.settings.mode == ServerMode.BUILTIN
        sharedRow = categoryRow(R.drawable.ic_l_folder_open, getString(R.string.shared_folder_title), SharedFolderUi.displayRoot()) { openShared() }
        val card = groupCard()
        card.addView(sharedRow, matchWrap())
        card.addView(divider())
        card.addView(categoryRow(R.drawable.ic_l_folder, getString(R.string.files_title), getString(R.string.tools_files_sub)) { open(FilesActivity::class.java) }, matchWrap())
        if (builtin) {
            card.addView(divider())
            card.addView(categoryRow(R.drawable.ic_l_folder_git_2, getString(R.string.my_projects), getString(R.string.tools_myproj_sub)) { open(ProjectsActivity::class.java) }, matchWrap())
            card.addView(divider())
            card.addView(categoryRow(R.drawable.ic_l_terminal, getString(R.string.term_title), getString(R.string.tools_term_sub)) { open(TerminalActivity::class.java) }, matchWrap())
        }
        root.addView(card, matchWrap().apply { topMargin = dp(6) })
        root.addView(section(R.string.set_linux))
        val rows = arrayListOf(
            Triple(R.drawable.ic_l_database, getString(R.string.srv_title) as CharSequence to getString(R.string.tools_linux_sub) as CharSequence?) { open(RuntimeActivity::class.java) },
        )
        if (builtin) {
            rows += Triple(R.drawable.ic_l_wrench, getString(R.string.tk_title) as CharSequence to getString(R.string.tools_tk_sub) as CharSequence?) { open(ToolkitActivity::class.java) }
            rows += Triple(R.drawable.ic_l_hammer, getString(R.string.tc_open) as CharSequence to getString(R.string.tools_tc_sub) as CharSequence?) { open(ToolchainActivity::class.java) }
            rows += Triple(R.drawable.ic_l_download, getString(R.string.apk_title) as CharSequence to getString(R.string.tools_apk_sub) as CharSequence?) { open(ApkActivity::class.java) }
        }
        linkCard(root, rows)
        val adv = advancedSection(root)
        addAdvanced(adv)
    }

    // ---- «ظاهر» ----
    private fun buildLook(root: LinearLayout) {
        val s = hub.settings
        root.addView(section(R.string.pref_theme))
        root.addView(radios(listOf(R.string.theme_system, R.string.theme_light, R.string.theme_dark), ThemeMode.entries.indexOf(s.themeMode)) { i ->
            val m = ThemeMode.entries[i]
            if (m != s.themeMode) { s.themeMode = m; recreate() }
        })
        // 2.3: Material You (Android 12+); the Armanx gradient palette stays the default
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            root.addView(switchRow(getString(R.string.pref_dynamic), getString(R.string.pref_dynamic_hint), s.dynamicColor) { on ->
                if (on != s.dynamicColor) { s.dynamicColor = on; recreate() }
            })
        }
        root.addView(section(R.string.pref_font))
        val preview = textView(MarkdownRenderer.render(this, getString(R.string.font_preview), s.language == "fa"), s.fontSize.sp(15f)).apply {
            background = rounded(color(R.color.bubble_agent), 18, color(R.color.bubble_agent_border))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        root.addView(radios(listOf(R.string.font_small, R.string.font_medium, R.string.font_large), FontSize.entries.indexOf(s.fontSize)) { i ->
            s.fontSize = FontSize.entries[i]
            preview.textSize = s.fontSize.sp(15f)
        })
        root.addView(preview, matchWrap().apply { topMargin = dp(4) })
        root.addView(section(R.string.pref_language))
        root.addView(radios(listOf(R.string.lang_fa, R.string.lang_en), if (s.language == "fa") 0 else 1) { i ->
            val l = if (i == 0) "fa" else "en"
            if (l != s.language) { s.language = l; com.ayar.agent.data.LangSync.push(this, l); recreate() }
        })
        root.addView(section(R.string.pref_general))
        root.addView(switchRow(getString(R.string.pref_notifications), getString(R.string.pref_notifications_hint), s.notificationsEnabled) { s.notificationsEnabled = it })
    }

    // ---- «خودآزمایی و گزارش خطاها» ----
    private fun buildDiag(root: LinearLayout) {
        linkCard(root, listOf(
            Triple(R.drawable.ic_l_flask_conical, getString(R.string.st_title) as CharSequence to getString(R.string.st_sub) as CharSequence?) { open(SelfTestActivity::class.java) },
            Triple(R.drawable.ic_l_bug, getString(R.string.crash_reports) as CharSequence to getString(R.string.crash_reports_sub) as CharSequence?) { open(CrashReportsActivity::class.java) },
        ))
    }

    // ---- «درباره» ----
    private fun buildAbout(root: LinearLayout) {
        root.addView(textView(getString(R.string.version_line, versionName()), 17f).apply { medium() }, matchWrap().apply { topMargin = dp(8) })
        root.addView(textView(getString(R.string.set_about_text), 14.5f), matchWrap().apply { topMargin = dp(8) })
        root.addView(section(R.string.set_whatsnew))
        root.addView(textView(getString(R.string.set_whatsnew_text), 14.5f), matchWrap())
        root.addView(hint(getString(R.string.set_credits)), matchWrap().apply { topMargin = dp(16) })
        // 3.5.2: third-party code (proot GPL-2.0, talloc LGPL-3.0 with source links) and model / data notices
        linkCard(root, listOf(Triple(R.drawable.ic_l_scroll_text, getString(R.string.lic_title) as CharSequence to getString(R.string.lic_sub) as CharSequence?) {
            open(LicensesActivity::class.java) }))
        // 3.8: in-app update from GitHub
        linkCard(root, listOf(Triple(R.drawable.ic_l_download, getString(R.string.upd_check) as CharSequence to getString(R.string.upd_check_sub) as CharSequence?) {
            com.ayar.agent.update.AppUpdater.manualCheck(this) }))
    }

    /** Online connection (built-in / external, connect screen, auto connect, auto start). */
    private fun addConnection(adv: LinearLayout) {
        val s = hub.settings
        val server = App.server
        adv.addView(radios(listOf(R.string.mode_builtin, R.string.mode_external), if (s.mode == ServerMode.BUILTIN) 0 else 1) { i ->
            val m = if (i == 0) ServerMode.BUILTIN else ServerMode.EXTERNAL
            if (m == s.mode) return@radios
            s.mode = m
            hub.disconnect()
            if (m == ServerMode.BUILTIN) {
                if (!server.runtime.isInstalled) startActivity(Intent(this, OnboardingActivity::class.java))
                else { s.onboardingDone = true; server.startAsync() }
            } else {
                server.stop()
                if (!s.configured) startActivity(Intent(this, ConnectActivity::class.java)) else hub.autoConnect()
            }
        })
        adv.addView(smallButton(getString(R.string.settings)) { startActivity(Intent(this, ConnectActivity::class.java)) }, wrapWrap())
        adv.addView(switchRow(getString(R.string.pref_auto_connect), getString(R.string.pref_auto_connect_hint), s.autoConnect) { s.autoConnect = it })
        adv.addView(switchRow(getString(R.string.pref_autostart), getString(R.string.pref_autostart_hint), s.autoStartServer) { s.autoStartServer = it })
    }

    private var sharedRow: LinearLayout? = null

    private fun refreshSharedRow() {
        val row = sharedRow ?: return
        row.findViewWithTag<TextView>("sub")?.text = SharedFolderUi.displayRoot()
    }

    private fun askAllFiles() {
        android.app.AlertDialog.Builder(this).setTitle(R.string.pref_shared).setMessage(R.string.shared_explain)
            .setPositiveButton(R.string.shared_grant) { _, _ -> requestAllFiles() }.setNegativeButton(R.string.later, null).show()
    }

    private fun openShared() {
        if (!App.server.runtime.sharedFolderAllowed()) { askAllFiles(); return }
        SharedFolderUi.open(this)
    }

    override fun onPause() {
        super.onPause()
        val save = saveMirrors ?: return
        save()
        val server = App.server
        server.runtime.abi?.let { abi -> if (server.runtime.rootfs.isDirectory) runCatching { server.installer.configure(abi) } }
        if (ToolchainInstaller.present(server.runtime)) runCatching { server.toolchain.writeConfig() }
    }

    private fun addAdvanced(adv: LinearLayout) {
        val s = hub.settings
        val server = App.server

        adv.addView(switchRow(getString(R.string.pref_shared), getString(R.string.pref_shared_hint), s.sharedFolder) { on ->
            s.sharedFolder = on
            if (on && !server.runtime.sharedFolderAllowed()) askAllFiles()
            if (server.isRunning) hub.scope.launch { server.restart() }
        })
        // 2.3.1: where it is, and a way to change it
        val pathText = hint(SharedFolderUi.layoutText(this)).apply { setPadding(0, dp(2), 0, dp(4)) }
        adv.addView(pathText, matchWrap())
        val pathRow = horizontal(this)
        pathRow.addView(smallButton(getString(R.string.shared_open)) { openShared() })
        pathRow.addView(smallButton(getString(R.string.shared_change)) {
            SharedFolderUi.changePath(this) { pathText.text = SharedFolderUi.layoutText(this); refreshSharedRow() }
        })
        adv.addView(pathRow, matchWrap())
        adv.addView(switchRow(getString(R.string.pref_l2s), getString(R.string.pref_l2s_hint), s.link2symlink) { s.link2symlink = it })

        adv.addView(section(R.string.pref_downloads))
        saveMirrors = MirrorFields.addTo(this, adv, s)

        adv.addView(section(R.string.pref_storage))
        val sizeText = textView(getString(R.string.env_size_calc), 14f)
        adv.addView(sizeText, matchWrap())
        fun refreshSize() {
            hub.scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val used = com.ayar.agent.runtime.treeSize(server.runtime.baseDir)
                val free = server.runtime.freeBytes()
                runOnUiThread { sizeText.text = getString(R.string.env_size, size(used), size(free.coerceAtLeast(0))) }
            }
        }
        refreshSize()
        adv.addView(smallButton(getString(R.string.env_free)) {
            hub.scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val freed = if (server.installing) 0L else server.installer.freeSpace(includeTmp = !server.isRunning)
                runOnUiThread {
                    android.widget.Toast.makeText(this@SettingsActivity, getString(R.string.env_freed, size(freed)), android.widget.Toast.LENGTH_LONG).show()
                    refreshSize()
                }
            }
        }, wrapWrap())
        adv.addView(smallButton(getString(R.string.battery_title)) { askBatteryExemption(force = true) }, wrapWrap())
    }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (_: Exception) {
        ""
    }

    private fun section(label: Int): TextView = textView(getString(label), 13.5f, R.color.muted, bold = true).apply {
        setPadding(0, dp(18), 0, dp(4))
    }

    private fun radios(labels: List<Int>, selected: Int, onPick: (Int) -> Unit): RadioGroup {
        val g = RadioGroup(this).apply { orientation = LinearLayout.HORIZONTAL }
        labels.forEachIndexed { i, l ->
            g.addView(RadioButton(this).apply {
                id = View.generateViewId()
                text = getString(l)
                textSize = 14.5f
                setTextColor(color(R.color.text))
                textDirection = View.TEXT_DIRECTION_LOCALE // 3.5.1: «فارسی» in an English row sits next to its button
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                isChecked = i == selected
                setOnCheckedChangeListener { _, on -> if (on) onPick(i) }
            }, RadioGroup.LayoutParams(0, -2, 1f))
        }
        return g
    }
}
