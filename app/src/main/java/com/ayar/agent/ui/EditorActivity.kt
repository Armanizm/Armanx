package com.ayar.agent.ui

import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.ayar.agent.R
import com.ayar.agent.files.EditorLimits
import com.ayar.agent.files.FileKinds
import com.ayar.agent.files.FindReplace
import com.ayar.agent.files.Syntax
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 2.4 text/code editor of the file manager: line numbers, syntax colours, undo/redo, find/replace, go to line,
 * wrap on/off, Persian lines right-to-left. Files over 1 MB open read-only, over 4 MB or binary files are not opened
 * (offer another app). CRLF files keep their line endings when saved.
 */
class EditorActivity : BaseActivity() {
    private lateinit var file: File
    private lateinit var editor: CodeEditor
    private lateinit var status: TextView
    private lateinit var findBar: LinearLayout
    private lateinit var findField: EditText
    private lateinit var replaceField: EditText
    private lateinit var matchCase: CheckBox
    private lateinit var regex: CheckBox
    private var readOnly = false
    private var crlf = false
    private var dirty = false
    private var wrap = true
    private var loaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        file = File(intent.getStringExtra(EXTRA_FILE) ?: run { finish(); return })
        title = file.name
        val root = vertical(this)

        findBar = vertical(this, 8).apply { visibility = View.GONE; setBackgroundColor(color(R.color.surface)) }
        val r1 = horizontal(this)
        findField = field(getString(R.string.ed_find))
        r1.addView(findField, LinearLayout.LayoutParams(0, -2, 1f))
        r1.addView(smallButton("↑") { find(forward = false) }.apply { contentDescription = getString(R.string.ed_prev) })
        r1.addView(smallButton("↓") { find(forward = true) }.apply { contentDescription = getString(R.string.ed_next) })
        r1.addView(smallButton("✕") { findBar.visibility = View.GONE }.apply { contentDescription = getString(R.string.close) })
        findBar.addView(r1, matchWrap())
        val r2 = horizontal(this)
        replaceField = field(getString(R.string.ed_replace_with))
        r2.addView(replaceField, LinearLayout.LayoutParams(0, -2, 1f))
        r2.addView(smallButton(getString(R.string.ed_replace)) { replaceOne() })
        r2.addView(smallButton(getString(R.string.ed_replace_all)) { replaceAll() })
        findBar.addView(r2, matchWrap())
        val r3 = horizontal(this)
        matchCase = CheckBox(this).apply { text = getString(R.string.ed_match_case) }
        regex = CheckBox(this).apply { text = getString(R.string.ed_regex) }
        r3.addView(matchCase); r3.addView(regex)
        findBar.addView(r3, matchWrap())
        root.addView(findBar, matchWrap())

        editor = CodeEditor(this, CodeEditor.palette(this)).apply {
            setTextColor(color(R.color.text))
            setBackgroundColor(color(R.color.bg))
            setPadding(paddingLeft, dp(8), dp(10), dp(24))
            onEdited = { if (!dirty) { dirty = true; updateTitle() }; updateStatus() }
            onCaret = { updateStatus() }
        }
        root.addView(editor, LinearLayout.LayoutParams(-1, 0, 1f))
        status = textView("", 12f, R.color.muted).apply {
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setBackgroundColor(color(R.color.surface))
        }
        root.addView(status, matchWrap())
        setContentView(root)
        open()
    }

    private fun field(hintText: String) = EditText(this).apply {
        hint = hintText; setSingleLine(); textSize = 14f
        typeface = android.graphics.Typeface.MONOSPACE
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG_LTR
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }

    private fun open() {
        hub.scope.launch {
            val (decision, text) = withContext(Dispatchers.IO) {
                if (!file.isFile) return@withContext EditorLimits.Decision.BINARY to null
                val d = EditorLimits.decide(file.length(), FileKinds.looksLikeText(file))
                if (d == EditorLimits.Decision.EDIT || d == EditorLimits.Decision.READ_ONLY) d to runCatching { file.readText() }.getOrNull()
                else d to null
            }
            when (decision) {
                EditorLimits.Decision.BINARY, EditorLimits.Decision.TOO_LARGE -> {
                    AlertDialog.Builder(this@EditorActivity).setTitle(file.name)
                        .setMessage(if (decision == EditorLimits.Decision.BINARY) R.string.ed_binary else R.string.ed_too_large)
                        .setPositiveButton(R.string.files_open_with) { _, _ -> FileActions.openWith(this@EditorActivity, file); finish() }
                        .setNegativeButton(R.string.cancel) { _, _ -> finish() }
                        .setOnCancelListener { finish() }
                        .show()
                    return@launch
                }
                else -> Unit
            }
            val t = text ?: run { Toast.makeText(this@EditorActivity, R.string.ed_read_failed, Toast.LENGTH_LONG).show(); finish(); return@launch }
            crlf = t.contains("\r\n")
            editor.load(if (crlf) t.replace("\r\n", "\n") else t)
            editor.lang = Syntax.langFor(file.name)
            readOnly = decision == EditorLimits.Decision.READ_ONLY || !file.canWrite()
            if (readOnly) {
                editor.keyListener = null
                editor.setTextIsSelectable(true)
                Toast.makeText(this@EditorActivity, if (decision == EditorLimits.Decision.READ_ONLY) R.string.ed_read_only_large else R.string.ed_read_only, Toast.LENGTH_LONG).show()
            }
            loaded = true
            updateTitle(); updateStatus(); invalidateOptionsMenu()
        }
    }

    private fun updateTitle() { title = (if (dirty) "• " else "") + file.name }

    private fun updateStatus() {
        if (!loaded) return
        val (line, col) = editor.caretLineCol()
        val fa = resources.configuration.locales[0].language == "fa"
        val parts = listOf(
            getString(R.string.ed_line_col, line, col),
            editor.lang.name,
            if (crlf) "CRLF" else "LF",
            when { readOnly -> getString(R.string.ed_ro_mark); dirty -> getString(R.string.ed_unsaved); else -> getString(R.string.ed_saved) },
        )
        status.text = parts.joinToString(" · ").let { if (fa) it else it }
    }

    private fun save(then: (() -> Unit)? = null) {
        if (readOnly) return
        val content = editor.text.toString().let { if (crlf) it.replace("\n", "\r\n") else it }
        hub.scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    // write next to the file, then swap in: a failed write never leaves half a file
                    val tmp = File(file.parentFile, ".${file.name}.armanx-tmp")
                    tmp.writeText(content)
                    if (!tmp.renameTo(file)) { file.writeText(content); tmp.delete() }
                }.isSuccess
            }
            if (ok) {
                dirty = false; editor.undo.seal(); updateTitle(); updateStatus()
                Toast.makeText(this@EditorActivity, R.string.ed_saved, Toast.LENGTH_SHORT).show()
                then?.invoke()
            } else Toast.makeText(this@EditorActivity, R.string.ed_save_failed, Toast.LENGTH_LONG).show()
        }
    }

    // ---------------------------------------------------------------- find / replace

    private fun opts() = FindReplace.Options(matchCase = matchCase.isChecked, regex = regex.isChecked)

    private fun find(forward: Boolean) {
        val q = findField.text.toString()
        if (q.isEmpty()) return
        if (regex.isChecked && FindReplace.pattern(q, opts()) == null) { Toast.makeText(this, R.string.ed_bad_regex, Toast.LENGTH_SHORT).show(); return }
        val t = editor.text ?: return
        val r = if (forward) FindReplace.next(t, q, editor.selectionEnd, opts()) else FindReplace.previous(t, q, editor.selectionStart, opts())
        if (r == null) { Toast.makeText(this, R.string.ed_not_found, Toast.LENGTH_SHORT).show(); return }
        editor.requestFocus()
        editor.setSelection(r.first, r.last + 1)
    }

    private fun replaceOne() {
        if (readOnly) return
        val q = findField.text.toString()
        val t = editor.text ?: return
        val s = editor.selectionStart; val e = editor.selectionEnd
        val match = FindReplace.findAll(t, q, opts()).firstOrNull { it.first == s && it.last + 1 == e }
        if (match == null) { find(forward = true); return }
        val rep = FindReplace.replacementFor(t, match, q, replaceField.text.toString(), opts())
        editor.replaceRange(s, e, rep)
        editor.setSelection(s + rep.length)
        find(forward = true)
    }

    private fun replaceAll() {
        if (readOnly) return
        val q = findField.text.toString()
        val (out, n) = FindReplace.replaceAll(editor.text.toString(), q, replaceField.text.toString(), opts())
        if (n == 0) { Toast.makeText(this, R.string.ed_not_found, Toast.LENGTH_SHORT).show(); return }
        editor.replaceRange(0, editor.text?.length ?: 0, out)
        Toast.makeText(this, resources.getQuantityString(R.plurals.ed_replaced_n, n, n), Toast.LENGTH_SHORT).show()
    }

    private fun goToLine() {
        val e = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; hint = "1 – ${editor.lineCount()}" }
        AlertDialog.Builder(this).setTitle(R.string.ed_goto).setView(e)
            .setPositiveButton(R.string.ok) { _, _ ->
                val n = e.text.toString().toIntOrNull() ?: return@setPositiveButton
                val off = FindReplace.lineStart(editor.text ?: "", n)
                editor.requestFocus(); editor.setSelection(off)
            }.setNegativeButton(R.string.cancel, null).show()
    }

    // ---------------------------------------------------------------- menu

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "↶").apply { setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS); contentDescription = getString(R.string.ed_undo) }
        menu.add(0, 2, 0, "↷").apply { setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS); contentDescription = getString(R.string.ed_redo) }
        menu.add(0, 3, 0, R.string.ed_save).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.add(0, 4, 0, R.string.ed_find_replace)
        menu.add(0, 5, 0, R.string.ed_goto)
        menu.add(0, 6, 0, R.string.ed_wrap).isCheckable = true
        menu.add(0, 7, 0, R.string.files_ask_agent)
        menu.add(0, 8, 0, R.string.files_open_with)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(1)?.isEnabled = !readOnly
        menu.findItem(2)?.isEnabled = !readOnly
        menu.findItem(3)?.isVisible = !readOnly
        menu.findItem(6)?.isChecked = wrap
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> if (!editor.doUndo()) Toast.makeText(this, R.string.ed_nothing_to_undo, Toast.LENGTH_SHORT).show()
            2 -> if (!editor.doRedo()) Toast.makeText(this, R.string.ed_nothing_to_redo, Toast.LENGTH_SHORT).show()
            3 -> save()
            4 -> { findBar.visibility = View.VISIBLE; findField.requestFocus() }
            5 -> goToLine()
            6 -> { wrap = !wrap; editor.setWrap(wrap); invalidateOptionsMenu() }
            7 -> FileActions.askAgent(this, file)
            8 -> FileActions.openWith(this, file)
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    /** Back: close the find bar, or ask about unsaved changes. Android 13+ via OnBackInvokedCallback. */
    private fun handleBack() {
        if (findBar.visibility == View.VISIBLE) { findBar.visibility = View.GONE; return }
        if (!dirty || readOnly) { finish(); return }
        AlertDialog.Builder(this).setTitle(file.name).setMessage(R.string.ed_unsaved_q)
            .setPositiveButton(R.string.ed_save) { _, _ -> save { finish() } }
            .setNegativeButton(R.string.ed_discard) { _, _ -> finish() }
            .setNeutralButton(R.string.cancel, null).show()
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { handleBack() }
    }

    @Deprecated("Called where the app is not opted in to predictive back (Android 14 and older)")
    override fun onBackPressed() = handleBack()

    companion object {
        /** Absolute phone path of the file. */
        const val EXTRA_FILE = "file"
    }
}
