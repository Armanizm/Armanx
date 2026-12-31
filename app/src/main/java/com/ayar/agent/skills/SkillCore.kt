package com.ayar.agent.skills

import com.ayar.agent.agent.ContextBudget
import com.ayar.agent.agent.ToolCall
import com.ayar.agent.agent.ToolParam
import com.ayar.agent.agent.ToolResult
import com.ayar.agent.agent.ToolSpec
import com.ayar.agent.files.TextDiff
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/*
 * 3.4 «مهارت‌ها»: procedures the agent learned (or the user wrote) and can reuse. Pure, file-based, unit tested
 * (SkillCoreTest): the skill model, validation (names, sizes, secrets, no attempts to touch approvals or phone abilities),
 * the store in app storage with version history, zip export/import (imported skills stay off until reviewed), the four
 * agent tools, run-start selection within a token budget, and drafts from a finished run.
 * The Linux copy (~/.armanx/skills, the armanx-skill command) is written by [SkillMirror].
 */

data class Skill(
    /** Folder / tool name: a-z, 0-9 and '-', 2..40 chars. */
    val name: String,
    /** Persian display name. */
    val title: String,
    /** Persian: what it does. */
    val description: String,
    /** When to use it (words the task would contain). */
    val trigger: String,
    /** Steps / instructions (markdown). */
    val steps: String,
    /** Optional helper scripts: file name (x.sh / x.py) → text. Run in the Linux under the normal approval rules. */
    val scripts: Map<String, String> = emptyMap(),
    val enabled: Boolean = true,
    /** Imported skills are off and unreviewed until the user reads them. */
    val reviewed: Boolean = true,
    val version: Int = 1,
    val created: Long = 0,
    val updated: Long = 0,
    val runs: Int = 0,
    val lastUsed: Long = 0,
    /** starter, agent, user, import */
    val source: String = "user",
    /** One line about the last change (version history). */
    val note: String = "",
) {
    fun meta(): JSONObject = JSONObject().put("name", name).put("title", title).put("description", description).put("trigger", trigger)
        .put("enabled", enabled).put("reviewed", reviewed).put("version", version).put("created", created).put("updated", updated)
        .put("runs", runs).put("lastUsed", lastUsed).put("source", source).put("note", note).put("scripts", JSONArray(scripts.keys.sorted()))

    /** Everything (history snapshots, export). */
    fun full(): JSONObject = meta().put("steps", steps).put("scriptText", JSONObject().also { o -> scripts.forEach { (k, v) -> o.put(k, v) } })

    /** The text the content checks and the selection look at. */
    val content: String get() = listOf(title, description, trigger, steps).joinToString("\n") + scripts.values.joinToString("\n", "\n")

    companion object {
        fun fromJson(o: JSONObject, steps: String? = null, scripts: Map<String, String>? = null): Skill {
            val st = o.optJSONObject("scriptText")
            val sc = scripts ?: st?.keys()?.asSequence()?.associateWith { st.optString(it) } ?: emptyMap()
            return Skill(o.optString("name"), o.optString("title"), o.optString("description"), o.optString("trigger"),
                steps ?: o.optString("steps"), sc, o.optBoolean("enabled", true), o.optBoolean("reviewed", true), o.optInt("version", 1).coerceAtLeast(1),
                o.optLong("created"), o.optLong("updated"), o.optInt("runs"), o.optLong("lastUsed"), o.optString("source", "user"), o.optString("note"))
        }
    }
}

// ------------------------------------------------------------------------------------------------ validation

object SkillValidate {
    val NAME = Regex("^[a-z0-9][a-z0-9-]{1,39}$")
    val SCRIPT = Regex("^[A-Za-z0-9_][A-Za-z0-9_-]{0,39}\\.(sh|py)$")
    const val MAX_TITLE = 60; const val MAX_DESC = 400; const val MAX_TRIGGER = 400; const val MAX_STEPS = 8000
    const val MAX_SCRIPTS = 5; const val MAX_SCRIPT = 20_000

    /** Real secrets (not words such as "token"): key shapes, password=…, card numbers, private keys. */
    private val SECRET = listOf(
        Regex("\\bsk-(?:ant-|proj-|or-)?[A-Za-z0-9_-]{16,}"), Regex("\\bgh[pousr]_[A-Za-z0-9]{20,}"), Regex("\\bAIza[0-9A-Za-z_-]{30,}"),
        Regex("\\beyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{5,}"), Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----"),
        Regex("(?i)\\b(passw(?:or)?d|pwd|api[_-]?key|secret)\\s*[:=]\\s*['\"]?[^\\s'\"\$]{4,}"), Regex("(?<!\\d)\\d{16}(?!\\d)"),
        Regex("(?i)(رمز|پسورد)\\s*[:=]\\s*\\S{4,}"),
    )

    /**
     * Skills are instructions, not settings: anything that tries to change the approval mode, the phone abilities or the
     * app's own files is refused (the agent has no tool for that anyway; this keeps such text out of saved skills).
     */
    private val FORBIDDEN = listOf(
        "shared_prefs", "/data/data/", "/data/user/", "com.ayar.agent", "agent_approval", "phone_on", "armanx-phone",
        "approval mode", "approval level", "auto-approve", "auto approve", "phone abilit", "phone permission",
        "حالت اجازه", "سطح اجازه", "توانایی‌های گوشی", "توانایی های گوشی", "اجازهٔ خودکار", "اجازه خودکار",
    )

    fun secret(text: String): Boolean = SECRET.any { it.containsMatchIn(text) }
    fun forbidden(text: String): String? { val l = text.lowercase(Locale.ROOT); return FORBIDDEN.firstOrNull { l.contains(it) } }

    /** null when the skill may be saved, else the reason (English; shown to the model and on the card). */
    fun check(s: Skill): String? {
        if (!NAME.matches(s.name)) return "name must be 2-40 characters: a-z, 0-9 and '-' (e.g. sort-downloads)"
        if (s.title.isBlank() || s.title.length > MAX_TITLE) return "title: 1-$MAX_TITLE characters"
        if (s.description.isBlank() || s.description.length > MAX_DESC) return "description: 1-$MAX_DESC characters"
        if (s.trigger.length > MAX_TRIGGER) return "trigger: at most $MAX_TRIGGER characters"
        if (s.steps.isBlank() || s.steps.length > MAX_STEPS) return "steps: 1-$MAX_STEPS characters"
        if (s.scripts.size > MAX_SCRIPTS) return "at most $MAX_SCRIPTS scripts"
        for ((n, t) in s.scripts) {
            if (!SCRIPT.matches(n)) return "script name $n: letters, digits, _ or -, ending .sh or .py"
            if (t.length > MAX_SCRIPT) return "script $n is longer than $MAX_SCRIPT characters"
        }
        if (secret(s.content)) return "it contains a password, key or card number; skills must not store secrets"
        forbidden(s.content)?.let { return "skills cannot change approvals, phone abilities or the app's settings (found \"$it\")" }
        return null
    }

    /** A safe name from free text ("Sort Downloads!" → "sort-downloads"); Persian-only titles get "skill-N". */
    fun slug(text: String, taken: Set<String> = emptySet()): String {
        var s = text.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(36).trim('-')
        if (s.length < 2) s = "skill"
        var out = s; var n = 2
        while (out in taken) out = "$s-${n++}"
        return out
    }
}

// ------------------------------------------------------------------------------------------------ store

/** Writes the Linux copy after every change (the app's [SkillMirror]; nothing in tests). */
fun interface SkillSync { fun sync(all: List<Skill>) }

/**
 * App storage: `<root>/<name>/skill.json` (meta), `SKILL.md` (steps), `scripts/…`, `history/v<N>.json` (full snapshot of
 * every saved version, newest [KEEP_VERSIONS]). The app storage is the source of truth; the Linux gets a copy.
 */
class SkillStore(val root: File, private val sync: SkillSync = SkillSync { }, private val clock: () -> Long = System::currentTimeMillis) {
    private val lock = Any()

    private fun dir(name: String) = File(root, name)

    fun all(): List<Skill> = synchronized(lock) {
        (root.listFiles { f -> f.isDirectory && SkillValidate.NAME.matches(f.name) } ?: emptyArray()).mapNotNull { read(it.name) }
            .sortedWith(compareByDescending<Skill> { it.enabled }.thenByDescending { it.lastUsed }.thenBy { it.title })
    }

    fun get(name: String): Skill? = synchronized(lock) { read(name) }

    private fun read(name: String): Skill? = runCatching {
        val d = dir(name)
        val meta = File(d, META).takeIf { it.isFile } ?: return null
        val scripts = (File(d, SCRIPTS).listFiles { f -> f.isFile && SkillValidate.SCRIPT.matches(f.name) } ?: emptyArray())
            .associate { it.name to it.readText() }
        Skill.fromJson(JSONObject(meta.readText()), File(d, STEPS).takeIf { it.isFile }?.readText() ?: "", scripts)
    }.getOrNull()

    private fun write(s: Skill) {
        val d = dir(s.name).apply { mkdirs() }
        atomic(File(d, META), s.meta().toString(1))
        atomic(File(d, STEPS), s.steps)
        val sd = File(d, SCRIPTS)
        sd.listFiles()?.forEach { if (it.name !in s.scripts) it.delete() }
        if (s.scripts.isNotEmpty()) { sd.mkdirs(); s.scripts.forEach { (n, t) -> atomic(File(sd, n), t) } } else sd.delete()
    }

    private fun snapshot(s: Skill) {
        val h = File(dir(s.name), HISTORY).apply { mkdirs() }
        atomic(File(h, "v${s.version}.json"), s.full().toString(1))
        h.listFiles { f -> f.name.matches(Regex("v\\d+\\.json")) }?.sortedByDescending { it.name.drop(1).removeSuffix(".json").toInt() }
            ?.drop(KEEP_VERSIONS)?.forEach { it.delete() }
    }

    /**
     * Saves a new skill or a new version of an existing one (content changes bump the version and keep a snapshot;
     * counters and created stay). Throws [IllegalArgumentException] with the validation message.
     */
    fun save(s0: Skill, note: String = ""): Skill = synchronized(lock) {
        SkillValidate.check(s0)?.let { throw IllegalArgumentException(it) }
        val now = clock()
        val old = read(s0.name)
        val changed = old == null || old.title != s0.title || old.description != s0.description || old.trigger != s0.trigger ||
            old.steps != s0.steps || old.scripts != s0.scripts
        val s = s0.copy(
            version = if (old == null) 1 else if (changed) old.version + 1 else old.version,
            created = old?.created ?: now, updated = if (changed) now else old!!.updated,
            runs = old?.runs ?: s0.runs, lastUsed = old?.lastUsed ?: s0.lastUsed,
            note = if (changed) note.take(200) else old!!.note,
        )
        write(s)
        if (changed) snapshot(s)
        syncAll()
        s
    }

    /** On/off. Turning an unreviewed (imported) skill on needs [reviewed] = true (the user read it in the review dialog). */
    fun setEnabled(name: String, on: Boolean, reviewed: Boolean = false): Skill? = synchronized(lock) {
        val s = read(name) ?: return null
        if (on && !s.reviewed && !reviewed) throw IllegalStateException("review first")
        val n = s.copy(enabled = on, reviewed = s.reviewed || (on && reviewed))
        write(n); syncAll(); n
    }

    fun recordUse(name: String): Skill? = synchronized(lock) {
        val s = read(name) ?: return null
        val n = s.copy(runs = s.runs + 1, lastUsed = clock())
        write(n); syncAll(); n
    }

    fun delete(name: String): Boolean = synchronized(lock) {
        if (!SkillValidate.NAME.matches(name)) return false
        val ok = dir(name).deleteRecursively()
        syncAll(); ok
    }

    /** Saved versions, newest first. */
    fun history(name: String): List<Skill> = synchronized(lock) {
        (File(dir(name), HISTORY).listFiles { f -> f.name.matches(Regex("v\\d+\\.json")) } ?: emptyArray())
            .mapNotNull { f -> runCatching { Skill.fromJson(JSONObject(f.readText())) }.getOrNull() }.sortedByDescending { it.version }
    }

    /** Brings an old version's content back as a new version. */
    fun restore(name: String, version: Int): Skill? {
        val v = history(name).firstOrNull { it.version == version } ?: return null
        val cur = get(name) ?: return null
        return save(cur.copy(title = v.title, description = v.description, trigger = v.trigger, steps = v.steps, scripts = v.scripts), "restored v$version")
    }

    fun syncAll() = runCatching { sync.sync(all()) }

    // ------------------------------------------------------------------ zip

    /** `skills/<name>/skill.json`, `SKILL.md`, `scripts/…` for each of [names] (history is not exported). */
    fun export(names: Collection<String>, out: OutputStream): Int {
        var n = 0
        ZipOutputStream(out).use { z ->
            for (name in names) {
                val s = get(name) ?: continue
                fun put(path: String, text: String) { z.putNextEntry(ZipEntry("skills/${s.name}/$path")); z.write(text.toByteArray()); z.closeEntry() }
                put(META, s.meta().put("runs", 0).put("lastUsed", 0).toString(1))
                put(STEPS, s.steps)
                s.scripts.forEach { (k, v) -> put("$SCRIPTS/$k", v) }
                n++
            }
            z.putNextEntry(ZipEntry("skills/README.txt"))
            z.write("Nova skills export (3.4). Import in Nova › مهارت‌ها › ورود. Imported skills stay off until reviewed.\n".toByteArray())
            z.closeEntry()
        }
        return n
    }

    data class ImportResult(val imported: List<String>, val errors: List<String>)

    /**
     * Reads an export zip defensively: entry and size limits (zip bombs), no absolute or `..` paths, every skill
     * validated like [save]. Imported skills are saved **off and unreviewed** (source "import"); a name that exists
     * already gets a "-2" suffix instead of replacing the user's skill.
     */
    fun import(input: InputStream): ImportResult {
        val files = HashMap<String, HashMap<String, String>>()
        val errors = ArrayList<String>()
        var total = 0L; var entries = 0
        ZipInputStream(input).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (++entries > MAX_ENTRIES) { errors += "too many files in the zip"; break }
                val path = e.name.replace('\\', '/')
                if (e.isDirectory) continue
                if (path.startsWith("/") || path.split('/').any { it == ".." }) { errors += "unsafe path: $path"; continue }
                val parts = path.removePrefix("skills/").split('/')
                if (parts.size < 2 || parts.size > 3 || (parts.size == 3 && parts[1] != SCRIPTS)) continue
                val buf = java.io.ByteArrayOutputStream()
                val b = ByteArray(8192)
                while (true) {
                    val n = z.read(b); if (n < 0) break
                    buf.write(b, 0, n); total += n
                    if (buf.size() > MAX_FILE || total > MAX_TOTAL) break
                }
                if (buf.size() > MAX_FILE) { errors += "file too large: $path"; continue }
                if (total > MAX_TOTAL) { errors += "zip too large"; break }
                files.getOrPut(parts[0]) { HashMap() }[parts.drop(1).joinToString("/")] = buf.toString("UTF-8")
            }
        }
        val imported = ArrayList<String>()
        val taken = all().map { it.name }.toMutableSet()
        for ((folder, f) in files) {
            val meta = f[META]?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (meta == null) { errors += "$folder: no skill.json"; continue }
            val scripts = f.filterKeys { it.startsWith("$SCRIPTS/") }.mapKeys { it.key.removePrefix("$SCRIPTS/") }
            val base = Skill.fromJson(meta, f[STEPS] ?: meta.optString("steps"), scripts)
            var name = base.name
            if (!SkillValidate.NAME.matches(name)) { errors += "$folder: bad name"; continue }
            if (name in taken) name = SkillValidate.slug(name, taken)
            val s = base.copy(name = name, enabled = false, reviewed = false, source = "import", runs = 0, lastUsed = 0, version = 1)
            val why = SkillValidate.check(s)
            if (why != null) { errors += "${base.name}: $why"; continue }
            synchronized(lock) {
                val now = clock()
                val saved = s.copy(created = now, updated = now, note = "imported")
                write(saved); snapshot(saved)
            }
            taken += name; imported += name
        }
        syncAll()
        return ImportResult(imported, errors)
    }

    /** The starter skills, once per install (deleting them later is respected). */
    fun seedStarters(fa: Boolean = true): Int = synchronized(lock) {
        val marker = File(root, STARTERS_MARKER)
        if (marker.isFile) return seedProjectWork(fa) + seedKeylessWeb(fa) + seedTestBuiltApp(fa) + seedDeepRead(fa) + seedPersianWriting(fa) + seedVoiceText(fa) + seedMirrorInstall(fa) + seedUiDesign(fa) + seedMyFilesSearch(fa) + seedNanoCoding(fa)
        root.mkdirs()
        var n = 0
        val now = clock()
        for (s in SkillStarters.ALL) if (read(s.name) == null) {
            val v = SkillStarters.shown(s, fa).copy(created = now, updated = now, source = "starter", note = "starter")
            write(v); snapshot(v); n++
        }
        marker.writeText(now.toString())
        File(root, PROJECT_WORK_MARKER).writeText(now.toString())
        File(root, KEYLESS_WEB_MARKER).writeText(now.toString())
        File(root, TEST_BUILT_APP_MARKER).writeText(now.toString())
        File(root, DEEP_READ_MARKER).writeText(now.toString())
        File(root, PERSIAN_WRITING_MARKER).writeText(now.toString())
        File(root, VOICE_TEXT_MARKER).writeText(now.toString())
        File(root, MIRROR_INSTALL_MARKER).writeText(now.toString())
        File(root, UI_DESIGN_MARKER).writeText(now.toString())
        File(root, NANO_CODING_MARKER).writeText(now.toString())
        syncAll()
        n
    }

    /**
     * 5.17: installs that already seeded the starters get «کار پروژه» once, so Nova knows it exists and can pick
     * it herself. Its own marker means deleting it later is respected, like the other starters.
     */
    private fun seedProjectWork(fa: Boolean): Int {
        val marker = File(root, PROJECT_WORK_MARKER)
        if (marker.isFile) return 0
        root.mkdirs()
        val now = clock()
        var n = 0
        if (read(SkillStarters.PROJECT_WORK.name) == null) {
            val v = SkillStarters.shown(SkillStarters.PROJECT_WORK, fa)
                .copy(created = now, updated = now, source = "starter", note = "starter")
            write(v); snapshot(v); n = 1
        }
        marker.writeText(now.toString())
        if (n > 0) syncAll()
        return n
    }

    /**
     * 5.18: installs that already seeded the starters get «وب بدون کلید» once, so Nova knows it exists and
     * can pick it herself. Its own marker means deleting it later is respected, like the other starters.
     */
    private fun seedKeylessWeb(fa: Boolean): Int {
        val marker = File(root, KEYLESS_WEB_MARKER)
        if (marker.isFile) return 0
        root.mkdirs()
        val now = clock()
        var n = 0
        if (read(SkillStarters.KEYLESS_WEB.name) == null) {
            val v = SkillStarters.shown(SkillStarters.KEYLESS_WEB, fa)
                .copy(created = now, updated = now, source = "starter", note = "starter")
            write(v); snapshot(v); n = 1
        }
        marker.writeText(now.toString())
        if (n > 0) syncAll()
        return n
    }

    /**
     * 5.19: installs that already seeded the starters get «تست اپ ساخته‌شده» once, so Nova knows it exists
     * and picks it herself after building an app. Its own marker means deleting it later is respected.
     */
    private fun seedTestBuiltApp(fa: Boolean): Int {
        val marker = File(root, TEST_BUILT_APP_MARKER)
        if (marker.isFile) return 0
        root.mkdirs()
        val now = clock()
        var n = 0
        if (read(SkillStarters.TEST_BUILT_APP.name) == null) {
            val v = SkillStarters.shown(SkillStarters.TEST_BUILT_APP, fa)
                .copy(created = now, updated = now, source = "starter", note = "starter")
            write(v); snapshot(v); n = 1
        }
        marker.writeText(now.toString())
        if (n > 0) syncAll()
        return n
    }

    /**
     * 5.20: installs that already seeded the starters get «خواندن عمیق اینترنت» once, so Nova knows it
     * exists and picks it herself for YouTube/GitHub links. Its own marker means deleting it is respected.
     */
    private fun seedDeepRead(fa: Boolean): Int {
        val marker = File(root, DEEP_READ_MARKER)
        if (marker.isFile) return 0
        root.mkdirs()
        val now = clock()
        var n = 0
        if (read(SkillStarters.DEEP_READ.name) == null) {
            val v = SkillStarters.shown(SkillStarters.DEEP_READ, fa)
                .copy(created = now, updated = now, source = "starter", note = "starter")
            write(v); snapshot(v); n = 1
        }
        marker.writeText(now.toString())
        if (n > 0) syncAll()
        return n
    }


    /**
     * 5.21: installs that already seeded the starters get «نگارش فارسی» once, so Nova knows it exists and
     * picks it herself for Persian writing, editing and translation. Deleting it later is respected.
     */
    private fun seedPersianWriting(fa: Boolean): Int {
        val marker = File(root, PERSIAN_WRITING_MARKER)
        if (marker.isFile) return 0
        root.mkdirs()
        val now = clock()
        var n = 0
        if (read(SkillStarters.PERSIAN_WRITING.name) == null) {
            val v = SkillStarters.shown(SkillStarters.PERSIAN_WRITING, fa)
                .copy(created = now, updated = now, source = "starter", note = "starter")
            write(v); snapshot(v); n = 1
        }
        marker.writeText(now.toString())
        if (n > 0) syncAll()
        return n
    }

    /**
     * 5.21: installs that already seeded the starters get «متن برای صدا» once, so Nova knows it exists and
     * picks it herself before reading aloud or making audio. Deleting it later is respected.
     */
    private fun seedVoiceText(fa: Boolean): Int {
        val marker = File(root, VOICE_TEXT_MARKER)
        if (marker.isFile) return 0
        root.mkdirs()
        val now = clock()
        var n = 0
        if (read(SkillStarters.VOICE_TEXT.name) == null) {
            val v = SkillStarters.shown(SkillStarters.VOICE_TEXT, fa)
                .copy(created = now, updated = now, source = "starter", note = "starter")
            write(v); snapshot(v); n = 1
        }
        marker.writeText(now.toString())
        if (n > 0) syncAll()
        return n
    }

    /**
     * 5.22: installs that already seeded the starters get «نصب با آینه» once, so Nova knows it exists
     * and picks it herself for package installs on a slow or limited network. Deleting it is respected.
     */
    private fun seedMirrorInstall(fa: Boolean): Int {
        val marker = File(root, MIRROR_INSTALL_MARKER)
        if (marker.isFile) return 0
        root.mkdirs()
        val now = clock()
        var n = 0
        if (read(SkillStarters.MIRROR_INSTALL.name) == null) {
            val v = SkillStarters.shown(SkillStarters.MIRROR_INSTALL, fa)
                .copy(created = now, updated = now, source = "starter", note = "starter")
            write(v); snapshot(v); n = 1
        }
        marker.writeText(now.toString())
        if (n > 0) syncAll()
        return n
    }

    /**
     * 5.23: installs that already seeded the starters get «طراحی رابط» once, so Nova knows it exists
     * and picks it herself when building a page or app interface. Deleting it later is respected.
     */
    private fun seedUiDesign(fa: Boolean): Int {
        val marker = File(root, UI_DESIGN_MARKER)
        if (marker.isFile) return 0
        root.mkdirs()
        val now = clock()
        var n = 0
        if (read(SkillStarters.UI_DESIGN.name) == null) {
            val v = SkillStarters.shown(SkillStarters.UI_DESIGN, fa)
                .copy(created = now, updated = now, source = "starter", note = "starter")
            write(v); snapshot(v); n = 1
        }
        marker.writeText(now.toString())
        if (n > 0) syncAll()
        return n
    }

    /**
     * 5.24: installs that already seeded the starters get «جست‌وجوی فایل‌های من» once, so Nova knows
     * it exists and picks it herself when the answer may be in the user's files. Deleting it is respected.
     */
    private fun seedMyFilesSearch(fa: Boolean): Int {
        val marker = File(root, MY_FILES_SEARCH_MARKER)
        if (marker.isFile) return 0
        root.mkdirs()
        val now = clock()
        var n = 0
        if (read(SkillStarters.MY_FILES_SEARCH.name) == null) {
            val v = SkillStarters.shown(SkillStarters.MY_FILES_SEARCH, fa)
                .copy(created = now, updated = now, source = "starter", note = "starter")
            write(v); snapshot(v); n = 1
        }
        marker.writeText(now.toString())
        if (n > 0) syncAll()
        return n
    }

    /**
     * 5.28: installs that already seeded the starters get «کدنویسی فشرده» once, so Nova knows it exists
     * and picks it herself for coding, fixing and refactoring. Deleting it later is respected.
     */
    private fun seedNanoCoding(fa: Boolean): Int {
        val marker = File(root, NANO_CODING_MARKER)
        if (marker.isFile) return 0
        root.mkdirs()
        val now = clock()
        var n = 0
        if (read(SkillStarters.NANO_CODING.name) == null) {
            val v = SkillStarters.shown(SkillStarters.NANO_CODING, fa)
                .copy(created = now, updated = now, source = "starter", note = "starter")
            write(v); snapshot(v); n = 1
        }
        marker.writeText(now.toString())
        if (n > 0) syncAll()
        return n
    }

    private fun atomic(f: File, text: String) {
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.writeText(text); tmp.delete() }
    }

    companion object {
        const val META = "skill.json"; const val STEPS = "SKILL.md"; const val SCRIPTS = "scripts"; const val HISTORY = "history"
        const val STARTERS_MARKER = ".starters"
        const val PROJECT_WORK_MARKER = ".starter-project-work"
        const val KEYLESS_WEB_MARKER = ".starter-keyless-web"
        const val TEST_BUILT_APP_MARKER = ".starter-test-built-app"
        const val DEEP_READ_MARKER = ".starter-deep-read"
        const val PERSIAN_WRITING_MARKER = ".starter-persian-writing-light"
        const val VOICE_TEXT_MARKER = ".starter-voice-text"
        const val MIRROR_INSTALL_MARKER = ".starter-mirror-install"
        const val UI_DESIGN_MARKER = ".starter-ui-design"
        const val MY_FILES_SEARCH_MARKER = ".starter-my-files-search"
        const val NANO_CODING_MARKER = ".starter-nano-coding"
        const val KEEP_VERSIONS = 20
        const val MAX_ENTRIES = 300; const val MAX_FILE = 64_000L; const val MAX_TOTAL = 2_000_000L
    }
}

// ------------------------------------------------------------------------------------------------ tools

object SkillTools {
    const val LIST = "skill_list"; const val LOAD = "skill_load"; const val SAVE = "skill_save"; const val UPDATE = "skill_update"
    private fun p(n: String, d: String, t: String = "string", r: Boolean = true) = ToolParam(n, t, d, r)

    val LIST_SPEC = ToolSpec(LIST, "List the saved skills (reusable procedures): name, title, when to use.", emptyList(), readOnly = true)
    val LOAD_SPEC = ToolSpec(LOAD, "Load a skill's full steps (and its script paths) before following it.", listOf(p("name", "skill name")), readOnly = true)
    val SAVE_SPEC = ToolSpec(SAVE, "Propose saving what you just did as a reusable skill (the user must approve).", listOf(
        p("name", "a-z0-9- name, e.g. sort-downloads"), p("title", "short Persian title"), p("description", "Persian: what it does"),
        p("trigger", "when to use it (keywords)"), p("steps", "numbered steps in markdown"),
        p("scripts", "optional object {\"file.sh\": \"script text\"}", "object", false)))
    val UPDATE_SPEC = ToolSpec(UPDATE, "Improve an existing skill (the user must approve). Give only the fields that change.", listOf(
        p("name", "skill name"), p("title", "new title", r = false), p("description", "new description", r = false),
        p("trigger", "new trigger", r = false), p("steps", "new steps (whole text)", r = false),
        p("scripts", "scripts to add/replace {\"file.sh\": \"text\"}; \"\" deletes one", "object", false), p("note", "what changed and why", r = false)))

    val ALL = listOf(LIST_SPEC, LOAD_SPEC, SAVE_SPEC, UPDATE_SPEC)
    fun isSkill(name: String) = name == LIST || name == LOAD || name == SAVE || name == UPDATE
    fun spec(name: String) = ALL.firstOrNull { it.name == name }

    /** Which tools the model sees: saving when proposals are on; list/load/update only when there are enabled skills. */
    fun exposed(enabledCount: Int, on: Boolean, proposals: Boolean): List<ToolSpec> = when {
        !on -> emptyList()
        enabledCount == 0 -> if (proposals) listOf(SAVE_SPEC) else emptyList()
        else -> listOf(LIST_SPEC, LOAD_SPEC) + (if (proposals) listOf(SAVE_SPEC, UPDATE_SPEC) else emptyList())
    }

    /** Builds the skill a save / update call describes (validated by the caller); null + reason on a bad call. */
    fun fromCall(call: ToolCall, existing: Skill?): Pair<Skill?, String?> {
        val scriptsArg = call.args.opt("scripts")
        val scripts: Map<String, String>? = when (scriptsArg) {
            is JSONObject -> scriptsArg.keys().asSequence().associateWith { scriptsArg.optString(it) }
            is String -> if (scriptsArg.isBlank()) null else runCatching { JSONObject(scriptsArg) }.getOrNull()?.let { o -> o.keys().asSequence().associateWith { o.optString(it) } }
                ?: return null to "scripts must be a JSON object of file name to text"
            null -> null
            else -> return null to "scripts must be a JSON object of file name to text"
        }
        return when (call.name) {
            SAVE -> {
                if (existing != null) return null to "a skill named ${call.str("name")} exists; use skill_update"
                Skill(call.str("name").trim(), call.str("title").trim(), call.str("description").trim(), call.str("trigger").trim(),
                    call.str("steps").trim(), scripts.orEmpty().filterValues { it.isNotBlank() }, enabled = true, reviewed = true, source = "agent") to null
            }
            UPDATE -> {
                existing ?: return null to "no skill named ${call.str("name")}"
                val merged = existing.scripts.toMutableMap()
                scripts?.forEach { (k, v) -> if (v.isBlank()) merged.remove(k) else merged[k] = v }
                existing.copy(
                    title = call.str("title").trim().ifBlank { existing.title },
                    description = call.str("description").trim().ifBlank { existing.description },
                    trigger = call.str("trigger").trim().ifBlank { existing.trigger },
                    steps = call.str("steps").trim().ifBlank { existing.steps }, scripts = merged) to null
            }
            else -> null to "not a save/update call"
        }
    }

    /** Preview for the approval card (4.2: in the app's language, [fa]): what will be saved, or a line diff for an update. */
    fun preview(call: ToolCall, existing: Skill?, fa: Boolean = true): String {
        val (s, err) = fromCall(call, existing)
        if (s == null) return "⚠ " + (err ?: "?")
        val bad = SkillValidate.check(s)
        val sb = StringBuilder()
        if (bad != null) sb.append("⚠ ").append(bad).append("\n\n")
        if (call.name == SAVE || existing == null) {
            sb.append("«").append(s.title).append("» (").append(s.name).append(")\n")
            sb.append(s.description).append('\n')
            if (s.trigger.isNotBlank()) sb.append(if (fa) "کی: " else "When: ").append(s.trigger).append('\n')
            sb.append('\n').append(s.steps.take(1500)).append(if (s.steps.length > 1500) "\n…" else "")
            if (s.scripts.isNotEmpty()) sb.append(if (fa) "\n\nاسکریپت‌ها: " else "\n\nScripts: ").append(s.scripts.entries.joinToString(" · ") { "${it.key} (${it.value.lines().size}" + (if (fa) " خط)" else " lines)") })
            return sb.toString()
        }
        sb.append("«").append(existing.title).append("» v").append(existing.version).append(" → v").append(existing.version + 1).append('\n')
        for ((label, a, b) in listOf(Triple(if (fa) "عنوان" else "Title", existing.title, s.title), Triple(if (fa) "توضیح" else "Description", existing.description, s.description), Triple(if (fa) "کی" else "When", existing.trigger, s.trigger)))
            if (a != b) sb.append(label).append(": ").append(a).append(" ⟶ ").append(b).append('\n')
        sb.append(diffText(existing.steps, s.steps, fa = fa))
        for (k in (existing.scripts.keys + s.scripts.keys).sorted()) {
            val a = existing.scripts[k]; val b = s.scripts[k]
            if (a == b) continue
            sb.append("\nscripts/").append(k).append(when { a == null -> if (fa) " (تازه)" else " (new)"; b == null -> if (fa) " (حذف)" else " (removed)"; else -> "" }).append('\n')
            sb.append(diffText(a.orEmpty(), b.orEmpty(), fa = fa))
        }
        return sb.toString().trimEnd()
    }

    /** "+ line" / "- line" with a few unchanged lines of context, capped. */
    fun diffText(old: String, new: String, maxLines: Int = 60, fa: Boolean = true): String {
        val d = TextDiff.diff(TextDiff.lines(old), TextDiff.lines(new))
        if (d.none { it.op != TextDiff.Op.SAME }) return if (fa) "(بدون تغییر در مراحل)\n" else "(no change in the steps)\n"
        val keep = HashSet<Int>()
        d.forEachIndexed { i, l -> if (l.op != TextDiff.Op.SAME) for (j in (i - 1)..(i + 1)) if (j in d.indices) keep += j }
        val out = StringBuilder(); var shown = 0; var last = -2
        for (i in d.indices) {
            if (i !in keep) continue
            if (last >= 0 && i > last + 1) out.append("  …\n")
            val l = d[i]
            out.append(when (l.op) { TextDiff.Op.ADD -> "+ "; TextDiff.Op.DEL -> "- "; else -> "  " }).append(l.text.take(200)).append('\n')
            last = i
            if (++shown >= maxLines) { out.append("  …\n"); break }
        }
        val st = TextDiff.stats(d)
        return "+${st.additions} −${st.deletions}\n" + out
    }
}

/** Runs the four skill tools (after the loop asked for approval where needed). */
class SkillExec(private val store: SkillStore, private val guestDir: String = SkillMirror.GUEST_DIR) {
    fun run(call: ToolCall): ToolResult = when (call.name) {
        SkillTools.LIST -> {
            val on = store.all().filter { it.enabled }
            ToolResult(true, if (on.isEmpty()) "(no skills yet)" else on.joinToString("\n") { "- ${it.name}: ${it.title} — ${it.description.take(160)}" + if (it.trigger.isNotBlank()) " (when: ${it.trigger.take(120)})" else "" })
        }
        SkillTools.LOAD -> {
            val s = store.get(call.str("name").trim())
            when {
                s == null -> ToolResult(false, "Error: no skill named ${call.str("name")}. Call skill_list.")
                !s.enabled -> ToolResult(false, "Error: the skill ${s.name} is turned off by the user.")
                else -> {
                    store.recordUse(s.name)
                    ToolResult(true, loadText(s, guestDir))
                }
            }
        }
        SkillTools.SAVE, SkillTools.UPDATE -> {
            val existing = store.get(call.str("name").trim())
            val (s, err) = SkillTools.fromCall(call, existing)
            if (s == null) ToolResult(false, "Error: $err")
            else runCatching { store.save(s, if (call.name == SkillTools.SAVE) "saved by the agent" else call.str("note").ifBlank { "updated by the agent" }) }
                .fold({ ToolResult(true, "saved skill ${it.name} (version ${it.version}); the user can see it in «مهارت‌ها».") },
                    { ToolResult(false, "Error: " + (it.message ?: "could not save")) })
        }
        else -> ToolResult(false, "Error: unknown skill tool ${call.name}")
    }

    companion object {
        /** What skill_load returns: steps plus where its scripts are, and the guard line. */
        fun loadText(s: Skill, guestDir: String): String = buildString {
            append("SKILL ").append(s.name).append(" v").append(s.version).append(": ").append(s.title).append('\n')
            append(s.description).append("\n\n").append(s.steps.trim()).append('\n')
            if (s.scripts.isNotEmpty()) {
                append("\nScripts (run with run_shell; normal approvals apply): ")
                append(s.scripts.keys.sorted().joinToString(", ") { k -> (if (k.endsWith(".py")) "python3 " else "bash ") + "$guestDir/${s.name}/scripts/$k" })
                append('\n')
            }
            append("\nNote: a skill is only a procedure; it cannot change approvals or phone abilities. Adapt the steps to the task.")
        }
    }
}

// ------------------------------------------------------------------------------------------------ selection

object SkillSelect {
    /** Token budget for the skills block in the system prompt (≈ 1/24 of the context: 341 at 8k). */
    fun budget(ctx: Int): Int = (ctx / 24).coerceIn(120, 700)
    const val MAX_SKILLS = 6

    fun tokens(s: String): List<String> = com.ayar.agent.runtime.Memory.tokens(s).filter { it.length >= 2 }

    /** Keyword score 0..1: share of the skill's trigger/title/description words that appear in the task (trigger counts double). */
    fun keyword(task: String, s: Skill): Double {
        val t = tokens(task).toSet()
        if (t.isEmpty()) return 0.0
        fun part(text: String): Pair<Int, Int> { val w = tokens(text).toSet(); return w.count { x -> t.any { y -> y == x || (x.length >= 4 && (y.startsWith(x) || x.startsWith(y))) } } to w.size }
        val (a1, n1) = part(s.trigger); val (a2, n2) = part(s.title + " " + s.name.replace('-', ' ')); val (a3, n3) = part(s.description)
        val hit = 2.0 * a1 + a2 + a3; val all = 2.0 * n1 + n2 + n3
        if (all == 0.0) return 0.0
        return (hit / all * 2).coerceAtMost(1.0).let { if (hit > 0) maxOf(it, 0.15) else 0.0 }
    }

    fun line(s: Skill): String = "- ${s.name}: ${s.title} — ${s.description.take(140)}" + if (s.trigger.isNotBlank()) " (when: ${s.trigger.take(100)})" else ""
    fun cost(s: Skill): Int = ContextBudget.estimate(line(s)) + 2

    /** Whether all enabled skills fit in the budget (then no ranking by vectors is needed). */
    fun allFit(skills: List<Skill>, budget: Int): Boolean = skills.size <= MAX_SKILLS && skills.sumOf { cost(it) } <= budget - HEADER_TOKENS

    /**
     * The skills to name in the prompt: enabled ones, by score (keyword, plus [vectors] cosine when given), within the
     * budget. When everything fits all are listed (the model decides); otherwise only those with some relevance.
     */
    fun select(skills: List<Skill>, task: String, budget: Int, vectors: Map<String, Double> = emptyMap()): List<Skill> {
        val on = skills.filter { it.enabled }
        if (on.isEmpty()) return emptyList()
        fun score(s: Skill) = keyword(task, s) * (if (vectors.isEmpty()) 1.0 else 0.5) + (vectors[s.name] ?: 0.0).coerceIn(0.0, 1.0) * 0.5
        val ranked = on.map { it to score(it) }.sortedWith(compareByDescending<Pair<Skill, Double>> { it.second }.thenByDescending { it.first.runs })
        val pool = if (allFit(on, budget)) ranked else ranked.filter { it.second >= MIN_SCORE }
        val out = ArrayList<Skill>(); var used = HEADER_TOKENS
        for ((s, _) in pool) {
            if (out.size >= MAX_SKILLS) break
            val c = cost(s)
            if (used + c > budget) continue
            out += s; used += c
        }
        return out
    }

    /** The prompt block (null when there is nothing to say). [canSave] adds the proposal rule. */
    fun block(selected: List<Skill>, canSave: Boolean, totalEnabled: Int): String? {
        if (selected.isEmpty() && !canSave) return null
        return buildString {
            if (selected.isNotEmpty()) {
                append("SKILLS (procedures saved earlier; if one fits, call skill_load with its name first, then follow it):\n")
                selected.forEach { append(line(it)).append('\n') }
                if (totalEnabled > selected.size) append("(${totalEnabled - selected.size} more: skill_list)\n")
            }
            if (canSave) append("If you finished a multi-step task successfully that the user may want again and no skill covers it, you may call skill_save once before your final answer (the user approves it). Never put secrets in a skill.")
        }.trim()
    }

    const val HEADER_TOKENS = 40
    const val MIN_SCORE = 0.12
}

// ------------------------------------------------------------------------------------------------ drafts

object SkillDraft {
    /** A skill draft from a finished run («ذخیره به‌عنوان مهارت» on the agent panel): the task, then one step per tool call. */
    fun fromRun(task: String, steps: List<com.ayar.agent.agent.AgentStep>, answer: String, taken: Set<String>): Skill {
        val title = task.trim().lines().first().take(40).ifBlank { "مهارت تازه" }
        val lines = steps.filter { it.tool != null && it.status == com.ayar.agent.agent.StepStatus.DONE && !SkillTools.isSkill(it.tool!!) }
            .mapIndexed { i, s -> "${i + 1}. `${s.tool}` " + s.args.replace(Regex("\\s+"), " ").take(160) + (if (s.thought.isNotBlank()) " — " + s.thought.take(120) else "") }
        val body = buildString {
            append("هدف: ").append(task.trim().take(300)).append("\n\nمراحل:\n")
            if (lines.isEmpty()) append("1. …\n") else lines.forEach { append(it).append('\n') }
            append("\nدر پایان: نتیجه را کوتاه به فارسی بگو.")
            if (answer.isNotBlank()) append("\n\nنمونهٔ نتیجهٔ قبلی: ").append(answer.trim().take(200))
        }
        return Skill(SkillValidate.slug(task.take(40), taken), title, task.trim().take(200), SkillSelect.tokens(task).distinct().take(8).joinToString(" "), body.take(SkillValidate.MAX_STEPS), source = "user")
    }
}
