package com.ayar.agent.files

/**
 * 2.4 review of a git project: changes in the working tree compared with the index (what the agent wrote and nobody
 * accepted yet). «پذیرفتن» = `git add` (the change becomes the new baseline), «برگرداندن» = restore the file from the
 * index (a new untracked file is deleted). Pure: builds the shell commands and parses git's output; the commands
 * run inside the Linux system. Unit-tested.
 */
object GitReview {
    data class Entry(val path: String, val index: Char, val work: Char, val origPath: String? = null) {
        val untracked get() = index == '?' && work == '?'
        /** Has changes the user has not accepted (staged-only entries are already accepted). */
        val pending get() = untracked || work != ' '
        fun status(): ChangedFile.Status = when {
            untracked -> ChangedFile.Status.UNTRACKED
            work == 'D' -> ChangedFile.Status.DELETED
            index == 'A' && work == ' ' -> ChangedFile.Status.ADDED
            index == 'R' -> ChangedFile.Status.RENAMED
            else -> ChangedFile.Status.MODIFIED
        }
    }

    /** Single-quoted for bash. */
    fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private fun git(dir: String) = "git -c safe.directory='*' -c core.quotepath=off -C ${q(dir)}"

    fun isRepoCommand(dir: String) = "${git(dir)} rev-parse --is-inside-work-tree 2>/dev/null"

    /** NUL-separated porcelain v1, all untracked files listed one by one. Printed with `tr` so lines stay readable. */
    fun statusCommand(dir: String) = "${git(dir)} status --porcelain=v1 -z -uall | tr '\\0' '\\n'"

    fun diffCommand(dir: String, path: String) = "${git(dir)} diff --no-color --no-ext-diff -- ${q(path)}"

    fun acceptCommand(dir: String, path: String) = "${git(dir)} add -A -- ${q(path)}"

    fun revertCommand(dir: String, e: Entry): String =
        if (e.untracked) "rm -f -- ${q(dir.trimEnd('/') + "/" + e.path)}"
        else "${git(dir)} checkout -- ${q(e.path)}"

    fun acceptAllCommand(dir: String) = "${git(dir)} add -A"

    /**
     * Parses `status --porcelain=v1 -z` (with NULs turned into newlines). Rename entries are followed by the original
     * path as its own record.
     */
    fun parseStatus(out: List<String>): List<Entry> {
        val res = ArrayList<Entry>()
        var i = 0
        while (i < out.size) {
            val rec = out[i]
            i++
            if (rec.length < 4 || rec[2] != ' ') continue
            val x = rec[0]; val y = rec[1]
            val path = rec.substring(3)
            if (x == 'R' || x == 'C') {
                val orig = out.getOrNull(i); i++
                res += Entry(path, x, y, orig)
            } else res += Entry(path, x, y)
        }
        return res
    }

    /** All unstaged changes in one call (one proot start instead of one per file). */
    fun diffAllCommand(dir: String) = "${git(dir)} diff --no-color --no-ext-diff"

    /** Splits `git diff` output into per-file patches keyed by the new path ("b/…"). */
    fun splitDiff(out: List<String>): Map<String, String> {
        val res = LinkedHashMap<String, String>()
        var path: String? = null
        val sb = StringBuilder()
        fun flush() { path?.let { res[it] = sb.toString() }; sb.setLength(0) }
        for (line in out) {
            if (line.startsWith("diff --git ")) {
                flush()
                val b = line.lastIndexOf(" b/")
                path = if (b > 0) line.substring(b + 3) else null
                continue
            }
            if (path != null) sb.append(line).append('\n')
        }
        flush()
        return res
    }
}
