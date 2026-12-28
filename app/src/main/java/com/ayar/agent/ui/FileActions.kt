package com.ayar.agent.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.ServerMode
import com.ayar.agent.files.FileKinds
import com.ayar.agent.files.GuestMap
import com.ayar.agent.runtime.SharedLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

/** 2.4: what the file manager and the editor do with a file beyond editing it. */
object FileActions {
    private fun uri(a: Activity, f: File): Uri = com.ayar.agent.files.SafeShare.uri(a, f)

    /** Android's «باز کردن با…» chooser (FileProvider URI, read-only grant). */
    fun openWith(a: Activity, f: File) = com.ayar.agent.files.SafeShare.withUris(a, listOf(f)) { u -> openWithUri(a, f, u[0]) }

    private fun openWithUri(a: Activity, f: File, u: Uri) {
        try {
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(u, FileKinds.mime(f.name))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            a.startActivity(Intent.createChooser(i, a.getString(R.string.files_open_with)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(a, R.string.files_no_app, Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(a, a.getString(R.string.files_failed, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
        }
    }

    fun share(a: Activity, f: File) = com.ayar.agent.files.SafeShare.withUris(a, listOf(f)) { u -> shareUri(a, f, u[0]) }

    private fun shareUri(a: Activity, f: File, u: Uri) {
        try {
            val i = Intent(Intent.ACTION_SEND).setType(FileKinds.mime(f.name)).putExtra(Intent.EXTRA_STREAM, u)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            a.startActivity(Intent.createChooser(i, f.name))
        } catch (e: Exception) {
            Toast.makeText(a, a.getString(R.string.files_failed, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
        }
    }

    /** 2.7: several files at once (ACTION_SEND_MULTIPLE). */
    fun shareMany(a: Activity, files: List<File>) {
        if (files.size == 1) { share(a, files[0]); return }
        com.ayar.agent.files.SafeShare.withUris(a, files) { uris -> shareManyUris(a, files, uris) }
    }

    private fun shareManyUris(a: Activity, files: List<File>, uris: ArrayList<Uri>) {
        try {
            val types = files.map { FileKinds.mime(it.name) }.distinct()
            val type = if (types.size == 1 && types[0] != "*/*") types[0] else types.map { it.substringBefore('/') }.distinct().singleOrNull()?.takeIf { it != "*" }?.let { "$it/*" } ?: "*/*"
            val i = Intent(Intent.ACTION_SEND_MULTIPLE).setType(type).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            a.startActivity(Intent.createChooser(i, a.getString(R.string.share)))
        } catch (e: Exception) {
            Toast.makeText(a, a.getString(R.string.files_failed, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
        }
    }

    /** Same path as «اپ‌های ساخته‌شده»: asks for «نصب برنامه‌های ناشناس» first when needed. */
    fun installApk(a: Activity, f: File) {
        a.startActivity(Intent(a, ApkActivity::class.java).putExtra(ApkActivity.EXTRA_FILE, f.absolutePath))
    }

    /** Linux path of a phone path (rootfs or Download/Armanx), or null. */
    fun guestPathOf(f: File): String? {
        val rt = App.server.runtime
        val rootfs = rt.rootfs.absolutePath.trimEnd('/')
        val p = f.absolutePath
        if (p == rootfs || p.startsWith("$rootfs/")) return p.removePrefix(rootfs).ifEmpty { "/" }
        val shared = rt.sharedHostDir().absolutePath.trimEnd('/')
        if (rt.sharedFolderAllowed() && App.hub.settings.sharedFolder && (p == shared || p.startsWith("$shared/")))
            return SharedLayout.GUEST_ROOT + p.removePrefix(shared)
        return null
    }

    fun openTerminalHere(a: Activity, dir: File) {
        val g = guestPathOf(dir)
        if (g == null || App.hub.settings.mode != ServerMode.BUILTIN) {
            Toast.makeText(a, R.string.files_not_in_linux, Toast.LENGTH_LONG).show(); return
        }
        a.startActivity(Intent(a, TerminalActivity::class.java).putExtra(TerminalActivity.EXTRA_CWD, g)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    /**
     * «از عامل بپرس»: a new chat in the file's project folder with a draft that names the file; the user finishes the
     * question and sends it.
     */
    fun askAgent(a: BaseActivity, f: File) {
        val g = guestPathOf(f)
        if (g == null) { Toast.makeText(a, R.string.files_not_in_linux, Toast.LENGTH_LONG).show(); return }
        val hub = App.hub
        val dir = GuestMap.projectDirFor(g, f.isDirectory)
        val rel = if (g.startsWith("$dir/")) g.removePrefix("$dir/") else g
        val draft = a.getString(if (f.isDirectory) R.string.files_ask_draft_dir else R.string.files_ask_draft, rel)
        Toast.makeText(a, R.string.files_ask_starting, Toast.LENGTH_SHORT).show()
        hub.scope.launch {
            try {
                if (hub.settings.activeDirectory != dir) {
                    hub.settings.activeDirectory = dir
                    hub.disconnect()
                }
                val s = hub.ensure().createSession(dir, f.name)
                a.startActivity(Intent(a, ChatPageActivity::class.java).putExtra(ChatActivity.EXTRA_SESSION, s.id) // 4.1: own screen
                    .putExtra(ChatActivity.EXTRA_DIRECTORY, dir).putExtra(ChatActivity.EXTRA_TITLE, s.title).putExtra(ChatActivity.EXTRA_DRAFT, draft))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                a.showError(e)
            }
        }
    }
}
