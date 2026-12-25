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

    // ---------------------------------------------------------------- 3.5.2: commands, paths and URLs in Persian text

    private const val PERSIAN = "\u0600-\u06FF\u200c"
    /** Command words that start an LTR command run (the run continues over its arguments, quoted ones included). */
    private val CMD_WORDS = "armanx-[a-z]+|apt-get|apt|pip3?|npm|npx|git|curl|wget|python3?|bash|kiwix-serve|tesseract|piper|whisper|pandoc|ffmpeg|opencode|gradle|\\./gradlew"
    private val INLINE = Regex(
        // 1) URLs
        "https?://[^\\s«»\"'،؛)]+[^\\s«»\"'،؛).,:!?]" +
        // 2) commands with their arguments: plain tokens or "quoted" (Persian allowed inside quotes)
        "|\\b(?:$CMD_WORDS)(?![\\w.-])(?:[ \\t]+(?:\"[^\"\\n]*\"|'[^'\\n]*'|[^\\s$PERSIAN«»،؛()]+))*" +
        // 3) absolute or home paths (/etc/apt/sources.list, ~/storage, /sdcard/Download)
        "|(?<![\\w/])~?/[A-Za-z0-9_.@+-]+(?:/[A-Za-z0-9_.@+-]*)*" +
        // 4) bare domains and file names (ports.ubuntu.com, hf-mirror.com, out.wav, AGENTS.md)
        "|\\b[A-Za-z0-9][A-Za-z0-9-]*(?:\\.[A-Za-z0-9-]+)+(?:/[^\\s«»،؛)]*)?"
    )

    /**
     * 3.5.2: in an RTL paragraph, wraps every command (with its arguments), path, URL and domain in a left-to-right
     * isolate (U+2066…U+2069), so «آینهٔ apt: https://ports.ubuntu.com/ubuntu-ports/» keeps its slash at the end and
     * «دستور armanx-tts "متن" out.wav» reads as one command. LTR paragraphs and already isolated text stay unchanged.
     */
    fun ltrInline(s: String, rtlUi: Boolean? = null): String =
        if ('\n' in s) s.split('\n').joinToString("\n") { line(it, rtlUi) } else line(s, rtlUi)

    /** Every LTR piece: the [INLINE] kinds first, then any other run of Latin words («Hugging Face», «pandas»). */
    private val ALL = Regex(INLINE.pattern + "|" + LTR_RUN.pattern)
    private val CMD_START = Regex("^(?:$CMD_WORDS)(?![\\w.-])")

    /**
     * One paragraph: mostly Persian → isolate the LTR pieces, and when it starts with a Latin word (e.g. «piper با
     * صدای فارسی…») put an RLM in front so the paragraph itself still lays out right-to-left.
     */
    private fun line(s: String, rtlUi: Boolean?): String {
        val plain = stripControls(s)
        // RTL paragraph: starts with Persian, or is mostly Persian, or (Persian app) has any Persian at all
        val rtl = firstStrongRtl(plain) == true || isMostlyRtl(plain) || (rtlUi == true && plain.any { isRtlChar(it) })
        if (s.isEmpty() || !rtl) return s
        val wrapped = wrapRuns(s)
        return if (firstStrongRtl(plain) == false) "\u200F" + wrapped else wrapped
    }

    private fun wrapRuns(s: String): String {
        val out = StringBuilder(s.length + 16)
        var last = 0
        var pendingBreak = false // 3.5.3: a command block ended; the rest of the text starts a new paragraph
        fun text(t: String) {
            if (!pendingBreak) { out.append(t); return }
            val rest = t.trimStart(' ', '\t')
            if (rest.isEmpty()) return
            out.append('\n').append(rest); pendingBreak = false
        }
        for (m in ALL.findAll(s)) {
            val r = m.range
            // skip what is already inside an isolate
            val before = s.substring(0, r.first)
            if (before.count { it == LRI || it == FSI || it == RLI } > before.count { it == PDI }) continue
            // a command never breaks across lines (its pieces would swap places): no-break spaces inside it
            // sentence punctuation after a name stays outside (in RTL it belongs at the sentence's end, on the left)
            val core = m.value.trimEnd('.', ',', ':', ';', '!', '?').ifEmpty { m.value }
            val tail = m.value.substring(core.length)
            val isCmd = CMD_START.containsMatchIn(core)
            val v = if (isCmd) core.replace(' ', '\u00A0') else core
            text(s.substring(last, r.first))
            if (isCmd && RTL_ARG.containsMatchIn(core)) {
                // 3.5.3: a command with a quoted Persian argument (`armanx-wiki "پرسش"`) goes on its own left-to-right
                // line (LRM first, so the first-strong paragraph is LTR). Inside an RTL paragraph Android drew the
                // argument before the command name, isolates or not (checked with Robolectric renders).
                while (out.isNotEmpty() && (out.last() == ' ' || out.last() == '\t')) out.setLength(out.length - 1)
                if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
                out.append('\u200E').append(ltr(v)).append(tail)
                pendingBreak = true
            } else out.append(ltr(v)).append(tail)
            last = r.last + 1
        }
        text(s.substring(last))
        return out.toString()
    }

    /** 3.5.3: a quoted argument with Persian inside a command (`armanx-wiki "پرسش"`). */
    private val RTL_ARG = Regex("\"[^\"\\n]*[$PERSIAN][^\"\\n]*\"|'[^'\\n]*[$PERSIAN][^'\\n]*'")

    /** 3.5.3: true when [cmd] has a quoted Persian argument (such a command is shown on its own LTR line). */
    fun hasRtlArg(cmd: String): Boolean = RTL_ARG.containsMatchIn(cmd)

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
