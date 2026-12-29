package com.ayar.agent.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.api.ProjectInfo
import com.ayar.agent.data.ServerMode
import com.ayar.agent.files.FsRoot
import com.ayar.agent.runtime.GuestSetup
import com.ayar.agent.runtime.ProjectList
import com.ayar.agent.runtime.ProjectTemplates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 2.6.1 «پروژه‌های من»: every project in one list, so a project made from a template is one tap away again.
 * Folders under /root/projects of the built-in Linux (template icon from its marker) plus the projects the server knows,
 * newest first, the active one marked. Tap = make it the active folder (reconnect, like the folder dialog) and open its
 * chats (a new chat when it has none). Long-press: quick run (templates), open in Files, terminal there.
 */
class ProjectsActivity : BaseActivity() {
    private lateinit var projects: ProjectsList

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.my_projects)
        val root = vertical(this, 16)
        projects = ProjectsList(this) { finish() } // 4.0: the same list is in the main screen's «پروژه‌ها» tab
        root.addView(projects.view, matchWrap())
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onStart() {
        super.onStart()
        projects.reload()
    }
}

/**
 * 4.0: the project list itself (was the body of [ProjectsActivity]), so the main screen's «پروژه‌ها» tab shows the same
 * rows. [onOpened] runs after a project's chats were opened (the activity finishes; the tab stays).
 */
class ProjectsList(private val a: BaseActivity, private val onOpened: () -> Unit) {
    private val hub get() = a.hub
    private val listBox: LinearLayout = vertical(a)
    private var busy = false
    private val serverIds = HashMap<String, String>()
    val view: LinearLayout = vertical(a)

    init {
        with(a) {
            if (builtin()) view.addView(mainAction("＋  " + getString(R.string.proj_new)) {
                startActivity(Intent(this, NewProjectActivity::class.java))
            }, matchWrap().apply { bottomMargin = dp(8) })
            view.addView(hint(getString(R.string.my_projects_intro)).apply { setPadding(dp(4), 0, dp(4), dp(6)) }, matchWrap())
            view.addView(listBox, matchWrap())
        }
    }

    private fun builtin() = hub.settings.mode == ServerMode.BUILTIN && App.server.runtime.isInstalled

    fun reload() {
        hub.scope.launch {
            val local = if (builtin()) withContext(Dispatchers.IO) {
                runCatching { ProjectList.scan(App.server.runtime.guest(GuestSetup.PROJECTS)) }.getOrDefault(emptyList())
            } else emptyList()
            render(ProjectList.build(local, emptyList(), null)) // 4.1: no «current» project: each has its own chat
            // server-known projects: only over an existing link or when the app may connect by itself (no surprise connects)
            val server: List<ProjectInfo> = try {
                val api = hub.api ?: if (hub.settings.autoConnect) hub.ensure() else null
                api?.projects() ?: emptyList()
            } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            serverIds.clear(); server.forEach { serverIds[ProjectList.norm(it.directory)] = it.id }
            val visible = server.filter { ProjectList.norm(it.directory) !in removed || local.any { l -> ProjectList.norm(GuestSetup.projectPath(l.name)) == ProjectList.norm(it.directory) } }
            if (server.isNotEmpty()) render(ProjectList.build(local, visible, null))
        }
    }

    private fun render(items: List<ProjectList.Entry>): Unit = with(a) {
        listBox.removeAllViews()
        if (items.isEmpty()) {
            listBox.addView(emptyState(R.drawable.ill_chat_empty, getString(R.string.my_projects_empty),
                getString(if (builtin()) R.string.my_projects_empty_sub else R.string.my_projects_empty_sub_ext)), matchWrap())
            return
        }
        for (e in items) listBox.addView(row(e), matchWrap().apply { setMargins(0, dp(5), 0, dp(5)) })
    }

    private fun row(e: ProjectList.Entry): View = with(a) {
        val box = horizontal(this).apply {
            setPadding(dp(14), dp(12), dp(14), dp(12))
            gravity = Gravity.CENTER_VERTICAL
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)),
                rounded(color(if (e.current) R.color.user_bubble else R.color.surface), 20), null)
            glow(R.color.grad_mid, 1)
            isClickable = true; isFocusable = true
            setOnClickListener { open(e) }
            setOnLongClickListener { actions(e); true }
        }
        val t = e.template
        box.addView(glyphBadge(t?.let { NewProjectActivity.glyphOf(it) } ?: R.drawable.ic_t_files,
            t?.let { NewProjectActivity.colorsOf(it) } ?: Tiles.SLATE, 44),
            LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) })
        val texts = vertical(this)
        texts.addView(textView(e.name, 16f, bold = true).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        })
        val kind = getString(t?.let { NewProjectActivity.titleOf(it) } ?: R.string.my_projects_folder)
        val ago = if (e.modified > 0) DateUtils.getRelativeTimeSpanString(e.modified, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
            else if (!e.local) getString(R.string.my_projects_server) else ""
        texts.addView(textView(listOf(kind, ago).filter { it.isNotEmpty() }.joinToString(" · "), 12.5f, R.color.muted).apply { maxLines = 1 })
        texts.addView(textView(e.dir, 12f, R.color.muted).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.START; textDirection = View.TEXT_DIRECTION_LTR
        })
        box.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        if (e.current) box.addView(textView("● " + getString(R.string.my_projects_current), 12.5f, R.color.accent, bold = true).apply {
            background = rounded(color(R.color.surface), 12)
            setPadding(dp(9), dp(3), dp(9), dp(3))
        }, wrapWrap().apply { marginStart = dp(8) })
        if (deletable(e)) box.addView(android.widget.FrameLayout(this).apply { // 4.0.2: visible delete
            tag = "proj-delete"; isClickable = true; isFocusable = true
            contentDescription = getString(R.string.proj_delete) + " " + e.name
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)), null,
                rounded(android.graphics.Color.WHITE, 20))
            addView(lucide(R.drawable.ic_l_trash, 20, color(R.color.muted)), android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            setOnClickListener { confirmDelete(e) }
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(4) })
        box.contentDescription = listOfNotNull(e.name, kind, ago.ifEmpty { null },
            if (e.current) getString(R.string.my_projects_current) else null).joinToString(getString(R.string.list_sep))
        box
    }

    /**
     * 4.1: a project is its own place: its one continuous chat opens on its own screen (online: the OpenCode session
     * remembered for this folder, offline: its offline chat). The main chat and the global folder are left alone.
     */
    private fun open(e: ProjectList.Entry) {
        ProjectChat.open(a, e.dir)
        onOpened()
    }

    /** 4.2: every project folder of the built-in Linux, local scan or server entry alike ([ProjectList.deletable]). */
    private fun deletable(e: ProjectList.Entry): Boolean = builtin() && ProjectList.deletable(e.dir)

    private fun confirmDelete(e: ProjectList.Entry): Unit = with(a) {
        AlertDialog.Builder(this).setTitle(getString(R.string.proj_delete_title, e.name))
            .setMessage(R.string.proj_delete_msg)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                hub.scope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        runCatching { App.server.runtime.guest(e.dir).let { f -> !f.exists() || f.deleteRecursively() } }.getOrDefault(false)
                    }
                    if (ok) {
                        val d = e.dir.trimEnd('/')
                        if (hub.settings.activeDirectory.trimEnd('/') == d) hub.settings.activeDirectory = GuestSetup.PROJECTS
                        hub.settings.setProjectSession(d, null); hub.settings.setProjectOfflineChat(d, null)
                        removed += d
                        // the server's own entry: removed where OpenCode supports it, else archived by OpenCode once
                        // it sees the folder is gone; hidden here meanwhile
                        serverIds[d]?.let { id -> runCatching { hub.api?.removeProject(id) } }
                    }
                    android.widget.Toast.makeText(a, getString(if (ok) R.string.proj_deleted else R.string.proj_delete_failed, e.name),
                        android.widget.Toast.LENGTH_SHORT).show()
                    reload()
                }
            }.show()
    }

    private fun actions(e: ProjectList.Entry): Unit = with(a) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.my_projects_open) to { open(e) }
        val t = e.template
        if (e.local && t != null && ProjectTemplates.quickRunCommand(t) != null) items += getString(R.string.tpl_quick_run) to {
            QuickRun.start(a, e.dir, t)
        }
        if (e.local) {
            items += getString(R.string.my_projects_files) to {
                startActivity(Intent(this, FilesActivity::class.java).putExtra(FilesActivity.EXTRA_ROOT, FsRoot.LINUX)
                    .putExtra(FilesActivity.EXTRA_PATH, e.dir.removePrefix(GuestSetup.PROJECTS).trimStart('/')))
            }
            items += getString(R.string.my_projects_terminal) to {
                startActivity(Intent(this, TerminalActivity::class.java).putExtra(TerminalActivity.EXTRA_CWD, e.dir))
            }
        }
        if (e.local) {
            items += getString(R.string.preview_title) to {
                startActivity(Intent(this, PreviewActivity::class.java).putExtra(PreviewActivity.EXTRA_DIR, e.dir))
            }
            items += getString(R.string.gh_title) to {
                startActivity(Intent(this, GithubSyncActivity::class.java).putExtra(PreviewActivity.EXTRA_DIR, e.dir))
            }
        }
        items += getString(R.string.copy_path) to { copyToClipboard(e.dir) }
        if (deletable(e)) items += getString(R.string.proj_delete) to { confirmDelete(e) }
        AlertDialog.Builder(this).setTitle(e.name)
            .setItems(items.map { it.first }.toTypedArray()) { _, w -> items[w].second() }
            .show()
    }

    companion object {
        /** 4.2: project folders deleted in this run, hidden from the server's list until OpenCode drops them. */
        val removed: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
    }
}
