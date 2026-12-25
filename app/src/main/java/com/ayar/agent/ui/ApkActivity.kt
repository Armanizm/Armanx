package com.ayar.agent.ui

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.ayar.agent.App
import com.ayar.agent.Notifier
import com.ayar.agent.R
import com.ayar.agent.data.ServerMode
import com.ayar.agent.runtime.ApkEntry
import com.ayar.agent.runtime.ApkFinder
import com.ayar.agent.runtime.GuestSetup
import com.ayar.agent.runtime.SharedLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/**
 * 2.1 «APKهای ساخته‌شده»: every APK under /root/projects (and, 2.3.1, Download/Armanx/APKs + Projects), newest first, with
 * Install (Android's package installer through a FileProvider URI; asks for "install unknown apps" first, in Persian)
 * and Share. Opened from the menu, the APK-toolchain screen, or the "new APK" notification (which installs directly).
 */
class ApkActivity : BaseActivity() {
    private lateinit var listBox: LinearLayout
    private var pending: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.apk_title)
        val root = vertical(this, 16)
        listBox = vertical(this)
        listBox.addView(ShimmerView(this, 3), matchWrap()) // 2.3: skeleton until the first scan returns
        root.addView(listBox, matchWrap())
        setContentView(ScrollView(this).apply { addView(root) })
        intent.getStringExtra(EXTRA_FILE)?.let { File(it) }?.takeIf { it.isFile }?.let { install(it) }
    }

    override fun onStart() { super.onStart(); load() } // 2.2: fresh list every time the screen shows

    override fun onResume() {
        super.onResume()
        // back from "install unknown apps": continue the install the user asked for
        val p = pending
        if (p != null && canInstall()) { pending = null; install(p) }
    }

    private fun load() {
        hub.scope.launch(Dispatchers.IO) {
            val apks = Apks.list(this@ApkActivity)
            runOnUiThread { render(apks) }
        }
    }

    private fun render(apks: List<ApkEntry>) {
        listBox.removeAllViews()
        if (apks.isEmpty()) {
            listBox.addView(emptyState(R.drawable.ill_apk_empty, getString(R.string.apk_empty)), matchWrap().apply { topMargin = dp(16) })
            return
        }
        // 2.3: a new APK since this list was last shown (built in the last half hour) → small celebration
        val prefs = getSharedPreferences("ayar", MODE_PRIVATE)
        val newest = apks.maxOf { it.modified }
        if (com.ayar.agent.data.Look.celebrateApk(newest, prefs.getLong("apk_seen", 0L), System.currentTimeMillis()))
            Celebrate.burst(this, getString(R.string.celebrate_apk))
        prefs.edit().putLong("apk_seen", maxOf(newest, prefs.getLong("apk_seen", 0L))).apply()
        for (e in apks) {
            val c = card()
            val head = horizontal(this)
            head.addView(glyphBadge(R.drawable.ic_t_apk, ToolsActivity.TILE_CYAN, 40), LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
            head.addView(ltrText(e.name, 14f, R.color.text).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
            c.addView(head, matchWrap())
            val ago = DateUtils.getRelativeTimeSpanString(e.modified, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            c.addView(hint(listOf(e.project.ifEmpty { "—" }, size(e.size), ago).joinToString(" · ")), matchWrap())
            val row = horizontal(this).apply { setPadding(0, dp(6), 0, 0) }
            row.addView(mainAction(getString(R.string.apk_install)) { install(e.file) }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(smallButton("⋯") {
                val acts = listOf<Pair<String, () -> Unit>>(
                    getString(R.string.apk_share) to { share(e.file) },
                    getString(R.string.copy) + " · " + e.guestPath to { copyToClipboard(e.guestPath) },
                )
                AlertDialog.Builder(this).setItems(acts.map { it.first }.toTypedArray()) { _, i -> acts[i].second() }.show()
            }.apply { contentDescription = getString(R.string.more) }, wrapWrap())
            c.addView(row, matchWrap())
            listBox.addView(c, matchWrap().apply { topMargin = dp(10) })
        }
    }

    private fun canInstall(): Boolean = packageManager.canRequestPackageInstalls() // minSdk 26

    private fun install(f: File) {
        if (!canInstall()) {
            AlertDialog.Builder(this).setTitle(R.string.apk_unknown_title).setMessage(R.string.apk_unknown_body)
                .setPositiveButton(R.string.apk_open_settings) { _, _ ->
                    pending = f
                    try {
                        startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                    } catch (_: ActivityNotFoundException) {
                        startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                    }
                }
                .setNegativeButton(R.string.cancel, null).show()
            return
        }
        try {
            val uri = Apks.shareUri(this, f)
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, Apks.MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.apk_failed, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
        }
    }

    private fun share(f: File) {
        try {
            val uri = Apks.shareUri(this, f)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(Apks.MIME).putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), f.name))
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.apk_failed, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val EXTRA_FILE = "file"
    }
}

/** Finding, announcing and handing out APKs. */
object Apks {
    const val MIME = "application/vnd.android.package-archive"

    fun list(ctx: Context): List<ApkEntry> {
        val rt = App.server.runtime
        val inLinux = ApkFinder.scan(rt.guest(GuestSetup.PROJECTS), GuestSetup.PROJECTS)
        // 2.3.1: Download/Armanx/APKs (where the agent copies builds) and the shared projects
        if (!rt.sharedFolderAllowed()) return inLinux
        val apks = ApkFinder.scan(rt.sharedApkDir(), SharedLayout.GUEST_APKS, maxDepth = 3)
        val projects = ApkFinder.scan(rt.sharedProjectsDir(), SharedLayout.GUEST_PROJECTS, maxDepth = 6)
        return ApkFinder.merge(apks, inLinux, projects)
    }

    /** Copies the APK into cache/apks (the only folder the FileProvider exposes) and returns its content:// URI. */
    fun shareUri(ctx: Context, f: File): Uri {
        val dir = File(ctx.cacheDir, "apks").apply { mkdirs() }
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.delete() }
        val out = File(dir, f.name)
        f.inputStream().use { i -> out.outputStream().use { o -> i.copyTo(o) } }
        return FileProvider.getUriForFile(ctx, ctx.packageName + ".files", out)
    }

    /** After an agent run in built-in mode: notify about APKs built in the last [windowMs] that were not announced yet. */
    fun announceNew(ctx: Context, sinceMs: Long = System.currentTimeMillis() - 45 * 60_000L) {
        val s = App.hub.settings
        if (s.mode != ServerMode.BUILTIN || !App.server.runtime.isInstalled) return
        App.hub.scope.launch(Dispatchers.IO) {
            val fresh = ApkFinder.fresh(list(ctx), s.announcedApks, sinceMs)
            if (fresh.isEmpty()) return@launch
            s.announcedApks = s.announcedApks + fresh.map { ApkFinder.announceKey(it) }
            Notifier.newApk(ctx, fresh.first())
        }
    }
}
