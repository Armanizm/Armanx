package com.ayar.agent.phone

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.view.KeyEvent
import androidx.core.content.FileProvider
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.agent.AgentPaths
import com.ayar.agent.agent.ToolCall
import com.ayar.agent.agent.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import kotlin.coroutines.resume

/**
 * 3.3: runs the phone tools on the phone (Android APIs and system intents). Every call is checked again here: the
 * ability must still be on and its permission granted (the user may change either mid-run), the arguments valid.
 * Nothing leaves the phone. compose_sms / dial only open the system app with the text / number filled in.
 */
class PhoneExec(private val ctx: Context, private val online: Boolean = false) {
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val c: Context get() = App.localized(ctx)

    suspend fun run(call: ToolCall): ToolResult {
        val t = PhoneTools.get(call.name) ?: return ToolResult(false, "Error: unknown phone tool ${call.name}")
        val choices = PhoneSettings(ctx).choices()
        PhoneGate.blocker(t, choices, PhoneAccess.granted(ctx), online)?.let { why ->
            return ToolResult(false, "Error: ${t.name} is not available ($why). Tell the user in Persian to turn on «${abilityName(t.ability)}» " +
                "and allow its permission in «توانایی‌های گوشی».")
        }
        PhoneArgs.validate(call, LocalDateTime.now())?.let { return ToolResult(false, it) }
        com.ayar.agent.crash.CrashReporter.event("phone tool ${t.name}" + if (online) " (online)" else "")
        return try {
            when (t.name) {
                PhoneTools.NOTIFY -> notifyUser(call)
                PhoneTools.READ_NOTIFS -> readNotifications(call, choices)
                PhoneTools.SET_ALARM -> setAlarm(call)
                PhoneTools.SET_TIMER -> setTimer(call)
                PhoneTools.SET_REMINDER -> setReminder(call)
                PhoneTools.LIST_REMINDERS -> listReminders()
                PhoneTools.CANCEL_REMINDER -> if (Reminders.cancel(ctx, call.str("id").trim())) ToolResult(true, "cancelled reminder ${call.str("id")}") else ToolResult(false, "Error: no reminder ${call.str("id")}")
                PhoneTools.CAL_LIST -> withContext(Dispatchers.IO) { calendars() }
                PhoneTools.CAL_EVENTS -> withContext(Dispatchers.IO) { events(call) }
                PhoneTools.CAL_ADD -> withContext(Dispatchers.IO) { addEvent(call) }
                PhoneTools.CAL_EDIT -> withContext(Dispatchers.IO) { editEvent(call) }
                PhoneTools.FIND_CONTACT -> withContext(Dispatchers.IO) { contacts(call) }
                PhoneTools.SMS -> sms(call)
                PhoneTools.DIAL -> dial(call)
                PhoneTools.CLIP_READ -> withContext(Dispatchers.Main) { clipRead() }
                PhoneTools.CLIP_WRITE -> withContext(Dispatchers.Main) { clipWrite(call) }
                PhoneTools.SHARE -> share(call)
                PhoneTools.OPEN_URL -> PhoneLaunch.result(PhoneLaunch.start(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(call.str("url").trim())), c.getString(R.string.ph_open_url_what, call.str("url").take(80))), "opened ${call.str("url")}")
                PhoneTools.OPEN_APP -> openApp(call)
                PhoneTools.OPEN_SETTINGS -> openSettings(call)
                PhoneTools.DEVICE_STATUS -> withContext(Dispatchers.IO) { deviceStatus() }
                PhoneTools.SET_VOLUME -> setVolume(call)
                PhoneTools.SET_BRIGHTNESS -> setBrightness(call)
                PhoneTools.FLASHLIGHT -> flashlight(call)
                PhoneTools.MEDIA_SEARCH -> withContext(Dispatchers.IO) { mediaSearch(call) }
                PhoneTools.TAKE_PHOTO -> takePhoto()
                PhoneTools.MEDIA_CONTROL -> mediaControl(call)
                PhoneTools.LOCATION -> location(call)
                PhoneTools.SPEAK -> speak(call)
                PhoneTools.VIBRATE -> vibrate(call)
                PhoneTools.SCREEN_READ -> screenRead(call)
                PhoneTools.SCREEN_ACT -> screenAct(call)
                else -> ToolResult(false, "Error: unknown phone tool ${t.name}")
            }
        } catch (e: SecurityException) {
            ToolResult(false, "Error: Android refused (${e.message?.take(160)}). The permission may have been withdrawn; ask the user to check «توانایی‌های گوشی».")
        }
    }

    private fun abilityName(a: Ability): String = c.getString(PhoneUiText.title(a))

    // ---------------------------------------------------------------- notifications

    private fun notifyUser(call: ToolCall): ToolResult {
        val id = ("agentmsg" + System.currentTimeMillis()).hashCode()
        val ok = PhoneNotes.post(ctx, id, androidx.core.app.NotificationCompat.Builder(ctx, PhoneNotes.CH_AGENT).setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(call.str("title").take(120)).setContentText(call.str("text"))
            .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(call.str("text")))
            .setContentIntent(PhoneNotes.openApp(ctx, 3310)).setAutoCancel(true).setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH))
        return if (ok) ToolResult(true, "notification shown") else ToolResult(false, "Error: notifications are off for Armanx.")
    }

    private fun readNotifications(call: ToolCall, ch: PhoneChoices): ToolResult {
        if (NotifListener.instance == null) return ToolResult(false, "Error: notification access is on but Android has not connected the listener yet; try again in a minute.")
        val list = NotifListener.read(ctx, ch, call.str("app").takeIf { it.isNotBlank() }, call.int("limit", 10))
        if (list.isEmpty()) return ToolResult(true, "(no recent notifications from the chosen apps: " + ch.notifApps.joinToString(", ") + ")")
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        return ToolResult(true, list.joinToString("\n") { "- ${fmt.format(java.util.Date(it.time))} [${it.app}] ${it.title}: ${it.text.replace('\n', ' ')}" })
    }

    // ---------------------------------------------------------------- alarms

    private fun setAlarm(call: ToolCall): ToolResult {
        val i = Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, call.int("hour", 7)).putExtra(AlarmClock.EXTRA_MINUTES, call.int("minute", 0))
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        call.str("label").takeIf { it.isNotBlank() }?.let { i.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        PhoneArgs.days(call.str("days"))?.takeIf { it.isNotEmpty() }?.let { i.putExtra(AlarmClock.EXTRA_DAYS, ArrayList(it)) }
        val hm = String.format(Locale.US, "%02d:%02d", call.int("hour", 7), call.int("minute", 0))
        return PhoneLaunch.result(PhoneLaunch.start(ctx, i, c.getString(R.string.ph_alarm_what, hm)), "alarm set for $hm in the Clock app" +
            (call.str("days").takeIf { it.isNotBlank() }?.let { " (repeats $it)" } ?: ""))
    }

    private fun setTimer(call: ToolCall): ToolResult {
        val s = call.int("seconds", 60)
        val i = Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, s).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        call.str("label").takeIf { it.isNotBlank() }?.let { i.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        return PhoneLaunch.result(PhoneLaunch.start(ctx, i, c.getString(R.string.ph_timer_what, s)), "timer started for $s seconds")
    }

    private fun setReminder(call: ToolCall): ToolResult {
        val (t, err) = PhoneArgs.reminderTime(call, LocalDateTime.now())
        if (t == null) return ToolResult(false, "Error: set_reminder: $err.")
        val r = Reminders.add(ctx, call.str("text").trim(), t.atZone(zone).toInstant().toEpochMilli())
        return ToolResult(true, "reminder ${r.id} set for ${t.format(PhoneTime.DATE_TIME)} (phone time)")
    }

    private fun listReminders(): ToolResult {
        val list = ReminderBook.pending(Reminders.all(ctx), System.currentTimeMillis())
        if (list.isEmpty()) return ToolResult(true, "(no pending reminders)")
        return ToolResult(true, list.joinToString("\n") { "- ${it.id} " + java.time.Instant.ofEpochMilli(it.at).atZone(zone).toLocalDateTime().format(PhoneTime.DATE_TIME) + " " + it.text })
    }

    // ---------------------------------------------------------------- calendar

    private fun ms(t: LocalDateTime) = t.atZone(zone).toInstant().toEpochMilli()
    private fun fmt(ms: Long, allDay: Boolean = false): String = if (allDay) java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneOffset.UTC).toLocalDate().toString()
        else java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDateTime().format(PhoneTime.DATE_TIME)

    private fun calendars(): ToolResult {
        val out = ArrayList<String>()
        ctx.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.IS_PRIMARY, CalendarContract.Calendars.VISIBLE),
            null, null, null)?.use { cur ->
            while (cur.moveToNext()) {
                val w = cur.getInt(3) >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR
                out += "- id ${cur.getLong(0)}: ${cur.getString(1)} (${cur.getString(2)})" + (if (w) " writable" else " read-only") + (if (cur.getInt(4) == 1) " main" else "") + (if (cur.getInt(5) == 0) " hidden" else "")
            }
        }
        return ToolResult(true, if (out.isEmpty()) "(no calendars on this phone; add an account in the Calendar app)" else out.joinToString("\n"))
    }

    private fun events(call: ToolCall): ToolResult {
        val (f, t) = PhoneArgs.eventsRange(call, LocalDateTime.now())
        val b = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(b, ms(f)); ContentUris.appendId(b, ms(t))
        val q = call.str("query").trim().lowercase()
        val limit = call.int("limit", 30).coerceIn(1, 100)
        val out = ArrayList<String>()
        ctx.contentResolver.query(b.build(), arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.CALENDAR_DISPLAY_NAME),
            null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { cur ->
            while (cur.moveToNext() && out.size < limit) {
                val title = cur.getString(1).orEmpty(); val loc = cur.getString(5).orEmpty()
                if (q.isNotEmpty() && !title.lowercase().contains(q) && !loc.lowercase().contains(q)) continue
                val allDay = cur.getInt(4) == 1
                out += "- event_id ${cur.getLong(0)}: ${fmt(cur.getLong(2), allDay)}" + (if (allDay) " (all day)" else " → " + fmt(cur.getLong(3)).substringAfter(' ')) +
                    " \"$title\"" + (if (loc.isNotBlank()) " @ $loc" else "") + " [${cur.getString(6)}]"
            }
        }
        return ToolResult(true, "${f.format(PhoneTime.DATE_TIME)} … ${t.format(PhoneTime.DATE_TIME)}\n" + if (out.isEmpty()) "(no events)" else out.joinToString("\n"))
    }

    private fun defaultCalendar(): Long? {
        ctx.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY),
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL + ">=" + CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR + " AND " + CalendarContract.Calendars.VISIBLE + "=1",
            null, CalendarContract.Calendars.IS_PRIMARY + " DESC")?.use { cur -> if (cur.moveToFirst()) return cur.getLong(0) }
        return null
    }

    private fun addEvent(call: ToolCall): ToolResult {
        val allDay = call.bool("all_day")
        val s = PhoneTime.parse(call.str("start"))!!
        val e = PhoneTime.parse(call.str("end")) ?: if (allDay) s.plusDays(1) else s.plusHours(1)
        val cal = call.int("calendar_id", 0).toLong().takeIf { it > 0 } ?: defaultCalendar()
            ?: return ToolResult(false, "Error: no writable calendar on this phone (calendar_list shows them).")
        val v = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, cal); put(CalendarContract.Events.TITLE, call.str("title").trim())
            if (allDay) {
                put(CalendarContract.Events.ALL_DAY, 1); put(CalendarContract.Events.EVENT_TIMEZONE, "UTC")
                put(CalendarContract.Events.DTSTART, s.toLocalDate().atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli())
                put(CalendarContract.Events.DTEND, e.toLocalDate().atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli().coerceAtLeast(
                    s.toLocalDate().plusDays(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()))
            } else {
                put(CalendarContract.Events.DTSTART, ms(s)); put(CalendarContract.Events.DTEND, ms(e)); put(CalendarContract.Events.EVENT_TIMEZONE, zone.id)
            }
            call.str("location").takeIf { it.isNotBlank() }?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
            call.str("description").takeIf { it.isNotBlank() }?.let { put(CalendarContract.Events.DESCRIPTION, it) }
        }
        val uri = ctx.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v) ?: return ToolResult(false, "Error: the calendar did not accept the event.")
        return ToolResult(true, "event created: event_id ${ContentUris.parseId(uri)} \"${call.str("title")}\" ${s.format(PhoneTime.DATE_TIME)}" + if (allDay) " (all day)" else " → " + e.format(PhoneTime.DATE_TIME))
    }

    private fun editEvent(call: ToolCall): ToolResult {
        val id = call.int("event_id", 0).toLong()
        val v = ContentValues()
        call.str("title").takeIf { it.isNotBlank() }?.let { v.put(CalendarContract.Events.TITLE, it) }
        call.str("location").takeIf { it.isNotBlank() }?.let { v.put(CalendarContract.Events.EVENT_LOCATION, it) }
        call.str("description").takeIf { it.isNotBlank() }?.let { v.put(CalendarContract.Events.DESCRIPTION, it) }
        val s = PhoneTime.parse(call.str("start"), false); val e = PhoneTime.parse(call.str("end"), false)
        if (s != null || e != null) {
            var oldS = 0L; var oldE = 0L
            ctx.contentResolver.query(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), arrayOf(CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND), null, null, null)
                ?.use { cur -> if (cur.moveToFirst()) { oldS = cur.getLong(0); oldE = cur.getLong(1) } else return ToolResult(false, "Error: no event $id") }
            val ns = s?.let { ms(it) } ?: oldS
            val ne = e?.let { ms(it) } ?: (if (oldE > 0) ns + (oldE - oldS) else ns + 3_600_000)
            if (ne < ns) return ToolResult(false, "Error: calendar_edit: 'end' must be after 'start'.")
            v.put(CalendarContract.Events.DTSTART, ns); v.put(CalendarContract.Events.DTEND, ne); v.put(CalendarContract.Events.EVENT_TIMEZONE, zone.id)
        }
        val n = ctx.contentResolver.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), v, null, null)
        return if (n > 0) ToolResult(true, "event $id changed: " + v.keySet().joinToString(", ")) else ToolResult(false, "Error: no event $id (or the calendar is read-only)")
    }

    // ---------------------------------------------------------------- contacts / comms

    private fun contacts(call: ToolCall): ToolResult {
        val name = call.str("name").trim()
        val limit = call.int("limit", 5).coerceIn(1, 20)
        val out = ArrayList<String>()
        val uri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_FILTER_URI, Uri.encode(name))
        ctx.contentResolver.query(uri, arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY), null, null,
            ContactsContract.Contacts.DISPLAY_NAME_PRIMARY + " ASC")?.use { cur ->
            while (cur.moveToNext() && out.size < limit) {
                val id = cur.getLong(0); val dn = cur.getString(1).orEmpty()
                PersonalRedactor.remember(dn)
                val phones = ArrayList<String>(); val mails = ArrayList<String>()
                ctx.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.TYPE),
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID + "=?", arrayOf(id.toString()), null)?.use { p ->
                    while (p.moveToNext()) { val num = p.getString(0).orEmpty(); PersonalRedactor.remember(num); if (num !in phones) phones += num }
                }
                ctx.contentResolver.query(ContactsContract.CommonDataKinds.Email.CONTENT_URI, arrayOf(ContactsContract.CommonDataKinds.Email.ADDRESS),
                    ContactsContract.CommonDataKinds.Email.CONTACT_ID + "=?", arrayOf(id.toString()), null)?.use { m -> while (m.moveToNext()) mails += m.getString(0).orEmpty() }
                out += "- $dn: " + (if (phones.isEmpty()) "(no number)" else phones.joinToString(", ")) + (if (mails.isNotEmpty()) " · " + mails.joinToString(", ") else "")
            }
        }
        return ToolResult(true, if (out.isEmpty()) "(no contact matches \"$name\")" else out.joinToString("\n"))
    }

    private fun sms(call: ToolCall): ToolResult {
        val to = PhoneNumbers.clean(call.str("to"))!!
        PersonalRedactor.remember(call.str("to").trim()); PersonalRedactor.remember(to)
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(to))).putExtra("sms_body", call.str("text"))
        return PhoneLaunch.result(PhoneLaunch.start(ctx, i, c.getString(R.string.ph_sms_what)),
            "The Messages app is open with the number and text filled in. The user must press send; the message is NOT sent yet.")
    }

    private fun dial(call: ToolCall): ToolResult {
        val n = PhoneNumbers.clean(call.str("number"))!!
        PersonalRedactor.remember(call.str("number").trim()); PersonalRedactor.remember(n)
        return PhoneLaunch.result(PhoneLaunch.start(ctx, Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(n))), c.getString(R.string.ph_dial_what)),
            "The Phone app is open with the number filled in. The user must press call; no call was made.")
    }

    // ---------------------------------------------------------------- clipboard / share / open

    private fun clipRead(): ToolResult {
        val cm = ctx.getSystemService(ClipboardManager::class.java)
        val clip = runCatching { cm.primaryClip }.getOrNull()
        if (clip == null || clip.itemCount == 0) return ToolResult(true, if (App.foreground) "(the clipboard is empty)"
            else "(Android lets apps read the clipboard only while they are on screen; Armanx is in the background now)")
        val text = clip.getItemAt(0).coerceToText(ctx)?.toString().orEmpty()
        return ToolResult(true, if (text.isBlank()) "(the clipboard has no text)" else text.take(20_000))
    }

    private fun clipWrite(call: ToolCall): ToolResult {
        val cm = ctx.getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("Armanx", call.str("text")))
        return ToolResult(true, "copied ${call.str("text").length} characters to the clipboard")
    }

    private fun share(call: ToolCall): ToolResult {
        val i = Intent(Intent.ACTION_SEND)
        val path = call.str("path").trim()
        if (path.isNotEmpty()) {
            val f = hostFile(path)
            if (!f.isFile) return ToolResult(false, "Error: not a file: $path")
            val uri = runCatching { FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f) }.getOrElse {
                return ToolResult(false, "Error: this file cannot be shared from here (put it in /sdcard/Download first)")
            }
            i.type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"
            i.putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            call.str("text").takeIf { it.isNotBlank() }?.let { i.putExtra(Intent.EXTRA_TEXT, it) }
        } else { i.type = "text/plain"; i.putExtra(Intent.EXTRA_TEXT, call.str("text")) }
        val chooser = Intent.createChooser(i, c.getString(R.string.ph_share_title)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return PhoneLaunch.result(PhoneLaunch.start(ctx, chooser, c.getString(R.string.ph_share_what)), "the share sheet is open; the user picks where to send it")
    }

    private fun hostFile(path: String): File {
        val p = AgentPaths.resolve(path)
        AgentPaths.storageRel(p)?.let { return File(App.server.runtime.storageRoot(), it) }
        if (p.startsWith("/storage/")) return File(p)
        return App.server.runtime.guest(p)
    }

    private fun openApp(call: ToolCall): ToolResult {
        val pm = ctx.packageManager
        var pkg = call.str("package").trim()
        if (pkg.isEmpty()) {
            val want = call.str("name").trim().lowercase()
            val apps = PhoneAccess.launcherApps(ctx)
            pkg = (apps.firstOrNull { it.second.lowercase() == want } ?: apps.firstOrNull { it.second.lowercase().contains(want) })?.first
                ?: return ToolResult(false, "Error: no installed app named \"${call.str("name")}\". Installed apps include: " + apps.take(40).joinToString(", ") { it.second })
        }
        val i = pm.getLaunchIntentForPackage(pkg) ?: return ToolResult(false, "Error: $pkg is not installed or has no screen to open.")
        val label = PhoneAccess.label(ctx, pkg) ?: pkg
        return PhoneLaunch.result(PhoneLaunch.start(ctx, i, c.getString(R.string.ph_open_app_what, label)), "opened $label ($pkg)")
    }

    private fun openSettings(call: ToolCall): ToolResult {
        val page = call.str("page").trim().lowercase()
        val i = Intent(SettingsPages.ACTIONS[page])
        if (page == "app_details") i.data = Uri.parse("package:" + call.str("package").trim())
        if (i.resolveActivity(ctx.packageManager) == null) i.action = android.provider.Settings.ACTION_SETTINGS
        return PhoneLaunch.result(PhoneLaunch.start(ctx, i, c.getString(R.string.ph_settings_what)), "opened settings: $page")
    }

    // ---------------------------------------------------------------- device

    @SuppressLint("MissingPermission")
    private fun deviceStatus(): ToolResult {
        val b = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.let { val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val s = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100); if (l >= 0) l * 100 / s else -1 } ?: -1
        val plugged = b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val temp = (b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
        val st = StatFs(Environment.getDataDirectory().path)
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = runCatching { cm.getNetworkCapabilities(cm.activeNetwork) }.getOrNull()
        val net = when {
            caps == null -> "none"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            else -> "other"
        } + if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true) " (internet ok)" else ""
        val wifiOn = runCatching { (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager).isWifiEnabled }.getOrNull()
        val btOn = runCatching { ctx.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled }.getOrNull()
        val am = ctx.getSystemService(AudioManager::class.java)
        fun vol(s: Int) = runCatching { am.getStreamVolume(s) * 100 / am.getStreamMaxVolume(s).coerceAtLeast(1) }.getOrDefault(-1)
        val cr = ctx.contentResolver
        val bright = runCatching { android.provider.Settings.System.getInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS) }.getOrNull()
        val autoB = runCatching { android.provider.Settings.System.getInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE) == 1 }.getOrNull()
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        val dnd = when (nm.currentInterruptionFilter) {
            android.app.NotificationManager.INTERRUPTION_FILTER_ALL -> "off"
            android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "on (priority only)"
            android.app.NotificationManager.INTERRUPTION_FILTER_ALARMS -> "on (alarms only)"
            android.app.NotificationManager.INTERRUPTION_FILTER_NONE -> "on (total silence)"
            else -> "unknown"
        }
        val pm = ctx.getSystemService(android.os.PowerManager::class.java)
        val gb = 1024.0 * 1024 * 1024
        val lines = listOf(
            "battery: ${if (level >= 0) "$level%" else "?"}, " + (if (plugged != 0) "charging (" + when (plugged) { BatteryManager.BATTERY_PLUGGED_AC -> "AC"; BatteryManager.BATTERY_PLUGGED_USB -> "USB"; BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"; else -> "plugged" } + ")" else "not charging") + ", ${temp}°C" +
                (if (pm?.isPowerSaveMode == true) ", battery saver on" else ""),
            String.format(Locale.US, "storage: %.1f GB free of %.1f GB", st.availableBytes / gb, st.totalBytes / gb),
            "network: $net; wifi ${onOff(wifiOn)}; bluetooth ${onOff(btOn)}",
            "screen brightness: " + (bright?.let { "${it * 100 / 255}%" } ?: "?") + (if (autoB == true) " (auto)" else ""),
            "volume: media ${vol(AudioManager.STREAM_MUSIC)}%, ring ${vol(AudioManager.STREAM_RING)}%, alarm ${vol(AudioManager.STREAM_ALARM)}%, notification ${vol(AudioManager.STREAM_NOTIFICATION)}%; ringer " +
                when (am.ringerMode) { AudioManager.RINGER_MODE_SILENT -> "silent"; AudioManager.RINGER_MODE_VIBRATE -> "vibrate"; else -> "normal" },
            "do not disturb: $dnd",
            "flashlight: " + (torchOn?.let { if (it) "on" else "off" } ?: "unknown"),
            "phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}",
        )
        return ToolResult(true, lines.joinToString("\n"))
    }

    private fun onOff(b: Boolean?) = when (b) { true -> "on"; false -> "off"; null -> "unknown" }

    private fun setVolume(call: ToolCall): ToolResult {
        val am = ctx.getSystemService(AudioManager::class.java)
        val s = when (call.str("stream").trim().lowercase()) { "ring" -> AudioManager.STREAM_RING; "alarm" -> AudioManager.STREAM_ALARM; "notification" -> AudioManager.STREAM_NOTIFICATION; else -> AudioManager.STREAM_MUSIC }
        val max = am.getStreamMaxVolume(s)
        val v = (call.int("level", 50).coerceIn(0, 100) * max + 50) / 100
        return try { am.setStreamVolume(s, v, AudioManager.FLAG_SHOW_UI); ToolResult(true, "${call.str("stream")} volume set to ${call.int("level", 50)}%") }
        catch (e: SecurityException) { ToolResult(false, "Error: Android refused (do-not-disturb is on). The user can change it in settings.") }
    }

    private fun setBrightness(call: ToolCall): ToolResult {
        val cr = ctx.contentResolver
        if (call.bool("auto")) {
            android.provider.Settings.System.putInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE, 1)
            return ToolResult(true, "automatic brightness on")
        }
        android.provider.Settings.System.putInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE, 0)
        val lv = call.int("level", 50).coerceIn(0, 100)
        android.provider.Settings.System.putInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS, (lv * 255 / 100).coerceIn(1, 255))
        return ToolResult(true, "brightness set to $lv%")
    }

    private fun flashlight(call: ToolCall): ToolResult {
        val on = call.bool("on")
        val cam = ctx.getSystemService(CameraManager::class.java)
        val id = cam.cameraIdList.firstOrNull { runCatching { cam.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }.getOrDefault(false) }
            ?: return ToolResult(false, "Error: this phone has no flashlight")
        return try { cam.setTorchMode(id, on); torchOn = on; ToolResult(true, "flashlight " + if (on) "on" else "off") }
        catch (e: Exception) { ToolResult(false, "Error: the camera is busy (${e.javaClass.simpleName})") }
    }

    // ---------------------------------------------------------------- media

    private fun mediaSearch(call: ToolCall): ToolResult {
        val kind = call.str("kind").trim().lowercase().ifBlank { "any" }
        val sel = ArrayList<String>(); val args = ArrayList<String>()
        when (kind) {
            "image" -> sel += MediaStore.Files.FileColumns.MEDIA_TYPE + "=" + MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
            "video" -> sel += MediaStore.Files.FileColumns.MEDIA_TYPE + "=" + MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
            "audio" -> sel += MediaStore.Files.FileColumns.MEDIA_TYPE + "=" + MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO
            else -> sel += MediaStore.Files.FileColumns.MEDIA_TYPE + " IN (1,2,3)"
        }
        call.str("name").trim().takeIf { it.isNotEmpty() }?.let { sel += MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?"; args += "%$it%" }
        PhoneTime.parse(call.str("after"))?.let { sel += MediaStore.MediaColumns.DATE_ADDED + ">=?"; args += (ms(it) / 1000).toString() }
        PhoneTime.parse(call.str("before"))?.let { sel += MediaStore.MediaColumns.DATE_ADDED + "<?"; args += (ms(it) / 1000).toString() }
        if (call.int("min_size_kb", 0) > 0) { sel += MediaStore.MediaColumns.SIZE + ">=?"; args += (call.int("min_size_kb", 0).toLong() * 1024).toString() }
        val limit = call.int("limit", 20).coerceIn(1, 100)
        val out = ArrayList<String>()
        val cols = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED,
            if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.MediaColumns.DATA, MediaStore.Files.FileColumns.MEDIA_TYPE)
        ctx.contentResolver.query(MediaStore.Files.getContentUri("external"), cols, sel.joinToString(" AND "), args.toTypedArray(), MediaStore.MediaColumns.DATE_ADDED + " DESC")?.use { cur ->
            val f = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            while (cur.moveToNext() && out.size < limit) {
                val name = cur.getString(0).orEmpty()
                val path = if (Build.VERSION.SDK_INT >= 29) "/sdcard/" + cur.getString(3).orEmpty() + name else cur.getString(3).orEmpty().replace(Environment.getExternalStorageDirectory().path, "/sdcard")
                val type = when (cur.getInt(4)) { 1 -> "image"; 2 -> "audio"; 3 -> "video"; else -> "file" }
                out += "- $path  ${cur.getLong(1) / 1024} KB  ${f.format(java.util.Date(cur.getLong(2) * 1000))}  $type"
            }
        }
        return ToolResult(true, if (out.isEmpty()) "(nothing found)" else out.joinToString("\n"))
    }

    private suspend fun takePhoto(): ToolResult {
        val name = "Armanx_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(java.util.Date()) + ".jpg"
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Armanx")
        }
        val uri = withContext(Dispatchers.IO) { ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) }
            ?: return ToolResult(false, "Error: could not create the photo file")
        val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val how = PhoneLaunch.start(ctx, i, c.getString(R.string.ph_photo_what))
        if (how == PhoneLaunch.How.FAILED) { withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.delete(uri, null, null) } }; return PhoneLaunch.result(how, "") }
        val size = withTimeoutOrNull(180_000) {
            while (true) {
                delay(2000)
                val s = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0L }.getOrDefault(0L) }
                if (s > 0) { delay(1500); return@withTimeoutOrNull s }
            }
            @Suppress("UNREACHABLE_CODE") 0L
        }
        if (size == null || size <= 0L) {
            withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.delete(uri, null, null) } }
            return ToolResult(false, "No photo was taken (the user did not take one within 3 minutes" + if (how == PhoneLaunch.How.NOTIFIED) ", or did not tap the notification)." else ").")
        }
        return ToolResult(true, "photo saved: /sdcard/Pictures/Armanx/$name (${size / 1024} KB)")
    }

    private fun mediaControl(call: ToolCall): ToolResult {
        val am = ctx.getSystemService(AudioManager::class.java)
        val key = when (call.str("action").trim().lowercase()) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY; "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE; "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS; "stop" -> KeyEvent.KEYCODE_MEDIA_STOP; else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)); am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
        return ToolResult(true, "sent ${call.str("action")} to the media player" + if (!am.isMusicActive && key != KeyEvent.KEYCODE_MEDIA_PLAY && key != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) " (nothing seems to be playing)" else "")
    }

    // ---------------------------------------------------------------- location

    @SuppressLint("MissingPermission")
    private suspend fun location(call: ToolCall): ToolResult {
        val lm = ctx.getSystemService(LocationManager::class.java)
        // 3.5.2 (lint NewApi): isLocationEnabled is API 28+; on 26-27 "any provider on" means location is on
        val on = if (android.os.Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled
            else listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).any { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        if (!on) return ToolResult(false, "Error: location is turned off on the phone (open_settings page=location).")
        val providers = (if (call.bool("precise")) listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER) else listOf(LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER))
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        var loc: Location? = null
        if (Build.VERSION.SDK_INT >= 30) for (p in providers) {
            loc = withTimeoutOrNull(if (p == LocationManager.GPS_PROVIDER) 30_000L else 15_000L) {
                suspendCancellableCoroutine<Location?> { cont ->
                    val sig = android.os.CancellationSignal()
                    cont.invokeOnCancellation { sig.cancel() }
                    runCatching { lm.getCurrentLocation(p, sig, ctx.mainExecutor) { l -> if (cont.isActive) cont.resume(l) } }.onFailure { if (cont.isActive) cont.resume(null) }
                }
            }
            if (loc != null) break
        }
        var cached = false
        if (loc == null) { loc = providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }; cached = loc != null }
        loc ?: return ToolResult(false, "Error: no location fix" + if (!App.foreground) " (Android gives the location only while Armanx is on screen)." else ".")
        val age = (System.currentTimeMillis() - loc.time) / 60_000
        return ToolResult(true, String.format(Locale.US, "lat %.6f, lng %.6f, accuracy ~%.0f m, %s%s", loc.latitude, loc.longitude, loc.accuracy, loc.provider,
            if (cached || age > 2) ", from $age min ago" else ", now"))
    }

    // ---------------------------------------------------------------- speak / vibrate

    private suspend fun speak(call: ToolCall): ToolResult {
        val text = call.str("text").trim()
        val lang = call.str("lang").ifBlank { "fa" }
        // the built-in piper voice (Agent Toolkit) when installed: armanx-tts → wav → MediaPlayer
        if (lang == "fa" && runCatching { App.server.toolkit.guestFile("/usr/local/bin/armanx-tts").exists() }.getOrDefault(false)) {
            val wav = "/tmp/armanx-speak-${System.currentTimeMillis()}.wav"
            val ok = withContext(Dispatchers.IO) { runCatching { App.server.toolkit.runTool(com.ayar.agent.agent.AgentCommands.tts(text, wav)) != null }.getOrDefault(false) }
            val f = App.server.runtime.guest(wav)
            if (ok && f.isFile && f.length() > 44) {
                val done = playWav(f)
                f.delete()
                if (done) return ToolResult(true, "said it aloud (${text.length} characters, Persian voice)")
            }
        }
        return systemTts(text, lang)
    }

    private suspend fun playWav(f: File): Boolean = withContext(Dispatchers.Main) {
        withTimeoutOrNull(5 * 60_000L) {
            suspendCancellableCoroutine<Boolean> { cont ->
                val mp = android.media.MediaPlayer()
                cont.invokeOnCancellation { runCatching { mp.release() } }
                runCatching {
                    mp.setDataSource(f.path); mp.setOnCompletionListener { it.release(); if (cont.isActive) cont.resume(true) }
                    mp.setOnErrorListener { p, _, _ -> p.release(); if (cont.isActive) cont.resume(false); true }
                    mp.prepare(); mp.start()
                }.onFailure { runCatching { mp.release() }; if (cont.isActive) cont.resume(false) }
            }
        } ?: false
    }

    private suspend fun systemTts(text: String, lang: String): ToolResult = withContext(Dispatchers.Main) {
        val res = withTimeoutOrNull(5 * 60_000L) {
            suspendCancellableCoroutine<String?> { cont ->
                var tts: TextToSpeech? = null
                tts = TextToSpeech(ctx) { status ->
                    val t = tts!!
                    if (status != TextToSpeech.SUCCESS) { t.shutdown(); if (cont.isActive) cont.resume("Error: the phone has no text-to-speech engine"); return@TextToSpeech }
                    val r = t.setLanguage(Locale(lang))
                    if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                        if (lang == "fa") { t.shutdown(); if (cont.isActive) cont.resume("Error: no Persian voice on this phone; install «جعبه‌ابزار عامل» (piper voice) or a Persian TTS engine"); return@TextToSpeech }
                    }
                    t.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                        override fun onStart(id: String?) = Unit
                        override fun onDone(id: String?) { t.shutdown(); if (cont.isActive) cont.resume(null) }
                        @Deprecated("Deprecated in Java") override fun onError(id: String?) { t.shutdown(); if (cont.isActive) cont.resume("Error: speaking failed") }
                    })
                    t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "armanx")
                }
                cont.invokeOnCancellation { runCatching { tts?.stop(); tts?.shutdown() } }
            }
        }
        when { res == null -> ToolResult(true, "said it aloud (${text.length} characters)"); else -> ToolResult(false, res) }
    }

    private fun vibrate(call: ToolCall): ToolResult {
        val ms = call.int("ms", 400).coerceIn(50, 3000).toLong()
        val v = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator else @Suppress("DEPRECATION") ctx.getSystemService(Vibrator::class.java)
        if (v == null || !v.hasVibrator()) return ToolResult(false, "Error: this phone cannot vibrate")
        v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        return ToolResult(true, "vibrated for $ms ms")
    }

    // ---------------------------------------------------------------- screen control

    private fun screenService(): ScreenControlService? = ScreenControlService.instance

    private suspend fun screenRead(call: ToolCall): ToolResult {
        val s = screenService() ?: return ToolResult(false, "Error: «کنترل صفحه» is on in Armanx but its Android accessibility service is not running.")
        val r = withContext(Dispatchers.Main) { s.read(call.int("max_nodes", 120).coerceIn(1, 300)) }
        return ToolResult(!r.startsWith("Error") && !r.startsWith("Refused"), r)
    }

    private suspend fun screenAct(call: ToolCall): ToolResult {
        val s = screenService() ?: return ToolResult(false, "Error: «کنترل صفحه» is on in Armanx but its Android accessibility service is not running.")
        val a = call.str("action").trim().lowercase()
        fun intOrNull(k: String) = if (call.args.has(k) && call.str(k).isNotBlank()) call.int(k, -1).takeIf { it >= 0 } else null
        val r = withContext(Dispatchers.Main) {
            s.act(a, intOrNull("node"), call.str("target").takeIf { it.isNotBlank() }, intOrNull("x"), intOrNull("y"),
                call.str("direction").trim().lowercase().takeIf { it.isNotBlank() }, call.str("text"))
        }
        return ToolResult(r.startsWith("ok"), r)
    }

    companion object {
        @Volatile var torchOn: Boolean? = null
    }
}
