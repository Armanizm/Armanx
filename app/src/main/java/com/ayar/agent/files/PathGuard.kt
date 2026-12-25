package com.ayar.agent.files

import java.io.File

/**
 * 2.4 file manager: every path the file manager touches is confined to one of its roots (Download/Armanx or the
 * Linux projects folder inside the rootfs). Pure (java.io only) and unit-tested in PathGuardTest.
 *
 * Rules: names never contain '/', NUL or control characters and are never "." / ".."; a resolved path must stay
 * inside its root after canonicalisation (so a symlink cannot lead the file manager outside it).
 */
object PathGuard {
    /** Longest name most Android file systems (ext4, f2fs, FUSE) accept, in UTF-8 bytes. */
    const val MAX_NAME_BYTES = 255

    enum class NameProblem { EMPTY, DOT, SLASH, CONTROL, TOO_LONG, RESERVED }

    /** Why [name] cannot be used for a new file or folder, or null when it is fine. */
    fun checkName(name: String): NameProblem? {
        val n = name.trim()
        if (n.isEmpty()) return NameProblem.EMPTY
        if (n == "." || n == "..") return NameProblem.DOT
        if (n.contains('/') || n.contains('\\')) return NameProblem.SLASH
        if (n.any { it.code < 0x20 || it.code == 0x7F }) return NameProblem.CONTROL
        if (n.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) return NameProblem.TOO_LONG
        // the proot link2symlink helper files; creating one by hand would confuse proot
        if (n.startsWith(".l2s.")) return NameProblem.RESERVED
        return null
    }

    /** True when [child] is [root] or lies inside it, comparing canonical paths (symlinks resolved). */
    fun isInside(root: File, child: File): Boolean {
        val r = canonical(root) ?: return false
        val c = canonical(child) ?: return false
        return c == r || c.startsWith(r.trimEnd('/') + "/")
    }

    /** Lexical containment only (no symlink resolution): for files that may not exist yet. */
    fun isInsideLexically(root: File, child: File): Boolean {
        val r = normalize(root.absolutePath) ?: return false
        val c = normalize(child.absolutePath) ?: return false
        return c == r || c.startsWith(r.trimEnd('/') + "/")
    }

    /**
     * Resolves [relative] ("a/b/c", "" for the root) under [root]; null when it would leave the root, lexically
     * or through a symlink of an existing parent.
     */
    fun resolve(root: File, relative: String): File? {
        val parts = relative.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." || it.contains('\u0000') }) return null
        var f = root
        for (p in parts) f = File(f, p)
        if (!isInsideLexically(root, f)) return null
        // the deepest existing ancestor must also stay inside after resolving symlinks
        var probe: File? = f
        while (probe != null && !probe.exists()) probe = probe.parentFile
        if (probe != null && !isInside(root, probe)) return null
        return f
    }

    /** Path of [file] relative to [root] ("" for the root itself), or null when outside. */
    fun relative(root: File, file: File): String? {
        if (!isInsideLexically(root, file)) return null
        val r = normalize(root.absolutePath)!!.trimEnd('/')
        val c = normalize(file.absolutePath)!!
        return if (c == r) "" else c.removePrefix("$r/")
    }

    /** Collapses "." and ".." lexically; null when ".." climbs above "/". */
    fun normalize(path: String): String? {
        val out = ArrayList<String>()
        for (p in path.split('/')) {
            when (p) {
                "", "." -> Unit
                ".." -> if (out.isEmpty()) return null else out.removeAt(out.size - 1)
                else -> out += p
            }
        }
        return "/" + out.joinToString("/")
    }

    /**
     * 2.7: Android/data and Android/obb (and everything below) of a phone storage volume. Android 11+ hides them from
     * every app, even with «دسترسی به همهٔ فایل‌ها», so the file manager shows them locked and never writes there.
     */
    fun isRestricted(volumeRoot: File, f: File): Boolean {
        val rel = relative(volumeRoot, f) ?: return false
        val parts = rel.split('/').filter { it.isNotEmpty() }
        return parts.size >= 2 && parts[0].equals("Android", ignoreCase = true) && (parts[1].equals("data", true) || parts[1].equals("obb", true))
    }

    private fun canonical(f: File): String? = try { f.canonicalPath } catch (_: Exception) { null }

    /**
     * Breadcrumbs from the root to [relative]: (label, relative path) pairs, the root first with [rootLabel].
     */
    fun breadcrumbs(rootLabel: String, relative: String): List<Pair<String, String>> {
        val out = mutableListOf(rootLabel to "")
        var acc = ""
        for (p in relative.split('/').filter { it.isNotEmpty() }) {
            acc = if (acc.isEmpty()) p else "$acc/$p"
            out += p to acc
        }
        return out
    }

    /** "name.txt" → "name (2).txt" (then 3, 4 …) until [exists] says it is free. */
    fun freeName(name: String, exists: (String) -> Boolean): String {
        if (!exists(name)) return name
        val dot = name.lastIndexOf('.')
        val (base, ext) = if (dot > 0) name.substring(0, dot) to name.substring(dot) else name to ""
        var i = 2
        while (true) {
            val n = "$base ($i)$ext"
            if (!exists(n)) return n
            i++
        }
    }
}

/**
 * A file-manager root and how its host folder appears inside Linux (for «باز کردن ترمینال اینجا» and for the agent).
 * [guestPath] is the Linux path of [host]; null when the folder is not visible inside Linux.
 */
data class FsRoot(val id: String, val host: File, val guestPath: String?, val label: String? = null) {
    /** 2.7: a whole storage volume (phone storage or an SD card): Android/data and Android/obb are off limits. */
    val isVolume get() = id == PHONE || id.startsWith(VOLUME_PREFIX)

    /** True when [f] is in a part of this root that Android blocks ([PathGuard.isRestricted]). */
    fun restricted(f: File): Boolean = isVolume && PathGuard.isRestricted(host, f)

    /** Linux path of [file] (inside this root), or null. */
    fun guestOf(file: File): String? {
        val g = guestPath ?: return null
        val rel = PathGuard.relative(host, file) ?: return null
        return if (rel.isEmpty()) g else g.trimEnd('/') + "/" + rel
    }

    companion object {
        const val SHARED = "shared"
        const val LINUX = "linux"
        /** 2.7: the whole phone storage (/storage/emulated/0). */
        const val PHONE = "phone"
        /** 2.7: removable volumes (SD card, USB drive): "vol:<uuid>". */
        const val VOLUME_PREFIX = "vol:"
    }
}
