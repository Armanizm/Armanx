package com.ayar.agent.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.ServerMode
import com.ayar.agent.runtime.GuestSetup
import com.ayar.agent.runtime.LinuxRuntime
import com.ayar.agent.runtime.ProjectTemplate
import com.ayar.agent.runtime.ProjectTemplates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 2.5 «پروژهٔ جدید» with ready-made templates («قالب آماده»): empty (the old behaviour, incl. git clone under
 * «پیشرفته»), Android app, website, Python. Writes the template from the APK's assets into /root/projects/<name>,
 * runs git init + a first commit inside Linux, then opens a chat in the project with a starter suggestion as a draft
 * (not sent). Built-in Linux mode only.
 * 2.6: eight templates, shown in sections (Android / Web / Python / from scratch).
 */
class NewProjectActivity : BaseActivity() {
    private var selected = ProjectTemplate.EMPTY
    private val cards = HashMap<ProjectTemplate, LinearLayout>()
    private lateinit var nameIn: EditText
    private lateinit var nameError: TextView
    private lateinit var pkgBox: LinearLayout
    private lateinit var pkgIn: EditText
    private lateinit var urlIn: EditText
    private var pkgEdited = false
    private var settingPkg = false
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.proj_new)
        if (hub.settings.mode != ServerMode.BUILTIN || !App.server.runtime.isInstalled) {
            setContentView(vertical(this, 16).apply {
                addView(emptyState(R.drawable.ill_error, getString(R.string.term_not_installed), getString(R.string.term_need_linux)), matchWrap())
            })
            return
        }
        selected = ProjectTemplate.byId(savedInstanceState?.getString(STATE_TEMPLATE) ?: intent.getStringExtra(EXTRA_TEMPLATE)) ?: ProjectTemplate.EMPTY
        val root = vertical(this, 16)
        root.addView(hint(getString(R.string.tpl_intro)), matchWrap())

        for ((family, label) in SECTIONS) {
            root.addView(sectionTitle(getString(label)), matchWrap().apply { topMargin = dp(14) })
            for (t in ProjectTemplate.entries.filter { it.family == family }) {
                val c = templateCard(t)
                cards[t] = c
                root.addView(c, matchWrap().apply { topMargin = dp(8) })
            }
        }

        root.addView(sectionTitle(getString(R.string.tpl_name)), matchWrap().apply { topMargin = dp(18) })
        nameIn = EditText(this).apply {
            hint = getString(R.string.proj_name_hint); setSingleLine()
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            addTextChangedListener(watcher { onNameChanged() })
        }
        root.addView(nameIn, matchWrap())
        nameError = textView("", 12.5f, R.color.error_text).apply { visibility = View.GONE }
        root.addView(nameError, matchWrap())
        root.addView(hint(getString(R.string.proj_hint)), matchWrap())

        pkgBox = vertical(this)
        pkgBox.addView(sectionTitle(getString(R.string.tpl_package)), matchWrap().apply { topMargin = dp(12) })
        pkgIn = EditText(this).apply {
            setSingleLine(); hint = "com.example.myapp"
            textDirection = View.TEXT_DIRECTION_LTR; layoutDirection = View.LAYOUT_DIRECTION_LTR
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            addTextChangedListener(watcher { if (!settingPkg) pkgEdited = text.isNotEmpty() })
        }
        pkgBox.addView(pkgIn, matchWrap())
        pkgBox.addView(hint(getString(R.string.tpl_package_hint)), matchWrap())
        root.addView(pkgBox, matchWrap())

        val adv = advancedSection(root)
        urlIn = EditText(this).apply {
            hint = getString(R.string.proj_git_hint); setSingleLine()
            textDirection = View.TEXT_DIRECTION_LTR; layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        adv.addView(urlIn, matchWrap())
        adv.addView(hint(getString(R.string.tpl_git_only_empty)), matchWrap())

        root.addView(mainAction(getString(R.string.tpl_create)) { create() }, matchWrap().apply { topMargin = dp(18) })
        setContentView(ScrollView(this).apply { addView(root) })
        select(selected)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_TEMPLATE, selected.id)
    }

    private fun watcher(f: () -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        override fun afterTextChanged(s: Editable?) = f()
    }

    private fun templateCard(t: ProjectTemplate): LinearLayout = horizontal(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(10), dp(14), dp(10))
        isClickable = true; isFocusable = true
        contentDescription = getString(titleOf(t)) + getString(R.string.list_sep) + getString(descOf(t))
        setOnClickListener { select(t) }
        addView(glyphBadge(glyphOf(t), colorsOf(t), 40), LinearLayout.LayoutParams(dp(40), dp(40)))
        val texts = vertical(context).apply {
            addView(textView(getString(titleOf(t)), 15.5f, bold = true).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, matchWrap())
            addView(hint(getString(descOf(t))).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, matchWrap())
        }
        addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
    }

    private fun select(t: ProjectTemplate) {
        selected = t
        for ((k, c) in cards) {
            val on = k == t
            c.background = rounded(color(if (on) R.color.user_bubble else R.color.surface), 18,
                stroke = color(if (on) R.color.accent else R.color.border))
            c.isSelected = on
        }
        pkgBox.gone(!t.isAndroid)
        onNameChanged()
    }

    private fun existingNames(): List<String> =
        App.server.runtime.guest(GuestSetup.PROJECTS).list()?.toList() ?: emptyList()

    private fun onNameChanged() {
        val n = nameIn.text.toString()
        val p = if (n.isBlank()) null else ProjectTemplates.checkName(n, existingNames())
        nameError.text = p?.let { getString(problemText(it)) } ?: ""
        nameError.gone(p == null)
        if (selected.isAndroid && !pkgEdited) {
            settingPkg = true
            pkgIn.setText(if (n.isBlank()) "" else ProjectTemplates.derivePackage(n.trim()))
            settingPkg = false
        }
    }

    private fun create() {
        if (busy) return
        val url = urlIn.text.toString().trim()
        val name = nameIn.text.toString().trim().ifEmpty { if (selected == ProjectTemplate.EMPTY) GuestSetup.repoName(url) ?: "" else "" }
        ProjectTemplates.checkName(name, existingNames())?.let { p ->
            nameError.text = getString(problemText(p)); nameError.gone(false); nameIn.requestFocus(); return
        }
        val t = selected
        val pkg = pkgIn.text.toString().trim()
        if (t.isAndroid && !ProjectTemplates.validPackage(pkg)) { showError(Exception(getString(R.string.tpl_bad_package))); return }
        if (t == ProjectTemplate.EMPTY && url.isNotEmpty() && !GuestSetup.validGitUrl(url)) { showError(Exception(getString(R.string.proj_bad_url))); return }
        if (t != ProjectTemplate.EMPTY && url.isNotEmpty()) { showError(Exception(getString(R.string.tpl_git_only_empty))); return }
        busy = true
        val dlg = AlertDialog.Builder(this).setTitle(R.string.proj_creating).setMessage("…").setCancelable(false).show()
        val dir = GuestSetup.projectPath(name)
        val st = hub.settings
        val prefs = LinuxRuntime.Prefs(st.link2symlink, st.sharedFolder, st.httpProxy.ifBlank { null })
        val rt = App.server.runtime
        hub.scope.launch {
            val error: String? = try {
                if (t == ProjectTemplate.EMPTY) {
                    val r = rt.run(GuestSetup.newProjectCommand(name, url.ifEmpty { null }), prefs) { line -> runOnUiThread { dlg.setMessage(line) } }
                    if (r.ok) null else r.tail.takeLast(6).joinToString("\n")
                } else {
                    withContext(Dispatchers.IO) {
                        val files = ProjectTemplates.plan(t, name, pkg.takeIf { t.isAndroid }) { p ->
                            assets.open("${ProjectTemplates.ASSET_DIR}/$p").use { it.readBytes() }
                        }
                        ProjectTemplates.writeTo(rt.guest(dir), files)
                    }
                    runOnUiThread { dlg.setMessage("git init…") }
                    // optional: a missing/failed git leaves the files in place without a repository
                    runCatching { rt.run(ProjectTemplates.gitInitCommand(dir), prefs) { } }
                    null
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
            dlg.dismiss(); busy = false
            if (error != null) { showError(Exception(getString(R.string.proj_failed) + "\n\n" + error)); return@launch }
            done(t, name, dir)
        }
    }

    /** Created: offer the chat (with a starter draft) and, where it is cheap, «اجرای سریع». */
    private fun done(t: ProjectTemplate, name: String, dir: String) {
        val b = AlertDialog.Builder(this).setTitle(R.string.tpl_done_title)
            .setMessage(getString(R.string.tpl_done_body, name))
            .setPositiveButton(R.string.tpl_open_chat) { _, _ -> openChat(t, name, dir) }
            .setOnCancelListener { openChat(t, name, dir) }
        if (ProjectTemplates.quickRunCommand(t) != null) b.setNeutralButton(R.string.tpl_quick_run) { _, _ ->
            hub.settings.activeDirectory = dir
            QuickRun.start(this, dir, t); finish()
        }
        b.show()
    }

    private fun openChat(t: ProjectTemplate, name: String, dir: String) {
        val draft = when (t) {
            ProjectTemplate.ANDROID -> getString(R.string.tpl_starter_android)
            ProjectTemplate.ANDROID_TABS -> getString(R.string.tpl_starter_android_tabs)
            ProjectTemplate.ANDROID_NOTES -> getString(R.string.tpl_starter_android_notes)
            ProjectTemplate.ANDROID_SETTINGS -> getString(R.string.tpl_starter_android_settings)
            ProjectTemplate.WEB -> getString(R.string.tpl_starter_web)
            ProjectTemplate.WEB_GAME -> getString(R.string.tpl_starter_web_game)
            ProjectTemplate.PYTHON -> getString(R.string.tpl_starter_python)
            ProjectTemplate.ACADEMY -> getString(R.string.tpl_starter_academy)
            ProjectTemplate.EMPTY -> null
        }
        hub.scope.launch {
            try {
                if (hub.settings.activeDirectory != dir) { hub.settings.activeDirectory = dir; hub.disconnect() }
                val s = hub.ensure().createSession(dir, name)
                startActivity(Intent(this@NewProjectActivity, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_SESSION, s.id)
                    .putExtra(ChatActivity.EXTRA_TITLE, s.title).apply { if (draft != null) putExtra(ChatActivity.EXTRA_DRAFT, draft) })
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showError(e) // the project exists; the server may still be starting
            }
        }
    }

    companion object {
        const val EXTRA_TEMPLATE = "template"
        private const val STATE_TEMPLATE = "tpl"

        /** 2.6: picker sections, in this order; every template sits in the section of its family. */
        val SECTIONS = listOf(
            ProjectTemplate.Family.LEARN to R.string.tpl_sec_learn, // 3.9
            ProjectTemplate.Family.ANDROID to R.string.tpl_sec_android,
            ProjectTemplate.Family.WEB to R.string.tpl_sec_web,
            ProjectTemplate.Family.PYTHON to R.string.tpl_sec_python,
            ProjectTemplate.Family.EMPTY to R.string.tpl_sec_empty,
        )

        fun titleOf(t: ProjectTemplate) = when (t) {
            ProjectTemplate.EMPTY -> R.string.tpl_empty
            ProjectTemplate.ANDROID -> R.string.tpl_android
            ProjectTemplate.ANDROID_TABS -> R.string.tpl_android_tabs
            ProjectTemplate.ANDROID_NOTES -> R.string.tpl_android_notes
            ProjectTemplate.ANDROID_SETTINGS -> R.string.tpl_android_settings
            ProjectTemplate.WEB -> R.string.tpl_web
            ProjectTemplate.WEB_GAME -> R.string.tpl_web_game
            ProjectTemplate.PYTHON -> R.string.tpl_python
            ProjectTemplate.ACADEMY -> R.string.tpl_academy
        }
        fun descOf(t: ProjectTemplate) = when (t) {
            ProjectTemplate.EMPTY -> R.string.tpl_empty_sub
            ProjectTemplate.ANDROID -> R.string.tpl_android_sub
            ProjectTemplate.ANDROID_TABS -> R.string.tpl_android_tabs_sub
            ProjectTemplate.ANDROID_NOTES -> R.string.tpl_android_notes_sub
            ProjectTemplate.ANDROID_SETTINGS -> R.string.tpl_android_settings_sub
            ProjectTemplate.WEB -> R.string.tpl_web_sub
            ProjectTemplate.WEB_GAME -> R.string.tpl_web_game_sub
            ProjectTemplate.PYTHON -> R.string.tpl_python_sub
            ProjectTemplate.ACADEMY -> R.string.tpl_academy_sub
        }
        fun glyphOf(t: ProjectTemplate) = when (t) {
            ProjectTemplate.EMPTY -> R.drawable.ic_t_files
            ProjectTemplate.ANDROID -> R.drawable.ic_t_apk
            ProjectTemplate.ANDROID_TABS -> R.drawable.ic_t_tabs
            ProjectTemplate.ANDROID_NOTES -> R.drawable.ic_t_notes
            ProjectTemplate.ANDROID_SETTINGS -> R.drawable.ic_t_theme
            ProjectTemplate.WEB -> R.drawable.ic_t_web
            ProjectTemplate.WEB_GAME -> R.drawable.ic_t_game
            ProjectTemplate.PYTHON -> R.drawable.ic_t_terminal
            ProjectTemplate.ACADEMY -> R.drawable.ic_t_notes
        }
        fun colorsOf(t: ProjectTemplate) = when (t) {
            ProjectTemplate.EMPTY -> ToolsActivity.TILE_FILES
            ProjectTemplate.ANDROID -> ToolsActivity.TILE_TEAL
            ProjectTemplate.ANDROID_TABS -> ToolsActivity.TILE_CYAN
            ProjectTemplate.ANDROID_NOTES -> ToolsActivity.TILE_AMBER
            ProjectTemplate.ANDROID_SETTINGS -> ToolsActivity.TILE_VIOLET
            ProjectTemplate.WEB -> ToolsActivity.TILE_ROSE
            ProjectTemplate.WEB_GAME -> ToolsActivity.TILE_PINK
            ProjectTemplate.PYTHON -> ToolsActivity.TILE_INDIGO
            ProjectTemplate.ACADEMY -> ToolsActivity.TILE_AMBER
        }
        fun problemText(p: ProjectTemplates.NameProblem) = when (p) {
            ProjectTemplates.NameProblem.EMPTY -> R.string.tpl_name_empty
            ProjectTemplates.NameProblem.TOO_LONG, ProjectTemplates.NameProblem.BAD_CHARS -> R.string.proj_bad_name
            ProjectTemplates.NameProblem.RESERVED -> R.string.tpl_name_reserved
            ProjectTemplates.NameProblem.EXISTS -> R.string.tpl_name_exists
        }
    }
}
