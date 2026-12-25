package com.ayar.agent.ui

import android.app.Activity
import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.ayar.agent.R
import com.ayar.agent.agent.AgentTools
import com.ayar.agent.agent.ToolCall
import com.ayar.agent.files.ZipInspect
import com.ayar.agent.text.Bidi
import java.io.File

/**
 * 3.4: the views of the zip chip and the source-project mode, kept out of the chat screen so Robolectric renders them
 * on their own (ProjectScreensTest): the zip chip, the zip summary sheet, the project bar and the diff approval card body.
 */
object ProjectUi {
    fun fa(n: Int) = Bidi.toPersianDigits(n.toString())

    /** «📦 app.zip · زیپ · ۱۲ فایل ✕». */
    fun zipChip(a: Activity, name: String, files: Int, onClick: () -> Unit): TextView =
        a.chip("📦 " + com.ayar.agent.files.FileKinds.displayName(name) + " · " + a.getString(R.string.zp_chip, fa(files)) + "   ✕", onClick).apply {
            contentDescription = name + " · " + a.getString(R.string.zp_chip, files.toString())
        }

    /** The summary sheet: counts and the first lines of the tree; actions «باز کردن به‌عنوان پروژه» / «حذف». */
    fun zipSummary(a: Activity, name: String, zip: File?, onOpen: (() -> Unit)?, onRemove: (() -> Unit)?) {
        val body = vertical(a).apply { setPadding(a.dp(20), a.dp(8), a.dp(20), a.dp(4)) }
        val text = if (zip == null || !zip.isFile) a.getString(R.string.zp_gone) else {
            val l = ZipInspect.list(zip)
            if (l.problem != null) ZipInspect.message(l.problem, l.detail) else ZipInspect.tree(l, 40)
        }
        body.addView(a.ltrText(text, 12f).apply {
            textDirection = View.TEXT_DIRECTION_LTR; setTextIsSelectable(true)
            background = a.rounded(a.color(R.color.code_bg), 14); setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(8))
        }, matchWrap())
        val b = AlertDialog.Builder(a).setTitle(a.getString(R.string.zp_summary_title, name))
            .setView(ScrollView(a).apply { addView(body) })
            .setNegativeButton(R.string.zp_close, null)
        if (onOpen != null && zip != null && zip.isFile) b.setPositiveButton(R.string.zp_open_project) { _, _ -> onOpen() }
        if (onRemove != null) b.setNeutralButton(R.string.zp_remove) { _, _ -> onRemove() }
        b.show()
    }

    /** The bar above the composer while a chat is in project mode. */
    fun projectBar(a: Activity, name: String, files: Int, undoable: Int, onUndo: () -> Unit, onExport: () -> Unit, onFiles: () -> Unit, onLeave: () -> Unit): View {
        val box = vertical(a).apply {
            background = a.rounded(a.color(R.color.glass), 18, a.color(R.color.glass_stroke))
            setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(6))
        }
        val head = horizontal(a).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(a.glyphBadge(R.drawable.ic_l_folder, a.brandColors(), 26).apply {
            imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE) }, LinearLayout.LayoutParams(a.dp(26), a.dp(26)).apply { marginEnd = a.dp(8) })
        val titles = vertical(a)
        titles.addView(a.textView(a.getString(R.string.pj_bar, name), 14f, R.color.text).medium().apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }, matchWrap())
        titles.addView(a.hint(a.getString(R.string.pj_bar_files, fa(files), fa(undoable))), matchWrap())
        head.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        // «بستن پروژه» as a ✕ in the corner, so the three actions below fit on a phone without scrolling
        head.addView(a.iconButton(R.drawable.ic_l_x, a.getString(R.string.pj_leave)) { onLeave() }, LinearLayout.LayoutParams(a.dp(40), a.dp(40)))
        box.addView(head, matchWrap())
        val row = horizontal(a).apply { setPadding(0, a.dp(6), 0, 0) }
        row.addView(a.chip("↶ " + a.getString(R.string.pj_undo), onUndo).apply { isEnabled = undoable > 0; alpha = if (undoable > 0) 1f else 0.45f }, wrapWrap().apply { marginEnd = a.dp(6) })
        row.addView(a.chip("📦 " + a.getString(R.string.pj_export), onExport), wrapWrap().apply { marginEnd = a.dp(6) })
        row.addView(a.chip("📁 " + a.getString(R.string.pj_files), onFiles), wrapWrap())
        box.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(row) }, matchWrap())
        return box
    }

    /** Approval card body for edit_file: file, +/− counts, «قابل بازگرداندن» and the colored diff (or why it fails). */
    fun diffHead(a: Activity, call: ToolCall, preview: String?): View {
        val box = vertical(a)
        val row = horizontal(a).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(a.glyphBadge(R.drawable.ic_l_square_pen, a.brandColors(), 30).apply {
            imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE) }, LinearLayout.LayoutParams(a.dp(30), a.dp(30)).apply { marginEnd = a.dp(8) })
        val path = call.str("path")
        row.addView(a.textView(a.getString(R.string.pj_diff_title) + " · " + path.substringAfterLast('/'), 14f, R.color.text).medium(), LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(row, matchWrap())
        val p = preview.orEmpty()
        if (p.startsWith("⚠")) {
            box.addView(a.textView(a.getString(R.string.pj_diff_error, p.removePrefix("⚠").trim()), 13f, R.color.error_text), matchWrap().apply { topMargin = a.dp(6) })
            return box
        }
        val st = com.ayar.agent.files.TextDiff.countPatch(p)
        val chips = horizontal(a).apply { setPadding(0, a.dp(8), 0, a.dp(2)); isBaselineAligned = false }
        fun chip(text: String, bg: Int, fg: Int) = chips.addView(a.textView(text, 12f, fg).apply {
            background = a.rounded(a.color(bg), 999); setPadding(a.dp(9), a.dp(3), a.dp(9), a.dp(3)); maxLines = 1; isSingleLine = true
            textDirection = View.TEXT_DIRECTION_LTR
        }, wrapWrap().apply { marginEnd = a.dp(6) })
        chip("+${st.additions}  −${st.deletions}", R.color.goal_running_bg, R.color.goal_running_text)
        chips.addView(a.textView("↶ " + a.getString(R.string.pj_diff_chip), 12f, R.color.goal_done_text).apply {
            background = a.rounded(a.color(R.color.goal_done_bg), 999); setPadding(a.dp(9), a.dp(3), a.dp(9), a.dp(3)); maxLines = 1; isSingleLine = true
        }, wrapWrap())
        box.addView(chips, matchWrap())
        // the full path, left-to-right, wrapping instead of being cut
        box.addView(a.ltrText(path, 11.5f, R.color.muted).apply { textDirection = View.TEXT_DIRECTION_LTR; textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            layoutDirection = View.LAYOUT_DIRECTION_LTR }, matchWrap().apply { topMargin = a.dp(4) })
        val shown = p.lines().filter { !it.startsWith("---") && !it.startsWith("+++") }.take(80).joinToString("\n").trimEnd('\n')
        val code = a.ltrText(a.coloredPatch(shown).let { if (it.endsWith("\n")) it.subSequence(0, it.length - 1) else it }, 12f).apply {
            setTextIsSelectable(true); textDirection = View.TEXT_DIRECTION_LTR; textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            layoutDirection = View.LAYOUT_DIRECTION_LTR; gravity = Gravity.START; setHorizontallyScrolling(true)
            setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(8))
        }
        box.addView(HorizontalScrollView(a).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            background = a.rounded(a.color(R.color.code_bg), 14); addView(code, android.widget.FrameLayout.LayoutParams(-2, -2))
            isFillViewport = true
        }, matchWrap().apply { topMargin = a.dp(8) })
        return box
    }

    fun isEdit(call: ToolCall) = call.name == AgentTools.EDIT_FILE
}
