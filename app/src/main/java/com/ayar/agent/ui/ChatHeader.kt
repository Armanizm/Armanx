package com.ayar.agent.ui

import android.app.ActionBar
import android.app.Activity
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.ayar.agent.R
import com.ayar.agent.chat.ChatChrome
import com.ayar.agent.chat.ChatTitles

/**
 * Chat header (online and offline chat), in the platform action bar's custom view so the ⋮ stays where Android puts it.
 *
 * 3.5.1: a surface card like every other card ([surfaceCard], radius [Tok.R_L], flat, hairline outline) on the canvas:
 * friendly title (never a raw "New session - <ISO>"), a «project · model» subtitle, and — only when there is something
 * to say — a thin context line with a small caption (the 3.5 opaque full-width band under the header is gone).
 * The model chip itself lives in the composer (placed by the chat screen); it shows a short name with one «…» at most
 * and a separate «رایگان» tag.
 */
class ChatHeader(private val a: Activity, private val onModel: () -> Unit) {
    val title: TextView = a.textView("", 16f).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        medium(); tag = "header-title"
        setTextColor(a.color(R.color.text))
    }
    private val chipText: TextView = a.textView("", 13f).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END; tag = "chip-text"
        setTextColor(a.color(R.color.text))
    }
    private val freeTag: TextView = a.textView(a.getString(R.string.model_free_tag), 11f, R.color.tag_green).apply {
        maxLines = 1; tag = "chip-free"; visibility = View.GONE
        setPadding(a.dp(6), 0, a.dp(6), 0)
        background = a.rounded(a.color(R.color.goal_done_bg), Tok.PILL)
    }
    private val cpuIcon: ImageView by lazy { icon(R.drawable.ic_l_cpu, 15) }
    private val spinner: android.widget.ProgressBar by lazy {
        android.widget.ProgressBar(a, null, android.R.attr.progressBarStyleSmall).apply {
            isIndeterminate = true; tag = "chip-loading"; visibility = View.GONE
            indeterminateTintList = android.content.res.ColorStateList.valueOf(a.color(R.color.accent))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }
    val chip: LinearLayout = horizontal(a).apply {
        tag = "model-chip"
        setPadding(a.dp(10), a.dp(6), a.dp(8), a.dp(6))
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(a.color(R.color.accent_soft)), a.rounded(a.color(R.color.chip_bg), Tok.PILL, a.outline()), null)
        isClickable = true; isFocusable = true
        minimumHeight = a.dp(36)
        setOnClickListener { onModel() }
        pressable()
        addView(cpuIcon, LinearLayout.LayoutParams(a.dp(15), a.dp(15)).apply { marginEnd = a.dp(6) })
        // 3.5.2: while the model loads, a small spinner takes the CPU icon's place (the only loading sign in the chat)
        addView(spinner, LinearLayout.LayoutParams(a.dp(15), a.dp(15)).apply { marginEnd = a.dp(6) })
        // weight 1 + wrap: natural width when there is room, shrinks (one «…» at the end) when the slot is narrow
        addView(chipText, LinearLayout.LayoutParams(-2, -2, 1f))
        addView(freeTag, LinearLayout.LayoutParams(-2, -2).apply { marginStart = a.dp(6) })
        addView(icon(R.drawable.ic_l_chevron_down, 14), LinearLayout.LayoutParams(a.dp(14), a.dp(14)).apply { marginStart = a.dp(4) })
    }

    private fun icon(res: Int, sizeDp: Int) = ImageView(a).apply {
        setImageResource(res)
        imageTintList = android.content.res.ColorStateList.valueOf(a.color(R.color.icon))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        minimumWidth = a.dp(sizeDp); minimumHeight = a.dp(sizeDp)
    }

    /** «project · model» under the title; hidden when empty. */
    val subtitle: TextView = a.textView("", 12.5f, R.color.muted).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END; visibility = View.INVISIBLE; tag = "header-sub"
    }

    /** The header card (title, subtitle, optional context line). */
    val card: LinearLayout = vertical(a).apply { tag = "header-card" }

    /** Slot for the thin context line (filled by the online chat; GONE while there is nothing to show). */
    val usageSlot: LinearLayout = vertical(a).apply { tag = "header-usage"; visibility = View.GONE }

    /**
     * 5.1: Nova in the header. In the main chat she sits between the tabs ([MainTabs.nova], top
     * centre); in any other chat this view joins the header row instead. Either way she is no
     * longer beside messages.
     */
    val nova: NovaView = NovaView(a, circular = true).apply { tag = "header-nova" }

    /** Nova's live face, driven by the chat screen from the run's real status. */
    fun setNova(state: NovaState) { if (nova.state != state) nova.setState(state) }

    private var rawTitle: CharSequence? = null
    private var firstMessage: String? = null
    private var project: String? = null
    private var modelName: String? = null

    /**
     * 4.0: the header card's row (title card + optional trailing views such as the online/offline switch). In the
     * tabbed main chat the action bar holds the three tabs instead, and the screen puts this row at the top of the chat.
     */
    val row: LinearLayout = horizontal(a).apply { setPadding(0, a.dp(2), 0, a.dp(2)); gravity = Gravity.CENTER_VERTICAL; tag = "header-row" }

    /** Installs the header; with [tabs] (4.0 main chat) the action bar shows the tabs and [row] is left to the screen. */
    fun install(tabs: View? = null) {
        card.background = a.surfaceCard(Tok.R_L)
        // two lines that always fit the 56dp action bar: title, then «project · model» with the context line at its end
        card.setPadding(a.dp(Tok.PAD), a.dp(6), a.dp(Tok.PAD), a.dp(6))
        title.includeFontPadding = false; title.setLineSpacing(0f, 1f)
        subtitle.includeFontPadding = false; subtitle.setLineSpacing(0f, 1f)
        card.addView(title, matchWrap())
        val sub = horizontal(a).apply { gravity = Gravity.CENTER_VERTICAL; tag = "header-subrow" }
        sub.addView(subtitle, LinearLayout.LayoutParams(0, -2, 1f))
        sub.addView(privateTag, LinearLayout.LayoutParams(-2, -2).apply { marginStart = a.dp(Tok.GAP) })
        sub.addView(usageSlot, LinearLayout.LayoutParams(-2, -2).apply { marginStart = a.dp(Tok.GAP) })
        card.addView(sub, matchWrap().apply { topMargin = a.dp(3) })
        // 5.1: outside the main chat (no tabs) Nova joins this row, before the title card;
        // Keep the same compact 44dp avatar size as the main-chat menu; NovaView handles its artwork inset.
        if (tabs == null) row.addView(nova, LinearLayout.LayoutParams(a.dp(44), a.dp(44)).apply { marginEnd = a.dp(8) })
        row.addView(card, LinearLayout.LayoutParams(0, -2, 1f))
        val ab = a.actionBar ?: return
        // 3.5.1: the chat's bar is see-through (its list never scrolls under it), so the canvas runs unbroken behind the card
        ab.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        ab.setDisplayShowTitleEnabled(false)
        if (tabs != null) {
            // Main chat: move the complete chat-info row into the content, above Nova; no separate top action bar.
            ab.setDisplayHomeAsUpEnabled(false)
            row.setPadding(a.dp(Tok.GAP_L), a.dp(2), a.dp(Tok.GAP_L), a.dp(2))
            ab.hide()
        } else {
            ab.setDisplayShowCustomEnabled(true)
            ab.setCustomView(row, ActionBar.LayoutParams(-1, -2, Gravity.START or Gravity.CENTER_VERTICAL))
        }
    }

    /** 4.3: «🔒 خصوصی» pill while private mode is on (tap: what it does, turn off). */
    val privateTag: TextView = a.textView("", 11.5f, R.color.text).apply {
        tag = "header-private"; visibility = View.GONE; maxLines = 1
        setPadding(a.dp(8), a.dp(1), a.dp(8), a.dp(1))
        background = a.rounded(a.color(R.color.accent_soft), Tok.PILL)
    }

    fun setPrivate(on: Boolean, onTap: () -> Unit) {
        privateTag.text = "🔒 " + a.getString(R.string.pm_short)
        privateTag.contentDescription = a.getString(R.string.pm_header_desc)
        privateTag.visibility = if (on) View.VISIBLE else View.GONE
        privateTag.setOnClickListener { onTap() }
    }

    /** Project / folder part of the subtitle (null = none). */
    fun setSubtitle(t: CharSequence?) {
        if (pinned != null) return // 4.1: a project chat's subtitle is its chat title
        project = t?.toString()?.takeIf { it.isNotBlank() }; renderSubtitle()
    }

    private var pinned: String? = null

    /** 4.1: a project's own chat: «📁 <project>» as the title, the chat's title underneath. */
    fun pinProject(name: String) { pinned = name; renderTitle() }

    private fun renderSubtitle() {
        // 3.5.2: the model name lives only in the composer chip (no repeat in the header)
        val t = project.orEmpty()
        subtitle.text = t
        // INVISIBLE (not GONE) keeps the second line's height, so the card does not jump when the context line appears
        subtitle.visibility = if (t.isBlank()) View.INVISIBLE else View.VISIBLE
    }

    /** Raw session title; placeholders («New session - <ISO>», blank) show as the first words or «گفتگوی تازه». */
    fun setTitle(t: CharSequence?) { rawTitle = t; renderTitle() }

    /** First user message of the chat (for the title while the server has not named it yet). */
    fun setFirstMessage(text: String?) {
        if (text == firstMessage) return
        firstMessage = text; renderTitle()
    }

    private fun renderTitle() {
        val chat = ChatTitles.display(rawTitle?.toString(), a.getString(R.string.new_chat_title), firstMessage)
        val p = pinned
        if (p == null) { title.text = chat; return }
        title.text = "📁 $p"
        project = chat; renderSubtitle()
    }

    /** True while the model is loading. */
    var loading = false
        private set
    private var chipDesc: String = ""

    /**
     * 3.5.2: the only loading state of the chat: a spinner instead of the CPU icon and «در حال بارگذاری…» after the
     * name (no strip under the header any more).
     */
    fun setLoading(on: Boolean) {
        if (on == loading) return
        loading = on
        spinner.visibility = if (on) View.VISIBLE else View.GONE
        cpuIcon.visibility = if (on) View.GONE else View.VISIBLE
        renderChipText()
    }

    private var shortName = ""
    private fun renderChipText() {
        chipText.setLabel(if (loading) a.getString(R.string.chip_loading, shortName) else shortName)
        chip.contentDescription = chipDesc + if (loading) ", " + a.getString(R.string.chip_loading_desc) else ""
    }

    /** [name] = the model's display name; [descRes] = the spoken label (a format with one %1$s); [free] adds «رایگان». */
    fun setModel(name: String, descRes: Int = R.string.model_chip_desc, free: Boolean = false) {
        val short = ChatChrome.shortModelName(name)
        shortName = short
        chipText.textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        val isFree = free || ChatChrome.looksFree(name)
        freeTag.visibility = if (isFree) View.VISIBLE else View.GONE
        chipDesc = a.getString(descRes, name) + if (isFree) ", " + a.getString(R.string.model_free_tag) else ""
        renderChipText()
        modelName = short.takeIf { it.isNotBlank() }
        renderSubtitle()
    }
}
