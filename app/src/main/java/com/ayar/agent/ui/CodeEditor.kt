package com.ayar.agent.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import com.ayar.agent.R
import com.ayar.agent.files.EditorLimits
import com.ayar.agent.files.Syntax
import com.ayar.agent.files.UndoStack

/**
 * 2.4 code editor: a monospace EditText with a line-number gutter, syntax colours ([Syntax]), undo/redo
 * ([UndoStack]) and RTL-safe text: code files are left-to-right paragraphs (Persian strings and comments inside still
 * read right-to-left), text and Markdown files take each line's direction from its first letter (Android applies the
 * heuristic per paragraph). Lines wrap by default, which keeps Persian lines readable.
 */
@SuppressLint("ViewConstructor")
class CodeEditor(ctx: Context, private val palette: Palette) : EditText(ctx) {
    data class Palette(
        val gutterBg: Int, val gutterText: Int, val currentLine: Int,
        val keyword: Int, val type: Int, val string: Int, val number: Int, val comment: Int,
        val meta: Int, val tag: Int, val attr: Int, val key: Int, val heading: Int,
    )

    /** Marks our colour spans so a re-colour removes only them. */
    private class SyntaxSpan(c: Int) : ForegroundColorSpan(c)

    val undo = UndoStack()
    var lang: Syntax.Lang = Syntax.PLAIN
        set(v) {
            field = v
            // code reads left to right (a Persian string or comment inside still reads right to left);
            // prose (text, Markdown) takes each line's direction from its first letter
            textDirection = if (v.family == Syntax.Family.PLAIN || v.family == Syntax.Family.MARKDOWN) View.TEXT_DIRECTION_FIRST_STRONG_LTR
            else View.TEXT_DIRECTION_LTR
            scheduleHighlight()
        }
    var onEdited: (() -> Unit)? = null
    var onCaret: (() -> Unit)? = null

    private var applying = false
    private var pendingRemoved = ""
    private val ui = Handler(Looper.getMainLooper())
    private val gutterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; textAlign = Paint.Align.RIGHT }
    private val gutterFill = Paint()
    private val linePaint = Paint()
    private var gutterWidth = 0
    /** Start offsets of the logical lines (recomputed after each edit). */
    private var lineStarts = intArrayOf(0)
    private var lineStartsDirty = true

    init {
        typeface = Typeface.MONOSPACE
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        gravity = Gravity.TOP or Gravity.START
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        // per paragraph: the first strong letter decides (Persian line → RTL), LTR when there is none
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG_LTR
        textAlignment = View.TEXT_ALIGNMENT_GRAVITY
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        background = null
        isVerticalScrollBarEnabled = true
        setHorizontallyScrolling(false)
        setLineSpacing(0f, 1.1f)
        gutterPaint.color = palette.gutterText
        gutterFill.color = palette.gutterBg
        linePaint.color = palette.currentLine
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
                if (!applying) pendingRemoved = s.subSequence(start, start + count).toString()
            }

            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                if (!applying) undo.record(start, pendingRemoved, s.subSequence(start, start + count).toString())
                lineStartsDirty = true
            }

            override fun afterTextChanged(s: Editable) {
                if (!applying) onEdited?.invoke()
                scheduleHighlight()
            }
        })
        updateGutter()
    }

    /** Replaces the whole text without recording an undo step. */
    fun load(text: String) {
        applying = true
        setText(text)
        applying = false
        undo.clear()
        lineStartsDirty = true
        updateGutter()
        scheduleHighlight()
    }

    fun doUndo(): Boolean = applyEdit(undo.undo())
    fun doRedo(): Boolean = applyEdit(undo.redo())

    private fun applyEdit(e: UndoStack.Edit?): Boolean {
        e ?: return false
        val t = text ?: return false
        if (e.start + e.removed.length > t.length) return false
        applying = true
        t.replace(e.start, e.start + e.removed.length, e.inserted)
        applying = false
        setSelection((e.start + e.inserted.length).coerceAtMost(t.length))
        onEdited?.invoke()
        return true
    }

    /** A replace the user asked for (find/replace): recorded as one undo step. */
    fun replaceRange(start: Int, end: Int, with: String) {
        undo.seal()
        text?.replace(start, end, with)
        undo.seal()
    }

    private val highlightTask = Runnable { highlight() }

    private fun scheduleHighlight() {
        ui.removeCallbacks(highlightTask)
        ui.postDelayed(highlightTask, 220)
    }

    private fun highlight() {
        val t = text ?: return
        t.getSpans(0, t.length, SyntaxSpan::class.java).forEach { t.removeSpan(it) }
        if (lang.family == Syntax.Family.PLAIN || t.length > EditorLimits.HIGHLIGHT_BYTES) return
        val tokens = Syntax.tokenize(t, lang)
        for (tok in tokens.take(MAX_SPANS)) {
            if (tok.end <= tok.start || tok.end > t.length) continue
            t.setSpan(SyntaxSpan(colorOf(tok.kind)), tok.start, tok.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun colorOf(k: Syntax.Kind) = when (k) {
        Syntax.Kind.KEYWORD -> palette.keyword
        Syntax.Kind.TYPE -> palette.type
        Syntax.Kind.STRING -> palette.string
        Syntax.Kind.NUMBER -> palette.number
        Syntax.Kind.COMMENT -> palette.comment
        Syntax.Kind.META -> palette.meta
        Syntax.Kind.TAG -> palette.tag
        Syntax.Kind.ATTR -> palette.attr
        Syntax.Kind.KEY -> palette.key
        Syntax.Kind.HEADING -> palette.heading
    }

    fun setWrap(wrap: Boolean) {
        setHorizontallyScrolling(!wrap)
        requestLayout()
    }

    override fun setTextSize(unit: Int, size: Float) {
        super.setTextSize(unit, size)
        gutterPaint?.textSize = textSize * 0.85f
        updateGutter()
    }

    private fun logicalLines(): IntArray {
        if (!lineStartsDirty) return lineStarts
        val t = text ?: return lineStarts
        var n = 1
        for (i in 0 until t.length) if (t[i] == '\n') n++
        val arr = IntArray(n)
        var k = 1
        for (i in 0 until t.length) if (t[i] == '\n') arr[k++] = i + 1
        lineStarts = arr
        lineStartsDirty = false
        return arr
    }

    private fun updateGutter() {
        val p = gutterPaint ?: return
        val digits = maxOf(3, logicalLines().size.toString().length)
        val w = (p.measureText("0".repeat(digits)) + resources.displayMetrics.density * 14).toInt()
        if (w != gutterWidth) {
            gutterWidth = w
            setPadding(w + (resources.displayMetrics.density * 8).toInt(), paddingTop, paddingRight, paddingBottom)
        }
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        onCaret?.invoke()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val l = layout
        if (l != null) {
            // highlight the caret's line
            val sel = selectionStart
            if (sel >= 0 && sel == selectionEnd) {
                val line = l.getLineForOffset(sel)
                canvas.drawRect(scrollX.toFloat(), (l.getLineTop(line) + totalPaddingTop).toFloat(),
                    (scrollX + width).toFloat(), (l.getLineBottom(line) + totalPaddingTop).toFloat(), linePaint)
            }
        }
        super.onDraw(canvas)
        if (l == null) return
        updateGutter()
        val starts = logicalLines()
        val top = scrollY
        val first = l.getLineForVertical(maxOf(0, top - totalPaddingTop))
        val last = l.getLineForVertical(top + height)
        canvas.drawRect(scrollX.toFloat(), top.toFloat(), (scrollX + gutterWidth).toFloat(), (top + height).toFloat(), gutterFill)
        val x = scrollX + gutterWidth - resources.displayMetrics.density * 6
        for (vl in first..last) {
            val off = l.getLineStart(vl)
            val isFirstOfLogical = vl == 0 || (off > 0 && text!![off - 1] == '\n')
            if (!isFirstOfLogical) continue
            val logical = java.util.Arrays.binarySearch(starts, off).let { if (it >= 0) it + 1 else -it - 1 }
            canvas.drawText(logical.toString(), x, (l.getLineBaseline(vl) + totalPaddingTop).toFloat(), gutterPaint)
        }
    }

    /** Caret position as 1-based (line, column). */
    fun caretLineCol(): Pair<Int, Int> {
        val starts = logicalLines()
        val off = selectionStart.coerceAtLeast(0)
        val idx = java.util.Arrays.binarySearch(starts, off).let { if (it >= 0) it else -it - 2 }.coerceAtLeast(0)
        return (idx + 1) to (off - starts[idx] + 1)
    }

    fun lineCount(): Int = logicalLines().size

    companion object {
        private const val MAX_SPANS = 40_000

        fun palette(ctx: Context): Palette {
            val night = Brand.isNight(ctx)
            fun c(s: String) = android.graphics.Color.parseColor(s)
            return if (night) Palette(
                gutterBg = c("#111833"), gutterText = c("#6B7390"), currentLine = c("#1A2246"),
                keyword = c("#C792EA"), type = c("#82AAFF"), string = c("#C3E88D"), number = c("#F78C6C"), comment = c("#7A84A8"),
                meta = c("#FFCB6B"), tag = c("#F07178"), attr = c("#FFCB6B"), key = c("#89DDFF"), heading = c("#82AAFF"),
            ) else Palette(
                gutterBg = c("#F1EEFB"), gutterText = c("#8A86A0"), currentLine = c("#F3EEFF"),
                keyword = c("#7C3AED"), type = c("#1D4ED8"), string = c("#15803D"), number = c("#C2410C"), comment = c("#6B7280"),
                meta = c("#A16207"), tag = c("#BE123C"), attr = c("#A16207"), key = c("#0E7490"), heading = c("#1D4ED8"),
            )
        }
    }
}
