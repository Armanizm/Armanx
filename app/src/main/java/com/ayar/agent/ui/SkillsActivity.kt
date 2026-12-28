package com.ayar.agent.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.skills.Skill
import com.ayar.agent.skills.SkillExec
import com.ayar.agent.skills.SkillMirror
import com.ayar.agent.skills.SkillSelect
import com.ayar.agent.skills.Skills
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 3.4 «مهارت‌ها»: the saved skills (list, view, edit, on/off, delete, versions, export/import zip, use counter and last
 * use, «اجرای آزمایشی»), the two switches (skills for the agent, «ذخیره به‌عنوان مهارت» proposals). Imported skills
 * stay off until the user read them in the review dialog. Reached from Settings, the main ⋮ menu, the offline-chat ⋮
 * menu and the agent panel.
 */
class SkillsActivity : BaseActivity() {
    private lateinit var body: LinearLayout
    private val store by lazy { Skills.store(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.sk_title)
        val root = vertical(this, 16)
        root.addView(hint(getString(R.string.sk_intro)), matchWrap())
        body = vertical(this)
        root.addView(body, matchWrap())
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        hub.scope.launch { withContext(Dispatchers.IO) { runCatching { Skills.collectUses(applicationContext) } }; render() }
        render()
    }

    fun render() {
        if (isFinishing) return
        body.removeAllViews()
        val all = store.all().map { com.ayar.agent.skills.SkillStarters.shown(it, hub.settings.language == "fa") } // 4.2: starters in the app language
        body.addView(switchCard(all), matchWrap().apply { topMargin = dp(12) })
        val bar = horizontal(this).apply { setPadding(0, dp(12), 0, 0); isBaselineAligned = false }
        bar.addView(GoalUi.pill(this, R.drawable.ic_l_plus, getString(R.string.sk_new), primary = true) { startActivity(Intent(this, SkillEditActivity::class.java)) }, wrapWrap().apply { marginEnd = dp(8) })
        bar.addView(GoalUi.pill(this, R.drawable.ic_l_download, getString(R.string.sk_import)) { pickImport() }, wrapWrap().apply { marginEnd = dp(8) })
        bar.addView(GoalUi.pill(this, R.drawable.ic_l_upload, getString(R.string.sk_export)) { export(all) }, wrapWrap())
        body.addView(bar, matchWrap())
        if (all.isEmpty()) { body.addView(emptyState(R.drawable.ic_l_book_open_check, getString(R.string.sk_empty)), matchWrap().apply { topMargin = dp(24) }); return }
        body.addView(sectionTitle(getString(R.string.sk_count, all.size, all.count { it.enabled })), matchWrap())
        for (s in all) body.addView(skillCard(s), matchWrap().apply { topMargin = dp(10) })
        body.addView(hint(getString(R.string.sk_cli_hint)).apply { textDirection = View.TEXT_DIRECTION_FIRST_STRONG }, matchWrap().apply { topMargin = dp(14) })
    }

    private fun switchCard(all: List<Skill>): View {
        val c = card()
        val head = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(glyphBadge(R.drawable.ic_l_book_open_check, brandColors(), 36).apply { imageTintList = monoTint() },
            LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(10) })
        head.addView(textView(getString(R.string.sk_title), 15.5f).medium(), LinearLayout.LayoutParams(0, -2, 1f))
        c.addView(head, matchWrap())
        c.addView(switchRow(getString(R.string.sk_on), getString(R.string.sk_on_hint), Skills.on(this)) { Skills.setOn(this, it) }, matchWrap().apply { topMargin = dp(4) })
        c.addView(divider(0), matchWrap())
        c.addView(switchRow(getString(R.string.sk_propose), getString(R.string.sk_propose_hint), Skills.proposals(this)) { Skills.setProposals(this, it) }, matchWrap())
        c.addView(hint("🛡  " + getString(R.string.sk_safety)), matchWrap().apply { topMargin = dp(6) })
        return c
    }

    private fun chip(text: String, bg: Int, fg: Int): TextView = textView(text, 12f, fg).apply {
        background = rounded(color(bg), 999); setPadding(dp(9), dp(3), dp(9), dp(3)); maxLines = 1; isSingleLine = true
    }

    private fun skillCard(s: Skill): View {
        val c = card()
        val head = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(glyphBadge(R.drawable.ic_l_book_open_check, if (s.enabled) brandColors() else intArrayOf(color(R.color.muted), color(R.color.muted), color(R.color.muted)), 40).apply {
            imageTintList = monoTint(); if (!s.enabled) alpha = 0.55f
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        val texts = vertical(this)
        texts.addView(textView(s.title, 15.5f).medium(), matchWrap())
        val chips = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL; isBaselineAligned = false; setPadding(0, dp(4), 0, 0) }
        chips.addView(when {
            !s.reviewed -> chip("●  " + getString(R.string.sk_st_review), R.color.goal_approval_bg, R.color.goal_approval_text)
            s.enabled -> chip("●  " + getString(R.string.sk_st_on), R.color.goal_done_bg, R.color.goal_done_text)
            else -> chip("●  " + getString(R.string.sk_st_off), R.color.goal_paused_bg, R.color.goal_paused_text)
        }.apply { tag = "skill-state:" + s.name }, wrapWrap())
        chips.addView(chip(getString(sourceLabel(s.source)) + " · v" + s.version, R.color.goal_running_bg, R.color.goal_running_text), wrapWrap().apply { marginStart = dp(6) })
        texts.addView(chips, matchWrap())
        head.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(styleSwitch(Switch(this)).apply {
            isChecked = s.enabled; contentDescription = s.title; tag = "skill-switch:" + s.name
            setOnCheckedChangeListener { b, v -> toggle(s, v) { b.isChecked = s.enabled } }
        }, wrapWrap())
        c.addView(head, matchWrap())
        c.addView(textView(s.description, 13.5f), matchWrap().apply { topMargin = dp(8) })
        c.addView(hint(s.name + (if (s.scripts.isNotEmpty()) " · " + s.scripts.keys.sorted().joinToString(", ") else "") + " · " +
            if (s.runs == 0) getString(R.string.sk_never) else getString(R.string.sk_runs, s.runs, GoalUi.time(this, s.lastUsed))).apply { textDirection = View.TEXT_DIRECTION_FIRST_STRONG },
            matchWrap().apply { topMargin = dp(6) })
        val row = horizontal(this).apply { setPadding(0, dp(10), 0, 0); isBaselineAligned = false }
        fun add(v: View) = row.addView(v, wrapWrap().apply { marginEnd = dp(8) })
        add(GoalUi.pill(this, R.drawable.ic_l_file_text, getString(R.string.sk_view)) { view(this, s.name) })
        add(GoalUi.pill(this, R.drawable.ic_l_square_pen, getString(R.string.sk_edit)) { startActivity(Intent(this, SkillEditActivity::class.java).putExtra(SkillEditActivity.EXTRA_NAME, s.name)) })
        c.addView(row, matchWrap())
        val row2 = horizontal(this).apply { setPadding(0, dp(8), 0, 0); isBaselineAligned = false }
        row2.addView(GoalUi.pill(this, R.drawable.ic_l_flask_conical, getString(R.string.sk_try)) { trial(this, s) }, wrapWrap().apply { marginEnd = dp(8) })
        row2.addView(GoalUi.pill(this, R.drawable.ic_l_trash, getString(R.string.sk_delete)) { delete(s) }, wrapWrap())
        c.addView(row2, matchWrap())
        return c
    }

    private fun sourceLabel(src: String) = when (src) {
        "starter" -> R.string.sk_src_starter; "agent" -> R.string.sk_src_agent; "import" -> R.string.sk_src_import; else -> R.string.sk_src_user
    }

    private fun toggle(s: Skill, on: Boolean, revert: () -> Unit) {
        if (on && !s.reviewed) { review(s, revert); return }
        runCatching { store.setEnabled(s.name, on) }
        render()
    }

    /** Imported skills: everything on one screen, then «خواندم، روشن شود». */
    private fun review(s: Skill, revert: () -> Unit) {
        val box = vertical(this, 20)
        box.addView(textView(getString(R.string.sk_review_hint), 14f, R.color.error_text), matchWrap())
        box.addView(ltrText(fullText(s), 12f).apply { setTextIsSelectable(true); textDirection = View.TEXT_DIRECTION_FIRST_STRONG }, matchWrap().apply { topMargin = dp(8) })
        AlertDialog.Builder(this).setTitle(R.string.sk_review_title).setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton(R.string.sk_review_ok) { _, _ -> runCatching { store.setEnabled(s.name, true, reviewed = true) }; render() }
            .setNegativeButton(R.string.cancel) { _, _ -> revert() }.setOnCancelListener { revert() }.show()
    }

    private fun delete(s: Skill) {
        AlertDialog.Builder(this).setTitle(s.title).setMessage(getString(R.string.sk_delete_q, s.title))
            .setPositiveButton(R.string.delete) { _, _ -> store.delete(s.name); render() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    // ---------------------------------------------------------------- zip

    private fun export(all: List<Skill>) {
        if (all.isEmpty()) return
        hub.scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = java.io.File(App.server.runtime.storageRoot(), "Download/Armanx/Skills").apply { mkdirs() }
                    val f = java.io.File(dir, "armanx-skills-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date()) + ".zip")
                    val n = f.outputStream().use { store.export(all.map { it.name }, it) }
                    n to f
                }.recoverCatching {
                    // no «All files access»: app cache + share sheet
                    val f = java.io.File(java.io.File(cacheDir, "skills").apply { mkdirs() }, "armanx-skills.zip")
                    val n = f.outputStream().use { o -> store.export(all.map { it.name }, o) }
                    n to f
                }.getOrNull()
            }
            if (res == null) { Toast.makeText(this@SkillsActivity, R.string.crash_failed, Toast.LENGTH_LONG).show(); return@launch }
            Toast.makeText(this@SkillsActivity, resources.getQuantityString(R.plurals.sk_exported, res.first, res.first, res.second.path.substringAfter("/0/")), Toast.LENGTH_LONG).show()
            runCatching {
                val uri = com.ayar.agent.files.SafeShare.uri(this@SkillsActivity, res.second)
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), getString(R.string.sk_export)))
            }
        }
    }

    private fun pickImport() {
        runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")), REQ_IMPORT)
        }.onFailure { Toast.makeText(this, it.message ?: "?", Toast.LENGTH_LONG).show() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_IMPORT || resultCode != Activity.RESULT_OK) return
        val uri: Uri = data?.data ?: return
        hub.scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { contentResolver.openInputStream(uri)!!.use { store.import(it) } }.getOrElse { com.ayar.agent.skills.SkillStore.ImportResult(emptyList(), listOf(it.message ?: "?")) } }
            render()
            val msg = resources.getQuantityString(R.plurals.sk_imported, r.imported.size, r.imported.size) + if (r.errors.isNotEmpty()) "\n\n" + getString(R.string.sk_import_errors, r.errors.size, r.errors.take(8).joinToString("\n")) else ""
            AlertDialog.Builder(this@SkillsActivity).setTitle(R.string.sk_import).setMessage(msg).setPositiveButton(R.string.ok, null).show()
        }
    }

    companion object {
        const val REQ_IMPORT = 3401

        fun fullText(s: Skill): String = buildString {
            append(s.title).append("  (").append(s.name).append(" · v").append(s.version).append(")\n\n")
            append(s.description).append('\n')
            if (s.trigger.isNotBlank()) append("\n▸ ").append(s.trigger).append('\n')
            append("\n").append(s.steps.trim()).append('\n')
            for ((n, t) in s.scripts.toSortedMap()) append("\n── scripts/").append(n).append(" ──\n").append(t.trimEnd()).append('\n')
        }

        /** «مشاهده»: the whole skill, its versions with «بازگرداندن». */
        fun view(a: Activity, name: String) {
            val store = Skills.store(a)
            val s = store.get(name) ?: return
            val box = vertical(a, 20)
            box.addView(a.ltrText(fullText(s), 12.5f).apply { setTextIsSelectable(true); textDirection = View.TEXT_DIRECTION_FIRST_STRONG }, matchWrap())
            box.addView(a.hint(a.getString(R.string.sk_scripts_note)), matchWrap().apply { topMargin = a.dp(8) })
            val hist = store.history(name)
            if (hist.size > 1) {
                box.addView(a.sectionTitle(a.getString(R.string.sk_history)), matchWrap())
                for (h in hist) box.addView(a.listRow(a.getString(R.string.sk_version, h.version) + " · " + GoalUi.time(a, h.updated), h.note.ifBlank { h.title },
                    if (h.version == s.version) "●" else a.getString(R.string.sk_restore)) {
                    if (h.version == s.version) return@listRow
                    store.restore(name, h.version)?.let { n -> Toast.makeText(a, a.getString(R.string.sk_restored, h.version, n.version), Toast.LENGTH_LONG).show() }
                    (a as? SkillsActivity)?.render()
                }, matchWrap())
            }
            AlertDialog.Builder(a).setTitle(s.title).setView(ScrollView(a).apply { addView(box) })
                .setPositiveButton(R.string.close, null)
                .setNeutralButton(R.string.copy) { _, _ -> a.copyToClipboard(fullText(s)) }.show()
        }

        /** «اجرای آزمایشی»: would it be picked for a sample task (same scoring as a run), what the model gets, and run it in the agent. */
        fun trial(a: Activity, s: Skill) {
            val box = vertical(a, 20)
            box.addView(a.hint(a.getString(R.string.sk_try_hint)), matchWrap())
            val input = EditText(a).apply {
                setText(s.description.take(80)); textDirection = View.TEXT_DIRECTION_FIRST_STRONG
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE; minLines = 2
                background = a.rounded(a.color(R.color.composer_bg), 18, a.color(R.color.composer_stroke)); setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10))
            }
            box.addView(input, matchWrap().apply { topMargin = a.dp(8) })
            val out = a.textView("", 13.5f)
            box.addView(out, matchWrap().apply { topMargin = a.dp(8) })
            val preview = a.ltrText("", 11.5f).apply { textDirection = View.TEXT_DIRECTION_FIRST_STRONG }
            box.addView(preview, matchWrap().apply { topMargin = a.dp(6) })
            fun check() {
                val task = input.text.toString()
                val store = Skills.store(a)
                val all = store.all().filter { it.enabled && it.reviewed }.ifEmpty { listOf(s) }
                val ctx = runCatching { App.server.llm.ctx() }.getOrDefault(8192)
                val picked = SkillSelect.select(if (all.any { it.name == s.name }) all else all + s, task, SkillSelect.budget(ctx))
                val score = String.format(java.util.Locale.US, "%.2f", SkillSelect.keyword(task, s))
                out.text = if (picked.any { it.name == s.name }) a.getString(R.string.sk_try_selected, score) else a.getString(R.string.sk_try_not, score)
                preview.text = (SkillSelect.block(picked, false, all.size) ?: "") + "\n\n— skill_load →\n" + SkillExec.loadText(s, SkillMirror.GUEST_DIR).take(1500)
            }
            check()
            val d = AlertDialog.Builder(a).setTitle(a.getString(R.string.sk_try_title) + " · " + s.title).setView(ScrollView(a).apply { addView(box) })
                .setPositiveButton(R.string.sk_try_run) { _, _ ->
                    a.startActivity(Intent(a, OfflineChatActivity::class.java).putExtra(OfflineChatActivity.EXTRA_DRAFT,
                        a.getString(R.string.sk_try_prefill, s.title, s.name, input.text.toString().trim())))
                }
                .setNeutralButton(R.string.sk_try_check, null)
                .setNegativeButton(R.string.close, null).show()
            d.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { check() }
        }
    }
}
