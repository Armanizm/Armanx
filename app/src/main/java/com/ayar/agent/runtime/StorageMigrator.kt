package com.ayar.agent.runtime

import android.content.Context
import android.os.Build
import com.ayar.agent.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 2.3.1: moves the old shared folder (/sdcard/Armanx, 2.0: /sdcard/Ayar) into Download/Armanx once, as soon as
 * Android allows it ("All files" access). Copy → verify → delete only verified files ([SharedMigration]). The built-in
 * server is stopped during the move (it had the old folder mounted) and started again afterwards.
 */
object StorageMigrator {
    private val busy = AtomicBoolean(false)

    fun runIfNeeded(ctx: Context, onDone: () -> Unit = {}) {
        val s = App.hub.settings
        if (s.storageMigrated) return
        if (Build.VERSION.SDK_INT < 30) { s.storageMigrated = true; return } // the old share needed Android 11+ anyway
        val rt = App.server.runtime
        if (!rt.sharedFolderAllowed()) return // tried again on every screen until access is granted
        if (!busy.compareAndSet(false, true)) return
        App.hub.scope.launch(Dispatchers.IO) {
            try {
                val root = rt.sharedHostDir()
                val sources = SharedLayout.legacySources(rt.storageRoot(), root)
                SharedLayout.SUBFOLDERS.forEach { File(root, it).mkdirs() }
                if (sources.isNotEmpty()) {
                    val server = App.server
                    val wasRunning = server.isRunning
                    if (wasRunning) {
                        server.stop()
                        for (i in 0 until 40) { if (!server.isRunning && server.status != ServerStatus.STOPPING) break; delay(250) }
                    }
                    val r = SharedMigration.migrate(sources, root)
                    s.storageReport = report(r)
                    if (wasRunning) server.startAsync()
                }
                s.storageMigrated = true
                android.os.Handler(android.os.Looper.getMainLooper()).post(onDone)
            } catch (_: Exception) {
                // nothing was deleted unless verified; try again next time
            } finally {
                busy.set(false)
            }
        }
    }

    /** "files|bytes|kept1;kept2" (read back by the one-time notice). */
    fun report(r: SharedMigration.Result): String = "${r.files}|${r.bytes}|" + r.keptSources.joinToString(";")

    data class Report(val files: Int, val bytes: Long, val kept: List<String>)

    fun parse(s: String): Report? {
        val p = s.split('|')
        if (p.size < 3) return null
        return Report(p[0].toIntOrNull() ?: return null, p[1].toLongOrNull() ?: 0, p[2].split(';').filter { it.isNotBlank() })
    }
}
