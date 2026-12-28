package com.ayar.agent.files

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * 4.7: the FileProvider only exposes a few app-cache folders. Any other file (shared storage, SD card, the Linux home)
 * is first copied into cache/shared/ and that copy is what the other app gets, so a granted URI can never reach
 * beyond the one file the user chose.
 */
object SafeShare {
    /** Cache sub-folders that file_paths.xml exposes directly. */
    val EXPOSED = listOf("apks", "agent", "crash", "shared")

    /** Pure: null when [f] already sits in an exposed cache folder, else where its copy goes. Unit-tested. */
    fun copyTarget(cacheDir: File, f: File, slot: String): File? {
        val c = cacheDir.canonicalFile; val p = f.canonicalFile
        if (EXPOSED.any { p.path.startsWith(File(c, it).path + File.separator) }) return null
        return File(File(File(c, "shared"), slot), f.name)
    }

    /** 4.8: copies bigger than this get a progress dialog and run off the main thread. */
    const val DIALOG_BYTES = 4L shl 20

    /** Bytes that [uri] would copy for [files] (0 when all are already exposed). */
    fun copyBytes(cacheDir: File, files: List<File>): Long =
        files.sumOf { f -> if (copyTarget(cacheDir, f, "x") == null) 0L else f.length() }

    /** Pure stream copy with progress and cancel; true when finished. Unit-tested. */
    fun copyWithProgress(src: File, dst: File, cancelled: () -> Boolean = { false }, onBytes: (Long) -> Unit = {}): Boolean {
        dst.parentFile?.mkdirs()
        var done = 0L
        src.inputStream().use { i -> dst.outputStream().use { o ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                if (cancelled()) break
                val n = i.read(buf); if (n < 0) return true
                o.write(buf, 0, n); done += n; onBytes(done)
            }
        } }
        dst.delete()
        return false
    }

    /**
     * 4.8: share/open helper for the UI. Small or already-exposed files → [done] at once (as before). Large copies run
     * on a background thread behind a small cancelable progress dialog; [done] runs on the main thread afterwards.
     */
    fun withUris(a: android.app.Activity, files: List<File>, done: (ArrayList<Uri>) -> Unit) {
        val total = copyBytes(a.cacheDir, files)
        if (total < DIALOG_BYTES) { done(ArrayList(files.map { uri(a, it) })); return }
        val cancel = java.util.concurrent.atomic.AtomicBoolean(false)
        val bar = android.widget.ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        val pad = (20 * a.resources.displayMetrics.density).toInt()
        val box = android.widget.FrameLayout(a).apply { setPadding(pad, pad, pad, pad); addView(bar) }
        val dlg = android.app.AlertDialog.Builder(a).setTitle(com.ayar.agent.R.string.share_preparing).setView(box)
            .setNegativeButton(com.ayar.agent.R.string.cancel) { _, _ -> cancel.set(true) }.setCancelable(false).show()
        Thread({
            val result = runCatching {
                var base = 0L
                val out = ArrayList<File>()
                for (f in files) {
                    val target = copyTarget(a.cacheDir, f, System.nanoTime().toString())
                    if (target == null) { out += f; continue }
                    cleanOld(a)
                    val start = base
                    if (!copyWithProgress(f, target, { cancel.get() }) { n -> a.runOnUiThread { bar.progress = ((start + n) * 1000 / total).toInt() } }) return@runCatching null
                    base += f.length(); out += target
                }
                out
            }
            a.runOnUiThread {
                runCatching { dlg.dismiss() }
                if (a.isFinishing) return@runOnUiThread
                result.onSuccess { list ->
                    if (list != null) done(ArrayList(list.map { FileProvider.getUriForFile(a, a.packageName + ".files", it) }))
                }.onFailure { e ->
                    android.widget.Toast.makeText(a, a.getString(com.ayar.agent.R.string.files_failed, e.message ?: e.javaClass.simpleName), android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }, "armanx-share-copy").start()
    }

    private fun cleanOld(ctx: Context) {
        val root = File(ctx.cacheDir, "shared")
        val old = System.currentTimeMillis() - 86_400_000L
        root.listFiles()?.filter { it.lastModified() < old }?.forEach { it.deleteRecursively() }
    }

    fun uri(ctx: Context, f: File): Uri {
        val target = copyTarget(ctx.cacheDir, f, System.nanoTime().toString())
        val use = if (target == null) f else {
            val root = File(ctx.cacheDir, "shared")
            val old = System.currentTimeMillis() - 86_400_000L
            root.listFiles()?.filter { it.lastModified() < old }?.forEach { it.deleteRecursively() }
            target.parentFile?.mkdirs(); f.copyTo(target, overwrite = true); target
        }
        return FileProvider.getUriForFile(ctx, ctx.packageName + ".files", use)
    }
}
