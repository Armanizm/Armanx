package com.ayar.agent.ui

import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import com.ayar.agent.R
import com.ayar.agent.skills.Skill
import com.ayar.agent.skills.SkillValidate
import com.ayar.agent.skills.Skills

/**
 * 3.4 «ویرایش مهارت» / «مهارت تازه»: name (fixed after creation), title, description, when to use it, steps (markdown)
 * and optional scripts (.sh / .py). Saving validates like the agent's skill_save and keeps a version in the history.
 * [draft] prefills a new skill (from «ذخیره به‌عنوان مهارت» on a finished agent run).
 */
class SkillEditActivity : BaseActivity() {
    private lateinit var nameEdit: EditText
    private lateinit var titleEdit: EditText
    private lateinit var descEdit: EditText
    private lateinit var triggerEdit: EditText
    private lateinit var stepsEdit: EditText
    private lateinit var scriptsBox: LinearLayout
    private val scriptRows = ArrayList<Pair<EditText, EditText>>()
    private var existing: Skill? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = Skills.store(this)
        existing = intent.getStringExtra(EXTRA_NAME)?.let { store.get(it) }
        val start = existing ?: draft.also { draft = null } ?: Skill("", "", "", "", "")
        title = getString(if (existing != null) R.string.sk_edit_title else R.string.sk_new_title)
        val root = vertical(this, 16)

        fun label(id: Int) = root.addView(textView(getString(id), 13.5f, R.color.muted).medium(), matchWrap().apply { topMargin = dp(14) })
        label(R.string.sk_f_title)
        titleEdit = field(start.title, single = true); root.addView(titleEdit, matchWrap().apply { topMargin = dp(6) })
        label(R.string.sk_f_name)
        nameEdit = field(start.name.ifBlank { SkillValidate.slug(start.title, store.all().map { it.name }.toSet()).takeIf { start.title.isNotBlank() } ?: "" }, single = true, ltr = true)
        if (existing != null) { nameEdit.isEnabled = false; nameEdit.alpha = 0.6f }
        root.addView(nameEdit, matchWrap().apply { topMargin = dp(6) })
        if (existing != null) root.addView(hint(getString(R.string.sk_name_locked)), matchWrap())
        label(R.string.sk_f_desc)
        descEdit = field(start.description, lines = 2); root.addView(descEdit, matchWrap().apply { topMargin = dp(6) })
        label(R.string.sk_f_trigger)
        triggerEdit = field(start.trigger, lines = 2); root.addView(triggerEdit, matchWrap().apply { topMargin = dp(6) })
        label(R.string.sk_f_steps)
        stepsEdit = field(start.steps, lines = 8); root.addView(stepsEdit, matchWrap().apply { topMargin = dp(6) })
        label(R.string.sk_f_scripts)
        root.addView(hint(getString(R.string.sk_scripts_note)), matchWrap())
        scriptsBox = vertical(this)
        root.addView(scriptsBox, matchWrap())
        for ((n, t) in start.scripts.toSortedMap()) addScript(n, t)
        root.addView(GoalUi.pill(this, R.drawable.ic_l_plus, getString(R.string.sk_add_script)) { addScript("", "") }, wrapWrap().apply { topMargin = dp(8) })
        root.addView(hint("🛡  " + getString(R.string.sk_safety)), matchWrap().apply { topMargin = dp(14) })
        root.addView(mainAction(getString(R.string.sk_save)) { save() }, matchWrap().apply { topMargin = dp(14) })
        existing?.let { e ->
            root.addView(GoalUi.pill(this, R.drawable.ic_l_history, getString(R.string.sk_history) + " · " + getString(R.string.sk_version, e.version)) {
                SkillsActivity.view(this, e.name) }, wrapWrap().apply { topMargin = dp(10) })
        }
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun field(text: String, single: Boolean = false, lines: Int = 1, ltr: Boolean = false): EditText = EditText(this).apply {
        setText(text); textSize = 15f
        textDirection = if (ltr) View.TEXT_DIRECTION_LTR else View.TEXT_DIRECTION_FIRST_STRONG
        background = rounded(color(R.color.composer_bg), 18, color(R.color.composer_stroke))
        setPadding(dp(14), dp(12), dp(14), dp(12))
        setTextColor(color(R.color.text)); setHintTextColor(color(R.color.muted))
        if (single) setSingleLine() else { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE; minLines = lines; gravity = Gravity.TOP or Gravity.START }
        if (!ltr) Brand.font(this@SkillEditActivity)?.let { typeface = it }
    }

    private fun addScript(name: String, text: String) {
        val box = vertical(this).apply { background = rounded(color(R.color.code_bg), 16); setPadding(dp(10), dp(8), dp(10), dp(10)) }
        val head = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val n = field(name, single = true, ltr = true).apply { hint = getString(R.string.sk_script_name); textSize = 13.5f }
        head.addView(n, LinearLayout.LayoutParams(0, -2, 1f))
        val t = field(text, lines = 6, ltr = true).apply { typeface = android.graphics.Typeface.MONOSPACE; textSize = 12.5f; setHorizontallyScrolling(false) }
        val pair = n to t
        head.addView(GoalUi.pill(this, R.drawable.ic_l_x, getString(R.string.sk_remove)) { scriptsBox.removeView(box); scriptRows.remove(pair) }, wrapWrap().apply { marginStart = dp(8) })
        box.addView(head, matchWrap())
        box.addView(t, matchWrap().apply { topMargin = dp(8) })
        scriptRows += pair
        scriptsBox.addView(box, matchWrap().apply { topMargin = dp(8) })
    }

    private fun save() {
        val store = Skills.store(this)
        val scripts = scriptRows.mapNotNull { (n, t) -> n.text.toString().trim().takeIf { it.isNotEmpty() }?.let { it to t.text.toString() } }.toMap()
        val base = existing
        val s = (base ?: Skill("", "", "", "", "", source = "user")).copy(
            name = base?.name ?: nameEdit.text.toString().trim().lowercase(),
            title = titleEdit.text.toString().trim(), description = descEdit.text.toString().trim(),
            trigger = triggerEdit.text.toString().trim(), steps = stepsEdit.text.toString().trim(), scripts = scripts)
        if (base == null && store.get(s.name) != null) { Toast.makeText(this, getString(R.string.sk_invalid, "name exists: ${s.name}"), Toast.LENGTH_LONG).show(); return }
        SkillValidate.check(s)?.let { Toast.makeText(this, getString(R.string.sk_invalid, it), Toast.LENGTH_LONG).show(); return }
        runCatching { store.save(s, if (base == null) "created in the app" else "edited in the app") }
            .onSuccess { Toast.makeText(this, getString(R.string.sk_saved, it.version), Toast.LENGTH_SHORT).show(); finish() }
            .onFailure { Toast.makeText(this, getString(R.string.sk_invalid, it.message ?: "?"), Toast.LENGTH_LONG).show() }
    }

    companion object {
        const val EXTRA_NAME = "skill"
        /** A prefilled new skill (from a finished run); taken once by the next editor. */
        @Volatile var draft: Skill? = null
    }
}
