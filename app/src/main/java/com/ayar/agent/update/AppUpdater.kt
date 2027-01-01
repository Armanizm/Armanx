package com.ayar.agent.update

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import com.ayar.agent.R
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread

/**
 * 3.8: in-app updates from the public GitHub repo (Armanizm/Nova_AI).
 *
 * version.json on main: {"versionCode":30,"versionName":"3.8","apk":"https://…/Armanx-3.8.apk","sha256":"…",
 * "notes_fa":"…","notes_en":"…"}. The APK is downloaded into cache/apks (exposed by the FileProvider), its SHA-256 is
 * checked, then Android's installer opens it. Android itself refuses an APK signed with another key, so a published
 * update always installs over the current app and keeps its data.
 */
object AppUpdater {
    const val RELEASE_VERSION_URL = "https://github.com/Armanizm/Nova_AI/releases/latest/download/version.json"
    const val VERSION_URL = "https://raw.githubusercontent.com/Armanizm/Nova_AI/main/version.json"
    private const val PREFS = "armanx_update"
    private const val DAY = 86_400_000L

    data class Info(val code: Long, val name: String, val apk: String, val sha256: String, val notes: String)

    private val main = Handler(Looper.getMainLooper())

    /** 4.7: largest update APK accepted. */
    const val MAX_BYTES = 200L * 1024 * 1024
    private val HOSTS = setOf("github.com", "raw.githubusercontent.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com", "github-releases.githubusercontent.com")

    /** 4.7: only https downloads from GitHub. Pure, unit-tested. */
    fun urlAllowed(url: String): Boolean = runCatching {
        val u = java.net.URI(url)
        u.scheme.equals("https", true) && u.host?.lowercase() in HOSTS && u.userInfo == null
    }.getOrDefault(false)

    /** 4.7: a 64-hex SHA-256 is required. Pure, unit-tested. */
    fun shaValid(sha: String): Boolean = sha.matches(Regex("[0-9a-f]{64}"))

    /** 4.7: the update must be signed by exactly the same certificate(s) as the installed app. Pure, unit-tested. */
    fun certsMatch(own: Set<String>, apk: Set<String>): Boolean = own.isNotEmpty() && own == apk

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Suppress("DEPRECATION")
    private fun certs(pi: android.content.pm.PackageInfo?): Set<String> {
        if (pi == null) return emptySet()
        val sigs = if (Build.VERSION.SDK_INT >= 28) pi.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory?.takeLast(1)?.toTypedArray() }
                   else pi.signatures
        return sigs.orEmpty().map { sha(it.toByteArray()) }.toSet()
    }

    @Suppress("DEPRECATION")
    private fun flags() = if (Build.VERSION.SDK_INT >= 28) android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES else android.content.pm.PackageManager.GET_SIGNATURES

    /** SHA-256 of the installed app's signing cert(s) vs the downloaded APK's. */
    private fun sameSigner(ctx: Context, apk: File): Boolean {
        val pm = ctx.packageManager
        val own = certs(runCatching { pm.getPackageInfo(ctx.packageName, flags()) }.getOrNull())
        val other = certs(runCatching { pm.getPackageArchiveInfo(apk.path, flags()) }.getOrNull())
        return certsMatch(own, other)
    }

    fun currentCode(ctx: Context): Long = try {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    } catch (_: Exception) { 0L }

    /** Parses version.json; [fa] picks the notes language. Pure, unit-tested. */
    fun parse(json: String, fa: Boolean): Info {
        val o = JSONObject(json)
        val notes = o.optString(if (fa) "notes_fa" else "notes_en").ifBlank { o.optString("notes") }
        return Info(o.getLong("versionCode"), o.optString("versionName"), o.getString("apk"), o.optString("sha256").lowercase(), notes)
    }

    private fun get(url: String): String {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 20_000; useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            if (c.responseCode !in 200..299) throw IllegalStateException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    /** Prefer latest Release metadata; keep raw main as a fallback for older and transitional releases. */
    internal fun loadInfo(fa: Boolean, fetch: (String) -> String): Info {
        fun read(url: String) = parse(fetch(url), fa).also {
            require(shaValid(it.sha256)) { "Invalid update SHA-256" }
            require(urlAllowed(it.apk)) { "Invalid update download URL" }
        }
        val release = runCatching { read(RELEASE_VERSION_URL) }
        return release.getOrElse { read(VERSION_URL) }
    }

    private fun latestInfo(fa: Boolean): Info = loadInfo(fa, ::get)

    private fun fa(ctx: Context) = ctx.resources.configuration.locales[0].language == "fa"

    /** Silent check (Home), at most once a day; shows the dialog only once per new version. */
    fun autoCheck(a: Activity) {
        val p = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - p.getLong("last", 0L) < DAY) return
        p.edit().putLong("last", now).apply()
        thread(name = "armanx-update", isDaemon = true) {
            val info = try { latestInfo(fa(a)) } catch (_: Exception) { return@thread }
            if (info.code <= currentCode(a) || p.getLong("shown", 0L) == info.code) return@thread
            main.post {
                if (a.isFinishing || a.isDestroyed) return@post
                p.edit().putLong("shown", info.code).apply()
                offer(a, info)
            }
        }
    }

    /** «بررسی به‌روزرسانی» in Settings → About. */
    fun manualCheck(a: Activity) {
        Toast.makeText(a, R.string.upd_checking, Toast.LENGTH_SHORT).show()
        thread(name = "armanx-update", isDaemon = true) {
            val r = runCatching { latestInfo(fa(a)) }
            main.post {
                if (a.isFinishing || a.isDestroyed) return@post
                val info = r.getOrNull()
                when {
                    info == null -> Toast.makeText(a, a.getString(R.string.upd_failed, r.exceptionOrNull()?.message ?: ""), Toast.LENGTH_LONG).show()
                    info.code <= currentCode(a) -> Toast.makeText(a, R.string.upd_latest, Toast.LENGTH_LONG).show()
                    else -> offer(a, info)
                }
            }
        }
    }

    private fun offer(a: Activity, info: Info) {
        AlertDialog.Builder(a)
            .setTitle(a.getString(R.string.upd_title, info.name))
            .setMessage(a.getString(R.string.upd_body)) // 5.9: release notes live on GitHub, not in the update dialog
            .setPositiveButton(R.string.upd_install) { _, _ -> download(a, info) }
            .setNegativeButton(R.string.upd_later, null)
            .show()
    }

    private fun download(a: Activity, info: Info) {
        if (!a.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(a).setTitle(R.string.apk_unknown_title).setMessage(R.string.apk_unknown_body)
                .setPositiveButton(R.string.apk_open_settings) { _, _ ->
                    try {
                        a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
                    } catch (_: ActivityNotFoundException) {
                        a.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                    }
                }
                .setNegativeButton(R.string.cancel, null).show()
            return
        }
        val progress = AlertDialog.Builder(a).setTitle(a.getString(R.string.upd_title, info.name))
            .setMessage(a.getString(R.string.upd_downloading, 0)).setCancelable(false).show()
        if (!shaValid(info.sha256) || !urlAllowed(info.apk)) {
            progress.dismiss()
            Toast.makeText(a, a.getString(R.string.upd_failed, a.getString(R.string.upd_bad_source)), Toast.LENGTH_LONG).show()
            return
        }
        thread(name = "armanx-update-dl", isDaemon = true) {
            val dir = File(a.cacheDir, "apks").apply { mkdirs() }
            val out = File(dir, "Nova-update.apk")
            val r = runCatching {
                val c = (URL(info.apk).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000; readTimeout = 30_000; instanceFollowRedirects = true
                }
                try {
                    if (c.responseCode !in 200..299) throw IllegalStateException("HTTP ${c.responseCode}")
                    if (!urlAllowed(c.url.toString())) throw IllegalStateException(a.getString(R.string.upd_bad_source))
                    val total = c.contentLengthLong
                    if (total > MAX_BYTES) throw IllegalStateException(a.getString(R.string.upd_too_big))
                    val md = MessageDigest.getInstance("SHA-256")
                    var done = 0L; var lastPct = -1
                    c.inputStream.use { i ->
                        out.outputStream().use { o ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = i.read(buf); if (n < 0) break
                                o.write(buf, 0, n); md.update(buf, 0, n); done += n
                                if (done > MAX_BYTES) throw IllegalStateException(a.getString(R.string.upd_too_big))
                                val pct = if (total > 0) (done * 100 / total).toInt() else 0
                                if (pct != lastPct) { lastPct = pct; main.post { progress.setMessage(a.getString(R.string.upd_downloading, pct)) } }
                            }
                        }
                    }
                    val hex = md.digest().joinToString("") { "%02x".format(it) }
                    if (hex != info.sha256) { out.delete(); throw IllegalStateException(a.getString(R.string.upd_bad_hash)) }
                    if (!sameSigner(a, out)) { out.delete(); throw IllegalStateException(a.getString(R.string.upd_bad_cert)) }
                } finally { c.disconnect() }
            }
            main.post {
                runCatching { progress.dismiss() }
                if (a.isFinishing || a.isDestroyed) return@post
                r.exceptionOrNull()?.let {
                    Toast.makeText(a, a.getString(R.string.upd_failed, it.message ?: ""), Toast.LENGTH_LONG).show(); return@post
                }
                try {
                    val uri = com.ayar.agent.files.SafeShare.uri(a, out)
                    a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                    Toast.makeText(a, a.getString(R.string.upd_failed, e.message ?: ""), Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
