package com.ayar.agent.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.files.PdfText
import com.ayar.agent.files.PhoneFileSearch
import com.ayar.agent.runtime.Memory
import com.ayar.agent.runtime.Toolkit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 2.9 «حافظه»: the shared long-term memory every model uses (offline Qwen/Gemma and online OpenCode models). View,
 * search, add, edit, pin and delete memories; edit the profile; the auto-remember and use-in-chat switches; export /
 * import (zip or json) and clear all. Everything goes through `armanx-mem` inside the built-in Linux, so the app and the
 * agents always see the same store.
 */
class MemoryActivity : BaseActivity() {
    private val tk get() = App.server.toolkit
    private lateinit var list: LinearLayout
    private lateinit var statsLine: TextView
    private lateinit var search: EditText
    private var items: List<Memory.Item> = emptyList()
    private lateinit var tasteBox: LinearLayout
    private lateinit var fileSearchBox: LinearLayout
    private var kindFilter: String? = null
    private var oldOnly = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.mem_title)
        val root = vertical(this, 20)
        setContentView(ScrollView(this).apply { addView(root) })
        if (!tk.memoryReady()) {
            root.addView(note(getString(R.string.mem_not_installed)), matchWrap())
            root.addView(mainAction(getString(R.string.tk_title)) { startActivity(Intent(this, ToolkitActivity::class.java)); finish() }, matchWrap())
            return
        }
        root.addView(textView(getString(R.string.mem_intro), 14.5f), matchWrap())
        root.addView(hint(getString(R.string.mem_privacy)), matchWrap().apply { topMargin = dp(6) })
        statsLine = hint("…")
        root.addView(statsLine, matchWrap().apply { topMargin = dp(6) })

        root.addView(switchRow(getString(R.string.mem_use), getString(R.string.mem_use_sub), hub.settings.memoryUse) { hub.settings.memoryUse = it }, matchWrap())
        root.addView(divider(0), matchWrap())
        root.addView(switchRow(getString(R.string.mem_auto), getString(R.string.mem_auto_sub), hub.settings.memoryAuto) { hub.settings.memoryAuto = it }, matchWrap())

        // 5.24 «جست‌وجوی فایل‌های من»: off by default; only folders the user picks are indexed, on the phone.
        root.addView(sectionTitle(getString(R.string.fs_title)))
        root.addView(hint(getString(R.string.fs_sub)), matchWrap())
        root.addView(switchRow(getString(R.string.fs_on), getString(R.string.fs_on_sub), hub.settings.fileSearch) {
            hub.settings.fileSearch = it; renderFileSearch()
        }, matchWrap())
        fileSearchBox = vertical(this)
        root.addView(fileSearchBox, matchWrap())
        renderFileSearch()

        // 5.12 taste profile cards: Nova fills them from chats, the user fixes them here (manual wins).
        root.addView(sectionTitle(getString(R.string.mem_taste)))
        root.addView(hint(getString(R.string.mem_taste_sub)), matchWrap())
        tasteBox = vertical(this)
        root.addView(tasteBox, matchWrap())
        renderTaste()

        val row1 = horizontal(this)
        row1.addView(smallButton(getString(R.string.mem_profile)) { editProfile() })
        row1.addView(smallButton(getString(R.string.mem_add)) { editItem(null) })
        row1.addView(smallButton(getString(R.string.mem_index)) { indexPath() })
        root.addView(row1, matchWrap().apply { topMargin = dp(6) })

        search = EditText(this).apply {
            hint = getString(R.string.mem_search_hint); setSingleLine(); imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, _, _ -> load(); true }
        }
        // 5.12 filters: by kind, and old ones only; plus controlled forgetting of old low-confidence items.
        val filters = horizontal(this)
        filters.addView(smallButton(getString(R.string.mem_filter_all)) { kindFilter = null; oldOnly = false; load() })
        for (k in Memory.KINDS) filters.addView(smallButton(kindLabel(k)) { kindFilter = k; oldOnly = false; load() })
        filters.addView(smallButton(getString(R.string.mem_filter_old)) { oldOnly = true; load() })
        root.addView(filters, matchWrap().apply { topMargin = dp(8) })
        root.addView(smallButton(getString(R.string.mem_prune)) { prune() }.apply { setTextColor(color(R.color.error_text)) }, wrapWrap())

        val sr = horizontal(this)
        sr.addView(search, LinearLayout.LayoutParams(0, -2, 1f))
        sr.addView(smallButton(getString(R.string.mem_search)) { load() })
        root.addView(sr, matchWrap().apply { topMargin = dp(8) })
        list = vertical(this)
        root.addView(list, matchWrap())

        root.addView(sectionTitle(getString(R.string.mem_backup)))
        val row2 = horizontal(this)
        row2.addView(smallButton(getString(R.string.mem_export)) { exportPick() })
        row2.addView(smallButton(getString(R.string.mem_import)) { importPick() })
        root.addView(row2, matchWrap())
        root.addView(smallButton(getString(R.string.mem_clear)) { clearAll() }.apply { setTextColor(color(R.color.error_text)) }, wrapWrap())
        load()
    }

    private fun run(cmd: String, after: (String?) -> Unit) {
        hub.scope.launch {
            val out = withContext(Dispatchers.IO) { tk.runTool(cmd) }
            if (!isFinishing && !isDestroyed) after(out)
        }
    }

    private fun load() {
        if (!::list.isInitialized) return
        list.removeAllViews()
        list.addView(hint(getString(R.string.mem_loading)), matchWrap())
        val q = search.text.toString().trim()
        run(Memory.listCommand(q.ifBlank { null }, kindFilter)) { out ->
            var all = Memory.items(Memory.jsonOf(out)?.optJSONArray("items"))
            if (oldOnly) {
                val cutoff = System.currentTimeMillis() / 1000 - 180L * 86400
                all = all.filter { (if (it.lastUsed > 0) it.lastUsed else it.updated) in 1 until cutoff }
            }
            items = all
            render(out == null)
        }
        renderTaste()
        run(Memory.STATS_COMMAND) { out ->
            val o = Memory.jsonOf(out) ?: return@run
            statsLine.text = getString(R.string.mem_stats, o.optInt("items"), o.optInt("summaries"), o.optInt("files"),
                if (o.optBoolean("vector_search")) getString(R.string.mem_mode_vector, o.optString("embedding_model")) else getString(R.string.mem_mode_keyword))
        }
    }

    private fun kindLabel(k: String) = getString(when (k) {
        "fact" -> R.string.mem_kind_fact; "preference" -> R.string.mem_kind_pref; "project" -> R.string.mem_kind_project
        "event" -> R.string.mem_kind_event; else -> R.string.mem_kind_note
    })

    private fun render(failed: Boolean) {
        list.removeAllViews()
        if (failed) { list.addView(textView(getString(R.string.mem_failed), 13.5f, R.color.error_text), matchWrap()); return }
        if (items.isEmpty()) { list.addView(hint(getString(R.string.mem_empty)), matchWrap()); return }
        for (it in items) {
            val sub = kindLabel(it.kind) + " · " + getString(R.string.mem_confidence, (it.confidence * 100).toInt()) +
                (if (it.muted) " · " + getString(R.string.mem_muted) else "") +
                (if (it.source.isNotBlank()) " · " + it.source else "")
            list.addView(listRow(it.text, sub, if (it.pinned) "📌" else null) { editItem(it) }, matchWrap())
        }
    }

    private fun field(text: String, lines: Int): EditText = EditText(this).apply {
        setText(text); minLines = lines; gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    }

    /** Add (item = null) or edit one memory: text, kind, pin, delete. */
    private fun editItem(item: Memory.Item?) {
        val box = vertical(this, 20)
        val e = field(item?.text.orEmpty(), 3)
        box.addView(e, matchWrap())
        var kind = item?.kind ?: "fact"
        box.addView(choiceRow(getString(R.string.mem_kind), Memory.KINDS.map { kindLabel(it) to it }, kind) { kind = it }, matchWrap())
        val b = AlertDialog.Builder(this).setTitle(if (item == null) R.string.mem_add else R.string.mem_edit).setView(box)
            .setPositiveButton(R.string.save) { _, _ ->
                val t = e.text.toString().trim()
                if (t.isEmpty()) return@setPositiveButton
                if (Memory.looksSecret(t)) { Toast.makeText(this, R.string.mem_secret, Toast.LENGTH_LONG).show(); return@setPositiveButton }
                run(if (item == null) Memory.addCommand(t, kind) else Memory.editCommand(item.id, t, kind)) { out ->
                    if (Memory.jsonOf(out)?.optBoolean("duplicate") == true) Toast.makeText(this, R.string.mem_duplicate, Toast.LENGTH_SHORT).show()
                    load()
                }
            }.setNegativeButton(R.string.cancel, null)
        if (item != null) {
            b.setNeutralButton(R.string.more) { _, _ ->
                AlertDialog.Builder(this).setItems(arrayOf(getString(if (item.pinned) R.string.mem_unpin else R.string.mem_pin),
                    getString(if (item.muted) R.string.mem_unmute else R.string.mem_mute), getString(R.string.delete))) { _, i ->
                    if (i == 0) run(Memory.pinCommand(item.id, !item.pinned)) { load() }
                    else if (i == 1) run(Memory.muteCommand(item.id, !item.muted)) { load() }
                    else AlertDialog.Builder(this).setMessage(R.string.mem_delete_q)
                        .setPositiveButton(R.string.delete) { _, _ -> run(Memory.forgetCommand(listOf(item.id))) { load() } }
                        .setNegativeButton(R.string.cancel, null).show()
                }.show()
            }
        }
        b.show()
    }

    /** profile.md, edited in place (read straight from the Linux files; the CLI creates it on first use). */
    private fun editProfile() {
        val f = tk.guestFile(Memory.PROFILE)
        val text = runCatching { if (f.isFile) f.readText() else "" }.getOrDefault("")
        val box = vertical(this, 20)
        box.addView(hint(getString(R.string.mem_profile_sub)), matchWrap())
        val e = field(text, 8)
        box.addView(e, matchWrap())
        AlertDialog.Builder(this).setTitle(R.string.mem_profile).setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton(R.string.save) { _, _ ->
                runCatching { f.parentFile?.mkdirs(); f.writeText(e.text.toString().trimEnd() + "\n") }
                    .onSuccess { App.server.llm.registerInOpenCode(); Toast.makeText(this, R.string.mem_saved, Toast.LENGTH_SHORT).show() }
                    .onFailure { Toast.makeText(this, R.string.mem_failed, Toast.LENGTH_LONG).show() }
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun tasteLabel(sec: String) = getString(when (sec) {
        "tone" -> R.string.mem_taste_tone; "format" -> R.string.mem_taste_format; "interests" -> R.string.mem_taste_interests
        "projects" -> R.string.mem_taste_projects; else -> R.string.mem_taste_dislikes
    })

    /** 5.12: one card per taste section, read straight from profile.md; tapping edits that section only. */
    private fun renderTaste() {
        if (!::tasteBox.isInitialized) return
        val f = tk.guestFile(Memory.PROFILE)
        val profile = runCatching { if (f.isFile) f.readText() else "" }.getOrDefault("")
        val taste = Memory.parseTaste(profile)
        tasteBox.removeAllViews()
        for (sec in Memory.TASTE_SECTIONS) {
            val lines = taste[sec].orEmpty()
            tasteBox.addView(listRow(tasteLabel(sec), if (lines.isEmpty()) getString(R.string.mem_taste_empty) else lines.joinToString(" · "), null) {
                editTaste(sec, profile, taste)
            }, matchWrap())
        }
    }

    private fun editTaste(sec: String, profile: String, taste: Map<String, List<String>>) {
        val box = vertical(this, 20)
        box.addView(hint(getString(R.string.mem_taste_hint)), matchWrap())
        val e = field(taste[sec].orEmpty().joinToString("\n"), 4)
        box.addView(e, matchWrap())
        AlertDialog.Builder(this).setTitle(tasteLabel(sec)).setView(box)
            .setPositiveButton(R.string.save) { _, _ ->
                val next = taste.toMutableMap()
                next[sec] = e.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
                val f = tk.guestFile(Memory.PROFILE)
                runCatching { f.parentFile?.mkdirs(); f.writeText(Memory.renderProfile(profile, next)) }
                    .onSuccess { App.server.llm.registerInOpenCode(); Toast.makeText(this, R.string.mem_saved, Toast.LENGTH_SHORT).show(); renderTaste() }
                    .onFailure { Toast.makeText(this, R.string.mem_failed, Toast.LENGTH_LONG).show() }
            }.setNegativeButton(R.string.cancel, null).show()
    }

    /** 5.12 controlled forgetting: list old low-confidence items first, delete only after confirmation. */
    private fun prune() {
        run(Memory.pruneCommand()) { out ->
            val found = Memory.items(Memory.jsonOf(out)?.optJSONArray("items"))
            if (found.isEmpty()) { Toast.makeText(this, R.string.mem_prune_none, Toast.LENGTH_SHORT).show(); return@run }
            AlertDialog.Builder(this).setTitle(R.string.mem_prune)
                .setMessage(getString(R.string.mem_prune_q, found.size) + "\n\n" + found.take(10).joinToString("\n") { "• " + it.text })
                .setPositiveButton(R.string.delete) { _, _ -> run(Memory.pruneCommand(yes = true)) { load() } }
                .setNegativeButton(R.string.cancel, null).show()
        }
    }

    /** 5.24: allowed folders and the index controls; nothing is indexed until the user picks a folder. */
    private fun renderFileSearch() {
        if (!::fileSearchBox.isInitialized) return
        fileSearchBox.removeAllViews()
        val folders = hub.settings.fileSearchFolders
        if (folders.isEmpty()) fileSearchBox.addView(hint(getString(R.string.fs_none)), matchWrap())
        else folders.forEach { u ->
            fileSearchBox.addView(listRow(folderLabel(android.net.Uri.parse(u)), null, null) {
                AlertDialog.Builder(this).setTitle(R.string.fs_remove_q)
                    .setPositiveButton(R.string.delete) { _, _ ->
                        hub.settings.fileSearchFolders = hub.settings.fileSearchFolders - u
                        runCatching { contentResolver.releasePersistableUriPermission(
                            android.net.Uri.parse(u), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                        renderFileSearch()
                    }.setNegativeButton(R.string.cancel, null).show()
            }, matchWrap())
        }
        val row = horizontal(this)
        row.addView(smallButton(getString(R.string.fs_pick)) { pickFolder() })
        row.addView(smallButton(getString(R.string.fs_index_now)) { indexPhoneFiles() })
        row.addView(smallButton(getString(R.string.fs_clear)) { clearPhoneIndex() })
        fileSearchBox.addView(row, matchWrap().apply { topMargin = dp(6) })
    }

    private fun folderLabel(uri: android.net.Uri): String =
        android.provider.DocumentsContract.getTreeDocumentId(uri).substringAfterLast(':').ifBlank { uri.lastPathSegment ?: "files" }

    private fun pickFolder() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        runCatching { @Suppress("DEPRECATION") startActivityForResult(i, REQ_FOLDER) }
    }

    /** 5.24: wipe only the phone-file chunks (phone://), never the memories themselves. */
    private fun clearPhoneIndex() {
        AlertDialog.Builder(this).setTitle(R.string.fs_clear).setMessage(R.string.fs_clear_q)
            .setPositiveButton(R.string.delete) { _, _ ->
                run(Memory.unindexCommand(PhoneFileSearch.PREFIX)) {
                    Toast.makeText(this, R.string.fs_cleared, Toast.LENGTH_LONG).show(); load()
                }
            }.setNegativeButton(R.string.cancel, null).show()
    }

    /**
     * 5.24 indexing: walk only the folders the user allowed, extract text (documents, PDF text, Persian
     * OCR of screenshots/images when the OCR toolkit is installed) and put short chunks in the existing
     * memory index. Caps on files, size and time; everything stays on the phone.
     */
    private fun indexPhoneFiles() {
        val folders = hub.settings.fileSearchFolders
        if (!hub.settings.fileSearch || folders.isEmpty()) {
            Toast.makeText(this, R.string.fs_need_folder, Toast.LENGTH_LONG).show(); return
        }
        Toast.makeText(this, R.string.mem_indexing, Toast.LENGTH_LONG).show()
        hub.scope.launch {
            var done = 0; var skipped = 0; var ocrMissing = 0; var seen = 0
            val deadline = System.currentTimeMillis() + PhoneFileSearch.MAX_SECONDS * 1000L
            withContext(Dispatchers.IO) {
                for (u in folders) {
                    if (!PhoneFileSearch.allowed(hub.settings.fileSearch, folders, u)) continue
                    val tree = android.net.Uri.parse(u)
                    val label = folderLabel(tree)
                    val stack = ArrayDeque<Pair<String, Int>>()
                    stack.add(android.provider.DocumentsContract.getTreeDocumentId(tree) to 0)
                    while (stack.isNotEmpty() && seen < PhoneFileSearch.MAX_FILES &&
                        System.currentTimeMillis() < deadline) {
                        val (docId, depth) = stack.removeLast()
                        val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
                        val cur = runCatching {
                            contentResolver.query(children, arrayOf(
                                android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                                android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                                android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE,
                                android.provider.DocumentsContract.Document.COLUMN_SIZE), null, null, null)
                        }.getOrNull() ?: continue
                        cur.use { c ->
                            while (c.moveToNext() && seen < PhoneFileSearch.MAX_FILES &&
                                System.currentTimeMillis() < deadline) {
                                val id = c.getString(0) ?: continue
                                val name = c.getString(1) ?: continue
                                val mime = c.getString(2)
                                val size = if (c.isNull(3)) -1L else c.getLong(3)
                                if (mime == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) {
                                    if (depth < PhoneFileSearch.MAX_DEPTH) stack.add(id to depth + 1)
                                    continue
                                }
                                val kind = PhoneFileSearch.kindOf(name, mime)
                                if (kind == PhoneFileSearch.Kind.SKIP || !PhoneFileSearch.withinCaps(
                                        if (size > 0) size else 1, seen)) { skipped++; continue }
                                seen++
                                val uri = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, id)
                                val bytes = runCatching {
                                    contentResolver.openInputStream(uri)?.use { it.readBytes() }
                                }.getOrNull()
                                if (bytes == null || bytes.size > PhoneFileSearch.MAX_BYTES) { skipped++; continue }
                                val text = when (kind) {
                                    PhoneFileSearch.Kind.TEXT -> String(bytes, Charsets.UTF_8)
                                    PhoneFileSearch.Kind.PDF -> PdfText.extract(bytes).text
                                    PhoneFileSearch.Kind.IMAGE -> {
                                        val tmp = tk.guestFile("/tmp/nova-fs-ocr")
                                        runCatching { tmp.parentFile?.mkdirs(); tmp.writeBytes(bytes) }
                                        val out = tk.runTool("timeout 120 armanx-ocr '/tmp/nova-fs-ocr' fas+eng 2>/dev/null")
                                        tmp.delete()
                                        if (out.isNullOrBlank()) { ocrMissing++; "" } else out
                                    }
                                    PhoneFileSearch.Kind.SKIP -> ""
                                }.take(PhoneFileSearch.MAX_TEXT_CHARS)
                                if (text.isBlank()) { skipped++; continue }
                                val tmp = tk.guestFile("/tmp/nova-fs-text.txt")
                                runCatching { tmp.parentFile?.mkdirs(); tmp.writeText(text) }
                                val out = tk.runTool(Memory.indexTextCommand(
                                    PhoneFileSearch.displayPath(label, name), "/tmp/nova-fs-text.txt"))
                                tmp.delete()
                                if (Memory.jsonOf(out)?.has("chunks") == true) done++ else skipped++
                            }
                        }
                    }
                }
            }
            if (!isFinishing && !isDestroyed) {
                Toast.makeText(this@MemoryActivity, getString(R.string.fs_done, done, skipped, ocrMissing),
                    Toast.LENGTH_LONG).show()
                load()
            }
        }
    }

    /** Index a Linux file or folder (text, code, PDF with poppler, docx with pandoc) for search. */
    private fun indexPath() {
        val e = EditText(this).apply { setText(DEFAULT_IMPORT_DIR); setSingleLine(); textDirection = android.view.View.TEXT_DIRECTION_LTR }
        val box = vertical(this, 20)
        box.addView(hint(getString(R.string.mem_index_sub)), matchWrap())
        box.addView(e, matchWrap())
        AlertDialog.Builder(this).setTitle(R.string.mem_index).setView(box)
            .setPositiveButton(R.string.mem_index_go) { _, _ ->
                Toast.makeText(this, R.string.mem_indexing, Toast.LENGTH_LONG).show()
                run(Memory.indexCommand(e.text.toString().trim())) { out ->
                    val o = Memory.jsonOf(out)
                    Toast.makeText(this, if (o == null || o.has("error")) getString(R.string.mem_failed)
                        else resources.getQuantityString(R.plurals.mem_indexed, o.optJSONArray("indexed")?.length() ?: 0, o.optJSONArray("indexed")?.length() ?: 0), Toast.LENGTH_LONG).show()
                    load()
                }
            }.setNegativeButton(R.string.cancel, null).show()
    }

    // ---------------------------------------------------------------- backup

    private fun exportPick() {
        val name = "armanx-memory-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date()) + ".zip"
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip").putExtra(Intent.EXTRA_TITLE, name)
        runCatching { @Suppress("DEPRECATION") startActivityForResult(i, REQ_EXPORT) }
    }

    private fun importPick() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/json", "application/octet-stream"))
        runCatching { @Suppress("DEPRECATION") startActivityForResult(i, REQ_IMPORT) }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        if (requestCode == REQ_FOLDER) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            hub.settings.fileSearchFolders = hub.settings.fileSearchFolders + uri.toString()
            hub.settings.fileSearch = true
            renderFileSearch()
            indexPhoneFiles()
            return
        }
        when (requestCode) {
            REQ_EXPORT -> run(Memory.exportCommand(TMP_ZIP)) { out ->
                val ok = Memory.jsonOf(out)?.has("path") == true && runCatching {
                    contentResolver.openOutputStream(uri)?.use { o -> tk.guestFile(TMP_ZIP).inputStream().use { it.copyTo(o) } }
                }.isSuccess
                tk.guestFile(TMP_ZIP).delete()
                Toast.makeText(this, if (ok) R.string.mem_exported else R.string.mem_failed, Toast.LENGTH_LONG).show()
            }
            REQ_IMPORT -> {
                // zip or json is told by the first byte ("PK" / "{"), not by the name (content URIs often have none)
                val copied = runCatching {
                    tk.guestFile(TMP_ZIP).apply { parentFile?.mkdirs() }.outputStream().use { o -> contentResolver.openInputStream(uri)?.use { it.copyTo(o) } }
                }.isSuccess
                val first = runCatching { tk.guestFile(TMP_ZIP).inputStream().use { it.read() } }.getOrDefault(-1)
                val tmp = if (first == '{'.code || first == 0xEF) TMP_JSON.also { tk.guestFile(TMP_ZIP).renameTo(tk.guestFile(it)) } else TMP_ZIP
                if (!copied) { Toast.makeText(this, R.string.mem_failed, Toast.LENGTH_LONG).show(); return }
                AlertDialog.Builder(this).setTitle(R.string.mem_import).setMessage(R.string.mem_import_q)
                    .setPositiveButton(R.string.mem_import_merge) { _, _ -> doImport(tmp, false) }
                    .setNeutralButton(R.string.mem_import_replace) { _, _ -> doImport(tmp, true) }
                    .setNegativeButton(R.string.cancel) { _, _ -> tk.guestFile(tmp).delete() }.show()
            }
        }
    }

    private fun doImport(tmp: String, replace: Boolean) {
        run(Memory.importCommand(tmp, replace)) { out ->
            val o = Memory.jsonOf(out)
            tk.guestFile(tmp).delete()
            Toast.makeText(this, if (o == null || o.has("error")) getString(R.string.mem_failed)
                else resources.getQuantityString(R.plurals.mem_imported, o.optInt("added"), o.optInt("added"), o.optInt("duplicates")), Toast.LENGTH_LONG).show()
            load()
        }
    }

    private fun clearAll() {
        AlertDialog.Builder(this).setTitle(R.string.mem_clear).setMessage(R.string.mem_clear_q)
            .setPositiveButton(R.string.mem_clear_yes) { _, _ ->
                AlertDialog.Builder(this).setMessage(R.string.mem_clear_q2)
                    .setPositiveButton(R.string.delete) { _, _ -> run(Memory.CLEAR_COMMAND) { load() } }
                    .setNegativeButton(R.string.cancel, null).show()
            }.setNegativeButton(R.string.cancel, null).show()
    }

    companion object {
        private const val REQ_FOLDER = 43
        private const val REQ_EXPORT = 41
        private const val REQ_IMPORT = 42
        private const val TMP_ZIP = "/tmp/armanx-memory-transfer.zip"
        private const val TMP_JSON = "/tmp/armanx-memory-transfer.json"
        @Suppress("unused") private val ITEM = Toolkit.MEMORY
    }
}

/** 3.5.3: a Linux path, never translated. */
private const val DEFAULT_IMPORT_DIR = "/root/armanx/"
