package com.ayar.agent.skills

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 3.4: the Linux copy of the enabled skills, so every model can use them: `~/.armanx/skills/<name>/` (SKILL.md,
 * skill.json, scripts/ executable), `index.tsv` / `index.json`, the `armanx-skill` command and the vector helper.
 * Disabled (and not yet reviewed) skills are removed from the Linux, so their scripts cannot be run there.
 * [rootfs] is the guest root on the phone's disk; plain file writes, no proot needed (testable with a temp dir).
 */
class SkillMirror(private val rootfs: () -> File?) : SkillSync {
    private fun g(path: String): File? = rootfs()?.let { File(it, path.removePrefix("/")) }

    override fun sync(all: List<Skill>) {
        val root = rootfs() ?: return
        if (!File(root, "usr").isDirectory) return // the Linux is not installed yet; synced again on the next change / start
        val dir = g(GUEST_DIR) ?: return
        dir.mkdirs()
        val on = all.filter { it.enabled && it.reviewed }
        val names = on.map { it.name }.toSet()
        dir.listFiles { f -> f.isDirectory }?.forEach { if (it.name !in names) it.deleteRecursively() }
        for (s in on) {
            val d = File(dir, s.name).apply { mkdirs() }
            File(d, SkillStore.STEPS).writeText(s.steps)
            File(d, SkillStore.META).writeText(s.meta().toString(1))
            File(d, ".title").writeText(s.title + "\n")
            val sd = File(d, SkillStore.SCRIPTS)
            sd.listFiles()?.forEach { if (it.name !in s.scripts) it.delete() }
            if (s.scripts.isEmpty()) sd.deleteRecursively()
            else { sd.mkdirs(); s.scripts.forEach { (n, t) -> File(sd, n).apply { writeText(t); setExecutable(true, false) } } }
        }
        File(dir, "index.tsv").writeText(on.joinToString("") { s ->
            listOf(s.name, s.title, s.description, s.trigger).joinToString("\t") { it.replace(Regex("[\\t\\r\\n]+"), " ").trim() } + "\n" })
        File(dir, "index.json").writeText(JSONArray().also { a -> on.forEach { s ->
            a.put(JSONObject().put("name", s.name).put("title", s.title).put("description", s.description).put("trigger", s.trigger)) } }.toString())
        g(CLI)?.takeIf { it.parentFile?.isDirectory == true }?.let { runCatching { it.writeText(com.ayar.agent.runtime.GeneratedScripts.SKILL_CLI); it.setExecutable(true, false) } }
        g(SELECT_PY)?.takeIf { it.parentFile?.isDirectory == true }?.let { runCatching { it.writeText(com.ayar.agent.runtime.GeneratedScripts.SKILL_SELECT) } }
    }

    /** Loads done through `armanx-skill load` (online models): name → times, then the log is emptied. */
    fun takeUses(): Map<String, Int> {
        val f = g("$GUEST_DIR/.uses") ?: return emptyMap()
        if (!f.isFile) return emptyMap()
        val m = HashMap<String, Int>()
        runCatching { f.readLines().forEach { l -> l.substringBefore('\t').trim().takeIf { SkillValidate.NAME.matches(it) }?.let { m[it] = (m[it] ?: 0) + 1 } } }
        f.delete()
        return m
    }

    /** The current content of a skill script as the Linux sees it (for the approval check of run_shell). */
    fun scriptText(guestPath: String): String? = g(guestPath)?.takeIf { it.isFile && it.length() < 200_000 }?.readText()

    companion object {
        const val GUEST_DIR = "/root/.armanx/skills"
        const val CLI = "/usr/local/bin/armanx-skill"
        const val SELECT_PY = "/usr/local/lib/armanx/armanx_skill.py"
        /** Skill script paths in a shell command: ~/.armanx/skills/x/scripts/y.sh, /root/.armanx/skills/…, $HOME/… */
        val SCRIPT_IN_CMD = Regex("(?:~|\\\$HOME|\\$\\{HOME\\}|/root)/\\.armanx/skills/([a-z0-9][a-z0-9-]{1,39})/scripts/([A-Za-z0-9_][A-Za-z0-9_-]{0,39}\\.(?:sh|py))")
        fun guestScript(name: String, file: String) = "$GUEST_DIR/$name/scripts/$file"
    }
}
