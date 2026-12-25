package com.ayar.agent.ui

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.storage.StorageManager
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.format.DateUtils
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.chat.OfflineFiles
import com.ayar.agent.data.ServerMode
import com.ayar.agent.files.FileEntry
import com.ayar.agent.files.FileKind
import com.ayar.agent.files.FileKinds
import com.ayar.agent.files.FileOpException
import com.ayar.agent.files.FileOps
import com.ayar.agent.files.FsRoot
import com.ayar.agent.files.PathGuard
import com.ayar.agent.files.SortBy
import com.ayar.agent.files.Transfer
import com.ayar.agent.runtime.GuestSetup
import com.ayar.agent.runtime.ProjectTemplates
import com.ayar.agent.runtime.SharedLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 2.4 «فایل‌ها»: one file manager for the places Armanx works with. Breadcrumbs, sort, search by name, new
 * folder/file, rename, delete (asks first), share / open with (FileProvider), install an APK on tap, the built-in
 * editor for text and code, «ترمینال اینجا», «از عامل بپرس» and «بازبینی تغییرها». Every path is confined to its root
 * ([PathGuard]).
 *
 * 2.7: roots for the whole phone storage («حافظهٔ گوشی», /storage/emulated/0) and any SD card, besides Download/Armanx
 * and the Linux projects; quick-access shortcuts; multi-select (long-press) with bulk copy / move / delete / share /
 * zip / send to the offline chat; copy and move between any roots with a progress dialog (bytes and files, cancel)
 * and a «جایگزینی / نگه داشتن هر دو / رد کردن (برای همه)» question on name conflicts; zip and unzip (zip-slip safe);
 * a file-info dialog. Android/data and Android/obb are shown locked: Android blocks them for every app.
 */
class FilesActivity : BaseActivity() {
    private data class Clip(val root: FsRoot, val files: List<File>, val move: Boolean)

    private lateinit var rootChips: LinearLayout
    private lateinit var quickChips: LinearLayout
    private lateinit var crumbs: LinearLayout
    private lateinit var crumbScroll: HorizontalScrollView
    private lateinit var search: EditText
    private lateinit var pasteBar: LinearLayout
    private lateinit var pasteText: TextView
    private lateinit var selBar: LinearLayout
    private lateinit var selText: TextView
    private lateinit var emptyBox: LinearLayout
    private lateinit var newBtn: View
    private lateinit var list: RecyclerView
    private val adapter = Adapter()

    private var roots = emptyList<FsRoot>()
    private lateinit var root: FsRoot
    private var rel = ""
    private val rows = ArrayList<Pair<String, FileEntry>>() // (path relative to root, entry)
    private val selected = LinkedHashSet<String>() // relative paths
    private var showHidden = false
    private var sortBy = SortBy.NAME
    private var desc = false
    private var query = ""
    private var clip: Clip? = null
    private var loadJob: Job? = null
    private val prefs get() = getSharedPreferences("ayar", Context.MODE_PRIVATE)
    private val selecting get() = selected.isNotEmpty()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.files_title)
        showHidden = prefs.getBoolean(PREF_HIDDEN, false)
        sortBy = SortBy.from(prefs.getString(PREF_SORT, null))
        desc = prefs.getBoolean(PREF_DESC, false)

        val page = vertical(this)
        val top = vertical(this).apply { setPadding(dp(12), dp(8), dp(12), dp(4)) }
        rootChips = horizontal(this)
        top.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(rootChips) }, matchWrap())
        quickChips = horizontal(this).apply { setPadding(0, dp(6), 0, 0) }
        top.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(quickChips) }, matchWrap())

        crumbs = horizontal(this).apply { setPadding(0, dp(6), 0, dp(2)) }
        crumbScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutDirection = View.LAYOUT_DIRECTION_LTR // paths read left to right
            addView(crumbs)
        }
        top.addView(crumbScroll, matchWrap())

        val sr = horizontal(this).apply { setPadding(0, dp(4), 0, dp(4)) }
        search = EditText(this).apply {
            hint = getString(R.string.files_search_hint)
            setSingleLine(); textSize = 14.5f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            background = rounded(color(R.color.composer_bg), 999, color(R.color.composer_stroke)) // 3.1 pill search
            setPadding(dp(16), dp(10), dp(16), dp(10))
            Brand.font(this@FilesActivity)?.let { typeface = it }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(s: Editable?) { query = s?.toString().orEmpty(); reload(debounce = true) }
            })
        }
        sr.addView(search, LinearLayout.LayoutParams(0, -2, 1f))
        sr.addView(chip("⇅") { chooseSort() }.apply { contentDescription = getString(R.string.files_sort) },
            wrapWrap().apply { marginStart = dp(8) })
        top.addView(sr, matchWrap())

        pasteBar = horizontal(this).apply {
            visibility = View.GONE
            background = rounded(color(R.color.user_bubble), 16)
            setPadding(dp(14), dp(6), dp(6), dp(6))
        }
        pasteText = textView("", 13.5f)
        pasteBar.addView(pasteText, LinearLayout.LayoutParams(0, -2, 1f))
        pasteBar.addView(smallButton(getString(R.string.files_paste_here)) { paste() })
        pasteBar.addView(smallButton(getString(R.string.cancel)) { clip = null; showPasteBar() })
        top.addView(pasteBar, matchWrap().apply { topMargin = dp(4) })

        // 2.7: selection mode bar
        selBar = vertical(this).apply {
            visibility = View.GONE
            background = rounded(color(R.color.user_bubble), 16)
            setPadding(dp(12), dp(6), dp(6), dp(6))
        }
        val selHead = horizontal(this)
        selText = textView("", 14f, bold = true)
        selHead.addView(selText, LinearLayout.LayoutParams(0, -2, 1f))
        selHead.addView(smallButton(getString(R.string.files_select_all)) { selectAll() })
        selHead.addView(smallButton("✕") { clearSelection() }.apply { contentDescription = getString(R.string.cancel) })
        selBar.addView(selHead, matchWrap())
        val selActions = horizontal(this)
        selActions.addView(chip("⧉ " + getString(R.string.copy)) { clipSelection(move = false) }, wrapWrap().apply { marginEnd = dp(6) })
        selActions.addView(chip("➜ " + getString(R.string.files_move)) { clipSelection(move = true) }, wrapWrap().apply { marginEnd = dp(6) })
        selActions.addView(chip("🗜 " + getString(R.string.files_zip)) { zipSelection() }, wrapWrap().apply { marginEnd = dp(6) })
        selActions.addView(chip("↗ " + getString(R.string.share)) { shareSelection() }, wrapWrap().apply { marginEnd = dp(6) })
        selActions.addView(chip("💬 " + getString(R.string.files_to_offline_chat)) { chatSelection() }, wrapWrap().apply { marginEnd = dp(6) })
        selActions.addView(chip("🗑 " + getString(R.string.delete)) { deleteSelection() }, wrapWrap().apply { marginEnd = dp(6) })
        selBar.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(selActions); setPadding(0, dp(4), 0, dp(2)) }, matchWrap())
        top.addView(selBar, matchWrap().apply { topMargin = dp(4) })
        page.addView(top, matchWrap())

        emptyBox = vertical(this, 16).apply { visibility = View.GONE; gravity = Gravity.CENTER_HORIZONTAL }
        page.addView(emptyBox, matchWrap())
        list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@FilesActivity)
            adapter = this@FilesActivity.adapter
            clipToPadding = false
            setPadding(dp(8), 0, dp(8), dp(96))
        }
        page.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        newBtn = mainAction("＋  " + getString(R.string.files_new)) { createNew() }
        page.addView(newBtn, matchWrap().apply { setMargins(dp(16), dp(4), dp(16), dp(10)) })
        setContentView(page)

        roots = buildRoots()
        val wanted = intent.getStringExtra(EXTRA_ROOT) ?: prefs.getString(PREF_ROOT, null)
        root = roots.firstOrNull { it.id == wanted } ?: roots.first()
        rel = intent.getStringExtra(EXTRA_PATH)?.takeIf { root.id == wanted } ?: ""
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { handleBack() }
    }

    @Deprecated("Called where the app is not opted in to predictive back (Android 14 and older)")
    override fun onBackPressed() = handleBack()

    /** Back: leave selection, then clear the search, then go up one folder, then close. */
    private fun handleBack() {
        when {
            selecting -> clearSelection()
            query.isNotEmpty() -> search.setText("")
            rel.isNotEmpty() -> { rel = rel.substringBeforeLast('/', ""); reload() }
            else -> finish()
        }
    }

    override fun onResume() {
        super.onResume()
        roots = buildRoots()
        root = roots.firstOrNull { it.id == root.id } ?: roots.first()
        renderRoots()
        reload()
    }

    private fun buildRoots(): List<FsRoot> {
        val rt = App.server.runtime
        val out = ArrayList<FsRoot>()
        out += FsRoot(FsRoot.SHARED, rt.sharedHostDir(), if (hub.settings.sharedFolder) SharedLayout.GUEST_ROOT else null)
        if (hub.settings.mode == ServerMode.BUILTIN && rt.isInstalled) out += FsRoot(FsRoot.LINUX, rt.guest(GuestSetup.PROJECTS), GuestSetup.PROJECTS)
        out += FsRoot(FsRoot.PHONE, rt.storageRoot(), null)
        out += removableVolumes()
        return out
    }

    /** SD cards / USB drives that are mounted now (Android 11+ gives their folder). */
    private fun removableVolumes(): List<FsRoot> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        return try {
            val sm = getSystemService(StorageManager::class.java) ?: return emptyList()
            sm.storageVolumes.filter { it.isRemovable && it.state == Environment.MEDIA_MOUNTED }.mapNotNull { v ->
                val dir = v.directory ?: return@mapNotNull null
                FsRoot(FsRoot.VOLUME_PREFIX + (v.uuid ?: dir.name), dir, null, v.getDescription(this))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun rootLabel(r: FsRoot) = when {
        r.id == FsRoot.SHARED -> getString(R.string.files_root_shared)
        r.id == FsRoot.LINUX -> getString(R.string.files_root_linux)
        r.id == FsRoot.PHONE -> getString(R.string.files_root_phone)
        else -> r.label ?: getString(R.string.files_root_sd)
    }

    private fun rootGlyph(r: FsRoot) = when (r.id) {
        FsRoot.SHARED -> "📥"
        FsRoot.LINUX -> "🐧"
        FsRoot.PHONE -> "📱"
        else -> "💾"
    }

    private fun renderRoots() {
        rootChips.removeAllViews()
        for (r in roots) {
            val c = chip(rootGlyph(r) + "  " + rootLabel(r)) { switchRoot(r, "") }
            styleChip(c, r.id == root.id)
            rootChips.addView(c, wrapWrap().apply { marginEnd = dp(8) })
        }
        renderQuick()
    }

    /** 2.7: quick-access shortcuts (phone folders, the Armanx folder, the Linux projects). */
    private fun renderQuick() {
        quickChips.removeAllViews()
        val phone = roots.firstOrNull { it.id == FsRoot.PHONE }
        val items = ArrayList<Pair<String, () -> Unit>>()
        if (phone != null) {
            for ((label, path) in listOf(
                R.string.files_q_download to Environment.DIRECTORY_DOWNLOADS,
                R.string.files_q_camera to Environment.DIRECTORY_DCIM + "/Camera",
                R.string.files_q_pictures to Environment.DIRECTORY_PICTURES,
                R.string.files_q_documents to Environment.DIRECTORY_DOCUMENTS,
                R.string.files_q_music to Environment.DIRECTORY_MUSIC,
                R.string.files_q_movies to Environment.DIRECTORY_MOVIES,
            )) items += getString(label) to {
                // DCIM/Camera may not exist on every phone: fall back to DCIM
                val p = if (File(phone.host, path).isDirectory || !path.contains('/')) path else path.substringBefore('/')
                switchRoot(phone, p)
            }
        }
        roots.firstOrNull { it.id == FsRoot.SHARED }?.let { r -> items += getString(R.string.files_q_armanx) to { switchRoot(r, "") } }
        roots.firstOrNull { it.id == FsRoot.LINUX }?.let { r -> items += getString(R.string.files_q_linux) to { switchRoot(r, "") } }
        for ((label, go) in items) {
            quickChips.addView(textView(label, 12.5f, R.color.accent).apply {
                setPadding(dp(10), dp(4), dp(10), dp(4))
                background = rounded(color(R.color.accent_soft), 14)
                isClickable = true; isFocusable = true
                setOnClickListener { go() }
            }, wrapWrap().apply { marginEnd = dp(6) })
        }
    }

    private fun switchRoot(r: FsRoot, path: String) {
        root = r; rel = path
        prefs.edit().putString(PREF_ROOT, r.id).apply()
        clearSelection(render = false)
        search.setText("")
        renderRoots()
        reload()
    }

    private fun dir(): File = PathGuard.resolve(root.host, rel) ?: root.host

    private fun renderCrumbs() {
        crumbs.removeAllViews()
        val parts = PathGuard.breadcrumbs(rootLabel(root), rel)
        parts.forEachIndexed { i, (label, path) ->
            if (i > 0) crumbs.addView(textView("›", 15f, R.color.muted).apply { setPadding(dp(4), 0, dp(4), 0) })
            val last = i == parts.size - 1
            crumbs.addView(textView(label, 14f, if (last) R.color.text else R.color.accent, bold = last).apply {
                setPadding(dp(6), dp(6), dp(6), dp(6))
                if (!last) { isClickable = true; setOnClickListener { rel = path; clearSelection(render = false); search.setText(""); reload() } }
            })
        }
        crumbScroll.post { crumbScroll.fullScroll(View.FOCUS_RIGHT) }
    }

    private fun needsPermission() = root.id != FsRoot.LINUX && !App.server.runtime.sharedFolderAllowed()

    private fun reload(debounce: Boolean = false) {
        renderCrumbs()
        loadJob?.cancel()
        if (needsPermission()) { showPermission(); return }
        val d = dir()
        val q = query.trim()
        val restrictedHere = root.restricted(d)
        loadJob = hub.scope.launch {
            if (debounce) delay(250)
            val items = withContext(Dispatchers.IO) {
                if (root.id == FsRoot.SHARED) App.server.runtime.ensureSharedDirs()
                if (q.isNotEmpty()) FileOps.search(d, q).map { (r, e) -> (if (rel.isEmpty()) r else "$rel/$r") to e }
                else FileOps.sort(FileOps.list(d, showHidden), sortBy, desc).map { (if (rel.isEmpty()) it.name else "$rel/${it.name}") to it }
            }
            rows.clear(); rows.addAll(items)
            selected.retainAll(rows.map { it.first }.toSet())
            @Suppress("NotifyDataSetChanged") adapter.notifyDataSetChanged()
            renderSelection()
            showEmpty(items.isEmpty(), q.isNotEmpty(), restrictedHere)
        }
    }

    private fun showEmpty(empty: Boolean, searching: Boolean, restricted: Boolean = false) {
        emptyBox.removeAllViews()
        emptyBox.visibility = if (empty) View.VISIBLE else View.GONE
        if (empty) emptyBox.addView(emptyState(R.drawable.ill_apk_empty,
            getString(when { restricted -> R.string.files_restricted; searching -> R.string.files_no_results; else -> R.string.files_empty }), null, 120), matchWrap())
    }

    private fun showPermission() {
        rows.clear()
        @Suppress("NotifyDataSetChanged") adapter.notifyDataSetChanged()
        emptyBox.removeAllViews()
        emptyBox.visibility = View.VISIBLE
        val title = getString(if (root.id == FsRoot.SHARED) R.string.files_need_permission else R.string.files_need_permission_phone)
        emptyBox.addView(emptyState(R.drawable.ill_error, title, getString(R.string.files_need_permission_sub), 120), matchWrap())
        emptyBox.addView(mainAction(getString(R.string.files_grant)) { requestAllFiles() }, matchWrap().apply { topMargin = dp(8) })
    }

    // ---------------------------------------------------------------- selection (2.7)

    private fun toggle(path: String) {
        if (!selected.remove(path)) selected += path
        val i = rows.indexOfFirst { it.first == path }
        if (i >= 0) adapter.notifyItemChanged(i)
        renderSelection()
    }

    private fun selectAll() {
        if (selected.size == rows.size) selected.clear() else rows.forEach { selected += it.first }
        @Suppress("NotifyDataSetChanged") adapter.notifyDataSetChanged()
        renderSelection()
    }

    private fun clearSelection(render: Boolean = true) {
        if (selected.isEmpty()) return
        selected.clear()
        if (render) { @Suppress("NotifyDataSetChanged") adapter.notifyDataSetChanged(); renderSelection() }
    }

    private fun renderSelection() {
        val n = selected.size
        selBar.visibility = if (n > 0) View.VISIBLE else View.GONE
        newBtn.visibility = if (n > 0) View.GONE else View.VISIBLE
        val label = resources.getQuantityString(R.plurals.files_selected, n, n)
        selText.text = label
        title = if (n > 0) label else getString(R.string.files_title)
        if (n > 0) pasteBar.visibility = View.GONE else showPasteBar()
    }

    private fun selectedFiles(): List<File> = selected.map { File(root.host, it) }

    private fun clipSelection(move: Boolean) {
        val files = selectedFiles()
        if (files.any { root.restricted(it) }) { info(getString(R.string.files_restricted)); return }
        clip = Clip(root, files, move)
        clearSelection()
        showPasteBar()
    }

    private fun shareSelection() {
        val files = selectedFiles().filter { it.isFile }
        if (files.isEmpty()) { Toast.makeText(this, R.string.files_share_files_only, Toast.LENGTH_LONG).show(); return }
        if (files.size < selected.size) Toast.makeText(this, R.string.files_share_files_only, Toast.LENGTH_SHORT).show()
        FileActions.shareMany(this, files)
    }

    private fun chatSelection() {
        val files = selectedFiles().filter { it.isFile && chatReadable(it) }
        if (files.isEmpty()) { info(getString(R.string.files_chat_none)); return }
        clearSelection()
        OfflineChatActivity.sendFiles(this, files.take(OfflineFiles.MAX_FILES))
    }

    private fun deleteSelection() {
        val files = selectedFiles()
        if (files.any { root.restricted(it) }) { info(getString(R.string.files_restricted)); return }
        val n = files.size
        AlertDialog.Builder(this).setTitle(R.string.delete)
            .setMessage(resources.getQuantityString(R.plurals.files_delete_many_q, n, n))
            .setPositiveButton(R.string.delete) { _, _ ->
                val r = root
                clearSelection()
                runOp { files.forEach { FileOps.delete(r.host, it) } }
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun zipSelection() {
        val files = selectedFiles()
        if (files.isEmpty()) return
        val base = if (files.size == 1) files[0].name.substringBeforeLast('.').ifBlank { files[0].name } else dir().name.ifBlank { "archive" }
        val d = dir()
        if (root.restricted(d)) { info(getString(R.string.files_restricted)); return }
        nameDialog(R.string.files_zip, Transfer.freeName(d, "$base.zip")) { n ->
            val name = if (n.endsWith(".zip", ignoreCase = true)) n else "$n.zip"
            val target = File(d, Transfer.freeName(d, name))
            clearSelection()
            runTransfer(R.string.files_zipping) { progress, cancelled ->
                Transfer.zip(files, target, progress, cancelled)
                null
            }
        }
    }

    private fun info(msg: String) {
        AlertDialog.Builder(this).setMessage(msg).setPositiveButton(R.string.ok, null).show()
    }

    // ---------------------------------------------------------------- actions

    private fun open(path: String, e: FileEntry) {
        if (selecting) { toggle(path); return }
        val f = File(root.host, path)
        if (root.restricted(f)) { info(getString(R.string.files_restricted)); return }
        if (e.isDir) {
            // /root/projects/shared is where Linux shows Download/Armanx/Projects: open that folder instead
            if (root.id == FsRoot.LINUX && path == "shared" && hub.settings.sharedFolder) {
                roots.firstOrNull { it.id == FsRoot.SHARED }?.let { switchRoot(it, SharedLayout.PROJECTS); return }
            }
            if (!PathGuard.isInside(root.host, f)) { Toast.makeText(this, R.string.files_outside, Toast.LENGTH_LONG).show(); return }
            rel = path; search.setText(""); reload(); return
        }
        when (FileKinds.kind(e)) {
            FileKind.APK -> FileActions.installApk(this, f)
            FileKind.CODE, FileKind.TEXT -> openEditor(f)
            FileKind.OTHER -> if (f.length() <= EDITOR_SNIFF && FileKinds.looksLikeText(f)) openEditor(f) else FileActions.openWith(this, f)
            else -> FileActions.openWith(this, f)
        }
    }

    private fun openEditor(f: File) = startActivity(Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_FILE, f.absolutePath))

    /** Text, code, PDF or (2.8) a picture: something the offline chat can take. */
    private fun chatReadable(f: File): Boolean {
        val k = OfflineFiles.kindOf(f.name, null, null)
        return k == OfflineFiles.Kind.TEXT || k == OfflineFiles.Kind.PDF || k == OfflineFiles.Kind.IMAGE ||
            (k == OfflineFiles.Kind.UNSUPPORTED && f.length() <= EDITOR_SNIFF && FileKinds.looksLikeText(f))
    }

    private fun itemMenu(path: String, e: FileEntry) {
        val f = File(root.host, path)
        if (root.restricted(f)) { info(getString(R.string.files_restricted)); return }
        val opts = ArrayList<Pair<String, () -> Unit>>()
        if (!e.isDir) {
            if (FileKinds.kind(e) == FileKind.APK) opts += getString(R.string.files_install) to { FileActions.installApk(this, f) }
            if (FileKinds.kind(e) == FileKind.ARCHIVE && e.ext == "zip") opts += getString(R.string.files_unzip) to { unzip(f) }
            opts += getString(R.string.files_edit) to { openEditor(f) }
            opts += getString(R.string.files_open_with) to { FileActions.openWith(this, f) }
            opts += getString(R.string.share) to { FileActions.share(this, f) }
            if (chatReadable(f)) opts += getString(R.string.files_to_offline_chat) to { OfflineChatActivity.sendFiles(this, listOf(f)) }
        } else {
            opts += getString(R.string.files_terminal_here) to { FileActions.openTerminalHere(this, f) }
            // 2.5: projects made from a template get «اجرای سریع» (build APK / run main.py / serve the site)
            val tpl = ProjectTemplates.detect(f)
            val g = FileActions.guestPathOf(f)
            if (tpl != null && g != null && hub.settings.mode == ServerMode.BUILTIN) opts.add(0, getString(R.string.tpl_quick_run) to { QuickRun.start(this, g, tpl) })
            opts += getString(R.string.review_title) to { reviewFolder(f) }
        }
        opts += getString(R.string.files_select) to { toggle(path) }
        opts += getString(R.string.files_ask_agent) to { FileActions.askAgent(this, f) }
        opts += getString(R.string.rename) to { rename(f) }
        opts += getString(R.string.copy) to { clip = Clip(root, listOf(f), move = false); showPasteBar() }
        opts += getString(R.string.files_move) to { clip = Clip(root, listOf(f), move = true); showPasteBar() }
        opts += getString(R.string.files_zip) to { selected.clear(); selected += path; zipSelection() }
        opts += getString(R.string.files_info) to { showInfo(f, e) }
        opts += getString(R.string.files_copy_path) to { copyToClipboard(FileActions.guestPathOf(f) ?: f.absolutePath) }
        opts += getString(R.string.delete) to { confirmDelete(f, e) }
        AlertDialog.Builder(this).setTitle(e.name).setItems(opts.map { it.first }.toTypedArray()) { _, i -> opts[i].second() }.show()
    }

    /** 2.7: size, place, date; for a folder also how many files and folders it holds (counted in the background). */
    private fun showInfo(f: File, e: FileEntry) {
        val body = textView("", 14f).apply { setPadding(dp(22), dp(10), dp(22), dp(4)); setTextIsSelectable(true) }
        fun fill(extra: String?) {
            val lines = ArrayList<String>()
            lines += getString(R.string.files_info_kind) + ": " + (if (e.isDir) getString(R.string.files_info_folder) else (e.ext.ifEmpty { "—" }).uppercase())
            if (!e.isDir) lines += getString(R.string.files_info_size) + ": " + size(e.size) + " (" + e.size + " B)"
            if (extra != null) lines += extra
            lines += getString(R.string.files_info_modified) + ": " + DateUtils.formatDateTime(this, e.modified,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME)
            lines += getString(R.string.files_info_path) + ":\n\u2066" + f.absolutePath + "\u2069"
            FileActions.guestPathOf(f)?.let { lines += getString(R.string.files_info_linux) + ":\n\u2066" + it + "\u2069" }
            if (e.isLink) lines += "↪ " + (e.linkTarget ?: "")
            body.text = lines.joinToString("\n")
        }
        fill(if (e.isDir) getString(R.string.files_info_counting) else null)
        AlertDialog.Builder(this).setTitle(FileKinds.displayName(e.name)).setView(body).setPositiveButton(R.string.ok, null).show()
        if (e.isDir) hub.scope.launch {
            val t = withContext(Dispatchers.IO) { runCatching { Transfer.measure(listOf(f)) }.getOrNull() }
            if (t != null) fill(getString(R.string.files_info_contents, t.files, (t.dirs - 1).coerceAtLeast(0), size(t.bytes)))
        }
    }

    private fun reviewFolder(f: File) {
        val g = FileActions.guestPathOf(f)
        if (g == null || hub.settings.mode != ServerMode.BUILTIN) { Toast.makeText(this, R.string.files_not_in_linux, Toast.LENGTH_LONG).show(); return }
        startActivity(Intent(this, ReviewActivity::class.java).putExtra(ReviewActivity.EXTRA_DIR, g))
    }

    private fun describeOp(e: Exception): String = when {
        e is Transfer.ZipSlipException -> getString(R.string.files_zip_unsafe, e.entry)
        e is java.util.zip.ZipException -> getString(R.string.files_zip_bad)
        else -> when ((e as? FileOpException)?.kind) {
            FileOpException.Kind.BAD_NAME -> getString(R.string.files_bad_name)
            FileOpException.Kind.EXISTS -> getString(R.string.files_exists)
            FileOpException.Kind.INTO_ITSELF -> getString(R.string.files_into_itself)
            FileOpException.Kind.OUTSIDE_ROOT -> getString(R.string.files_outside)
            FileOpException.Kind.NOT_FOUND -> getString(R.string.files_not_found)
            FileOpException.Kind.CANCELLED -> getString(R.string.files_cancelled)
            else -> getString(R.string.files_failed, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun runOp(op: suspend () -> Unit) {
        hub.scope.launch {
            try {
                withContext(Dispatchers.IO) { op() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AlertDialog.Builder(this@FilesActivity).setTitle(R.string.error_title).setMessage(describeOp(e)).setPositiveButton(R.string.ok, null).show()
            }
            reload()
        }
    }

    /**
     * 2.7: a long operation with a progress dialog (files and bytes, «لغو»). [work] runs on a background thread and may
     * return a message to show at the end.
     */
    private fun runTransfer(titleRes: Int, work: (progress: (Transfer.Progress) -> Unit, cancelled: () -> Boolean) -> String?) {
        val cancel = java.util.concurrent.atomic.AtomicBoolean(false)
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; isIndeterminate = true }
        val line = textView("", 13.5f, R.color.muted).apply { textDirection = View.TEXT_DIRECTION_FIRST_STRONG }
        val current = textView("", 13f, R.color.muted).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
        val box = vertical(this).apply {
            setPadding(dp(22), dp(12), dp(22), dp(4))
            addView(bar, matchWrap()); addView(line, matchWrap().apply { topMargin = dp(8) }); addView(current, matchWrap())
        }
        val dlg = AlertDialog.Builder(this).setTitle(titleRes).setView(box).setCancelable(false)
            .setNegativeButton(R.string.cancel) { _, _ -> cancel.set(true) }.show()
        val onProgress: (Transfer.Progress) -> Unit = { p ->
            runOnUiThread {
                if (p.bytesTotal > 0 || p.filesTotal > 0) {
                    bar.isIndeterminate = false
                    bar.progress = if (p.bytesTotal > 0) (p.bytesDone * 1000 / p.bytesTotal).toInt().coerceIn(0, 1000)
                    else (p.filesDone * 1000 / p.filesTotal.coerceAtLeast(1))
                }
                line.text = getString(R.string.files_progress, p.filesDone, p.filesTotal, size(p.bytesDone), size(p.bytesTotal))
                current.text = FileKinds.displayName(p.current)
            }
        }
        hub.scope.launch {
            var msg: String? = null
            try {
                msg = withContext(Dispatchers.IO) { work(onProgress) { cancel.get() } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                msg = if ((e as? FileOpException)?.kind == FileOpException.Kind.CANCELLED) getString(R.string.files_cancelled) else describeOp(e)
            } finally {
                runCatching { dlg.dismiss() }
            }
            if (msg != null && !isFinishing) info(msg)
            reload()
        }
    }

    /** Asks about a name conflict from the worker thread and waits for the answer. */
    private fun askConflict(name: String, isDir: Boolean): Transfer.Answer {
        val answer = CompletableDeferred<Transfer.Answer>()
        runOnUiThread {
            if (isFinishing) { answer.complete(Transfer.Answer(Transfer.Choice.SKIP, true)); return@runOnUiThread }
            val all = CheckBox(this).apply { text = getString(R.string.files_conflict_all) }
            val box = vertical(this).apply {
                setPadding(dp(22), dp(10), dp(22), 0)
                addView(textView(getString(if (isDir) R.string.files_conflict_dir_q else R.string.files_conflict_q, name), 14.5f), matchWrap())
                addView(all, matchWrap().apply { topMargin = dp(8) })
            }
            AlertDialog.Builder(this).setTitle(R.string.files_conflict_title).setView(box).setCancelable(false)
                .setPositiveButton(if (isDir) R.string.files_conflict_merge else R.string.files_conflict_replace) { _, _ ->
                    answer.complete(Transfer.Answer(Transfer.Choice.REPLACE, all.isChecked)) }
                .setNeutralButton(R.string.files_conflict_keep) { _, _ -> answer.complete(Transfer.Answer(Transfer.Choice.KEEP_BOTH, all.isChecked)) }
                .setNegativeButton(R.string.files_conflict_skip) { _, _ -> answer.complete(Transfer.Answer(Transfer.Choice.SKIP, all.isChecked)) }
                .show()
        }
        return runBlocking { answer.await() }
    }

    private fun nameDialog(titleRes: Int, initial: String, onOk: (String) -> Unit) {
        val e = EditText(this).apply {
            setSingleLine(); setText(initial)
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG_LTR
            val dot = initial.lastIndexOf('.')
            if (initial.isNotEmpty()) setSelection(0, if (dot > 0) dot else initial.length)
        }
        val box = vertical(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(e, matchWrap()) }
        AlertDialog.Builder(this).setTitle(titleRes).setView(box)
            .setPositiveButton(R.string.ok) { _, _ ->
                val n = e.text.toString().trim()
                if (PathGuard.checkName(n) != null) Toast.makeText(this, R.string.files_bad_name, Toast.LENGTH_LONG).show() else onOk(n)
            }
            .setNegativeButton(R.string.cancel, null).show()
        e.requestFocus()
    }

    private fun createNew() {
        if (needsPermission()) { requestAllFiles(); return }
        if (root.restricted(dir())) { info(getString(R.string.files_restricted)); return }
        val items = arrayOf(getString(R.string.files_new_folder), getString(R.string.files_new_file))
        AlertDialog.Builder(this).setTitle(R.string.files_new).setItems(items) { _, i ->
            if (i == 0) nameDialog(R.string.files_new_folder, "") { n -> runOp { FileOps.mkdir(root.host, dir(), n) } }
            else nameDialog(R.string.files_new_file, "") { n ->
                runOp {
                    val f = FileOps.createFile(root.host, dir(), n)
                    withContext(Dispatchers.Main) { openEditor(f) }
                }
            }
        }.show()
    }

    private fun rename(f: File) = nameDialog(R.string.rename, f.name) { n -> runOp { FileOps.rename(root.host, f, n) } }

    private fun confirmDelete(f: File, e: FileEntry) {
        val msg = if (e.isDir) getString(R.string.files_delete_folder_q, e.name) else getString(R.string.files_delete_q, e.name)
        AlertDialog.Builder(this).setTitle(R.string.delete).setMessage(msg)
            .setPositiveButton(R.string.delete) { _, _ -> val r = root; runOp { FileOps.delete(r.host, f) } }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun showPasteBar() {
        val c = clip
        pasteBar.visibility = if (c == null || selecting) View.GONE else View.VISIBLE
        if (c != null) {
            val what = if (c.files.size == 1) c.files[0].name else resources.getQuantityString(R.plurals.files_items, c.files.size, c.files.size)
            pasteText.text = getString(if (c.move) R.string.files_move_pending else R.string.files_copy_pending, what)
        }
    }

    private fun paste() {
        val c = clip ?: return
        val destRoot = root; val destDir = dir()
        if (destRoot.restricted(destDir)) { info(getString(R.string.files_restricted)); return }
        if (needsPermission()) { requestAllFiles(); return }
        clip = null; showPasteBar()
        runTransfer(if (c.move) R.string.files_moving else R.string.files_copying) { progress, cancelled ->
            val r = Transfer.run(c.files, c.root.host, destRoot.host, destDir, c.move, ::askConflict, progress, cancelled)
            if (r.skipped > 0) getString(R.string.files_done_skipped, r.skipped) else null
        }
    }

    private fun unzip(f: File) {
        val d = f.parentFile ?: return
        val folder = File(d, Transfer.freeName(d, f.name.substringBeforeLast('.').ifBlank { "unzipped" }))
        runTransfer(R.string.files_unzipping) { progress, cancelled ->
            try {
                Transfer.unzip(f, folder, ::askConflict, progress, cancelled)
                null
            } catch (e: Exception) {
                // never leave a half-extracted folder behind
                if (folder.exists()) runCatching { Transfer.deleteTree(folder) }
                throw e
            }
        }
    }

    private fun chooseSort() {
        val labels = arrayOf(getString(R.string.files_sort_name), getString(R.string.files_sort_date), getString(R.string.files_sort_size),
            getString(R.string.files_sort_type), getString(if (desc) R.string.files_sort_asc else R.string.files_sort_desc))
        AlertDialog.Builder(this).setTitle(R.string.files_sort).setItems(labels) { _, i ->
            if (i == 4) desc = !desc else sortBy = SortBy.entries[i]
            prefs.edit().putString(PREF_SORT, sortBy.key).putBoolean(PREF_DESC, desc).apply()
            reload()
        }.show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, R.string.files_terminal_here)
        menu.add(0, 2, 0, R.string.review_title)
        menu.add(0, 3, 0, R.string.files_show_hidden).isCheckable = true
        menu.add(0, 4, 0, R.string.refresh)
        menu.add(0, 5, 0, R.string.files_select_all)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(3)?.isChecked = showHidden
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> FileActions.openTerminalHere(this, dir())
            2 -> reviewFolder(dir())
            3 -> { showHidden = !showHidden; prefs.edit().putBoolean(PREF_HIDDEN, showHidden).apply(); reload() }
            4 -> reload()
            5 -> selectAll()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    // ---------------------------------------------------------------- list

    private fun sub(path: String, e: FileEntry): String {
        if (root.restricted(File(root.host, path))) return getString(R.string.files_restricted_short)
        val parts = ArrayList<String>()
        if (!e.isDir) parts += size(e.size)
        if (e.modified > 0) parts += DateUtils.formatDateTime(this, e.modified,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME)
        if (e.isLink) parts += "↪ " + (e.linkTarget ?: "")
        return parts.joinToString(" · ")
    }

    private fun badgeColors(k: FileKind): IntArray = when (k) {
        FileKind.FOLDER -> ToolsActivity.TILE_AMBER
        FileKind.CODE -> ToolsActivity.TILE_VIOLET
        FileKind.TEXT -> ToolsActivity.TILE_SLATE
        FileKind.APK -> ToolsActivity.TILE_TEAL
        FileKind.IMAGE, FileKind.VIDEO -> ToolsActivity.TILE_PINK
        FileKind.ARCHIVE -> ToolsActivity.TILE_INDIGO
        FileKind.AUDIO -> ToolsActivity.TILE_ROSE
        FileKind.PDF -> ToolsActivity.TILE_ROSE
        FileKind.OTHER -> ToolsActivity.TILE_CYAN
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val row = horizontal(this@FilesActivity).apply {
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(dp(4), dp(3), dp(4), dp(3)) }
                setPadding(dp(10), dp(10), dp(6), dp(10))
                isClickable = true; isFocusable = true
            }
            val badge = textView("", 14f, bold = true).apply {
                gravity = Gravity.CENTER; setTextColor(android.graphics.Color.WHITE); tag = "badge"
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            row.addView(badge, LinearLayout.LayoutParams(dp(42), dp(42)))
            val texts = vertical(this@FilesActivity).apply { setPadding(dp(12), 0, dp(4), 0) }
            // one edge for every row (Latin and Persian names alike), next to the icon
            texts.addView(textView("", 15f).apply {
                tag = "name"; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE; textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }, matchWrap())
            texts.addView(hint("").apply {
                tag = "sub"; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }, matchWrap())
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(textView("⋮", 20f, R.color.muted).apply {
                tag = "more"; gravity = Gravity.CENTER; setPadding(dp(12), dp(4), dp(12), dp(4))
                isClickable = true; contentDescription = getString(R.string.files_more)
            }, wrapWrap())
            return object : RecyclerView.ViewHolder(row) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val (path, e) = rows[position]
            val v = holder.itemView
            val k = FileKinds.kind(e)
            val locked = root.restricted(File(root.host, path))
            val isSel = path in selected
            v.background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)),
                rounded(color(if (isSel) R.color.user_bubble else R.color.surface), 18, if (isSel) color(R.color.accent) else null), null)
            v.findViewWithTag<TextView>("badge").apply {
                text = when { isSel -> "✓"; locked -> "🔒"; else -> FileKinds.glyph(k) }
                textSize = if (k == FileKind.CODE && !isSel && !locked) 12f else 17f
                background = gradient(14, android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                    if (isSel) ToolsActivity.TILE_VIOLET else badgeColors(k))
            }
            val name = v.findViewWithTag<TextView>("name")
            // search results show where they are
            name.text = FileKinds.displayName(if (query.isNotBlank()) path.removePrefix("$rel/").let { if (rel.isEmpty()) path else it } else e.name)
            val s = sub(path, e)
            v.findViewWithTag<TextView>("sub").text = s
            v.contentDescription = (if (isSel) getString(R.string.files_selected_mark) + getString(R.string.list_sep) else "") + e.name + getString(R.string.list_sep) + s
            v.setOnClickListener { open(path, e) }
            v.setOnLongClickListener { if (!locked) toggle(path) else info(getString(R.string.files_restricted)); true }
            v.findViewWithTag<TextView>("more").setOnClickListener { itemMenu(path, e) }
        }
    }

    companion object {
        const val EXTRA_ROOT = "root"
        const val EXTRA_PATH = "path"
        private const val PREF_ROOT = "files_root"
        private const val PREF_HIDDEN = "files_hidden"
        private const val PREF_SORT = "files_sort"
        private const val PREF_DESC = "files_desc"
        private const val EDITOR_SNIFF = 4L * 1024 * 1024
    }
}
