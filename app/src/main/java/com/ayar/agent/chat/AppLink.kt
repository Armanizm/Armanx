package com.ayar.agent.chat

/**
 * 4.1: in-chat buttons. The agent (online or offline) may put a Markdown link with the app's own scheme in its answer,
 * e.g. `[باز کردن پروژه](armanx://open/project?dir=/root/projects/todo)`; the chat draws it as a tappable chip that
 * opens that screen. Pure parsing here (unit-tested in AppLinkTest); the Android side is ui/AppLinks.
 *
 * Supported: `armanx://open/<screen>[?k=v]` and `armanx://do/<action>`. Unknown screens are ignored (no chip), and
 * nothing here ever runs by itself: every chip waits for a tap, and actions that change something ask first.
 */
object AppLink {
    const val SCHEME = "armanx://"

    /** Short rule for the small offline models (each prompt token costs time on a phone). */
    const val PROMPT_SHORT = "To open an app screen, add a Markdown link shown as a button: " +
        "[پروژه](armanx://open/project?dir=/root/projects/NAME), [مدل آفلاین](armanx://open/offline-model), " +
        "[فایل‌ها](armanx://open/files), [پیش‌نمایش](armanx://open/preview?dir=/root/projects/NAME), " +
        "[به‌روزرسانی](armanx://do/update-all). No other armanx:// links."

    /** Screens a chip may open. */
    val SCREENS = setOf(
        "project", "new-project", "projects", "offline-model", "toolchain", "apk", "automation", "goals", "files",
        "terminal", "linux", "toolkit", "memory", "skills", "phone", "settings", "advanced", "models", "tools", "chat",
        "preview", "github-sync",
    )

    /** Actions a chip may start (each confirms first). */
    val ACTIONS = setOf("update-opencode", "update-app", "update-all")

    data class Target(val kind: String, val name: String, val params: Map<String, String>)
    data class Chip(val label: String, val url: String)

    fun parse(url: String?): Target? {
        val u = url?.trim() ?: return null
        if (!u.startsWith(SCHEME, ignoreCase = true)) return null
        val rest = u.substring(SCHEME.length)
        val path = rest.substringBefore('?').trim('/')
        val kind = path.substringBefore('/').lowercase()
        val name = path.substringAfter('/', "").lowercase()
        val ok = when (kind) {
            "open" -> name in SCREENS
            "do" -> name in ACTIONS
            else -> false
        }
        if (!ok) return null
        val params = LinkedHashMap<String, String>()
        rest.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.forEach { kv ->
            val k = decode(kv.substringBefore('='))
            val v = decode(kv.substringAfter('=', ""))
            if (k.isNotEmpty()) params[k] = v
        }
        return Target(kind, name, params)
    }

    private fun decode(s: String): String = try {
        java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) {
        s
    }

    private val MD_LINK = Regex("""\[([^\]\n]{1,80})]\((armanx://[^)\s]+)\)""", RegexOption.IGNORE_CASE)
    private val BARE = Regex("""(?<![(\w])armanx://[^\s)\]>"'`]+""", RegexOption.IGNORE_CASE)

    /** Chips for an answer: Markdown links first, then bare links; valid targets only, each URL once, at most [max]. */
    fun chips(text: String, max: Int = 4): List<Chip> {
        val out = LinkedHashMap<String, Chip>()
        for (m in MD_LINK.findAll(text)) {
            val url = m.groupValues[2]
            if (parse(url) != null && url !in out) out[url] = Chip(m.groupValues[1].trim(), url)
        }
        for (m in BARE.findAll(text)) {
            val url = m.value.trimEnd('.', ',', '،', ';')
            if (parse(url) != null && url !in out) out[url] = Chip("", url)
        }
        return out.values.take(max)
    }

    /** A project folder a link may open: a direct child of /root/projects (no `..`, not the root itself). */
    fun safeProjectDir(dir: String?, root: String = "/root/projects"): String? {
        val d = dir?.trim()?.trimEnd('/') ?: return null
        if (!d.startsWith("$root/")) return null
        val name = d.removePrefix("$root/")
        if (name.isEmpty() || name.contains('/') || name == ".." || name == "." || name.startsWith(".")) return null
        return d
    }

    /** A path inside /root/projects for the file manager (relative), or null when it leaves that tree. */
    fun safeProjectsPath(path: String?, root: String = "/root/projects"): String? {
        val p = path?.trim()?.trimEnd('/') ?: return null
        if (p == root) return ""
        if (!p.startsWith("$root/")) return null
        val rel = p.removePrefix("$root/")
        if (rel.split('/').any { it == ".." }) return null
        return rel
    }
}
