package com.ayar.agent.phone

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings as AndroidSettings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.ayar.agent.agent.ToolSpec

/** 3.3: the user's choices on «توانایی‌های گوشی» (same preference file as the rest of the app). */
class PhoneSettings(ctx: Context) {
    private val prefs = ctx.applicationContext.getSharedPreferences("ayar", Context.MODE_PRIVATE)

    var enabled: Set<Ability>
        get() = prefs.getStringSet("phone_on", emptySet())!!.mapNotNull { Ability.from(it) }.toSet()
        set(v) = prefs.edit().putStringSet("phone_on", v.map { it.key }.toSet()).apply()
    var notifApps: Set<String>
        get() = prefs.getStringSet("phone_notif_apps", emptySet())!!.toSet()
        set(v) = prefs.edit().putStringSet("phone_notif_apps", HashSet(v)).apply()
    /** «اجازه به مدل آنلاین»: online OpenCode models get the phone tools (through armanx-phone). Off by default. */
    var allowOnline: Boolean
        get() = prefs.getBoolean("phone_online", false)
        set(v) = prefs.edit().putBoolean("phone_online", v).apply()
    /** Personal data (numbers, message text, contact names …) hidden in run logs and crash reports. On by default. */
    var redactLogs: Boolean
        get() = prefs.getBoolean("phone_redact", true)
        set(v) { prefs.edit().putBoolean("phone_redact", v).apply(); PersonalRedactor.enabled = v }
    var screenExcluded: Set<String>
        get() = prefs.getStringSet("phone_screen_excl", emptySet())!!.toSet()
        set(v) = prefs.edit().putStringSet("phone_screen_excl", HashSet(v)).apply()

    fun set(a: Ability, on: Boolean) { enabled = if (on) enabled + a else enabled - a }

    fun choices() = PhoneChoices(enabled, notifApps, allowOnline, redactLogs, screenExcluded)
}

/** 3.3: real permission checks and the ways to ask for each one. */
object PhoneAccess {
    const val REQ = 3301

    fun granted(ctx: Context): Set<PhonePerm> {
        val out = HashSet<PhonePerm>()
        fun has(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS)) {
            if (NotificationManagerCompat.from(ctx).areNotificationsEnabled()) out += PhonePerm.POST_NOTIFICATIONS
        }
        if (runCatching { listenerEnabled(ctx) }.getOrDefault(false)) out += PhonePerm.NOTIFICATION_LISTENER
        if (has(Manifest.permission.READ_CALENDAR)) out += PhonePerm.READ_CALENDAR
        if (has(Manifest.permission.WRITE_CALENDAR)) out += PhonePerm.WRITE_CALENDAR
        if (has(Manifest.permission.READ_CONTACTS)) out += PhonePerm.READ_CONTACTS
        val media = when {
            Build.VERSION.SDK_INT >= 30 && runCatching { Environment.isExternalStorageManager() }.getOrDefault(false) -> true
            Build.VERSION.SDK_INT >= 33 -> has(Manifest.permission.READ_MEDIA_IMAGES) && has(Manifest.permission.READ_MEDIA_VIDEO) && has(Manifest.permission.READ_MEDIA_AUDIO)
            else -> has(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (media) out += PhonePerm.READ_MEDIA
        if (has(Manifest.permission.ACCESS_FINE_LOCATION) || has(Manifest.permission.ACCESS_COARSE_LOCATION)) out += PhonePerm.LOCATION
        if (runCatching { AndroidSettings.System.canWrite(ctx) }.getOrDefault(false)) out += PhonePerm.WRITE_SETTINGS
        if (runCatching { ScreenControlService.enabledInSettings(ctx) }.getOrDefault(false)) out += PhonePerm.ACCESSIBILITY
        return out
    }

    fun listenerEnabled(ctx: Context): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)

    /** The tools the model may see right now (offline agent and goals; [online] = OpenCode through the bridge). */
    fun exposedSpecs(ctx: Context, online: Boolean = false): List<ToolSpec> = runCatching {
        PhoneGate.exposedSpecs(PhoneSettings(ctx).choices(), granted(ctx), online)
    }.getOrDefault(emptyList())

    /** Runtime permissions of [p] (empty for the special accesses opened in system settings). */
    fun runtime(p: PhonePerm): Array<String> = when (p) {
        PhonePerm.POST_NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()
        PhonePerm.READ_CALENDAR -> arrayOf(Manifest.permission.READ_CALENDAR)
        PhonePerm.WRITE_CALENDAR -> arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        PhonePerm.READ_CONTACTS -> arrayOf(Manifest.permission.READ_CONTACTS)
        PhonePerm.READ_MEDIA -> if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
                                else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        PhonePerm.LOCATION -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        else -> emptyArray()
    }

    /** Asks for the missing permissions of [a]: runtime dialogs first, then the system page of one special access. */
    fun request(a: Activity, ability: Ability) {
        val have = granted(a)
        val missing = ability.perms.filter { it !in have }
        val rt = missing.flatMap { runtime(it).toList() }.distinct()
        if (rt.isNotEmpty()) { a.requestPermissions(rt.toTypedArray(), REQ); return }
        val special = missing.firstOrNull() ?: return
        openSpecial(a, special)
    }

    fun openSpecial(a: Activity, p: PhonePerm) {
        val pkg = Uri.parse("package:" + a.packageName)
        val intent = when (p) {
            PhonePerm.POST_NOTIFICATIONS -> Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, a.packageName)
            PhonePerm.NOTIFICATION_LISTENER -> if (Build.VERSION.SDK_INT >= 30)
                Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(AndroidSettings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    ComponentName(a, NotifListener::class.java).flattenToString())
                else Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
            PhonePerm.WRITE_SETTINGS -> Intent(AndroidSettings.ACTION_MANAGE_WRITE_SETTINGS, pkg)
            PhonePerm.ACCESSIBILITY -> Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)
            PhonePerm.READ_MEDIA -> if (Build.VERSION.SDK_INT >= 30) Intent(AndroidSettings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg) else Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
            else -> Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        }
        runCatching { a.startActivity(intent) }.onFailure { runCatching { a.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)) } }
    }

    /** Launchable apps (package, label) for the pickers, sorted by label. */
    fun launcherApps(ctx: Context): List<Pair<String, String>> = runCatching {
        val pm = ctx.packageManager
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }.distinctBy { it.first }.filter { it.first != ctx.packageName }
            .sortedBy { it.second.lowercase() }
    }.getOrDefault(emptyList())

    fun label(ctx: Context, pkg: String): String? = runCatching {
        val pm = ctx.packageManager; pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrNull()
}
