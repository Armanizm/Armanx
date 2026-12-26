package com.ayar.agent.runtime

import com.ayar.agent.api.ProjectInfo

/**
 * 2.6.1 «پروژه‌های من»: the folders under /root/projects of the built-in Linux plus the projects the server knows, as one
 * list (newest first, the active one marked). Pure; unit-tested in ProjectListTest.
 */
object ProjectList {
    /** Folders under /root/projects that are not projects: the phone's shared folder and the APK drop folder. */
    val SKIP = setOf("shared", "apk-out")

    /** One folder found in /root/projects: its name, template (marker file) and last change (ms, 0 = unknown). */
    data class LocalDir(val name: String, val template: ProjectTemplate?, val modified: Long)

    data class Entry(
        val dir: String,
        val name: String,
        val template: ProjectTemplate?,
        val modified: Long,
        /** In /root/projects of the built-in Linux (files / terminal / quick run work on it). */
        val local: Boolean,
        val current: Boolean,
    )

    fun skip(name: String): Boolean = name.isEmpty() || name.startsWith(".") || name in SKIP

    /** `/a/b/` → `/a/b`; blank → "". */
    fun norm(dir: String?): String {
        val t = dir?.trim() ?: return ""
        if (t.isEmpty()) return ""
        return t.trimEnd('/').ifEmpty { "/" }
    }

    fun build(local: List<LocalDir>, server: List<ProjectInfo>, active: String?, root: String = GuestSetup.PROJECTS): List<Entry> {
        val act = norm(active)
        val r = norm(root)
        val out = LinkedHashMap<String, Entry>()
        for (l in local) {
            if (skip(l.name)) continue
            val d = "$r/${l.name}"
            out[d] = Entry(d, l.name, l.template?.takeIf { it != ProjectTemplate.EMPTY }, l.modified, true, d == act)
        }
        for (p in server) {
            val d = norm(p.directory)
            if (d.isEmpty() || d == "/" || d == r || d in out) continue
            val name = d.substringAfterLast('/')
            // a folder right under /root/projects that the local scan skipped on purpose (shared, dot folders) stays out
            if (d.substringBeforeLast('/') == r && skip(name)) continue
            out[d] = Entry(d, p.name?.takeIf { it.isNotBlank() } ?: name, null, 0L, false, d == act)
        }
        return out.values.sortedWith(compareByDescending<Entry> { it.modified }.thenBy { it.name.lowercase() })
    }

    /**
     * 4.2: a project the trash can remove: a folder directly under /root/projects of the built-in Linux, whether it
     * came from the local scan or from the server's list (server entries pointing there are local folders too).
     */
    fun deletable(dir: String, root: String = GuestSetup.PROJECTS): Boolean {
        val d = norm(dir); val r = norm(root)
        if (!d.startsWith("$r/")) return false
        val rest = d.removePrefix("$r/")
        return rest.isNotBlank() && !rest.contains('/') && rest != "." && rest != ".." && !skip(rest)
    }

    /** Last change of a project folder: the folder itself or one of its direct entries (cheap, no deep walk). */
    fun lastModified(dir: java.io.File): Long {
        var t = dir.lastModified()
        dir.listFiles()?.forEach { f -> if (!f.name.startsWith(".git")) t = maxOf(t, f.lastModified()) }
        return t
    }

    /** Scans /root/projects on the host side of the rootfs. */
    fun scan(projectsDir: java.io.File): List<LocalDir> =
        projectsDir.listFiles()?.filter { it.isDirectory && !skip(it.name) }
            ?.map { LocalDir(it.name, ProjectTemplates.detect(it), lastModified(it)) } ?: emptyList()
}
