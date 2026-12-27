package com.ayar.agent.runtime

import org.json.JSONObject

/**
 * 4.3 «حالت خصوصی» (private mode, off by default): OpenCode permission rules that keep ONLINE models out of the phone's
 * personal folders and make every deletion ask, even with «Run actions without asking» on.
 *
 * Checked against the real OpenCode 2.6.7 (linux-arm64, stub model, 2026-12-27):
 *  (✱ below stands for the `*` wildcard; a slash-star cannot be written inside a comment.)
 *  - v2 still takes the v1 `permission` map; a tool's value may be a pattern map and the LAST matching pattern wins
 *    (`*` matches any characters including `/`, `?` exactly one).
 *  - `read`, `glob`, `grep` and a shell `cd` into a folder outside the project ask `external_directory` with the folder
 *    as `<dir>/✱` (a file → its parent folder). So `external_directory` is the real gate: denying `<root>/✱` stops
 *    sweeps of the storage root (glob/grep/`cd /sdcard`), `<root>/?*` + `/✱` lets the other folders (Music …) through,
 *    and `<root>/DCIM` + `<root>/DCIM/✱` (last, so they win) stop the private folders at any depth.
 *  - `read` asks with the file path itself: the same deny patterns again (belt and braces).
 *  - `shell` asks once per sub-command (`ls && rm -f x` → `ls`, `rm -f x`); a path given as a plain argument does
 *    NOT ask `external_directory`, so shell gets the folder patterns too, and deletions get `ask`
 *    (`rm`, `/bin/rm`, `rmdir`, `unlink`, `shred`, `find … -delete`, `git clean`, `sh -c "rm …"`).
 *  - folders that hold private sub-folders are denied whole (`Android` holds `data` and `media/com.whatsapp`).
 *  - an agent's own `permission` is applied after the global one: the on-phone model's agents get the plain rules
 *    back, so the offline model is not affected.
 * Shell rules match the command text; a determined script could still reach a folder indirectly (variables, globs
 * from the storage root). That is why the root itself is denied too. Pure; unit-tested (PrivateModeTest).
 */
object PrivateMode {
    /** Where the phone storage appears inside the built-in Linux (bound by proot) and Android's alias. */
    val ROOTS = PhoneStorage.GUEST_PATHS + "/storage/self/primary"

    /** Personal folders, relative to the storage root. */
    val FOLDERS = listOf(
        "DCIM", "Pictures", "Download", "Documents", "WhatsApp", "Telegram",
        // Android/data (apps' files) and Android/media (WhatsApp / Telegram media on Android 11+): the whole folder, so
        // a sweep of /sdcard/Android cannot reach them either
        "Android",
    )

    /** Deletion commands that always ask (approval card) in private mode. */
    val DELETE_PATTERNS = listOf(
        "rm *", "*/rm *", "rmdir *", "*/rmdir *", "unlink *", "*/unlink *", "shred *", "*/shred *",
        "find * -delete*", "find *-exec rm *", "git clean*", "sh -c *rm *", "bash -c *rm *",
    )

    /** Ordered (pattern, effect) rules; [base] is "allow" or "ask" (the «Run actions without asking» switch). */
    fun externalDirectoryRules(base: String): List<Pair<String, String>> = buildList {
        add("*" to base)
        for (r in ROOTS) { add(r to "deny"); add("$r/*" to "deny"); add("$r/?*/*" to base) }
        for (r in ROOTS) for (f in FOLDERS) { add("$r/$f" to "deny"); add("$r/$f/*" to "deny") }
    }

    /** Only denies: OpenCode's own read defaults (`*.env` asks) stay in force before them. */
    fun readRules(): List<Pair<String, String>> = buildList {
        for (r in ROOTS) for (f in FOLDERS) { add("$r/$f" to "deny"); add("$r/$f/*" to "deny") }
    }

    fun shellRules(base: String): List<Pair<String, String>> = buildList {
        add("*" to base)
        // the storage root as a plain argument (`find /sdcard -name …`, `ls /sdcard`, `du /sdcard/`)
        for (r in ROOTS) { add("* $r" to "deny"); add("* $r/" to "deny"); add("* $r *" to "deny"); add("* $r/ *" to "deny") }
        for (r in ROOTS) for (f in FOLDERS) add("*$r/$f*" to "deny")
        DELETE_PATTERNS.forEach { add(it to "ask") }
    }

    private fun obj(rules: List<Pair<String, String>>): JSONObject = JSONObject().also { o -> rules.forEach { (k, v) -> o.put(k, v) } }

    /**
     * Writes the rules into [perm] (the config's `permission` object) when [on], else puts the plain values back.
     * Each map is built fresh in order (Android's JSONObject keeps insertion order, and the last match wins).
     */
    fun apply(perm: JSONObject, on: Boolean, base: String) {
        val read = perm.opt("read")
        val ours = read is JSONObject && read.has(ROOTS.first() + "/" + FOLDERS.first())
        // a `read` value of the user's own (e.g. "deny") is kept: in front of the rules while on, alone when off
        val userRead: String? = if (ours) (read as JSONObject).optString("*").takeIf { it.isNotEmpty() } else read as? String
        if (on) {
            perm.put("bash", obj(shellRules(base)))
            perm.put("external_directory", obj(externalDirectoryRules(base)))
            perm.put("read", obj((userRead?.let { listOf("*" to it) } ?: emptyList()) + readRules()))
        } else {
            perm.put("bash", base)
            perm.put("external_directory", base)
            if (ours) { if (userRead != null) perm.put("read", userRead) else perm.remove("read") }
        }
    }

    /** The on-phone model's agents get the plain rules back (agent permission is applied after the global one). */
    fun applyToOfflineAgents(config: JSONObject, on: Boolean, base: String) {
        val agents = config.optJSONObject("agent") ?: return
        for (id in listOf(LocalLlm.AGENT_ID, LocalLlm.CHAT_AGENT_ID)) {
            val a = agents.optJSONObject(id) ?: continue
            if (on) a.put("permission", JSONObject().put("bash", base).put("external_directory", base).put("read", "allow"))
            else a.remove("permission")
        }
    }

    /** True when the config has private mode's rules (read back for the switches). */
    fun isOn(config: String?): Boolean = try {
        JSONObject(config ?: "").optJSONObject("permission")?.optJSONObject("external_directory")?.has("/sdcard/DCIM") == true
    } catch (_: Exception) { false }

    /** The base effect of a permission value: a plain string, or the `*` entry of a pattern map. */
    fun baseOf(v: Any?): String? = when (v) {
        is String -> v
        is JSONObject -> v.optString("*").takeIf { it.isNotEmpty() }
        else -> null
    }

    private val DELETE_CMD = Regex("""(^|[\s;&|/(])(rm|rmdir|unlink|shred)(\s|$)|\s-delete\b|git\s+clean""")

    /** A shell permission request that deletes something (scheduled tasks never auto-approve these in private mode). */
    fun isDeletion(action: String, resources: List<String>): Boolean =
        (action == "shell" || action == "bash") && resources.any { DELETE_CMD.containsMatchIn(it) }

    /** Wildcard as OpenCode 2.6.7 evaluates it (`*` → `.*`, `?` → `.`, trailing " *" optional), for the tests. */
    fun matches(resource: String, pattern: String): Boolean {
        var p = Regex("""[.+^${'$'}{}()|\[\]\\]""").replace(pattern) { "\\" + it.value }.replace("*", ".*").replace("?", ".")
        if (p.endsWith(" .*")) p = p.dropLast(3) + "( .*)?"
        return Regex("^$p$", RegexOption.DOT_MATCHES_ALL).matches(resource)
    }

    /** The effect OpenCode would pick for [resource] (last match wins; null = no rule matched). */
    fun evaluate(rules: List<Pair<String, String>>, resource: String): String? = rules.lastOrNull { matches(resource, it.first) }?.second
}
