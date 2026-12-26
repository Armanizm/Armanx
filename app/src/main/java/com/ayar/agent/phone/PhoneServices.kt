package com.ayar.agent.phone

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.ayar.agent.App
import com.ayar.agent.R
import java.io.File

/** 3.3: notifications of the phone abilities (agent messages, reminders, «بزنید تا باز شود», approvals, screen control). */
object PhoneNotes {
    const val CH_AGENT = "phone_agent"      // notify_user + reminders (high importance)
    const val CH_ASK = "phone_ask"          // online-model approvals and "tap to open" (high)
    const val CH_SCREEN = "phone_screen"    // the ongoing «کنترل صفحه روشن است» (low, silent)

    fun channels(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val c = App.localized(ctx)
        nm.createNotificationChannel(NotificationChannel(CH_AGENT, c.getString(R.string.ph_ch_agent), NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_ASK, c.getString(R.string.ph_ch_ask), NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_SCREEN, c.getString(R.string.ph_ch_screen), NotificationManager.IMPORTANCE_LOW))
    }

    fun canPost(ctx: Context) = NotificationManagerCompat.from(ctx).areNotificationsEnabled()

    // 3.5.3: lint's MissingPermission is a false positive here: canPost() (areNotificationsEnabled) is false whenever
    // POST_NOTIFICATIONS is not granted on Android 13+, so notify() is only reached with the permission (and any
    // SecurityException is still caught below).
    @android.annotation.SuppressLint("MissingPermission")
    fun post(ctx: Context, id: Int, b: NotificationCompat.Builder): Boolean {
        channels(ctx)
        if (!canPost(ctx)) return false
        return runCatching { NotificationManagerCompat.from(ctx).notify(id, b.build()); true }.getOrDefault(false)
    }

    fun cancel(ctx: Context, id: Int) { runCatching { NotificationManagerCompat.from(ctx).cancel(id) } }

    fun openApp(ctx: Context, req: Int): PendingIntent = PendingIntent.getActivity(ctx, req,
        Intent(ctx, com.ayar.agent.ui.HomeActivity::class.java).setAction(Intent.ACTION_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) /* 4.0: opens on the chat */, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

/**
 * 3.3: opening another app (Messages, Phone, Clock, camera, browser, settings, share sheet). While Armanx is on screen
 * the app opens directly; from the background (goals, screen off) Android 14 blocks that, so a notification «بزنید تا
 * باز شود» opens it when the user taps. Never sends or calls anything itself.
 */
object PhoneLaunch {
    enum class How { OPENED, NOTIFIED, FAILED }

    fun start(ctx: Context, intent: Intent, what: String): How {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (App.foreground) {
            if (runCatching { ctx.startActivity(intent); true }.getOrDefault(false)) return How.OPENED
        }
        val c = App.localized(ctx)
        val req = (what + System.currentTimeMillis()).hashCode()
        val pi = runCatching { PendingIntent.getActivity(ctx, req, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }.getOrNull() ?: return How.FAILED
        val ok = PhoneNotes.post(ctx, req, NotificationCompat.Builder(ctx, PhoneNotes.CH_ASK).setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(c.getString(R.string.ph_tap_to_open_title)).setContentText(what).setStyle(NotificationCompat.BigTextStyle().bigText(what))
            .setContentIntent(pi).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH))
        return if (ok) How.NOTIFIED else How.FAILED
    }

    fun result(how: How, opened: String): com.ayar.agent.agent.ToolResult = when (how) {
        How.OPENED -> com.ayar.agent.agent.ToolResult(true, opened)
        How.NOTIFIED -> com.ayar.agent.agent.ToolResult(true, "Armanx is in the background, so Android did not allow opening it directly; " +
            "a notification asks the user to tap it to open. Tell the user to tap the notification.")
        How.FAILED -> com.ayar.agent.agent.ToolResult(false, "Error: could not open it (no app for this on the phone, or notifications are off).")
    }
}

// ------------------------------------------------------------------------------------------------ reminders

/** 3.3: Armanx's own reminders: filesDir/reminders.json + one exact alarm each (USE_EXACT_ALARM), re-armed after boot. */
object Reminders {
    private fun file(ctx: Context) = File(ctx.filesDir, "reminders.json")
    @Synchronized fun all(ctx: Context): List<Reminder> = ReminderBook.fromJson(runCatching { file(ctx).readText() }.getOrNull())
    @Synchronized private fun save(ctx: Context, list: List<Reminder>) {
        val f = file(ctx); val tmp = File(f.path + ".tmp"); tmp.writeText(ReminderBook.toJson(list)); tmp.renameTo(f)
    }

    fun add(ctx: Context, text: String, at: Long): Reminder {
        val now = System.currentTimeMillis()
        val list = ReminderBook.pending(all(ctx), now)
        val r = Reminder(ReminderBook.newId(now, list), text, at, now)
        save(ctx, ReminderBook.add(list, r))
        arm(ctx, r)
        return r
    }

    fun cancel(ctx: Context, id: String): Boolean {
        val (list, ok) = ReminderBook.cancel(all(ctx), id)
        if (ok) { save(ctx, list); alarm(ctx)?.cancel(pi(ctx, id)) }
        return ok
    }

    private fun alarm(ctx: Context) = ctx.getSystemService(AlarmManager::class.java)
    private fun pi(ctx: Context, id: String) = PendingIntent.getBroadcast(ctx, ("rem$id").hashCode(),
        Intent(ctx, ReminderReceiver::class.java).putExtra("id", id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun arm(ctx: Context, r: Reminder) {
        val am = alarm(ctx) ?: return
        val p = pi(ctx, r.id)
        runCatching { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, p) }
            .onFailure { runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, p) } }
    }

    /** After boot / update / time change: due ones fire now, the rest are armed again. */
    fun rearm(ctx: Context) = runCatching {
        val now = System.currentTimeMillis()
        val list = all(ctx)
        ReminderBook.due(list, now).forEach { fire(ctx, it) }
        val pend = ReminderBook.pending(list, now)
        save(ctx, pend)
        pend.forEach { arm(ctx, it) }
    }

    fun fire(ctx: Context, r: Reminder) {
        val c = App.localized(ctx)
        PhoneNotes.post(ctx, ("rem" + r.id).hashCode(), NotificationCompat.Builder(ctx, PhoneNotes.CH_AGENT).setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(c.getString(R.string.ph_reminder_title)).setContentText(r.text).setStyle(NotificationCompat.BigTextStyle().bigText(r.text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER).setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(PhoneNotes.openApp(ctx, 3311)).setAutoCancel(true))
    }

    fun onAlarm(ctx: Context, id: String) {
        val list = all(ctx)
        list.firstOrNull { it.id == id }?.let { fire(ctx, it) }
        save(ctx, list.filter { it.id != id })
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        intent.getStringExtra("id")?.let { Reminders.onAlarm(context, it) }
    }
}

// ------------------------------------------------------------------------------------------------ notification reading

/**
 * 3.3 «خواندن اعلان‌ها» (sensitive, off by default): keeps only the title and text of notifications from the apps the
 * user chose, in memory (never on disk, at most 100), while the ability is on. Android itself asks the user to allow
 * this service in «دسترسی به اعلان‌ها».
 */
class NotifListener : NotificationListenerService() {
    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { if (instance === this) instance = null }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        runCatching { if (!sbn.isOngoing) take(this, sbn, PhoneSettings(this).choices()) }
    }

    companion object {
        @Volatile var instance: NotifListener? = null
        private val buf = ArrayList<SeenNotification>()

        fun take(ctx: Context, sbn: StatusBarNotification, c: PhoneChoices) {
            if (!NotifFilter.keep(sbn.packageName, c)) return
            val e = sbn.notification.extras
            val title = e.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString().orEmpty()
            val text = (e.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(android.app.Notification.EXTRA_TEXT))?.toString().orEmpty()
            if (title.isBlank() && text.isBlank()) return
            val app = PhoneAccess.label(ctx, sbn.packageName) ?: sbn.packageName
            synchronized(buf) { NotifFilter.add(buf, SeenNotification(sbn.packageName, app, title, text, sbn.postTime)) }
        }

        /** What read_notifications returns: the kept ones plus the ones still in the shade (chosen apps only). */
        fun read(ctx: Context, c: PhoneChoices, app: String?, limit: Int): List<SeenNotification> {
            instance?.let { s -> runCatching { s.activeNotifications?.forEach { take(ctx, it, c) } } }
            return synchronized(buf) { NotifFilter.select(buf, c, app, limit) }
        }

        fun clear() = synchronized(buf) { buf.clear() }
    }
}
