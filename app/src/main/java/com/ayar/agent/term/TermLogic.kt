package com.ayar.agent.term

/**
 * 2.4 terminal: the pure parts (extra-keys row, tab bookkeeping, colours, font size), unit-tested in TermLogicTest.
 * The emulator and the view themselves are Termux's terminal-emulator / terminal-view libraries (Apache 2.0).
 */
object ExtraKeys {
    enum class Key(val label: String, val desc: String) {
        ESC("ESC", "Escape"), TAB("TAB", "Tab"), CTRL("CTRL", "Control"), ALT("ALT", "Alt"),
        LEFT("←", "Left"), DOWN("↓", "Down"), UP("↑", "Up"), RIGHT("→", "Right"),
        PIPE("|", "|"), SLASH("/", "/"), DASH("-", "-"), TILDE("~", "~"),
        HOME("HOME", "Home"), END("END", "End"), PGUP("PGUP", "Page up"), PGDN("PGDN", "Page down"),
    }

    /** The row, left to right (always laid out left-to-right, even in the Persian UI). */
    val ROW = listOf(
        Key.ESC, Key.TAB, Key.CTRL, Key.ALT, Key.LEFT, Key.DOWN, Key.UP, Key.RIGHT,
        Key.PIPE, Key.SLASH, Key.DASH, Key.TILDE, Key.HOME, Key.END, Key.PGUP, Key.PGDN,
    )

    fun isModifier(k: Key) = k == Key.CTRL || k == Key.ALT

    /** xterm modifier parameter: 1 + shift(1) + alt(2) + ctrl(4). */
    private fun modParam(ctrl: Boolean, alt: Boolean) = 1 + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)

    /**
     * Bytes (as a string) a key sends to the program. Arrows/Home/End follow the program's cursor-key mode (vim, less
     * and htop switch to "application" mode: ESC O A instead of ESC [ A); with Ctrl/Alt they use xterm's
     * `ESC [ 1 ; m X` form. Printable keys with Ctrl give the control character, with Alt an ESC prefix.
     */
    fun bytes(k: Key, ctrl: Boolean = false, alt: Boolean = false, cursorApp: Boolean = false): String {
        val mod = modParam(ctrl, alt)
        fun cursor(c: Char) = when {
            mod > 1 -> "\u001b[1;$mod$c"
            cursorApp -> "\u001bO$c"
            else -> "\u001b[$c"
        }
        fun tilde(n: Int) = if (mod > 1) "\u001b[$n;$mod~" else "\u001b[$n~"
        return when (k) {
            Key.ESC -> if (alt) "\u001b\u001b" else "\u001b"
            Key.TAB -> if (ctrl) "\t" else if (alt) "\u001b\t" else "\t"
            Key.UP -> cursor('A')
            Key.DOWN -> cursor('B')
            Key.RIGHT -> cursor('C')
            Key.LEFT -> cursor('D')
            Key.HOME -> cursor('H')
            Key.END -> cursor('F')
            Key.PGUP -> tilde(5)
            Key.PGDN -> tilde(6)
            Key.PIPE, Key.SLASH, Key.DASH, Key.TILDE -> printable(k.label[0], ctrl, alt)
            Key.CTRL, Key.ALT -> ""
        }
    }

    /** A typed character with the one-shot Ctrl/Alt of the row applied. */
    fun printable(c: Char, ctrl: Boolean, alt: Boolean): String {
        var ch = c
        if (ctrl) ch = when (c) {
            in 'a'..'z' -> (c - 'a' + 1).toChar()
            in 'A'..'Z' -> (c - 'A' + 1).toChar()
            ' ', '2', '@' -> 0.toChar()
            '[', '3' -> 27.toChar()
            '\\', '4' -> 28.toChar()
            ']', '5' -> 29.toChar()
            '^', '6', '~' -> 30.toChar()
            '_', '7', '/', '-' -> 31.toChar()
            '8', '?' -> 127.toChar()
            else -> c
        }
        return if (alt) "\u001b$ch" else ch.toString()
    }

    /**
     * One-shot modifiers: a tap arms CTRL/ALT for the next key, a second tap (or a long press) locks it until tapped
     * again. Pure state machine.
     */
    class Modifiers {
        enum class State { OFF, ONCE, LOCKED }

        var ctrl = State.OFF; private set
        var alt = State.OFF; private set

        fun tap(k: Key) {
            when (k) {
                Key.CTRL -> ctrl = next(ctrl)
                Key.ALT -> alt = next(alt)
                else -> Unit
            }
        }

        fun lock(k: Key) {
            if (k == Key.CTRL) ctrl = if (ctrl == State.LOCKED) State.OFF else State.LOCKED
            if (k == Key.ALT) alt = if (alt == State.LOCKED) State.OFF else State.LOCKED
        }

        private fun next(s: State) = when (s) { State.OFF -> State.ONCE; State.ONCE -> State.LOCKED; State.LOCKED -> State.OFF }

        /** Reads Ctrl for one key and clears a one-shot. */
        fun consumeCtrl(): Boolean = (ctrl != State.OFF).also { if (ctrl == State.ONCE) ctrl = State.OFF }
        fun consumeAlt(): Boolean = (alt != State.OFF).also { if (alt == State.ONCE) alt = State.OFF }
        fun peekCtrl() = ctrl != State.OFF
        fun peekAlt() = alt != State.OFF
    }
}

/**
 * Tabs of the terminal. Generic so it is tested without Android; the app keeps [com.termux.terminal.TerminalSession]s
 * in it. Each tab has a stable number ("۱", "۲" …), reused once its tab is closed.
 */
class TabRegistry<T>(val max: Int = 8) {
    data class Tab<T>(val number: Int, val item: T, var name: String? = null)

    private val tabs = ArrayList<Tab<T>>()
    var current = -1; private set

    val size get() = tabs.size
    val isFull get() = tabs.size >= max
    fun all(): List<Tab<T>> = tabs.toList()
    fun currentTab(): Tab<T>? = tabs.getOrNull(current)
    fun indexOf(item: T) = tabs.indexOfFirst { it.item === item }

    fun add(item: T): Tab<T>? {
        if (isFull) return null
        val used = tabs.map { it.number }.toSet()
        val n = (1..max).first { it !in used }
        val t = Tab(n, item)
        tabs += t
        current = tabs.size - 1
        return t
    }

    fun select(index: Int) { if (index in tabs.indices) current = index }

    /** Removes [item]; the tab on its left (or the new first) becomes current. Returns the removed tab. */
    fun remove(item: T): Tab<T>? {
        val i = indexOf(item)
        if (i < 0) return null
        val t = tabs.removeAt(i)
        current = when {
            tabs.isEmpty() -> -1
            current > i -> current - 1
            current == i -> maxOf(0, i - 1)
            else -> current
        }
        return t
    }

    fun rename(item: T, name: String?) { tabs.getOrNull(indexOf(item))?.name = name?.trim()?.takeIf { it.isNotEmpty() } }

    /** "۱: ~/projects" style label (a dot would read as the Persian zero "۰"): the user's name, else the program's title, else just the number. */
    fun label(t: Tab<T>, title: String?, persianDigits: Boolean): String {
        val num = if (persianDigits) toPersianDigits(t.number.toString()) else t.number.toString()
        val text = t.name ?: shortTitle(title)
        return if (text.isNullOrEmpty()) num else "$num: $text"
    }

    companion object {
        fun toPersianDigits(s: String) = s.map { if (it in '0'..'9') '۰' + (it - '0') else it }.joinToString("")

        /** "root@localhost: ~/projects/app" → "~/projects/app"; long titles keep their end. */
        fun shortTitle(title: String?): String? {
            var t = title?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val colon = t.indexOf(": ")
            if (colon in 1..40 && t.substring(0, colon).contains('@')) t = t.substring(colon + 2)
            return if (t.length > 18) "…" + t.takeLast(17) else t
        }
    }
}

/** Colours of the terminal in the app's two themes (indices 0–15 + foreground/background/cursor). */
object TermTheme {
    /** Dark: the app's deep navy background, bright readable ANSI colours. */
    val DARK = mapOf(
        "background" to "#000000", "foreground" to "#E5E7EB", "cursor" to "#2DD4BF",
        "color0" to "#1F2937", "color1" to "#F87171", "color2" to "#4ADE80", "color3" to "#FACC15",
        "color4" to "#60A5FA", "color5" to "#C084FC", "color6" to "#22D3EE", "color7" to "#D1D5DB",
        "color8" to "#6B7280", "color9" to "#FCA5A5", "color10" to "#86EFAC", "color11" to "#FDE68A",
        "color12" to "#93C5FD", "color13" to "#D8B4FE", "color14" to "#67E8F9", "color15" to "#F9FAFB",
    )

    /** Light: lilac-white background; "white"/"yellow" darkened so `ls` and prompts stay readable. */
    val LIGHT = mapOf(
        "background" to "#FAF8FF", "foreground" to "#1F2937", "cursor" to "#6D28D9",
        "color0" to "#111827", "color1" to "#B91C1C", "color2" to "#15803D", "color3" to "#A16207",
        "color4" to "#1D4ED8", "color5" to "#7E22CE", "color6" to "#0E7490", "color7" to "#4B5563",
        "color8" to "#6B7280", "color9" to "#DC2626", "color10" to "#16A34A", "color11" to "#B45309",
        "color12" to "#2563EB", "color13" to "#9333EA", "color14" to "#0891B2", "color15" to "#374151",
    )

    fun colors(night: Boolean) = if (night) DARK else LIGHT
}

/** Font size of the terminal (sp-like pixels per dp), changed by pinch. */
object TermFont {
    const val MIN = 7
    const val MAX = 28
    const val DEFAULT = 12

    fun clamp(v: Int) = v.coerceIn(MIN, MAX)

    /**
     * Pinch: the view reports an accumulated scale factor; one step per 10 % of zoom. Returns the new size and the
     * scale to keep accumulating from (1 after a step).
     */
    fun onScale(current: Int, scale: Float): Pair<Int, Float> = when {
        scale > 1.1f -> clamp(current + 1) to 1f
        scale < 0.9f -> clamp(current - 1) to 1f
        else -> current to scale
    }
}
