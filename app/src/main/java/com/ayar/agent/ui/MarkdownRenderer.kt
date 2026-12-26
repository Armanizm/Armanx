package com.ayar.agent.ui

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.BulletSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.QuoteSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import com.ayar.agent.R
import com.ayar.agent.text.Bidi
import com.ayar.agent.text.Markdown

/**
 * Renders the prose part of Markdown (headings, nested lists, task lists, quotes, bold/italic/strike/code/links)
 * to Android spans. Every line starts with an RLM or LRM mark chosen by [Markdown.directions], so a Persian line
 * is laid out right-to-left and an English line left-to-right inside the same TextView (textDirection=firstStrong).
 */
object MarkdownRenderer {
    private const val RLM = '\u200F'
    private const val LRM = '\u200E'

    fun render(ctx: Context, prose: String, defaultRtl: Boolean = true): CharSequence {
        val out = SpannableStringBuilder()
        val codeBg = ctx.color(R.color.code_bg)
        val accent = ctx.color(R.color.accent)
        val muted = ctx.color(R.color.muted)
        val lines = prose.split('\n')
        val dirs = Markdown.directions(lines, defaultRtl)
        lines.forEachIndexed { idx, raw ->
            val line = Markdown.parseLine(raw)
            val rtl = dirs[idx]
            val start = out.length
            out.append(if (rtl) RLM else LRM)
            when (line.kind) {
                Markdown.LineKind.NUMBERED -> out.append(if (rtl) Bidi.toPersianDigits(line.marker) else line.marker).append(' ')
                Markdown.LineKind.TASK -> out.append(line.marker).append(' ')
                Markdown.LineKind.RULE -> out.append("────────")
                else -> Unit
            }
            val textStart = out.length
            // Inline code (paths, commands) is wrapped in LRI…PDI so it stays left-to-right inside Persian sentences.
            val inserts = line.spans.filter { it.style == Markdown.Style.CODE && it.start < it.end }
                .flatMap { listOf(it.start to Bidi.LRI, it.end to Bidi.PDI) }.sortedBy { it.first }
            val text = StringBuilder(line.text)
            for ((pos, ch) in inserts.asReversed()) text.insert(pos, ch)
            fun mapStart(p: Int) = textStart + p + inserts.count { it.first <= p }
            fun mapEnd(p: Int) = textStart + p + inserts.count { it.first < p }
            out.append(text)
            for (s in line.spans) {
                val a = mapStart(s.start)
                val b = mapEnd(s.end)
                if (a >= b) continue
                when (s.style) {
                    Markdown.Style.BOLD -> out.setSpan(StyleSpan(Typeface.BOLD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    Markdown.Style.ITALIC -> out.setSpan(StyleSpan(Typeface.ITALIC), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    Markdown.Style.STRIKE -> out.setSpan(StrikethroughSpan(), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    Markdown.Style.CODE -> {
                        out.setSpan(TypefaceSpan("monospace"), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        out.setSpan(BackgroundColorSpan(codeBg), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    Markdown.Style.LINK -> {
                        out.setSpan(linkSpan(s.url, accent), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) // 4.1: armanx:// opens in the app
                        out.setSpan(ForegroundColorSpan(accent), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
            }
            val end = out.length
            if (line.indent > 0 && end > start) {
                out.setSpan(LeadingMarginSpan.Standard(ctx.dp(14) * line.indent), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            when (line.kind) {
                Markdown.LineKind.H1 -> heading(out, start, end, 1.35f)
                Markdown.LineKind.H2 -> heading(out, start, end, 1.2f)
                Markdown.LineKind.H3 -> heading(out, start, end, 1.08f)
                Markdown.LineKind.BULLET -> if (end > start) out.setSpan(BulletSpan(ctx.dp(8), accent), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                Markdown.LineKind.NUMBERED, Markdown.LineKind.TASK ->
                    if (end > start) out.setSpan(LeadingMarginSpan.Standard(ctx.dp(4)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                Markdown.LineKind.QUOTE -> if (end > start) {
                    out.setSpan(QuoteSpan(muted), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(ForegroundColorSpan(muted), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                Markdown.LineKind.RULE -> out.setSpan(ForegroundColorSpan(muted), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                Markdown.LineKind.PLAIN -> Unit
            }
            if (idx < lines.size - 1) out.append('\n')
        }
        return out
    }

    /** One table cell: inline Markdown (bold, code, links) without line-level markup. */
    fun renderInline(ctx: Context, src: String): CharSequence {
        val line = Markdown.inline(src)
        val out = SpannableStringBuilder(line.text)
        for (s in line.spans) {
            if (s.start >= s.end) continue
            when (s.style) {
                Markdown.Style.BOLD -> out.setSpan(StyleSpan(Typeface.BOLD), s.start, s.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                Markdown.Style.ITALIC -> out.setSpan(StyleSpan(Typeface.ITALIC), s.start, s.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                Markdown.Style.STRIKE -> out.setSpan(StrikethroughSpan(), s.start, s.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                Markdown.Style.CODE -> {
                    out.setSpan(TypefaceSpan("monospace"), s.start, s.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(BackgroundColorSpan(ctx.color(R.color.code_bg)), s.start, s.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                Markdown.Style.LINK -> {
                    out.setSpan(linkSpan(s.url, ctx.color(R.color.accent)), s.start, s.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(ForegroundColorSpan(ctx.color(R.color.accent)), s.start, s.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        return out
    }

    /** 4.1: an `armanx://` link is the app's own (Android knows no app for that scheme); everything else stays a URL. */
    private fun linkSpan(url: String?, tint: Int): Any =
        if (url != null && com.ayar.agent.chat.AppLink.parse(url) != null) AppLinks.Span(url, tint) else URLSpan(url)

    private fun heading(out: SpannableStringBuilder, a: Int, b: Int, size: Float) {
        if (a >= b) return
        out.setSpan(StyleSpan(Typeface.BOLD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        out.setSpan(RelativeSizeSpan(size), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}
