package com.ayar.agent.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.ayar.agent.R
import com.ayar.agent.chat.HomeModel
import com.ayar.agent.chat.StepTimeline
import com.ayar.agent.text.Bidi

/*
 * 3.5 calm, categorized look (ideas from opencode-mobile-next, MIT; our own code): grouped cards with hairline
 * dividers, category rows with a chevron, status tags, project dots, a branched bottom sheet for ⋮ menus and the
 * agent step timeline. Builds on the 3.1 kit (colours, Vazirmatn, Lucide icons, light/dark from the phone).
 */

private val PROJECT_COLORS = intArrayOf(R.color.proj_0, R.color.proj_1, R.color.proj_2, R.color.proj_3, R.color.proj_4,
    R.color.proj_5, R.color.proj_6, R.color.proj_7)

fun Context.projectColor(project: String?): Int = color(PROJECT_COLORS[HomeModel.colorSlot(project, PROJECT_COLORS.size)])

/** A small filled circle (project dot, status dot). */
fun Context.dot(colorInt: Int, sizeDp: Int = 8): View = View(this).apply {
    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(colorInt) }
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    minimumWidth = dp(sizeDp); minimumHeight = dp(sizeDp)
}

/** A Lucide icon tinted with the icon colour (or [tint]). */
fun Context.lucide(res: Int, sizeDp: Int = 22, tint: Int = color(R.color.icon)): ImageView = ImageView(this).apply {
    setImageResource(res)
    imageTintList = ColorStateList.valueOf(tint)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    minimumWidth = dp(sizeDp); minimumHeight = dp(sizeDp)
}

/** A rounded group card (rows inside are separated by [divider]s). */
fun Context.groupCard(): LinearLayout = vertical(this).apply {
    background = surfaceCard(Tok.R_L)
    setPadding(0, dp(4), 0, dp(4))
}

/** Hairline between rows of a group card, inset on the text side like a list. */
fun Context.divider(insetStartDp: Int = 64): View = View(this).apply {
    setBackgroundColor(color(R.color.divider))
    layoutParams = LinearLayout.LayoutParams(-1, maxOf(1, dp(1) / 2 + 1)).apply { marginStart = dp(insetStartDp) }
}

/** Ripple for a row inside a card. */
fun Context.rowRipple(): RippleDrawable = RippleDrawable(ColorStateList.valueOf(color(R.color.accent_soft)), null, rounded(android.graphics.Color.WHITE, Tok.R_M))

/** «منتظر شما» (amber) / «در حال کار» (green, with a dot). */
fun Context.statusTag(live: HomeModel.Live): TextView {
    val needs = live == HomeModel.Live.NEEDS_YOU
    return textView((if (needs) "" else "● ") + getString(if (needs) R.string.h_needs_you else R.string.h_working), 13.5f,
        if (needs) R.color.tag_amber else R.color.tag_green).apply { medium(); maxLines = 1 }
}

/** Section label above a card («همین حالا», «اخیر»). */
fun Context.sectionLabel(text: CharSequence): TextView = textView(text, 15f, R.color.muted).apply {
    medium(); setPadding(dp(6), dp(18), dp(6), dp(8))
}

/**
 * Category row: icon in a soft circle, title, one muted line, chevron (‹ in RTL). Used by the settings root and the
 * branched menus.
 */
fun Context.categoryRow(icon: Int?, title: CharSequence, sub: CharSequence?, trailing: View? = null, chevron: Boolean = true, onClick: () -> Unit): LinearLayout {
    val row = horizontal(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(12), dp(12))
        minimumHeight = dp(60)
        isClickable = true; isFocusable = true
        background = rowRipple()
        setOnClickListener { onClick() }
        contentDescription = listOfNotNull(title, sub).joinToString(", ")
    }
    if (icon != null) {
        val bubble = android.widget.FrameLayout(this).apply { background = rounded(color(R.color.chip_bg), 999) }
        bubble.addView(lucide(icon, 20), android.widget.FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        row.addView(bubble, LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(12) })
    }
    val texts = vertical(this)
    texts.addView(textView(title, 15.5f).apply { tag = "title"; maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
    if (!sub.isNullOrEmpty()) texts.addView(textView(sub, 12.5f, R.color.muted).apply { tag = "sub"; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(1), 0, 0) })
    row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
    if (trailing != null) row.addView(trailing, wrapWrap().apply { marginStart = dp(8) })
    if (chevron) row.addView(lucide(R.drawable.ic_l_chevron_right, 18, color(R.color.muted)), LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(6) })
    return row
}

/** A pill chip with an optional leading dot and a trailing ▾ (Home filters, composer chips). */
fun Context.filterChip(label: CharSequence, dotColor: Int? = null, caret: Boolean = true, selected: Boolean = false, onClick: () -> Unit): LinearLayout =
    horizontal(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(8), dp(if (caret) 10 else 14), dp(8))
        minimumHeight = dp(40)
        background = RippleDrawable(ColorStateList.valueOf(color(R.color.accent_soft)),
            rounded(color(if (selected) R.color.accent_soft else R.color.chip_bg), 999, color(R.color.bubble_agent_border)), null)
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
        if (dotColor != null) addView(dot(dotColor, 9), LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(8) })
        addView(textView(label, 14f).apply { tag = "label"; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = dp(170) })
        if (caret) addView(lucide(R.drawable.ic_l_chevron_down, 16, color(R.color.muted)), LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(6) })
        contentDescription = label
    }

// ------------------------------------------------------------------------------------------ branched menu sheet

/** One entry of a branched menu: a leaf ([action]) or a branch ([children]). */
class MenuNode(
    val title: CharSequence,
    val icon: Int? = null,
    val sub: CharSequence? = null,
    val checked: Boolean? = null,
    val children: List<MenuNode> = emptyList(),
    val action: (() -> Unit)? = null,
)

/**
 * 3.5: a bottom sheet with top-level categories; a category opens its own list (with «بازگشت»). Replaces the long
 * flat ⋮ menus. Branches with one item are shown as that item.
 */
object BranchMenu {
    fun show(a: Activity, title: CharSequence, nodes: List<MenuNode>): Dialog {
        val d = Dialog(a)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val sheet = vertical(a).apply {
            background = GradientDrawable().apply {
                // 3.5.1: the sheet is a canvas-coloured layer and the rows sit on one surface card (no white-on-white)
                setColor(a.color(R.color.bg))
                setStroke(a.dp(1), a.outline())
                val r = a.dp(Tok.R_L).toFloat(); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            setPadding(a.dp(Tok.GAP_L), a.dp(10), a.dp(Tok.GAP_L), a.dp(Tok.GAP_L))
            tag = "branch-sheet"
        }
        // 3.5.1: clear of the navigation bar (and gesture handle) on edge-to-edge Android 15/16
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val pb = sheet.paddingBottom
            sheet.setOnApplyWindowInsetsListener { v, ins ->
                val nav = ins.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
                v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, pb + InsetMath.bottomPadding(nav, 0))
                ins
            }
        }
        val scroll = ScrollView(a).apply { addView(sheet) }
        fun render(level: List<MenuNode>, head: CharSequence, back: (() -> Unit)?) {
            sheet.removeAllViews()
            sheet.addView(View(a).apply { background = a.rounded(a.color(R.color.divider), 999) },
                LinearLayout.LayoutParams(a.dp(38), a.dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = a.dp(8) })
            val top = horizontal(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(8), a.dp(4), a.dp(8), a.dp(8)) }
            if (back != null) top.addView(a.iconButton(R.drawable.ic_l_arrow_left, a.getString(R.string.mn_back)) { back() }, LinearLayout.LayoutParams(a.dp(44), a.dp(44)))
            top.addView(a.textView(head, 17f).apply { medium(); padStart(a.dp(6)) }, LinearLayout.LayoutParams(0, -2, 1f))
            sheet.addView(top, matchWrap())
            val card = a.groupCard()
            level.forEachIndexed { i, n0 ->
                val n = if (n0.children.size == 1 && n0.action == null) n0.children[0] else n0
                if (i > 0) card.addView(a.divider(if (n.icon != null) 64 else 16))
                val trailing = when {
                    n.checked == true -> a.lucide(R.drawable.ic_l_circle_check, 20, a.color(R.color.accent))
                    n.checked == false -> a.lucide(R.drawable.ic_l_square, 18, a.color(R.color.muted))
                    else -> null
                }
                card.addView(a.categoryRow(n.icon, n.title, n.sub, trailing, chevron = n.children.isNotEmpty()) {
                    if (n.children.isNotEmpty()) render(n.children, n.title) { render(level, head, back) }
                    else { d.dismiss(); n.action?.invoke() }
                }, matchWrap())
            }
            sheet.addView(card, matchWrap())
        }
        render(nodes, title, null)
        d.setContentView(scroll)
        d.window?.let { w ->
            w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            w.setGravity(Gravity.BOTTOM)
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            w.decorView.layoutDirection = a.window.decorView.layoutDirection
        }
        d.show()
        return d
    }
}

// ------------------------------------------------------------------------------------------ step timeline

/** Draws the vertical timeline line (and nothing else) on the leading side of a column. */
class TimelineLine(ctx: Context, private val xDp: Int) : android.graphics.drawable.Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ctx.color(R.color.timeline_line); strokeWidth = ctx.dp(2).toFloat() }
    private val x = ctx.dp(xDp).toFloat()
    private val rtl = ctx.isRtl()
    var fromY = 0f; var toY = -1f
    override fun draw(c: Canvas) {
        val b = bounds
        val cx = if (rtl) b.right - x else b.left + x
        c.drawLine(cx, b.top + fromY, cx, if (toY < 0) b.bottom.toFloat() else b.top + toY, p)
    }
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(cf: android.graphics.ColorFilter?) = Unit
    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}

/**
 * 3.5 agent step timeline (online chat and offline agent): one header for the whole run ("۱۱ فرمان · ۲ مرحلهٔ دیگر ·
 * ۲۶٫۷ث" + chevron), and when open the groups, each expandable to its steps (icon, label, detail, duration), with the
 * narration lines as dots on the line. Pure view building; expansion state lives in the caller ([open] / [toggle]).
 */
object TimelineUi {
    fun icon(k: StepTimeline.Kind): Int = when (k) {
        StepTimeline.Kind.COMMAND -> R.drawable.ic_l_terminal
        StepTimeline.Kind.EDIT -> R.drawable.ic_l_file_pen
        StepTimeline.Kind.READ -> R.drawable.ic_l_file_text
        StepTimeline.Kind.SEARCH -> R.drawable.ic_l_file_search
        StepTimeline.Kind.WEB -> R.drawable.ic_l_globe
        StepTimeline.Kind.MEMORY -> R.drawable.ic_l_brain
        StepTimeline.Kind.PHONE -> R.drawable.ic_l_smartphone
        StepTimeline.Kind.SKILL -> R.drawable.ic_l_book_open_check
        StepTimeline.Kind.THINK -> R.drawable.ic_l_sparkles
        StepTimeline.Kind.OTHER -> R.drawable.ic_l_puzzle
    }

    private fun Context.fa() = resources.configuration.locales[0].language == "fa"

    private fun Context.timeText(ms: Long): TextView = textView(StepTimeline.seconds(ms, fa()), 13f, R.color.muted).apply {
        maxLines = 1; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun Context.chev(open: Boolean): ImageView =
        lucide(if (open) R.drawable.ic_l_chevron_up else R.drawable.ic_l_chevron_down, 18, color(R.color.muted))

    /** One header line: icon, title (+ muted subtitle), time, optional chevron. */
    private fun Context.line(iconRes: Int, title: CharSequence, sub: CharSequence?, ms: Long, open: Boolean?, error: Boolean, running: Boolean,
                             iconDp: Int = 22, onClick: (() -> Unit)?): LinearLayout {
        val row = horizontal(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, dp(7))
            minimumHeight = dp(40)
            if (onClick != null) { isClickable = true; isFocusable = true; background = rowRipple(); setOnClickListener { onClick() } }
        }
        val iconBox = android.widget.FrameLayout(this).apply { background = rounded(color(R.color.surface), 8) }
        iconBox.addView(lucide(iconRes, iconDp - 4, color(if (error) R.color.error_text else R.color.icon)),
            android.widget.FrameLayout.LayoutParams(dp(iconDp - 4), dp(iconDp - 4), Gravity.CENTER))
        row.addView(iconBox, LinearLayout.LayoutParams(dp(iconDp + 4), dp(iconDp + 4)).apply { marginEnd = dp(10) })
        val t = textView(title, 14.5f, if (error) R.color.error_text else R.color.text).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val texts = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL }
        texts.addView(t, wrapWrap())
        if (!sub.isNullOrEmpty()) texts.addView(textView(sub, 13.5f, R.color.muted).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            // the detail reads in the screen's direction, right after the label (a gap of 10dp)
            textDirection = View.TEXT_DIRECTION_LOCALE; textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        if (running) row.addView(android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleSmall).apply {
            indeterminateTintList = ColorStateList.valueOf(color(R.color.accent)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(6) })
        else if (ms > 0) row.addView(timeText(ms), wrapWrap().apply { marginStart = dp(8) })
        if (open != null) row.addView(chev(open), LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(6) })
        row.contentDescription = listOfNotNull(title, sub, StepTimeline.seconds(ms, fa()).takeIf { it.isNotEmpty() }).joinToString(", ")
        return row
    }

    private fun Context.narration(text: String): LinearLayout {
        val row = horizontal(this).apply { gravity = Gravity.TOP; setPadding(0, dp(6), 0, dp(6)) }
        val dotBox = android.widget.FrameLayout(this)
        dotBox.addView(dot(color(R.color.timeline_line), 9), android.widget.FrameLayout.LayoutParams(dp(9), dp(9), Gravity.CENTER))
        row.addView(dotBox, LinearLayout.LayoutParams(dp(26), dp(20)).apply { marginEnd = dp(10) })
        row.addView(textView(text, 14f, R.color.muted).apply {
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG; setLineSpacing(0f, 1.15f)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        return row
    }

    /**
     * The whole timeline for [entries]. [open] answers "is this key expanded" (the run header uses [runKey]);
     * [toggle] flips a key; [detail] builds a step's input/output card when a step is opened (null = no card).
     */
    fun build(ctx: Context, runKey: String, entries: List<StepTimeline.Entry>, open: (String) -> Boolean, toggle: (String) -> Unit,
              detail: (StepTimeline.Step) -> View?): LinearLayout = with(ctx) {
        val fa = fa()
        val totals = StepTimeline.totals(entries)
        val col = vertical(this).apply { tag = "timeline" }
        val runOpen = open(runKey)
        val headIcon = if (totals.commands > 0) R.drawable.ic_l_terminal else R.drawable.ic_l_list_checks
        col.addView(line(headIcon, StepTimeline.headline(totals, fa), null, totals.durationMs, runOpen, totals.errors > 0, totals.running) { toggle(runKey) }.apply {
            tag = "tl-head"; contentDescription = getString(R.string.tl_toggle) + ": " + contentDescription
        }, matchWrap())
        if (!runOpen) {
            // folded: only what is happening now (the running step), so a long run stays one line
            entries.lastOrNull()?.let { e ->
                if (totals.running && e is StepTimeline.Entry.Group) e.steps.lastOrNull()?.let { s ->
                    col.addView(line(icon(s.kind), StepTimeline.kindLabel(s.kind, fa), Bidi.ltr(s.detail), 0, null, false, true, 20, null).apply {
                        padStart(dp(18), dp(2), dp(2))
                    }, matchWrap())
                }
            }
            return col
        }
        val body = vertical(this).apply {
            setPadding(0, 0, 0, dp(2))
            background = TimelineLine(this@with, 13).apply { fromY = 0f }
        }
        for (e in entries) when (e) {
            is StepTimeline.Entry.Narration -> body.addView(narration(e.text), matchWrap())
            is StepTimeline.Entry.Group -> {
                val gOpen = open(e.key)
                val (main, sub) = StepTimeline.groupTitle(e, fa)
                val g = e.steps.first()
                body.addView(line(if (e.commands == e.steps.size) R.drawable.ic_l_terminal else icon(g.kind), main, sub, e.durationMs, gOpen, e.errors > 0, e.running) { toggle(e.key) }, matchWrap())
                if (gOpen) {
                    val nested = vertical(this).apply { padStart(dp(22)); background = TimelineLine(this@with, 34) }
                    for (s in e.steps) {
                        val sKey = "s:" + s.key
                        val sOpen = open(sKey)
                        val failed = s.state == StepTimeline.State.FAILED || s.state == StepTimeline.State.DENIED
                        nested.addView(line(icon(s.kind), StepTimeline.kindLabel(s.kind, fa), Bidi.ltr(s.detail), s.durationMs, null, failed,
                            s.state == StepTimeline.State.RUNNING || s.state == StepTimeline.State.WAITING, 20) { toggle(sKey) }, matchWrap())
                        if (sOpen) detail(s)?.let { nested.addView(it, matchWrap().apply { marginStart = dp(30); bottomMargin = dp(6) }) }
                    }
                    body.addView(nested, matchWrap())
                }
            }
        }
        col.addView(body, matchWrap())
        col
    }
}

/** 3.5: «پرش به آخرین ↓» pill over a chat list (shown when scrolled up). */
fun Context.jumpPill(onClick: () -> Unit): LinearLayout = horizontal(this).apply {
    tag = "jump"
    gravity = Gravity.CENTER_VERTICAL
    setPadding(dp(16), dp(9), dp(12), dp(9))
    background = RippleDrawable(ColorStateList.valueOf(color(R.color.accent_soft)), raisedSurface(Tok.PILL), null)
    raise(Tok.ELEV_FLOAT)
    isClickable = true; isFocusable = true
    setOnClickListener { onClick() }
    addView(textView(getString(R.string.tl_jump), 14.5f).apply { medium() }, wrapWrap())
    addView(lucide(R.drawable.ic_l_arrow_down, 18), LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(8) })
    contentDescription = getString(R.string.tl_jump)
}

/** The folder name to show for a project path, null for the default projects folder or nothing. */
fun projectLabel(dir: String?): String? {
    val d = dir?.trim()?.trimEnd('/') ?: return null
    if (d.isEmpty() || d == com.ayar.agent.runtime.GuestSetup.PROJECTS) return null
    return com.ayar.agent.chat.SessionFilter.folderName(d)
}


/** Padding on the reading-start side, resolved now from the context's direction (robust for views built off-screen). */
fun View.padStart(start: Int, top: Int = 0, bottom: Int = 0) {
    if (context.isRtl()) setPadding(0, top, start, bottom) else setPadding(start, top, 0, bottom)
}
