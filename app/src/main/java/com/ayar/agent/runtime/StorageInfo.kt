package com.ayar.agent.runtime

import java.io.File

/**
 * 4.3 Settings › «فضای ذخیره‌سازی»: the offline Wikipedia files (usually most of the Linux system's size) with their
 * real size on disk, Persian first, then by size. Also lists .zim files the app's catalogue does not know (copied in by
 * hand) and unfinished `.part` downloads. Pure apart from reading the folder; unit-tested (StorageInfoTest).
 */
object StorageInfo {
    data class Zim(val name: String, val path: String, val bytes: Long, val lang: String)

    /** "wikipedia_en_top1m_mini_2026-11.zim" → "en"; anything else → "?". */
    fun langOf(name: String): String = Regex("^wikipedia_([a-z]{2,3})_").find(name)?.groupValues?.get(1) ?: "?"

    /** Rows for a listing of (file name, size); only `.zim` and `.zim.part` files. */
    fun rows(dir: String, files: List<Pair<String, Long>>): List<Zim> = files
        .filter { (n, _) -> n.endsWith(".zim") || n.endsWith(".zim.part") }
        .map { (n, b) -> Zim(n, dir.trimEnd('/') + "/" + n, b, langOf(n)) }
        .sortedWith(compareBy<Zim> { when (it.lang) { "fa" -> 0; "en" -> 1; else -> 2 } }.thenByDescending { it.bytes })

    fun zims(dir: File): List<Zim> = rows(dir.path, dir.listFiles()?.filter { it.isFile }?.map { it.name to it.length() } ?: emptyList())

    /** Deletes one Wikipedia file and its unfinished download. */
    fun delete(f: File): Boolean {
        val ok = f.delete()
        File(f.path.removeSuffix(".part") + ".part").delete()
        return ok
    }
}
