package com.ayar.agent.runtime

import java.io.File

/**
 * 3.5: the app's own processes from /proc (Android hides other apps' processes, so this only ever sees ours). Used to
 * make sure llama-server really exits when the model is unloaded: the proot wrapper and the traced llama-server are
 * found by their command line, signalled by PID and watched until they are gone. Pure file reading, so tests use a
 * fake /proc folder.
 */
object ProcScan {
    data class Proc(val pid: Int, val cmdline: String, val rssKb: Long, val state: Char)

    /** NUL-separated argv joined with spaces ("" when unreadable). */
    fun cmdline(proc: File, pid: Int): String = runCatching {
        File(proc, "$pid/cmdline").readBytes().let { b -> String(b, Charsets.UTF_8).replace('\u0000', ' ').trim() }
    }.getOrDefault("")

    /** Resident set size from /proc/<pid>/status (VmRSS, kB); 0 when unknown. */
    fun rssKb(proc: File, pid: Int): Long = runCatching {
        File(proc, "$pid/status").readLines().firstOrNull { it.startsWith("VmRSS:") }
            ?.substringAfter(':')?.trim()?.substringBefore(' ')?.toLongOrNull() ?: 0L
    }.getOrDefault(0L)

    /** Process state letter from /proc/<pid>/stat (R, S, D, Z…); '?' when the process is gone. */
    fun state(proc: File, pid: Int): Char = runCatching {
        val s = File(proc, "$pid/stat").readText()
        s.substring(s.lastIndexOf(')') + 1).trim().firstOrNull() ?: '?'
    }.getOrDefault('?')

    /** Alive = still listed and not a zombie / dead entry waiting to be reaped. */
    fun alive(proc: File, pid: Int): Boolean = File(proc, pid.toString()).isDirectory && state(proc, pid) !in setOf('Z', 'X', 'x', '?')

    /** Every process (except [self]) whose command line contains all of [needles]. */
    fun matching(proc: File, needles: List<String>, self: Int): List<Proc> =
        (proc.listFiles() ?: emptyArray()).mapNotNull { it.name.toIntOrNull() }.filter { it != self }.sorted().mapNotNull { pid ->
            val c = cmdline(proc, pid)
            if (c.isNotEmpty() && needles.all { c.contains(it) } && alive(proc, pid)) Proc(pid, c, rssKb(proc, pid), state(proc, pid)) else null
        }

    /** The llama-server of the offline chat (and its proot wrapper) on [port]. */
    fun llamaNeedles(port: Int): List<String> = listOf("llama-server", "--port", port.toString())

    fun survivors(proc: File, pids: Collection<Int>): List<Int> = pids.filter { alive(proc, it) }

    fun mb(kb: Long): Long = kb / 1024
}
