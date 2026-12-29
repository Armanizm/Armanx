package com.ayar.agent.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.ayar.agent.R
import com.ayar.agent.crash.CrashReporter
import com.ayar.agent.crash.ReportDoc
import com.ayar.agent.crash.ReportKind
import com.ayar.agent.crash.ReportStore
import com.ayar.agent.crash.ReportText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 3.0.1 «گزارش خطاها»: the saved reports (last 20) — view, copy (compact, ≤ 12 000 chars), share (the full file),
 * delete all — and «ساخت گزارش وضعیت» for bugs that do not crash. Reached from Settings and the main menu.
 */
class CrashReportsActivity : BaseActivity() {
    private lateinit var listBox: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.crash_reports)
        val root = vertical(this, 16)
        root.addView(hint(getString(R.string.crash_reports_intro)), matchWrap())
        val row = horizontal(this)
        row.addView(smallButton("🩺 " + getString(R.string.crash_status_build)) { buildStatus() })
        row.addView(smallButton("🗑 " + getString(R.string.crash_delete_all)) { deleteAll() })
        // 3.4 «خودآزمایی»
        root.addView(listRow(getString(R.string.st_title), getString(R.string.st_sub), "›") {
            startActivity(android.content.Intent(this, SelfTestActivity::class.java)) }, matchWrap().apply { topMargin = dp(4) })
        root.addView(row, matchWrap().apply { topMargin = dp(6) })
        listBox = vertical(this)
        root.addView(listBox, matchWrap().apply { topMargin = dp(8) })
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onStart() { super.onStart(); render() }

    private fun render() {
        listBox.removeAllViews()
        val entries = CrashReporter.store?.list().orEmpty()
        if (entries.isEmpty()) { listBox.addView(hint(getString(R.string.crash_none)), matchWrap()); return }
        for (e in entries) {
            val t = android.text.format.DateUtils.formatDateTime(this, e.time,
                android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME)
            listBox.addView(listRow(CrashUi.kindLabel(this, e.kind) + " · " + t, e.headline.take(140), "›") { CrashUi.view(this, e.file) }, matchWrap())
        }
    }

    private fun buildStatus() {
        val busy = Toast.makeText(this, R.string.crash_status_building, Toast.LENGTH_SHORT); busy.show()
        hub.scope.launch {
            val f = withContext(Dispatchers.IO) { runCatching { CrashReporter.store?.save(CrashReporter.statusDoc(applicationContext)) }.getOrNull() }
            busy.cancel()
            if (isFinishing || isDestroyed) return@launch
            render()
            if (f != null) CrashUi.view(this@CrashReportsActivity, f) else Toast.makeText(this@CrashReportsActivity, R.string.crash_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun deleteAll() {
        AlertDialog.Builder(this).setTitle(R.string.crash_delete_all).setMessage(R.string.crash_delete_all_q)
            .setPositiveButton(R.string.delete) { _, _ -> CrashReporter.store?.deleteAll(); render() }
            .setNegativeButton(R.string.cancel, null).show()
    }
}

/** The dialogs and actions shared by the list screen and the after-crash dialog. */
object CrashUi {
    @Volatile private var checked = false

    fun kindLabel(a: Activity, k: ReportKind): String = a.getString(when (k) {
        ReportKind.CRASH -> R.string.crash_kind_crash
        ReportKind.NATIVE -> R.string.crash_kind_native
        ReportKind.ANR -> R.string.crash_kind_anr
        ReportKind.MEMORY -> R.string.crash_kind_memory
        ReportKind.KILLED -> R.string.crash_kind_killed
        ReportKind.NONFATAL -> R.string.crash_kind_nonfatal
        ReportKind.SERVICE -> R.string.crash_kind_service
        ReportKind.PROCESS -> R.string.crash_kind_process
        ReportKind.STATUS -> R.string.crash_kind_status
        ReportKind.SELFTEST -> R.string.st_kind // 3.4
    })

    /** After a crash: «برنامه به‌طور غیرمنتظره بسته شد» once, on the first screen of the next launch. */
    fun maybeShowPending(a: Activity) {
        if (checked) return
        val store = CrashReporter.store ?: return
        // exit reasons are read on a background thread at start: look again shortly after the first screen
        val f = store.pending()
        if (f == null) { a.window?.decorView?.postDelayed({ if (!checked) showIfPending(a, store) }, 2500); return }
        showIfPending(a, store)
    }

    private fun showIfPending(a: Activity, store: ReportStore) {
        if (a.isFinishing || a.isDestroyed) return
        val f = store.pending() ?: return
        checked = true
        // 5.16: the offer is made once — confirming, copying or dismissing all take the crash out of the
        // pending queue, so it never asks again on the next launch.
        store.clearPending()
        val e = ReportStore.parse(f)
        val msg = a.getString(if (e.kind == ReportKind.MEMORY) R.string.crash_dialog_memory else R.string.crash_dialog_msg) +
            "\n\n" + kindLabel(a, e.kind) + ": " + e.headline.take(200)
        runCatching {
            AlertDialog.Builder(a).setTitle(R.string.crash_dialog_title).setMessage(msg)
                // 5.16 «گزارش کرش یک‌ضربه‌ای»: only this confirmation opens the prepared GitHub issue;
                // without it nothing is sent or opened anywhere.
                .setPositiveButton(R.string.crash_issue) { _, _ -> openIssue(a, f) }
                .setNeutralButton(R.string.crash_copy) { _, _ -> copy(a, f) }
                .setNegativeButton(R.string.crash_dismiss, null).show()
        }
    }

    /** Opens the prepared GitHub issue (version, phone model, redacted log) in the browser. User-confirmed only. */
    fun openIssue(a: Activity, f: File) {
        runCatching {
            val doc = ReportDoc.parse(f.readText())
            val version = runCatching { a.packageManager.getPackageInfo(a.packageName, 0).versionName }.getOrNull() ?: "?"
            val device = android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL
            val prepared = com.ayar.agent.crash.CrashIssue.prepare(doc, version, device, CrashReporter.knownSecrets())
            a.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(prepared.url)))
        }.onFailure { Toast.makeText(a, R.string.crash_failed, Toast.LENGTH_LONG).show() }
    }

    fun view(a: Activity, f: File) {
        val text = runCatching { f.readText() }.getOrDefault("")
        val tv = a.ltrText(ReportText.cut(text, 80_000), 11.5f).apply { setTextIsSelectable(true); setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10)) }
        AlertDialog.Builder(a).setTitle(kindLabel(a, ReportStore.parse(f).kind)).setView(ScrollView(a).apply { addView(tv) })
            .setPositiveButton(R.string.crash_issue) { _, _ -> openIssue(a, f) }
            .setNeutralButton(R.string.crash_copy) { _, _ -> copy(a, f) }
            .setNegativeButton(R.string.crash_share) { _, _ -> share(a, f) }.show()
    }

    /** The compact report (≤ 12 000 chars: key info + trimmed stack + log tails) on the clipboard. */
    fun copy(a: Activity, f: File) {
        val text = runCatching { shortText(f) }.getOrElse { a.getString(R.string.crash_failed) }
        a.copyToClipboard(text)
    }

    /** 3.4: a self-test report keeps every check line in its short form (SelfTestText); others use the 3.0.1 compact form. */
    fun shortText(f: File): String {
        val doc = ReportDoc.parse(f.readText())
        return if (doc.kind == ReportKind.SELFTEST) com.ayar.agent.selftest.SelfTestText.short(doc) else doc.compact()
    }

    /** The full report as a file (FileProvider) plus the compact text for apps that only take text. */
    fun share(a: Activity, f: File) {
        runCatching {
            val dir = File(a.cacheDir, "crash").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val out = File(dir, "armanx-" + f.name)
            f.copyTo(out, overwrite = true)
            val uri = com.ayar.agent.files.SafeShare.uri(a, out)
            val compact = shortText(f)
            val i = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "Nova " + f.name.removeSuffix(".txt"))
                .putExtra(Intent.EXTRA_TEXT, compact)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            a.startActivity(Intent.createChooser(i, a.getString(R.string.crash_share)))
        }.onFailure { Toast.makeText(a, it.message ?: a.getString(R.string.crash_failed), Toast.LENGTH_LONG).show() }
    }
}
