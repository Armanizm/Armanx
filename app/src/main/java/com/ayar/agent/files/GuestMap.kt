package com.ayar.agent.files

import com.ayar.agent.runtime.SharedLayout
import java.io.File

/**
 * 2.4: Linux paths ↔ phone paths. Inside Linux, Download/Armanx is bound at /root/armanx and its Projects folder at
 * /root/projects/shared; everything else lives in the rootfs. Pure, unit-tested.
 */
object GuestMap {
    fun hostFor(guest: String, rootfs: File, sharedRoot: File?): File? {
        val n = PathGuard.normalize(guest) ?: return null
        if (sharedRoot != null) {
            under(n, SharedLayout.GUEST_PROJECTS)?.let { return child(File(sharedRoot, SharedLayout.PROJECTS), it) }
            under(n, SharedLayout.GUEST_ROOT)?.let { return child(sharedRoot, it) }
        }
        return child(rootfs, n.removePrefix("/"))
    }

    private fun under(path: String, prefix: String): String? = when {
        path == prefix -> ""
        path.startsWith("$prefix/") -> path.removePrefix("$prefix/")
        else -> null
    }

    private fun child(base: File, rel: String) = if (rel.isEmpty()) base else File(base, rel)

    /**
     * The project folder the agent should work in for a file at [guest]: the first folder below /root/projects
     * (or below the shared Projects folder), else the file's own folder.
     */
    fun projectDirFor(guest: String, isDir: Boolean): String {
        val n = PathGuard.normalize(guest) ?: "/root"
        fun first(prefix: String): String? {
            val rest = under(n, prefix) ?: return null
            // a file right in the prefix folder has no project of its own
            if (rest.isEmpty() || (!rest.contains('/') && !isDir)) return null
            return "$prefix/" + rest.substringBefore('/')
        }
        first(SharedLayout.GUEST_PROJECTS)?.let { return it }
        under(n, SharedLayout.GUEST_ROOT + "/" + SharedLayout.PROJECTS)?.let { rest ->
            if (rest.isNotEmpty() && (rest.contains('/') || isDir)) return SharedLayout.GUEST_PROJECTS + "/" + rest.substringBefore('/')
        }
        if (under(n, SharedLayout.GUEST_PROJECTS) == null) first("/root/projects")?.let { return it }
        return if (isDir) n else n.substringBeforeLast('/').ifEmpty { "/" }
    }
}
