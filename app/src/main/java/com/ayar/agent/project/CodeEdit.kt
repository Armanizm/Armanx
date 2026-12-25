package com.ayar.agent.project

import com.ayar.agent.files.TextDiff

/**
 * 3.4 edit_file: two ways for a small model to change code without rewriting a whole file.
 *  1. exact find/replace: [find] must occur exactly once (or [all]); when it does not, the error says how often and on
 *     which lines, and also tries a whitespace-tolerant match (indentation / trailing spaces are what small models get wrong);
 *  2. a unified diff (`@@ -12,4 +12,5 @@` hunks): each hunk is applied where its old lines are, searching near the line
 *     range it names when the numbers are off, all-or-nothing.
 * Line endings (CRLF) and a missing final newline are kept. Pure, unit tested in ProjectCoreTest.
 */
object CodeEdit {
    class EditException(msg: String) : Exception(msg)

    data class Result(val text: String, val count: Int, val diff: String, val added: Int, val removed: Int)

    fun replace(old: String, find: String, repl: String, all: Boolean = false, path: String = "file"): Result {
        if (find.isEmpty()) throw EditException("find is empty; give the exact text to change (or use patch)")
        val crlf = old.contains("\r\n")
        val text = old.replace("\r\n", "\n")
        val f = find.replace("\r\n", "\n"); val r = repl.replace("\r\n", "\n")
        val hits = occurrences(text, f)
        val out: String; val n: Int
        if (hits.size == 1 || (all && hits.isNotEmpty())) {
            out = if (all) text.replace(f, r) else text.replaceFirst(f, r); n = if (all) hits.size else 1
        } else if (hits.size > 1) {
            throw EditException("find occurs ${hits.size} times (lines ${hits.take(8).joinToString(", ") { lineOf(text, it) }}); add more surrounding lines so it is unique, or set all=true")
        } else {
            // whitespace-tolerant: compare lines with trimmed ends and normalised indentation
            val loose = looseMatch(text, f)
            when {
                loose.size == 1 -> {
                    val (s, e) = loose[0]
                    val lines = text.split('\n').toMutableList()
                    // indentation: a replacement line takes the file's indent of the find line it equals, else of a
                    // find line with the same indent, else the first line's indent plus its own extra
                    val fLines = f.trim('\n').split('\n')
                    fun ind(l: String) = l.takeWhile { it == ' ' || it == '\t' }
                    val byIndent = HashMap<String, String>()
                    fLines.forEachIndexed { k, l -> if (l.isNotBlank()) byIndent.putIfAbsent(ind(l), ind(lines[s + k])) }
                    val fIndent = ind(fLines.firstOrNull { it.isNotBlank() } ?: "")
                    val baseIndent = ind(lines[s])
                    val newLines = r.split('\n').map { l ->
                        if (l.isBlank()) return@map l.trim()
                        val j = fLines.indexOfFirst { norm(it) == norm(l) && norm(it).isNotEmpty() }
                        val target = when {
                            j >= 0 -> ind(lines[s + j])
                            byIndent.containsKey(ind(l)) -> byIndent[ind(l)]!!
                            ind(l).startsWith(fIndent) -> baseIndent + ind(l).removePrefix(fIndent)
                            else -> baseIndent
                        }
                        target + l.trimStart(' ', '\t')
                    }
                    for (k in e downTo s) lines.removeAt(k)
                    lines.addAll(s, if (r.isEmpty()) emptyList() else newLines)
                    out = lines.joinToString("\n"); n = 1
                }
                loose.size > 1 -> throw EditException("find matches ${loose.size} places when spaces are ignored (lines ${loose.take(8).joinToString(", ") { (it.first + 1).toString() }}); add more context")
                else -> throw EditException("find text not found in $path. Read the file again (read_file with offset) and copy the lines exactly, without line numbers" + hint(text, f))
            }
        }
        val fixed = if (crlf) out.replace("\n", "\r\n") else out
        return result(old, fixed, n, path)
    }

    private fun occurrences(text: String, f: String): List<Int> {
        val out = ArrayList<Int>(); var i = text.indexOf(f)
        while (i >= 0) { out += i; i = text.indexOf(f, i + maxOf(1, f.length)) }
        return out
    }

    private fun lineOf(text: String, off: Int) = (text.substring(0, off).count { it == '\n' } + 1).toString()

    private fun norm(l: String) = l.trim().replace(Regex("\\s+"), " ")

    /** Line ranges (start, end inclusive) where [f]'s lines equal the text's lines after [norm]. */
    private fun looseMatch(text: String, f: String): List<Pair<Int, Int>> {
        val t = text.split('\n'); val fl = f.trim('\n').split('\n').map { norm(it) }
        if (fl.isEmpty() || fl.all { it.isEmpty() }) return emptyList()
        val out = ArrayList<Pair<Int, Int>>()
        for (s in 0..t.size - fl.size) if ((fl.indices).all { norm(t[s + it]) == fl[it] }) out += s to s + fl.size - 1
        return out
    }

    /** "closest line: 42: …" for the first line of [f], to help the model retry. */
    private fun hint(text: String, f: String): String {
        val first = norm(f.trim('\n').lineSequence().firstOrNull() ?: return "")
        if (first.length < 4) return ""
        val lines = text.split('\n')
        val best = lines.indices.maxByOrNull { common(norm(lines[it]), first) } ?: return ""
        return if (common(norm(lines[best]), first) >= first.length / 2) ". Closest line ${best + 1}: ${lines[best].trim().take(160)}" else ""
    }

    private fun common(a: String, b: String): Int { var i = 0; while (i < a.length && i < b.length && a[i] == b[i]) i++; return i }

    // ------------------------------------------------------------------ unified diff

    data class Hunk(val oldStart: Int, val oldLines: List<String>, val newLines: List<String>)

    private val HEADER = Regex("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@")

    fun parse(patch: String): List<Hunk> {
        val out = ArrayList<Hunk>()
        var cur: Triple<Int, ArrayList<String>, ArrayList<String>>? = null
        for (raw in patch.replace("\r\n", "\n").split('\n')) {
            val m = HEADER.find(raw)
            if (m != null) { cur?.let { out += Hunk(it.first, it.second, it.third) }; cur = Triple(m.groupValues[1].toInt(), ArrayList(), ArrayList()); continue }
            val c = cur ?: continue
            if (raw.startsWith("---") || raw.startsWith("+++")) continue
            when {
                raw.startsWith("+") -> c.third += raw.substring(1)
                raw.startsWith("-") -> c.second += raw.substring(1)
                raw.startsWith(" ") -> { c.second += raw.substring(1); c.third += raw.substring(1) }
                raw.isEmpty() -> { c.second += ""; c.third += "" } // a blank context line whose space was eaten
                raw.startsWith("\\") -> {} // "\ No newline at end of file"
            }
        }
        cur?.let { out += Hunk(it.first, it.second, it.third) }
        // trailing blank "context" lines added by the split above are not real
        return out.map { h -> var o = h.oldLines; var n = h.newLines
            while (o.isNotEmpty() && n.isNotEmpty() && o.last() == "" && n.last() == "") { o = o.dropLast(1); n = n.dropLast(1) }
            Hunk(h.oldStart, o, n) }
    }

    fun applyPatch(old: String, patch: String, path: String = "file"): Result {
        val hunks = parse(patch)
        if (hunks.isEmpty()) throw EditException("patch has no @@ hunks; use the unified diff format (@@ -start,count +start,count @@ then ' '/'-'/'+' lines)")
        val crlf = old.contains("\r\n")
        val endsNl = old.endsWith("\n")
        val lines = old.replace("\r\n", "\n").removeSuffix("\n").split('\n').toMutableList().let { if (old.isEmpty()) ArrayList() else it }
        var shift = 0
        for ((k, h) in hunks.withIndex()) {
            val want = (h.oldStart - 1 + shift).coerceAtLeast(0)
            val at = locate(lines, h.oldLines, want) ?: throw EditException("hunk ${k + 1} (@@ -${h.oldStart}) does not match the file: its ' ' and '-' lines must be the current lines. Read the file again around line ${h.oldStart}")
            for (i in h.oldLines.indices) lines.removeAt(at)
            lines.addAll(at, h.newLines)
            shift += h.newLines.size - h.oldLines.size + (at - want)
        }
        var out = lines.joinToString("\n") + if (endsNl || old.isEmpty()) "\n" else ""
        if (crlf) out = out.replace("\n", "\r\n")
        return result(old, out, hunks.size, path)
    }

    /** Where [block] sits in [lines], nearest to [want] (exact first, then trailing-space tolerant). */
    private fun locate(lines: List<String>, block: List<String>, want: Int): Int? {
        if (block.isEmpty()) return want.coerceIn(0, lines.size)
        for (eq in listOf<(String, String) -> Boolean>({ a, b -> a == b }, { a, b -> a.trimEnd() == b.trimEnd() }, { a, b -> norm(a) == norm(b) })) {
            val maxStart = lines.size - block.size
            if (maxStart < 0) return null
            for (d in 0..maxOf(want, maxStart - want).coerceAtLeast(0)) {
                for (s in listOf(want - d, want + d)) if (s in 0..maxStart && block.indices.all { eq(lines[s + it], block[it]) }) return s
            }
        }
        return null
    }

    private fun result(old: String, new: String, n: Int, path: String): Result {
        val diff = TextDiff.unified("a/$path", "b/$path", old.replace("\r\n", "\n"), new.replace("\r\n", "\n"))
        val st = TextDiff.countPatch(diff)
        return Result(new, n, diff, st.additions, st.deletions)
    }
}
