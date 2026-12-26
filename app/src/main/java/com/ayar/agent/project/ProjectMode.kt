package com.ayar.agent.project

import com.ayar.agent.files.ZipInspect
import com.ayar.agent.runtime.LinuxRuntime
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 3.4: how much of the 8k (or bigger) context the project index may take, in characters (≈ 1/3 token each). */
object ProjectPrompt {
    fun indexChars(ctx: Int): Int = (ctx * 0.42).toInt().coerceIn(1800, 9000)
}

/**
 * 3.4 «حالت پروژهٔ سورس» on the phone: where projects live (/root/projects/<name> inside the built-in Linux, also a root
 * of the file manager), opening a zip there, undo and export. Thin: the logic is in [ProjectOpen], [ProjectHistory],
 * [ProjectExport] (pure, unit tested).
 */
object ProjectMode {
    const val GUEST_DIR = "/root/projects"

    fun hostParent(rt: LinuxRuntime): File = rt.guest(GUEST_DIR)
    fun host(rt: LinuxRuntime, guestPath: String): File = rt.guest(guestPath)
    fun guestPath(dir: File): String = "$GUEST_DIR/${dir.name}"

    /** Extracts [zip] to /root/projects/<name> (atomic, guarded); returns the guest path. */
    fun open(rt: LinuxRuntime, zip: File, displayName: String, cancelled: () -> Boolean = { false }): String {
        val parent = hostParent(rt).apply { mkdirs() }
        val dir = ProjectOpen.open(zip, displayName, parent, cancelled)
        return guestPath(dir)
    }

    fun undo(rt: LinuxRuntime, guestPath: String): ProjectHistory.Step? = ProjectHistory(host(rt, guestPath)).undo()
    fun steps(rt: LinuxRuntime, guestPath: String): List<ProjectHistory.Step> = ProjectHistory(host(rt, guestPath)).steps()

    /** «خروجی زیپ»: into Download/Armanx/Exports when the phone folder is reachable, else /root/projects/exports. */
    fun export(rt: LinuxRuntime, guestPath: String, sharedOk: Boolean, now: Long = System.currentTimeMillis()): Pair<File, ProjectExport.Summary> {
        val root = host(rt, guestPath)
        val dir = if (sharedOk) File(rt.sharedHostDir(), "Exports") else rt.guest("$GUEST_DIR/.exports")
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(now))
        val out = File(dir, ProjectExport.outName(root, stamp))
        val s = ProjectExport.export(root, out, SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(now)))
        return out to s
    }

    /** Short Persian line for the chip / bar: «پروژه: name · ۱۲۳ فایل». */
    fun files(rt: LinuxRuntime, guestPath: String): Int = runCatching { ProjectFiles.walk(host(rt, guestPath)).size }.getOrDefault(0)

    /** 4.2: in the app's language ([fa] true = Persian). */
    fun problemText(e: Throwable, fa: Boolean = true): String = when (e) {
        is ZipInspect.ZipGuardException -> ZipInspect.message(e.problem, e.detail, fa)
        is ZipInspect.StoppedException -> if (fa) "باز کردن پروژه متوقف شد؛ چیزی نیمه‌کاره نماند." else "Opening the project was stopped; nothing was left half done."
        else -> (if (fa) "باز کردن پروژه ناموفق بود: " else "Could not open the project: ") + (e.message ?: e.javaClass.simpleName)
    }
}
