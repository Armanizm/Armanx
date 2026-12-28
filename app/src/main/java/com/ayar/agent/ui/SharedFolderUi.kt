package com.ayar.agent.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.DocumentsContract
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.Toast
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.runtime.SharedLayout
import com.ayar.agent.runtime.StorageMigrator
import kotlinx.coroutines.launch

/** 2.3.1: the Download/Armanx folder in the UI: open it, change it, and the one-time "it moved" notice. */
object SharedFolderUi {
    fun displayRoot(): String {
        val rt = App.server.runtime
        return SharedLayout.displayPath(rt.sharedHostDir(), rt.storageRoot())
    }

    /** Lines like "Download/Armanx/Projects ← /root/projects/shared". */
    fun layoutText(a: Activity): String {
        val r = displayRoot()
        return a.getString(R.string.shared_layout, "$r/${SharedLayout.PROJECTS}", "$r/${SharedLayout.APKS}", "$r/${SharedLayout.TASKS}")
    }

    /** Opens the folder in the phone's Files app; falls back to the Downloads view, then copies the path. */
    fun open(a: Activity) {
        val rt = App.server.runtime
        rt.ensureSharedDirs()
        val id = SharedLayout.documentId(rt.sharedHostDir(), rt.storageRoot())
        val intents = ArrayList<Intent>()
        if (id != null) {
            val uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", id)
            intents += Intent(Intent.ACTION_VIEW).setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intents += Intent(Intent.ACTION_VIEW).setDataAndType(uri, "resource/folder")
        }
        intents += Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
        for (i in intents) {
            try { a.startActivity(i); return } catch (_: ActivityNotFoundException) { /* no such app: try the next intent */ } catch (_: SecurityException) { /* not exported to us: try the next intent */ }
        }
        a.copyToClipboard(rt.sharedHostDir().absolutePath)
        Toast.makeText(a, a.getString(R.string.shared_open_failed, displayRoot()), Toast.LENGTH_LONG).show()
    }

    /** «تغییر مسیر» under «پیشرفته». Files already in the old place are not moved. */
    fun changePath(a: Activity, onChanged: () -> Unit) {
        val s = App.hub.settings
        val rt = App.server.runtime
        val field = EditText(a).apply {
            setText(rt.sharedHostDir().absolutePath)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            textDirection = View.TEXT_DIRECTION_LTR
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val box = vertical(a, 20).apply {
            addView(a.hint(a.getString(R.string.shared_path_hint, SharedLayout.defaultRoot(rt.storageRoot()).absolutePath)))
            addView(field, matchWrap())
        }
        fun apply(v: String) {
            s.sharedRoot = v
            rt.ensureSharedDirs()
            onChanged()
            val server = App.server
            if (server.isRunning) App.hub.scope.launch { server.restart() }
        }
        AlertDialog.Builder(a).setTitle(R.string.shared_change).setView(box)
            .setPositiveButton(R.string.save) { _, _ ->
                val v = field.text.toString().trim()
                val err = SharedLayout.validateCustom(v, rt.storageRoot())
                if (err != null) Toast.makeText(a, R.string.shared_path_bad, Toast.LENGTH_LONG).show()
                else apply(if (SharedLayout.normalize(v) == SharedLayout.normalize(SharedLayout.defaultRoot(rt.storageRoot()).path)) "" else SharedLayout.normalize(v))
            }
            .setNeutralButton(R.string.shared_default) { _, _ -> apply("") }
            .setNegativeButton(R.string.cancel, null).show()
    }

    /** Called from every screen's onResume: moves the old folder once, then tells the user where things are (once). */
    fun onResume(a: BaseActivity) {
        if (a is OnboardingActivity || a.isFinishing) return
        StorageMigrator.runIfNeeded(a) { if (!a.isFinishing && !a.isDestroyed) showPending(a) }
        showPending(a)
    }

    private var showing = false

    private fun showPending(a: BaseActivity) {
        if (showing) return
        val s = App.hub.settings
        val rt = App.server.runtime
        val existingUser = s.onboardingDone || s.configured
        val report = StorageMigrator.parse(s.storageReport)
        val needNotice = !s.storageNoticeShown && existingUser
        if (!needNotice && report == null) return
        val msg = StringBuilder(a.getString(R.string.shared_moved_body, displayRoot()))
        msg.append("\n\n").append(layoutText(a))
        if (report != null) {
            if (report.files > 0) msg.append("\n\n").append(a.resources.getQuantityString(R.plurals.shared_moved_files, report.files, report.files))
            if (report.kept.isNotEmpty()) msg.append("\n\n").append(a.getString(R.string.shared_moved_kept, report.kept.joinToString("\n")))
        }
        val allowed = rt.sharedFolderAllowed()
        if (!allowed) msg.append("\n\n").append(a.getString(R.string.shared_need_access))
        showing = true
        s.storageNoticeShown = true
        s.storageReport = ""
        val b = AlertDialog.Builder(a).setTitle(R.string.shared_moved_title).setMessage(msg.toString())
            .setOnDismissListener { showing = false }
        if (allowed) b.setPositiveButton(R.string.shared_open) { _, _ -> open(a) }.setNegativeButton(R.string.ok, null)
        else b.setPositiveButton(R.string.shared_grant) { _, _ -> a.requestAllFiles() }.setNegativeButton(R.string.later, null)
        b.show()
    }
}
