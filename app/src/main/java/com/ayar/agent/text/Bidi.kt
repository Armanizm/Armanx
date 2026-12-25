package com.ayar.agent.text

/**
 * Helpers for mixed Persian/English text. Android lays out each paragraph by its own first strong character
 * when textDirection=firstStrong; these helpers decide direction for whole messages and isolate embedded
 * runs (file names, commands, model ids) so they do not scramble neighbouring punctuation.
 */
object Bidi {
    const val FSI = '\u2068'
    const val LRI = '\u2066'
    const val RLI = '\u2067'
    const val PDI = '\u2069'

    fun isRtlChar(c: Char): Boolean {
        val d = Character.getDirectionality(c)
        return d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
    }

    fun isLtrChar(c: Char): Boolean = Character.getDirectionality(c) == Character.DIRECTIONALITY_LEFT_TO_RIGHT

    /** Direction of the first strong character; null when there is none (digits, symbols, empty). */
    fun firstStrongRtl(s: CharSequence): Boolean? {
        var inCode = false
        for (c in s) {
            if (c == '`') { inCode = !inCode; continue }
            if (inCode) continue
            if (isRtlChar(c)) return true
            if (isLtrChar(c)) return false
        }
        return null
    }

    /** Overall direction of a message: RTL when it has any meaningful Persian/Arabic share (≥ 30% of letters). */
    fun isMostlyRtl(s: CharSequence, threshold: Double = 0.3): Boolean {
        var rtl = 0
        var ltr = 0
        for (c in s) {
            if (isRtlChar(c)) rtl++ else if (isLtrChar(c)) ltr++
        }
        if (rtl + ltr == 0) return false
        return rtl.toDouble() / (rtl + ltr) >= threshold
    }

    /** Wraps [s] in a first-strong isolate so it keeps its own direction inside surrounding text. */
    fun isolate(s: CharSequence): String = "$FSI$s$PDI"

    /** Wraps [s] in a left-to-right isolate (paths, commands, code, model ids). */
    fun ltr(s: CharSequence): String = "$LRI$s$PDI"

    fun stripControls(s: String): String = s.filterNot { it == FSI || it == LRI || it == RLI || it == PDI || it == '\u200E' || it == '\u200F' }

    private val LTR_RUN = Regex("[A-Za-z0-9_./\\\\:@#~+\\-]*[A-Za-z][A-Za-z0-9_./\\\\:@#~+\\-]*(?:\\s+[A-Za-z0-9_./\\\\:@#~+\\-]*[A-Za-z][A-Za-z0-9_./\\\\:@#~+\\-]*)*")

    /**
     * In an RTL paragraph, isolates each Latin run (words, paths, flags) so trailing punctuation and numbers stay
     * where a Persian reader expects them. LTR paragraphs are returned unchanged.
     */
    fun isolateLatinRuns(s: String): String {
        if (firstStrongRtl(s) != true) return s
        return LTR_RUN.replace(s) { m -> ltr(m.value) }
    }

    private val FA_DIGITS = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')

    /** 3.5: Persian digits only when the app speaks Persian. */
    fun toPersianDigitsIf(s: String, fa: Boolean): String = if (fa) toPersianDigits(s) else s

    fun toPersianDigits(s: String): String = buildString(s.length) {
        for (c in s) append(if (c in '0'..'9') FA_DIGITS[c - '0'] else c)
    }

    /** Converts Persian/Arabic-Indic digits to ASCII, e.g. for a port typed on a Persian keyboard. */
    fun toAsciiDigits(s: String): String = buildString(s.length) {
        for (c in s) append(
            when (c) {
                in '۰'..'۹' -> '0' + (c - '۰')
                in '٠'..'٩' -> '0' + (c - '٠')
                else -> c
            }
        )
    }
}
