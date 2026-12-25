package com.ayar.agent.project

import com.ayar.agent.files.TextDiff
import com.ayar.agent.files.ZipInspect
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * 3.4 «بازگرداندن»: one snapshot per agent step that changes project files. Before the first change of a file in a step
 * its current bytes (or "did not exist") are copied to `<project>/.armanx/history/<n>/`; [undo] puts the newest step
 * back exactly (files the step created are removed). Works without git (git is optional in the built-in Linux).
 * Pure JVM, unit tested in ProjectCoreTest.
 */
class ProjectHistory(private val root: File, private val maxSteps: Int = 60) {
    private val dir = File(root, ".armanx/history")

    data class Step(val n: Int, val label: String, val time: Long, val files: List<String>)

    fun steps(): List<Step> = (dir.listFiles() ?: emptyArray()).mapNotNull { d -> d.name.toIntOrNull()?.let { read(it) } }.sortedBy { it.n }

    private fun read(n: Int): Step? = runCatching {
        val o = JSONObject(File(File(dir, n.toString()), "step.json").readText())
        val a = o.optJSONArray("files")
        Step(n, o.optString("label"), o.optLong("time"), (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it).getString("p") })
    }.getOrNull()

    /** Starts a step; returns its number. */
    fun begin(label: String, now: Long = System.currentTimeMillis()): Int {
        val n = (steps().maxOfOrNull { it.n } ?: 0) + 1
        val d = File(dir, n.toString()); d.mkdirs()
        File(d, "step.json").writeText(JSONObject().put("label", label).put("time", now).put("files", org.json.JSONArray()).toString())
        prune()
        return n
    }

    /** Records [rel] (relative to the project) before step [n] changes it; later calls for the same file are ignored. */
    fun record(n: Int, rel: String) {
        val d = File(dir, n.toString())
        val meta = File(d, "step.json")
        val o = JSONObject(meta.readText())
        val a = o.optJSONArray("files") ?: org.json.JSONArray()
        for (i in 0 until a.length()) if (a.getJSONObject(i).getString("p") == rel) return
        val f = File(root, rel)
        val existed = f.isFile
        if (f.isDirectory) { // a folder (delete / move): record every file inside
            ProjectFiles.walk(f).forEach { record(n, "$rel/$it") }
            return
        }
        if (existed) File(d, "files/$rel").apply { parentFile?.mkdirs() }.let { f.copyTo(it, overwrite = true) }
        a.put(JSONObject().put("p", rel).put("e", existed))
        o.put("files", a); meta.writeText(o.toString())
    }

    /** Undoes the newest step; returns its label and files (null when there is nothing to undo). */
    fun undo(): Step? {
        val s = steps().lastOrNull() ?: return null
        val d = File(dir, s.n.toString())
        val a = JSONObject(File(d, "step.json").readText()).optJSONArray("files") ?: org.json.JSONArray()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i); val rel = o.getString("p")
            val target = File(root, rel)
            if (!com.ayar.agent.files.PathGuard.isInsideLexically(root, target)) continue
            if (o.optBoolean("e")) { target.parentFile?.mkdirs(); File(d, "files/$rel").copyTo(target, overwrite = true) }
            else { target.delete(); var p = target.parentFile; while (p != null && p != root && p.list()?.isEmpty() == true) { p.delete(); p = p.parentFile } }
        }
        d.deleteRecursively()
        return s
    }

    /** Drops a step that ended up changing nothing (no files, or every file is as it was: a failed edit). */
    fun dropIfUnchanged(n: Int) {
        val d = File(dir, n.toString())
        val a = runCatching { JSONObject(File(d, "step.json").readText()).optJSONArray("files") }.getOrNull() ?: return
        val same = (0 until a.length()).all { i ->
            val o = a.getJSONObject(i); val cur = File(root, o.getString("p"))
            if (o.optBoolean("e")) cur.isFile && cur.readBytes().contentEquals(File(d, "files/" + o.getString("p")).readBytes()) else !cur.exists()
        }
        if (same) d.deleteRecursively()
    }

    private fun prune() { val all = steps(); if (all.size > maxSteps) all.take(all.size - maxSteps).forEach { File(dir, it.n.toString()).deleteRecursively() } }
}

/** `<project>/.armanx/project.json`: where the project came from (for «خروجی زیپ» and its patch). */
data class ProjectMeta(val name: String, val sourceZip: String, val opened: Long, val strip: String = "") {
    fun json(): String = JSONObject().put("name", name).put("source", sourceZip).put("opened", opened).put("strip", strip).toString()
    companion object {
        fun file(root: File) = File(root, ".armanx/project.json")
        fun load(root: File): ProjectMeta? = runCatching { val o = JSONObject(file(root).readText()); ProjectMeta(o.optString("name"), o.optString("source"), o.optLong("opened"), o.optString("strip")) }.getOrNull()
        fun save(root: File, m: ProjectMeta) { file(root).apply { parentFile?.mkdirs() }.writeText(m.json()) }
    }
}

object ProjectOpen {
    /** A folder name for a zip: "My App-v2.zip" → "My-App-v2"; Persian letters are kept; never empty. */
    fun nameFor(zipName: String): String {
        val base = zipName.substringAfterLast('/').removeSuffix(".zip").removeSuffix(".ZIP").removeSuffix("-main").removeSuffix("-master")
        val clean = base.map { c -> if (c.isLetterOrDigit() || c == '-' || c == '_' || c == '.') c else '-' }.joinToString("")
            .replace(Regex("-+"), "-").trim('-', '.')
        return clean.take(60).ifEmpty { "project" }
    }

    /** [base] or base-2, base-3 … that does not exist yet under [parent]. */
    fun freeName(parent: File, base: String): String {
        if (!File(parent, base).exists()) return base
        var i = 2; while (File(parent, "$base-$i").exists()) i++
        return "$base-$i"
    }

    /** The single top folder [ZipInspect.extract] flattens ("" when none). */
    fun stripOf(l: ZipInspect.Listing): String {
        val names = l.files.map { it.path }
        val top = names.map { it.substringBefore('/') }.distinct()
        return if (top.size == 1 && names.isNotEmpty() && names.all { it.contains('/') }) top[0] + "/" else ""
    }

    /** Extracts [zip] into `parent/<free name>` (guarded, atomic), writes the meta and returns the folder. */
    fun open(zip: File, displayName: String, parent: File, cancelled: () -> Boolean = { false }, now: Long = System.currentTimeMillis()): File {
        val l = ZipInspect.list(zip)
        l.problem?.let { throw ZipInspect.ZipGuardException(it, l.detail) }
        val dest = File(parent, freeName(parent, nameFor(displayName)))
        ZipInspect.extract(zip, dest, cancelled = cancelled)
        ProjectMeta.save(dest, ProjectMeta(dest.name, zip.absolutePath, now, stripOf(l)))
        return dest
    }
}

/** 3.4 «خروجی زیپ»: the changed project as a zip, with a Persian/English change list and a patch against the original. */
object ProjectExport {
    data class Change(val path: String, val kind: Kind, val added: Int, val removed: Int) { enum class Kind { ADDED, MODIFIED, DELETED } }
    data class Summary(val changes: List<Change>, val patch: String)

    /** Compares the project with the original zip (text files get a unified diff; binaries are listed only). */
    fun changes(root: File, meta: ProjectMeta?): Summary {
        val orig = meta?.sourceZip?.let { File(it) }?.takeIf { it.isFile } ?: return Summary(emptyList(), "")
        val strip = meta.strip
        val now = ProjectFiles.walk(root).toSet()
        val out = ArrayList<Change>(); val patch = StringBuilder()
        ZipFile(orig).use { z ->
            val origFiles = HashMap<String, ZipEntry>()
            for (e in z.entries()) if (!e.isDirectory) { val rel = e.name.replace('\\', '/').removePrefix(strip); if (rel.isNotEmpty() && !skipped(rel)) origFiles[rel] = e }
            for (rel in (origFiles.keys + now).toSortedSet()) {
                val e = origFiles[rel]; val f = File(root, rel)
                when {
                    e == null -> { val t = textOf(f); out += Change(rel, Change.Kind.ADDED, t?.lines()?.size ?: 0, 0)
                        if (t != null) patch.append(TextDiff.unified("/dev/null", "b/$rel", "", t)) }
                    rel !in now -> { val t = z.getInputStream(e).use { s -> s.readBytes() }.let { if (textBytes(it, rel)) String(it) else null }
                        out += Change(rel, Change.Kind.DELETED, 0, t?.lines()?.size ?: 0)
                        if (t != null) patch.append(TextDiff.unified("a/$rel", "/dev/null", t, "")) }
                    else -> {
                        val ob = z.getInputStream(e).use { s -> s.readBytes() }
                        val nb = f.readBytes()
                        if (!ob.contentEquals(nb)) {
                            if (textBytes(ob, rel) && textBytes(nb, rel)) {
                                val d = TextDiff.unified("a/$rel", "b/$rel", String(ob), String(nb)); val st = TextDiff.countPatch(d)
                                out += Change(rel, Change.Kind.MODIFIED, st.additions, st.deletions); patch.append(d)
                            } else out += Change(rel, Change.Kind.MODIFIED, 0, 0)
                        }
                    }
                }
            }
        }
        return Summary(out, patch.toString())
    }

    private fun skipped(rel: String) = rel.split('/').dropLast(1).any { ProjectFiles.skipDir(it) }
    private fun textOf(f: File): String? = if (ProjectFiles.isText(f)) f.readText() else null
    private fun textBytes(b: ByteArray, name: String) = !ProjectFiles.binaryName(name) && b.size < ProjectFiles.MAX_TEXT && com.ayar.agent.files.FileKinds.looksLikeText(b, minOf(b.size, 4096))

    fun changesMarkdown(name: String, s: Summary, date: String): String = buildString {
        append("# تغییرات «").append(name).append("» با آرمانکس — Armanx changes\n\n")
        append("تاریخ / date: ").append(date).append("\n\n")
        if (s.changes.isEmpty()) { append("هیچ تغییری نسبت به زیپ اصلی پیدا نشد. (No changes against the original zip.)\n"); return@buildString }
        val add = s.changes.count { it.kind == Change.Kind.ADDED }; val mod = s.changes.count { it.kind == Change.Kind.MODIFIED }; val del = s.changes.count { it.kind == Change.Kind.DELETED }
        append("- ").append(mod).append(" فایل تغییر کرد (modified)\n- ").append(add).append(" فایل تازه (added)\n- ").append(del).append(" فایل حذف شد (deleted)\n\n")
        append("| فایل / file | وضعیت | + | − |\n|---|---|---|---|\n")
        for (c in s.changes) append("| `").append(c.path).append("` | ").append(when (c.kind) { Change.Kind.ADDED -> "تازه"; Change.Kind.MODIFIED -> "تغییر"; Change.Kind.DELETED -> "حذف" })
            .append(" | ").append(c.added).append(" | ").append(c.removed).append(" |\n")
        append("\nپچ کامل در `armanx-changes.patch` است (`git apply armanx-changes.patch` روی سورس اصلی).\n")
    }

    /**
     * Writes [out]: every project file (no build outputs / .git / .armanx) under `<name>/`, plus ARMANX-CHANGES.md and
     * armanx-changes.patch at the top. Written to a temp file first and renamed, so a failed export leaves nothing half-done.
     */
    fun export(root: File, out: File, date: String, cancelled: () -> Boolean = { false }): Summary {
        val meta = ProjectMeta.load(root)
        val s = changes(root, meta)
        val name = root.name
        out.parentFile?.mkdirs()
        val tmp = File(out.parentFile, ".${out.name}.part")
        try {
            ZipOutputStream(tmp.outputStream().buffered()).use { z ->
                for (rel in ProjectFiles.walk(root)) {
                    if (cancelled()) throw ZipInspect.StoppedException()
                    val f = File(root, rel)
                    z.putNextEntry(ZipEntry("$name/$rel").apply { time = f.lastModified() })
                    f.inputStream().use { it.copyTo(z) }
                    z.closeEntry()
                }
                z.putNextEntry(ZipEntry("ARMANX-CHANGES.md")); z.write(changesMarkdown(name, s, date).toByteArray()); z.closeEntry()
                if (s.patch.isNotEmpty()) { z.putNextEntry(ZipEntry("armanx-changes.patch")); z.write(s.patch.toByteArray()); z.closeEntry() }
            }
            if (out.exists()) out.delete()
            if (!tmp.renameTo(out)) throw java.io.IOException("rename failed")
        } catch (t: Throwable) { tmp.delete(); throw t }
        return s
    }

    fun outName(root: File, stamp: String) = "${root.name}-armanx-$stamp.zip".replace(' ', '-').let { if (it.length > 100) it.takeLast(100) else it }
}
