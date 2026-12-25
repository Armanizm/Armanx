package com.ayar.agent.files

/**
 * 2.4: line diff (Myers' O(ND) algorithm) for the snapshot-based review when a project has no git repository.
 * Produces a standard unified diff, the same format git prints, so one renderer colours both. Pure, unit-tested.
 */
object TextDiff {
    enum class Op { SAME, ADD, DEL }

    data class Line(val op: Op, val text: String)

    /** Above this many differing lines the edit script is not searched (a rewrite: all old lines out, all new in). */
    private const val MAX_D = 1500
    private const val NEG = -1

    fun lines(s: String): List<String> {
        if (s.isEmpty()) return emptyList()
        val l = s.split('\n')
        return if (s.endsWith("\n")) l.dropLast(1) else l
    }

    fun diff(old: List<String>, new: List<String>): List<Line> {
        // common prefix / suffix first: most edits touch a few lines of a long file
        var pre = 0
        while (pre < old.size && pre < new.size && old[pre] == new[pre]) pre++
        var suf = 0
        while (suf < old.size - pre && suf < new.size - pre && old[old.size - 1 - suf] == new[new.size - 1 - suf]) suf++
        val a = old.subList(pre, old.size - suf)
        val b = new.subList(pre, new.size - suf)
        val mid = myers(a, b)
        val out = ArrayList<Line>(pre + mid.size + suf)
        for (i in 0 until pre) out += Line(Op.SAME, old[i])
        out += mid
        for (i in old.size - suf until old.size) out += Line(Op.SAME, old[i])
        return out
    }

    /**
     * Myers' greedy forward search. Diagonals whose next point would leave the edit grid are marked invalid (the
     * unbounded textbook version can step past the end of one file on unequal lengths). [trace] keeps, for each d, the
     * furthest x of diagonals −d−1 … d+1 before step d, which is all the backtrack needs.
     */
    private fun myers(a: List<String>, b: List<String>): List<Line> {
        val n = a.size; val m = b.size
        if (n == 0) return b.map { Line(Op.ADD, it) }
        if (m == 0) return a.map { Line(Op.DEL, it) }
        val maxD = minOf(n + m, MAX_D)
        val off = maxD + 2
        val v = IntArray(2 * maxD + 5) { NEG }
        v[off + 1] = 0
        val trace = ArrayList<IntArray>()
        fun at(slice: IntArray, d: Int, k: Int) = if (k < -d - 1 || k > d + 1) NEG else slice[k + d + 1]
        /** (start x on diagonal k, the diagonal it came from) or null when no valid move reaches k. */
        fun choose(prev: IntArray, d: Int, k: Int): Pair<Int, Int>? {
            var best: Pair<Int, Int>? = null
            val xd = at(prev, d, k + 1)
            if (xd != NEG && xd - k in 0..m) best = xd to k + 1
            val xr = at(prev, d, k - 1)
            if (xr != NEG && xr + 1 <= n && xr + 1 - k >= 0 && (best == null || xr + 1 > best.first)) best = xr + 1 to k - 1
            return best
        }
        var found = false
        loop@ for (d in 0..maxD) {
            val slice = IntArray(2 * d + 3) { i -> v[off + i - d - 1] }
            trace += slice
            var k = -d
            while (k <= d) {
                val c = choose(slice, d, k)
                if (c == null) { v[off + k] = NEG; k += 2; continue }
                var x = c.first
                var y = x - k
                while (x < n && y < m && a[x] == b[y]) { x++; y++ }
                v[off + k] = x
                if (x >= n && y >= m) { found = true; break@loop }
                k += 2
            }
        }
        if (!found) return a.map { Line(Op.DEL, it) } + b.map { Line(Op.ADD, it) }
        val out = ArrayList<Line>()
        var x = n; var y = m
        for (d in trace.size - 1 downTo 0) {
            val k = x - y
            val c = choose(trace[d], d, k) ?: break
            val pk = c.second
            val px = at(trace[d], d, pk)
            val py = px - pk
            val sx = c.first
            val sy = sx - k
            while (x > sx && y > sy) { out += Line(Op.SAME, a[x - 1]); x--; y-- }
            if (d > 0) {
                if (pk == k + 1) out += Line(Op.ADD, b[y - 1]) else out += Line(Op.DEL, a[x - 1])
            }
            x = px; y = py
        }
        out.reverse()
        return out
    }

    data class Stats(val additions: Int, val deletions: Int)

    fun stats(d: List<Line>) = Stats(d.count { it.op == Op.ADD }, d.count { it.op == Op.DEL })

    /** Unified diff with [context] lines around each change; "" when nothing changed. */
    fun unified(oldName: String, newName: String, oldText: String, newText: String, context: Int = 3): String {
        val d = diff(lines(oldText), lines(newText))
        if (d.none { it.op != Op.SAME }) return ""
        val sb = StringBuilder()
        sb.append("--- ").append(oldName).append('\n').append("+++ ").append(newName).append('\n')
        // positions of each diff line in old/new (1-based)
        val oldNo = IntArray(d.size); val newNo = IntArray(d.size)
        var o = 0; var nn = 0
        for ((i, l) in d.withIndex()) {
            oldNo[i] = o + 1; newNo[i] = nn + 1
            if (l.op != Op.ADD) o++
            if (l.op != Op.DEL) nn++
        }
        var i = 0
        while (i < d.size) {
            if (d[i].op == Op.SAME) { i++; continue }
            val start = maxOf(0, i - context)
            var end = i
            // extend while the next change is within 2*context lines
            while (true) {
                var j = end
                while (j < d.size && d[j].op != Op.SAME) j++
                var k = j
                while (k < d.size && d[k].op == Op.SAME && k - j < 2 * context) k++
                if (k < d.size && d[k].op != Op.SAME) { end = k; continue }
                end = minOf(d.size, j + context)
                break
            }
            val oc = (start until end).count { d[it].op != Op.ADD }
            val nc = (start until end).count { d[it].op != Op.DEL }
            val os = if (oc == 0) oldNo[start] - 1 else oldNo[start]
            val ns = if (nc == 0) newNo[start] - 1 else newNo[start]
            sb.append("@@ -").append(os).append(',').append(oc).append(" +").append(ns).append(',').append(nc).append(" @@\n")
            for (t in start until end) {
                val l = d[t]
                sb.append(when (l.op) { Op.SAME -> ' '; Op.ADD -> '+'; Op.DEL -> '-' }).append(l.text).append('\n')
            }
            i = end
        }
        return sb.toString()
    }

    /** +/- counts of a unified diff (git's or ours). */
    fun countPatch(patch: String): Stats {
        var a = 0; var d = 0
        for (l in patch.lineSequence()) {
            if (l.startsWith("+++") || l.startsWith("---")) continue
            if (l.startsWith("+")) a++ else if (l.startsWith("-")) d++
        }
        return Stats(a, d)
    }
}
