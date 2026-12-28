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
