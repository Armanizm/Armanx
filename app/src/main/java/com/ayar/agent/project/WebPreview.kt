package com.ayar.agent.project

import java.io.File

/**
 * 5.23 «پیش‌نمایش زنده»: pure rules for showing a web project inside Nova (the idea of Anvex, MIT; own
 * implementation). Only files inside the user's own project folder are ever served, under a made-up
 * https origin the WebView intercepts; anything else is an external link that needs the user's say-so.
 * No JavaScript bridge to Android exists at all.
 */
object WebPreview {
    const val HOST = "nova-preview.local"
    const val ORIGIN = "https://$HOST"

    /** Entry page of a project folder: index.html, else the first top-level .html, else null. */
    fun entryFile(project: File): File? {
        if (!project.isDirectory) return null
        val index = File(project, "index.html")
        if (index.isFile) return index
        return project.listFiles()
            ?.filter { it.isFile && it.extension.equals("html", true) }
            ?.sortedBy { it.name.lowercase() }
            ?.firstOrNull()
    }

    fun entryUrl(project: File): String? = entryFile(project)?.let { "$ORIGIN/${it.name}" }

    /**
     * The project file a preview URL asks for, or null when it leaves the project (dot-dot, an absolute
     * path, a symlink pointing out) or names a folder with no index page.
     */
    fun fileFor(project: File, url: String): File? {
        val path = url.substringBefore('?').substringBefore('#')
        if (!path.startsWith("$ORIGIN/") && path != ORIGIN) return null
        var rel = path.removePrefix(ORIGIN).trimStart('/')
        rel = try {
            java.net.URLDecoder.decode(rel.replace("+", "%2B"), "UTF-8")
        } catch (_: Exception) {
            return null
        }
        if (rel.isEmpty()) rel = "index.html"
        if (rel.split('/').any { it == ".." || it == "." }) return null
        val root = project.canonicalFile
        var f = File(root, rel).canonicalFile
        if (f.isDirectory) f = File(f, "index.html").canonicalFile
        if (!f.path.startsWith(root.path + File.separator)) return null
        return f.takeIf { it.isFile }
    }

    /** True for a link that leaves the preview (the user is asked before anything opens). */
    fun isExternal(url: String): Boolean {
        val u = url.trim().lowercase()
        if (u.startsWith(ORIGIN)) return false
        return u.startsWith("http://") || u.startsWith("https://") || u.startsWith("mailto:") || u.startsWith("tel:")
    }

    fun mime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html"
        "css" -> "text/css"
        "js", "mjs" -> "text/javascript"
        "json" -> "application/json"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "ico" -> "image/x-icon"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "ttf" -> "font/ttf"
        "txt", "md" -> "text/plain"
        "mp3" -> "audio/mpeg"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        else -> "application/octet-stream"
    }
}
