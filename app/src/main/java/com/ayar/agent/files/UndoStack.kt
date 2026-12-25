package com.ayar.agent.files

/**
 * 2.4 editor undo/redo. Pure: the editor reports every text change as (start, removed, inserted); undo returns the
 * inverse edit to apply. Typing within [mergeMs] at the end of the previous edit merges into one step (a word, not a
 * letter, per undo), a new line or a pause starts a new step. Memory is capped by [maxChars] of stored text.
 */
class UndoStack(private val maxSteps: Int = 300, private val maxChars: Int = 2_000_000, private val mergeMs: Long = 1200) {
    data class Edit(val start: Int, val removed: String, val inserted: String, val time: Long = 0) {
        fun inverse() = Edit(start, inserted, removed, time)
        val size get() = removed.length + inserted.length
    }

    private val undo = ArrayList<Edit>()
    private val redo = ArrayList<Edit>()
    private var chars = 0
    /** A save or an explicit break: the next edit never merges with the previous one. */
    private var sealed = false

    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()
    val undoDepth get() = undo.size

    fun record(start: Int, removed: String, inserted: String, now: Long = System.currentTimeMillis()) {
        if (removed == inserted) return
        redo.clear()
        val e = Edit(start, removed, inserted, now)
        val last = undo.lastOrNull()
        if (!sealed && last != null && now - last.time <= mergeMs && mergeable(last, e)) {
            chars -= last.size
            val merged = merge(last, e)
            undo[undo.size - 1] = merged
            chars += merged.size
        } else {
            undo += e
            chars += e.size
        }
        sealed = false
        trim()
    }

    /** Typing forward, or backspacing backwards, without a line break. */
    private fun mergeable(a: Edit, b: Edit): Boolean {
        if (b.inserted.contains('\n') || a.inserted.endsWith("\n")) return false
        val typing = a.removed.isEmpty() && b.removed.isEmpty() && b.start == a.start + a.inserted.length
        val backspace = a.inserted.isEmpty() && b.inserted.isEmpty() && b.start + b.removed.length == a.start
        return typing || backspace
    }

    private fun merge(a: Edit, b: Edit): Edit =
        if (a.removed.isEmpty() && b.removed.isEmpty()) Edit(a.start, "", a.inserted + b.inserted, b.time)
        else Edit(b.start, b.removed + a.removed, "", b.time)

    private fun trim() {
        while (undo.size > maxSteps || (chars > maxChars && undo.size > 1)) {
            chars -= undo.removeAt(0).size
        }
    }

    fun seal() { sealed = true }

    /** The edit to apply to the text to undo the last step (the stack moves it to redo). */
    fun undo(): Edit? {
        val e = undo.removeLastOrNull() ?: return null
        chars -= e.size
        redo += e
        sealed = true
        return e.inverse()
    }

    fun redo(): Edit? {
        val e = redo.removeLastOrNull() ?: return null
        undo += e
        chars += e.size
        sealed = true
        return e
    }

    fun clear() { undo.clear(); redo.clear(); chars = 0 }

    companion object {
        /** Applies [e] to [text] (for tests and for documents held as strings). */
        fun apply(text: String, e: Edit): String = text.substring(0, e.start) + e.inserted + text.substring(e.start + e.removed.length)
    }
}
