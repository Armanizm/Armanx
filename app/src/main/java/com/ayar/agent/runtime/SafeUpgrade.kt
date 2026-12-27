package com.ayar.agent.runtime

import org.json.JSONArray
import org.json.JSONObject

/**
 * 4.3 safe OpenCode updates. Before the new binary is unpacked, the working one is kept as ONE backup (renamed, so it
 * costs no extra space and never two copies); after the update the server must pass a health check, otherwise the
 * backup comes back by itself and the user is told.
 *
 * Health check (each step against the real 2.6.7 API, verified in the sandbox):
 *  1. the new binary runs (`opencode --version`);
 *  2. the server starts and answers;
 *  3. `GET /api/info` reports the version that was installed;
 *  4. a session can be created (`POST /api/session`, deleted again);
 *  5. the permission config was accepted: OpenCode 2.6.7 silently IGNORES a config it cannot read (an invalid file
 *     still starts, with OpenCode's own allow-all rules), so `GET /api/agent` must show our rules on `build`: the last
 *     `question` rule is `deny` (we always write it), and in private mode `/sdcard/DCIM` is denied.
 * A prompt dry-run is not possible without calling a model, so none is sent. Pure; unit-tested (SafeUpgradeTest).
 */
object SafeUpgrade {
    const val BACKUP_SUFFIX = ".bak"
    val BACKUP_BIN = GuestSetup.OPENCODE_BIN + BACKUP_SUFFIX
    val BACKUP_VERSION = GuestSetup.OPENCODE_VERSION_FILE + BACKUP_SUFFIX

    enum class Step { BINARY, START, VERSION, SESSION, CONFIG }

    data class Health(
        val binaryVersion: String?,
        val started: Boolean,
        val apiVersion: String?,
        val sessionCreated: Boolean,
        /** null = could not be read (older server without the route): not counted as a failure. */
        val configAccepted: Boolean?,
    )

    sealed class Verdict {
        object Ok : Verdict()
        data class Failed(val step: Step, val detail: String) : Verdict()
    }

    /** "opencode v2.6.7", "v2.6.7", "2.6.7\n" → "2.6.7"; null when no version is in it. */
    fun versionOf(text: String?): String? =
        text?.let { Regex("""v?(\d+\.\d+\.\d+(?:[-+][0-9A-Za-z.\-]+)?)""").findAll(it).lastOrNull()?.groupValues?.get(1) }

    fun sameVersion(a: String?, b: String?): Boolean {
        val x = versionOf(a) ?: return false
        val y = versionOf(b) ?: return false
        return x == y
    }

    /** First failing step, in order; [expected] is the version that was just installed. */
    fun verdict(expected: String, h: Health): Verdict = when {
        versionOf(h.binaryVersion) == null -> Verdict.Failed(Step.BINARY, h.binaryVersion?.take(200) ?: "no output")
        !h.started -> Verdict.Failed(Step.START, "server did not start")
        !sameVersion(h.apiVersion, expected) -> Verdict.Failed(Step.VERSION, "server says ${h.apiVersion ?: "?"}, installed $expected")
        !h.sessionCreated -> Verdict.Failed(Step.SESSION, "could not create a session")
        h.configAccepted == false -> Verdict.Failed(Step.CONFIG, "permission config not applied")
        else -> Verdict.Ok
    }

    /** Roll back only when the check failed and a backup exists. */
    fun shouldRollBack(v: Verdict, hasBackup: Boolean): Boolean = v is Verdict.Failed && hasBackup

    /**
     * Step 5 from `GET /api/agent`: the `build` agent's rules include ours. null = no `build` agent / no rule list
     * (an API shape this check does not know).
     */
    fun configAccepted(agentsBody: String?, privateMode: Boolean): Boolean? {
        val root = runCatching { JSONObject(agentsBody ?: return null) }.getOrNull()
        val list: JSONArray = root?.optJSONArray("data") ?: runCatching { JSONArray(agentsBody) }.getOrNull() ?: return null
        var build: JSONObject? = null
        for (i in 0 until list.length()) list.optJSONObject(i)?.let { if (it.optString("id") == "build" || it.optString("name") == "build") build = it }
        val rules = build?.optJSONArray("permissions") ?: return null
        var lastQuestion: String? = null
        var dcimDenied = false
        for (i in 0 until rules.length()) {
            val r = rules.optJSONObject(i) ?: continue
            if (r.optString("action") == "question") lastQuestion = r.optString("effect")
            if (r.optString("action") == "external_directory" && r.optString("resource") == "/sdcard/DCIM" && r.optString("effect") == "deny") dcimDenied = true
        }
        return lastQuestion == "deny" && (!privateMode || dcimDenied)
    }

    /**
     * Moves [bin] (and a copy of [ver]) to the one backup, replacing an older backup. A rename: no extra space, and
     * there are never two backups.
     */
    fun backup(bin: java.io.File, bak: java.io.File, ver: java.io.File, verBak: java.io.File): Boolean {
        if (!bin.isFile) return false
        if (bak.exists() && !bak.delete()) return false
        if (!bin.renameTo(bak)) return false
        if (ver.isFile) runCatching { ver.copyTo(verBak, overwrite = true) } else verBak.delete()
        return true
    }

    /** Puts the backup back in place of a failed [bin]; the backup is gone afterwards. False without a backup. */
    fun restore(bin: java.io.File, bak: java.io.File, ver: java.io.File, verBak: java.io.File): Boolean {
        if (!bak.isFile) return false
        if (bin.exists() && !bin.delete()) return false
        if (!bak.renameTo(bin)) return false
        runCatching { bin.setExecutable(true, false) }
        if (verBak.isFile) runCatching { verBak.copyTo(ver, overwrite = true); verBak.delete() }
        return true
    }

    /** Text for the log / the user: which step failed. */
    fun describe(v: Verdict.Failed): String = "${v.step.name.lowercase()}: ${v.detail}"
}
