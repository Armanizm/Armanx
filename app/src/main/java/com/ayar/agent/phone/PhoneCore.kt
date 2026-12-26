package com.ayar.agent.phone

import com.ayar.agent.agent.Risk
import com.ayar.agent.agent.ToolCall
import com.ayar.agent.agent.ToolParam
import com.ayar.agent.agent.ToolSpec
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/*
 * 3.3 «توانایی‌های گوشی»: the pure (Android-free, unit-tested) half of the phone abilities: the abilities and their
 * tools, argument validation, which tools the model may see (ability on + permission granted, online models only with
 * «اجازه به مدل آنلاین»), approval classification (sensitive / always ask), the screen-control exclusion list, the
 * personal-data redaction for logs and crash reports, and the prompt block. The Android half is PhoneExec.
 */

/** Android permissions / special accesses an ability needs (mapped to real checks in PhoneAccess). */
enum class PhonePerm {
    POST_NOTIFICATIONS, NOTIFICATION_LISTENER, READ_CALENDAR, WRITE_CALENDAR, READ_CONTACTS, READ_MEDIA, LOCATION,
    WRITE_SETTINGS, ACCESSIBILITY,
}

/** One card on «توانایی‌های گوشی». Every ability is off until the user turns it on. */
enum class Ability(val key: String, val perms: List<PhonePerm>, val sensitive: Boolean) {
    NOTIFY("notify", listOf(PhonePerm.POST_NOTIFICATIONS), false),
    NOTIF_READ("notif_read", listOf(PhonePerm.NOTIFICATION_LISTENER), true),
    ALARMS("alarms", listOf(PhonePerm.POST_NOTIFICATIONS), false),
    CALENDAR("calendar", listOf(PhonePerm.READ_CALENDAR, PhonePerm.WRITE_CALENDAR), true),
    CONTACTS("contacts", listOf(PhonePerm.READ_CONTACTS), true),
    COMMS("comms", emptyList(), true),
    APPS("apps", emptyList(), false),
    DEVICE("device", emptyList(), false),
    MEDIA("media", listOf(PhonePerm.READ_MEDIA), false),
    LOCATION("location", listOf(PhonePerm.LOCATION), true),
    SPEAK("speak", emptyList(), false),
    SCREEN("screen", listOf(PhonePerm.ACCESSIBILITY), true);

    companion object { fun from(k: String?) = entries.firstOrNull { it.key == k } }
}

/**
 * One phone tool. [sensitive] = asks in «فقط حساس»; [alwaysAsk] = asks in every mode, also «خودکار» (SMS, calls,
 * screen control); [perms] = what this tool needs beyond nothing (a subset of its ability's, e.g. brightness needs
 * WRITE_SETTINGS while the rest of «وضعیت گوشی» needs nothing).
 */
data class PhoneTool(val spec: ToolSpec, val ability: Ability, val perms: Set<PhonePerm>, val sensitive: Boolean = false,
                     val alwaysAsk: Boolean = false, val personalArgs: Set<String> = emptySet(), val personalResult: Boolean = false) {
    val name: String get() = spec.name
}

object PhoneTools {
    const val NOTIFY = "notify_user"; const val READ_NOTIFS = "read_notifications"
    const val SET_ALARM = "set_alarm"; const val SET_TIMER = "set_timer"; const val SET_REMINDER = "set_reminder"
    const val LIST_REMINDERS = "list_reminders"; const val CANCEL_REMINDER = "cancel_reminder"
    const val CAL_LIST = "calendar_list"; const val CAL_EVENTS = "calendar_events"; const val CAL_ADD = "calendar_add"; const val CAL_EDIT = "calendar_edit"
    const val FIND_CONTACT = "find_contact"
    const val SMS = "compose_sms"; const val DIAL = "dial"
    const val CLIP_READ = "clipboard_read"; const val CLIP_WRITE = "clipboard_write"; const val SHARE = "share"
    const val OPEN_URL = "open_url"; const val OPEN_APP = "open_app"; const val OPEN_SETTINGS = "open_settings"
    const val DEVICE_STATUS = "device_status"; const val SET_VOLUME = "set_volume"; const val SET_BRIGHTNESS = "set_brightness"; const val FLASHLIGHT = "flashlight"
    const val MEDIA_SEARCH = "media_search"; const val TAKE_PHOTO = "take_photo"; const val MEDIA_CONTROL = "media_control"
    const val LOCATION = "get_location"
    const val SPEAK = "speak"; const val VIBRATE = "vibrate"
    const val SCREEN_READ = "screen_read"; const val SCREEN_ACT = "screen_act"

    private fun p(n: String, d: String, t: String = "string", r: Boolean = true) = ToolParam(n, t, d, r)
    private fun spec(n: String, d: String, ps: List<ToolParam>, ro: Boolean = false) = ToolSpec(n, d, ps, readOnly = ro)
    private val NONE = emptySet<PhonePerm>()

    val ALL: List<PhoneTool> = listOf(
        PhoneTool(spec(NOTIFY, "Show a notification on the user's phone (a message from you).",
            listOf(p("title", "short title"), p("text", "notification text"))), Ability.NOTIFY, setOf(PhonePerm.POST_NOTIFICATIONS)),
        PhoneTool(spec(READ_NOTIFS, "Read recent notifications (title + text) from the apps the user chose.",
            listOf(p("app", "package name filter", r = false), p("limit", "max items 1-50 (default 10)", "integer", false)), ro = true),
            Ability.NOTIF_READ, setOf(PhonePerm.NOTIFICATION_LISTENER), sensitive = true, personalResult = true),

        PhoneTool(spec(SET_ALARM, "Set an alarm in the phone's Clock app.", listOf(p("hour", "0-23", "integer"), p("minute", "0-59", "integer"),
            p("label", "alarm label", r = false), p("days", "repeat days, e.g. sat,sun,mon (empty = once)", r = false))), Ability.ALARMS, NONE),
        PhoneTool(spec(SET_TIMER, "Start a countdown timer in the Clock app.", listOf(p("seconds", "1-86400", "integer"), p("label", "timer label", r = false))),
            Ability.ALARMS, NONE),
        PhoneTool(spec(SET_REMINDER, "Armanx reminder: a notification at a time. Give at (YYYY-MM-DD HH:MM, phone time) or in_minutes.",
            listOf(p("text", "what to remind"), p("at", "YYYY-MM-DD HH:MM", r = false), p("in_minutes", "minutes from now", "integer", false))),
            Ability.ALARMS, setOf(PhonePerm.POST_NOTIFICATIONS)),
        PhoneTool(spec(LIST_REMINDERS, "List the pending Armanx reminders with their ids.", emptyList(), ro = true), Ability.ALARMS, NONE),
        PhoneTool(spec(CANCEL_REMINDER, "Cancel an Armanx reminder by id.", listOf(p("id", "reminder id"))), Ability.ALARMS, NONE),

        PhoneTool(spec(CAL_LIST, "List the phone's calendars (id, name, account, writable).", emptyList(), ro = true), Ability.CALENDAR, setOf(PhonePerm.READ_CALENDAR)),
        PhoneTool(spec(CAL_EVENTS, "Events between two dates (default: today + 7 days).", listOf(p("from", "YYYY-MM-DD[ HH:MM]", r = false),
            p("to", "YYYY-MM-DD[ HH:MM]", r = false), p("query", "text in title/location", r = false), p("limit", "1-100 (default 30)", "integer", false)), ro = true),
            Ability.CALENDAR, setOf(PhonePerm.READ_CALENDAR), personalResult = true),
        PhoneTool(spec(CAL_ADD, "Create an event in a phone calendar.", listOf(p("title", "event title"), p("start", "YYYY-MM-DD HH:MM (or YYYY-MM-DD with all_day)"),
            p("end", "YYYY-MM-DD HH:MM (default start + 1 h)", r = false), p("all_day", "all-day event", "boolean", false),
            p("location", "place", r = false), p("description", "notes", r = false), p("calendar_id", "from calendar_list (default: main)", "integer", false))),
            Ability.CALENDAR, setOf(PhonePerm.READ_CALENDAR, PhonePerm.WRITE_CALENDAR), sensitive = true),
        PhoneTool(spec(CAL_EDIT, "Change an event (event_id from calendar_events). Give only the fields to change.", listOf(p("event_id", "event id", "integer"),
            p("title", "new title", r = false), p("start", "YYYY-MM-DD HH:MM", r = false), p("end", "YYYY-MM-DD HH:MM", r = false),
            p("location", "place", r = false), p("description", "notes", r = false))),
            Ability.CALENDAR, setOf(PhonePerm.READ_CALENDAR, PhonePerm.WRITE_CALENDAR), sensitive = true),

        PhoneTool(spec(FIND_CONTACT, "Look up a contact by name (read-only): names, phone numbers, emails.", listOf(p("name", "name or part of it"),
            p("limit", "1-20 (default 5)", "integer", false)), ro = true), Ability.CONTACTS, setOf(PhonePerm.READ_CONTACTS),
            personalArgs = setOf("name"), personalResult = true),

        PhoneTool(spec(SMS, "Open the Messages app with the number and text filled in. The USER presses send; nothing is sent by you.",
            listOf(p("to", "phone number"), p("text", "message text"))), Ability.COMMS, NONE, sensitive = true, alwaysAsk = true, personalArgs = setOf("to", "text")),
        PhoneTool(spec(DIAL, "Open the Phone app with the number filled in. The USER presses call.", listOf(p("number", "phone number"))),
            Ability.COMMS, NONE, sensitive = true, alwaysAsk = true, personalArgs = setOf("number")),

        PhoneTool(spec(CLIP_READ, "Read the text on the clipboard (works only while Armanx is on screen).", emptyList(), ro = true),
            Ability.APPS, NONE, sensitive = true, personalResult = true),
        PhoneTool(spec(CLIP_WRITE, "Copy text to the clipboard.", listOf(p("text", "text to copy"))), Ability.APPS, NONE, personalArgs = setOf("text")),
        PhoneTool(spec(SHARE, "Open Android's share sheet with a text or a file (the user picks the app).", listOf(p("text", "text to share", r = false),
            p("path", "file path to share", r = false))), Ability.APPS, NONE, personalArgs = setOf("text")),
        PhoneTool(spec(OPEN_URL, "Open an http(s) link in the browser.", listOf(p("url", "http(s) url"))), Ability.APPS, NONE),
        PhoneTool(spec(OPEN_APP, "Open an installed app by package or by its name.", listOf(p("package", "e.g. com.android.chrome", r = false),
            p("name", "app name as on the home screen", r = false))), Ability.APPS, NONE),
        PhoneTool(spec(OPEN_SETTINGS, "Open a page of Android settings: " + SettingsPages.KEYS.joinToString(", ") + ".",
            listOf(p("page", "settings page"), p("package", "for app_details", r = false))), Ability.APPS, NONE),

        PhoneTool(spec(DEVICE_STATUS, "Battery, charging, storage, network, Wi-Fi/Bluetooth, brightness, volume, do-not-disturb.", emptyList(), ro = true),
            Ability.DEVICE, NONE),
        PhoneTool(spec(SET_VOLUME, "Set a volume in percent.", listOf(p("stream", "media, ring, alarm or notification"), p("level", "0-100", "integer"))),
            Ability.DEVICE, NONE),
        PhoneTool(spec(SET_BRIGHTNESS, "Set screen brightness in percent, or auto.", listOf(p("level", "0-100", "integer", false),
            p("auto", "automatic brightness", "boolean", false))), Ability.DEVICE, setOf(PhonePerm.WRITE_SETTINGS)),
        PhoneTool(spec(FLASHLIGHT, "Turn the flashlight on or off.", listOf(p("on", "true = on, false = off", "boolean"))), Ability.DEVICE, NONE),

        PhoneTool(spec(MEDIA_SEARCH, "Find photos/videos/audio on the phone by name, date and size (newest first).", listOf(
            p("kind", "image, video, audio or any (default any)", r = false), p("name", "text in the file name", r = false),
            p("after", "YYYY-MM-DD", r = false), p("before", "YYYY-MM-DD", r = false), p("min_size_kb", "minimum size in KB", "integer", false),
            p("limit", "1-100 (default 20)", "integer", false)), ro = true), Ability.MEDIA, setOf(PhonePerm.READ_MEDIA)),
        PhoneTool(spec(TAKE_PHOTO, "Open the camera; the USER takes the photo. Returns the saved path (waits up to 3 minutes).", emptyList()),
            Ability.MEDIA, NONE),
        PhoneTool(spec(MEDIA_CONTROL, "Control the music/video that is playing.", listOf(p("action", "play_pause, play, pause, next, previous or stop"))),
            Ability.MEDIA, NONE),

        PhoneTool(spec(LOCATION, "The phone's current location (latitude, longitude, accuracy).", listOf(p("precise", "true = GPS (slower)", "boolean", false)), ro = true),
            Ability.LOCATION, setOf(PhonePerm.LOCATION), sensitive = true, personalResult = true),

        PhoneTool(spec(SPEAK, "Say a text aloud on the phone's speaker.", listOf(p("text", "what to say"), p("lang", "fa or en (default fa)", r = false))), Ability.SPEAK, NONE),
        PhoneTool(spec(VIBRATE, "Vibrate the phone.", listOf(p("ms", "50-3000 (default 400)", "integer", false))), Ability.SPEAK, NONE),

        PhoneTool(spec(SCREEN_READ, "Read the text and controls on the screen right now (numbered nodes; password fields are hidden).",
            listOf(p("max_nodes", "1-300 (default 120)", "integer", false)), ro = true), Ability.SCREEN, setOf(PhonePerm.ACCESSIBILITY),
            sensitive = true, alwaysAsk = true, personalResult = true),
        PhoneTool(spec(SCREEN_ACT, "Act on the screen: tap / long_tap (node, text or x,y), scroll (direction), type (text into node or the focused field), back, home, recents.",
            listOf(p("action", "tap, long_tap, scroll, type, back, home or recents"), p("node", "node number from screen_read", "integer", false),
                p("target", "visible text of the thing to tap", r = false), p("x", "x pixel", "integer", false), p("y", "y pixel", "integer", false),
                p("direction", "up, down, left or right (scroll)", r = false), p("text", "text to type", r = false))),
            Ability.SCREEN, setOf(PhonePerm.ACCESSIBILITY), sensitive = true, alwaysAsk = true, personalArgs = setOf("text")),
    )

    private val byName = ALL.associateBy { it.name }
    val NAMES: Set<String> = byName.keys
    fun get(name: String): PhoneTool? = byName[name]
    fun isPhone(name: String): Boolean = name in byName
    fun of(a: Ability): List<PhoneTool> = ALL.filter { it.ability == a }
}

// ------------------------------------------------------------------------------------------------ settings + gate

/** What the user chose on «توانایی‌های گوشی» (pure snapshot of the preferences). */
data class PhoneChoices(
    val enabled: Set<Ability> = emptySet(),
    val notifApps: Set<String> = emptySet(),
    val allowOnline: Boolean = false,
    val redactLogs: Boolean = true,
    val screenExcluded: Set<String> = emptySet(),
) {
    fun on(a: Ability) = a in enabled
}

object PhoneGate {
    /** Why a tool is not offered right now (null = offered). */
    fun blocker(t: PhoneTool, c: PhoneChoices, granted: Set<PhonePerm>, online: Boolean = false): String? = when {
        online && !c.allowOnline -> "online models are not allowed"
        !c.on(t.ability) -> "ability off"
        !granted.containsAll(t.perms) -> "permission missing: " + (t.perms - granted).joinToString(",") { it.name }
        t.ability == Ability.NOTIF_READ && c.notifApps.isEmpty() -> "no apps chosen"
        else -> null
    }

    /** The tools the model may see: the ability is on, its permissions are granted (online: only with the switch). */
    fun exposed(c: PhoneChoices, granted: Set<PhonePerm>, online: Boolean = false): List<PhoneTool> =
        PhoneTools.ALL.filter { blocker(it, c, granted, online) == null }

    fun exposedSpecs(c: PhoneChoices, granted: Set<PhonePerm>, online: Boolean = false): List<ToolSpec> = exposed(c, granted, online).map { it.spec }

    /** Ability status for its card. */
    enum class Status { OFF, NEEDS_PERMISSION, READY }
    fun status(a: Ability, c: PhoneChoices, granted: Set<PhonePerm>): Status = when {
        !c.on(a) -> Status.OFF
        !granted.containsAll(a.perms) -> Status.NEEDS_PERMISSION
        else -> Status.READY
    }
    fun missing(a: Ability, granted: Set<PhonePerm>): List<PhonePerm> = a.perms.filter { it !in granted }
}

// ------------------------------------------------------------------------------------------------ approvals

object PhoneApproval {
    fun classify(call: ToolCall): Risk {
        val t = PhoneTools.get(call.name) ?: return Risk(true, "unknown tool")
        val why = when (t.name) {
            PhoneTools.SMS -> "opens Messages with a text to send"
            PhoneTools.DIAL -> "opens the Phone app to call"
            PhoneTools.SCREEN_READ -> "reads the screen"
            PhoneTools.SCREEN_ACT -> "controls the screen: " + call.str("action")
            PhoneTools.CAL_ADD -> "adds a calendar event"
            PhoneTools.CAL_EDIT -> "changes a calendar event"
            PhoneTools.READ_NOTIFS -> "reads notifications"
            PhoneTools.CLIP_READ -> "reads the clipboard"
            PhoneTools.LOCATION -> "reads your location"
            else -> ""
        }
        return Risk(t.sensitive, why, always = t.alwaysAsk)
    }
}

// ------------------------------------------------------------------------------------------------ validation

object PhoneTime {
    val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private val DIGITS = mapOf('۰' to '0', '۱' to '1', '۲' to '2', '۳' to '3', '۴' to '4', '۵' to '5', '۶' to '6', '۷' to '7', '۸' to '8', '۹' to '9',
        '٠' to '0', '١' to '1', '٢' to '2', '٣' to '3', '٤' to '4', '٥' to '5', '٦' to '6', '٧' to '7', '٨' to '8', '٩' to '9')

    fun latin(s: String): String = buildString { for (c in s) append(DIGITS[c] ?: c) }

    /** "YYYY-MM-DD HH:MM", "YYYY-MM-DDTHH:MM[:SS]" or (dateOnly allowed) "YYYY-MM-DD" → the start of that minute/day. */
    fun parse(s: String, dateOnlyOk: Boolean = true): LocalDateTime? {
        val t = latin(s.trim()).replace('T', ' ').replace('/', '-')
        if (t.isEmpty()) return null
        if (t.length >= 16) runCatching { return LocalDateTime.parse(t.take(16), DATE_TIME) }
        if (dateOnlyOk && t.length == 10) runCatching { return LocalDate.parse(t, DATE).atStartOfDay() }
        return null
    }
}

object PhoneNumbers {
    private val ALLOWED = Regex("^\\+?[0-9 ()\\-.]+$")
    /** A dialable number: digits (Persian digits ok), optional leading +, spaces/dashes/brackets; 3-15 digits; no * or # (USSD). */
    fun clean(s: String): String? {
        val t = PhoneTime.latin(s.trim())
        if (!ALLOWED.matches(t)) return null
        val digits = t.count { it.isDigit() }
        if (digits < 3 || digits > 15) return null
        return (if (t.startsWith("+")) "+" else "") + t.filter { it.isDigit() }
    }
}

object SettingsPages {
    /** page key → Android settings action. */
    val ACTIONS = linkedMapOf(
        "main" to "android.settings.SETTINGS",
        "wifi" to "android.settings.WIFI_SETTINGS",
        "bluetooth" to "android.settings.BLUETOOTH_SETTINGS",
        "network" to "android.settings.WIRELESS_SETTINGS",
        "battery" to "android.intent.action.POWER_USAGE_SUMMARY",
        "display" to "android.settings.DISPLAY_SETTINGS",
        "sound" to "android.settings.SOUND_SETTINGS",
        "dnd" to "android.settings.ZEN_MODE_SETTINGS",
        "notifications" to "android.settings.NOTIFICATION_SETTINGS",
        "apps" to "android.settings.APPLICATION_SETTINGS",
        "app_details" to "android.settings.APPLICATION_DETAILS_SETTINGS",
        "location" to "android.settings.LOCATION_SOURCE_SETTINGS",
        "storage" to "android.settings.INTERNAL_STORAGE_SETTINGS",
        "date" to "android.settings.DATE_SETTINGS",
        "accessibility" to "android.settings.ACCESSIBILITY_SETTINGS",
        "security" to "android.settings.SECURITY_SETTINGS",
    )
    val KEYS: List<String> get() = ACTIONS.keys.toList()
}

object PhoneArgs {
    private val PKG = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    val DAYS = listOf("sun", "mon", "tue", "wed", "thu", "fri", "sat") // index + 1 = java.util.Calendar day
    private val DAY_ALIASES = mapOf("sunday" to "sun", "monday" to "mon", "tuesday" to "tue", "wednesday" to "wed", "thursday" to "thu",
        "friday" to "fri", "saturday" to "sat", "یکشنبه" to "sun", "دوشنبه" to "mon", "سه‌شنبه" to "tue", "سه شنبه" to "tue",
        "چهارشنبه" to "wed", "پنجشنبه" to "thu", "پنج‌شنبه" to "thu", "جمعه" to "fri", "شنبه" to "sat")
    val STREAMS = listOf("media", "ring", "alarm", "notification")
    val MEDIA_ACTIONS = listOf("play_pause", "play", "pause", "next", "previous", "stop")
    val MEDIA_KINDS = listOf("image", "video", "audio", "any")
    val SCREEN_ACTIONS = listOf("tap", "long_tap", "scroll", "type", "back", "home", "recents")
    val DIRECTIONS = listOf("up", "down", "left", "right")
    const val MAX_SPAN_DAYS = 366L

    fun validPackage(s: String) = PKG.matches(s.trim()) && s.length <= 150
    fun validUrl(s: String) = Regex("^https?://[^\\s/$.?#][^\\s]*$", RegexOption.IGNORE_CASE).matches(s.trim()) && s.length <= 4000

    /** "sat,sun" / "Saturday, Sunday" / Persian names → Calendar day numbers (1 = Sunday); null when one is unknown. */
    fun days(s: String): List<Int>? {
        if (s.isBlank()) return emptyList()
        val out = ArrayList<Int>()
        for (raw in s.split(',', '،', ';')) {
            val k = raw.trim().lowercase()
            if (k.isEmpty()) continue
            val key = DAY_ALIASES[k] ?: k.take(3).takeIf { it in DAYS } ?: return null
            val n = DAYS.indexOf(key) + 1
            if (n !in out) out += n
        }
        return out
    }

    private fun has(c: ToolCall, k: String) = c.args.has(k) && !c.args.isNull(k) && c.str(k).isNotBlank()
    private fun intArg(c: ToolCall, k: String): Int? = c.args.opt(k)?.toString()?.trim()?.let { PhoneTime.latin(it) }?.toDoubleOrNull()?.toInt()
    private fun need(c: ToolCall, k: String, max: Int): String? = when {
        !has(c, k) -> "'$k' is required"
        c.str(k).length > max -> "'$k' is too long (max $max characters)"
        else -> null
    }
    private fun opt(c: ToolCall, k: String, max: Int): String? = if (has(c, k) && c.str(k).length > max) "'$k' is too long (max $max characters)" else null
    private fun range(c: ToolCall, k: String, lo: Int, hi: Int, required: Boolean = false): String? {
        if (!has(c, k)) return if (required) "'$k' is required" else null
        val v = intArg(c, k) ?: return "'$k' must be a number"
        return if (v < lo || v > hi) "'$k' must be $lo-$hi" else null
    }
    private fun oneOf(c: ToolCall, k: String, values: List<String>, required: Boolean): String? {
        if (!has(c, k)) return if (required) "'$k' is required (one of ${values.joinToString(", ")})" else null
        return if (c.str(k).trim().lowercase() !in values) "'$k' must be one of ${values.joinToString(", ")}" else null
    }
    private fun dt(c: ToolCall, k: String, required: Boolean, dateOnlyOk: Boolean = true): String? {
        if (!has(c, k)) return if (required) "'$k' is required (YYYY-MM-DD HH:MM)" else null
        return if (PhoneTime.parse(c.str(k), dateOnlyOk) == null) "'$k' must look like 2026-01-31 14:30" else null
    }

    /** Null when the arguments are fine; otherwise an English error for the model. [now] = the phone's local time. */
    fun validate(c: ToolCall, now: LocalDateTime = LocalDateTime.now()): String? {
        val err: String? = when (c.name) {
            PhoneTools.NOTIFY -> need(c, "title", 120) ?: need(c, "text", 2000)
            PhoneTools.READ_NOTIFS -> range(c, "limit", 1, 50) ?: c.str("app").takeIf { it.isNotBlank() && !validPackage(it) }?.let { "'app' must be a package name like com.whatsapp" }
            PhoneTools.SET_ALARM -> range(c, "hour", 0, 23, true) ?: range(c, "minute", 0, 59, true) ?: opt(c, "label", 80)
                ?: if (days(c.str("days")) == null) "'days' must be like sat,sun,mon" else null
            PhoneTools.SET_TIMER -> range(c, "seconds", 1, 86_400, true) ?: opt(c, "label", 80)
            PhoneTools.SET_REMINDER -> need(c, "text", 500) ?: reminderTime(c, now).second
            PhoneTools.LIST_REMINDERS, PhoneTools.CAL_LIST, PhoneTools.CLIP_READ, PhoneTools.DEVICE_STATUS, PhoneTools.TAKE_PHOTO -> null
            PhoneTools.CANCEL_REMINDER -> need(c, "id", 64)
            PhoneTools.CAL_EVENTS -> dt(c, "from", false) ?: dt(c, "to", false) ?: range(c, "limit", 1, 100) ?: opt(c, "query", 100) ?: run {
                val (f, t) = eventsRange(c, now)
                when { !t.isAfter(f) -> "'to' must be after 'from'"; java.time.Duration.between(f, t).toDays() > MAX_SPAN_DAYS -> "range too long (max $MAX_SPAN_DAYS days)"; else -> null }
            }
            PhoneTools.CAL_ADD -> need(c, "title", 300) ?: dt(c, "start", true, dateOnlyOk = c.bool("all_day")) ?: dt(c, "end", false, c.bool("all_day"))
                ?: opt(c, "location", 300) ?: opt(c, "description", 4000) ?: range(c, "calendar_id", 1, Int.MAX_VALUE) ?: endAfterStart(c)
            PhoneTools.CAL_EDIT -> range(c, "event_id", 1, Int.MAX_VALUE, true) ?: opt(c, "title", 300) ?: dt(c, "start", false, false) ?: dt(c, "end", false, false)
                ?: opt(c, "location", 300) ?: opt(c, "description", 4000)
                ?: if (listOf("title", "start", "end", "location", "description").none { has(c, it) }) "give at least one field to change" else null
            PhoneTools.FIND_CONTACT -> need(c, "name", 60) ?: range(c, "limit", 1, 20)
            PhoneTools.SMS -> (if (!has(c, "to")) "'to' is required" else if (PhoneNumbers.clean(c.str("to")) == null) "'to' must be a phone number (digits, optional +; no * or #)" else null)
                ?: need(c, "text", 2000)
            PhoneTools.DIAL -> if (!has(c, "number")) "'number' is required" else if (PhoneNumbers.clean(c.str("number")) == null) "'number' must be a phone number (digits, optional +; no * or #)" else null
            PhoneTools.CLIP_WRITE -> need(c, "text", 20_000)
            PhoneTools.SHARE -> if (!has(c, "text") && !has(c, "path")) "give 'text' or 'path'" else opt(c, "text", 20_000) ?: opt(c, "path", 1000)
            PhoneTools.OPEN_URL -> if (!has(c, "url")) "'url' is required" else if (!validUrl(c.str("url"))) "'url' must be an http(s) link" else null
            PhoneTools.OPEN_APP -> when {
                !has(c, "package") && !has(c, "name") -> "give 'package' or 'name'"
                has(c, "package") && !validPackage(c.str("package")) -> "'package' must look like com.example.app"
                else -> opt(c, "name", 80)
            }
            PhoneTools.OPEN_SETTINGS -> oneOf(c, "page", SettingsPages.KEYS, true)
                ?: if (c.str("page").trim().lowercase() == "app_details" && !validPackage(c.str("package"))) "'package' is required for app_details" else null
            PhoneTools.SET_VOLUME -> oneOf(c, "stream", STREAMS, true) ?: range(c, "level", 0, 100, true)
            PhoneTools.SET_BRIGHTNESS -> if (!has(c, "level") && !c.bool("auto")) "give 'level' (0-100) or auto=true" else range(c, "level", 0, 100)
            PhoneTools.FLASHLIGHT -> if (!c.args.has("on")) "'on' is required (true or false)" else if (c.args.opt("on")?.toString()?.trim()?.lowercase() !in setOf("true", "false", "1", "0", "yes", "no")) "'on' must be true or false" else null
            PhoneTools.MEDIA_SEARCH -> oneOf(c, "kind", MEDIA_KINDS, false) ?: opt(c, "name", 100) ?: dt(c, "after", false) ?: dt(c, "before", false)
                ?: range(c, "min_size_kb", 0, 100_000_000) ?: range(c, "limit", 1, 100)
            PhoneTools.MEDIA_CONTROL -> oneOf(c, "action", MEDIA_ACTIONS, true)
            PhoneTools.LOCATION -> null
            PhoneTools.SPEAK -> need(c, "text", 3000) ?: oneOf(c, "lang", listOf("fa", "en"), false)
            PhoneTools.VIBRATE -> range(c, "ms", 50, 3000)
            PhoneTools.SCREEN_READ -> range(c, "max_nodes", 1, 300)
            PhoneTools.SCREEN_ACT -> screenAct(c)
            else -> "unknown phone tool"
        }
        return err?.let { "Error: ${c.name}: $it." }
    }

    private fun endAfterStart(c: ToolCall): String? {
        if (!has(c, "end")) return null
        val s = PhoneTime.parse(c.str("start")) ?: return null
        val e = PhoneTime.parse(c.str("end")) ?: return null
        return when { e.isBefore(s) -> "'end' must be after 'start'"; java.time.Duration.between(s, e).toDays() > 31 -> "event longer than 31 days"; else -> null }
    }

    private fun screenAct(c: ToolCall): String? {
        oneOf(c, "action", SCREEN_ACTIONS, true)?.let { return it }
        val a = c.str("action").trim().lowercase()
        val target = has(c, "node") || has(c, "target") || (has(c, "x") && has(c, "y"))
        return when (a) {
            "tap", "long_tap" -> if (!target) "give 'node', 'target' or both 'x' and 'y'" else range(c, "node", 0, 10_000) ?: range(c, "x", 0, 20_000) ?: range(c, "y", 0, 20_000)
            "scroll" -> oneOf(c, "direction", DIRECTIONS, true)
            "type" -> need(c, "text", 2000) ?: range(c, "node", 0, 10_000)
            else -> null
        }
    }

    /** The reminder's time (phone local) or an error. In the past / more than a year ahead are errors. */
    fun reminderTime(c: ToolCall, now: LocalDateTime): Pair<LocalDateTime?, String?> {
        val hasAt = has(c, "at"); val hasIn = has(c, "in_minutes")
        if (hasAt == hasIn) return null to "give exactly one of 'at' (YYYY-MM-DD HH:MM) or 'in_minutes'"
        val t = if (hasIn) {
            val m = intArg(c, "in_minutes") ?: return null to "'in_minutes' must be a number"
            if (m < 1 || m > 525_600) return null to "'in_minutes' must be 1-525600"
            now.plusMinutes(m.toLong())
        } else PhoneTime.parse(c.str("at"), dateOnlyOk = false) ?: return null to "'at' must look like 2026-01-31 14:30"
        return when {
            !t.isAfter(now) -> null to "that time is in the past (now ${now.format(PhoneTime.DATE_TIME)})"
            t.isAfter(now.plusDays(366)) -> null to "more than a year ahead"
            else -> t to null
        }
    }

    /** [from, to) for calendar_events (default: today 00:00 … +7 days). */
    fun eventsRange(c: ToolCall, now: LocalDateTime): Pair<LocalDateTime, LocalDateTime> {
        val f = PhoneTime.parse(c.str("from")) ?: now.toLocalDate().atStartOfDay()
        val toRaw = c.str("to")
        val t = PhoneTime.parse(toRaw)?.let { if (PhoneTime.latin(toRaw.trim()).length <= 10) it.plusDays(1) else it } ?: f.plusDays(7)
        return f to t
    }
}

// ------------------------------------------------------------------------------------------------ screen control

/** Apps the screen control never reads or touches: banking/payment, wallets, password managers, authenticators, Armanx. */
object ScreenGuard {
    const val SELF = "com.ayar.agent"
    val BUILT_IN = setOf(
        SELF, // never approve its own requests or change its own settings
        "com.android.permissioncontroller", "com.google.android.permissioncontroller", "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.x8bit.bitwarden", "com.agilebits.onepassword", "com.lastpass.lpandroid", "keepass2android.keepass2android", "com.kunzisoft.keepass.free",
        "com.kunzisoft.keepass.libre", "com.dashlane", "com.google.android.apps.authenticator2", "com.azure.authenticator", "com.authy.authy",
        "com.paypal.android.p2pmobile", "com.google.android.apps.walletnfcrel", "com.samsung.android.spay", "com.wallet.crypto.trustapp", "io.metamask",
        "com.asanpardakht.android", "com.samanpr.blu", "ir.nobitex", "com.wallex.app",
    )
    /** Words in a package name or app label that mark a bank / payment / wallet / password app (Persian labels too). */
    val KEYWORDS = listOf("bank", "pay", "wallet", "mellat", "melli", "saderat", "tejarat", "sepah", "pasargad", "saman", "parsian", "refah",
        "maskan", "keshavarzi", "ayandeh", "sadad", "pardakht", "shaparak", "nobitex", "wallex", "crypto", "password", "passwd", "keepass",
        "bitwarden", "1password", "lastpass", "dashlane", "authenticator", "otp", "بانک", "پرداخت", "کیف پول", "رمز", "همراه بانک")

    /** Why [pkg] (label [label]) is blocked, or null when the screen control may act there. */
    fun blocked(pkg: String?, label: String? = null, userExcluded: Set<String> = emptySet()): String? {
        val p = pkg?.trim()?.lowercase().orEmpty()
        if (p.isEmpty()) return "unknown app"
        if (p in BUILT_IN || p in userExcluded.map { it.lowercase() }) return "excluded app ($p)"
        val l = label?.lowercase().orEmpty()
        KEYWORDS.firstOrNull { k -> p.contains(k) || (l.isNotBlank() && l.contains(k)) }?.let { return "protected app ($p: $it)" }
        return null
    }
}

/** A node of the screen tree in a form the tests can build (the service fills it from AccessibilityNodeInfo). */
data class ScreenNode(
    val id: Int, val depth: Int, val cls: String, val text: String?, val desc: String?, val viewId: String?,
    val clickable: Boolean = false, val editable: Boolean = false, val scrollable: Boolean = false, val password: Boolean = false,
    val focused: Boolean = false, val checked: Boolean? = null, val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0,
)

object ScreenText {
    const val PASSWORD = "[password field — hidden]"

    /** The screen as numbered lines for the model; password fields never show their text, empty layout nodes are skipped. */
    fun render(pkg: String, nodes: List<ScreenNode>, max: Int = 120): String {
        val lines = ArrayList<String>()
        for (n in nodes) {
            val label = when {
                n.password -> PASSWORD
                else -> listOfNotNull(n.text?.takeIf { it.isNotBlank() }, n.desc?.takeIf { it.isNotBlank() && it != n.text }).joinToString(" | ")
            }
            if (label.isBlank() && !n.clickable && !n.editable && !n.scrollable) continue
            val flags = buildList {
                if (n.clickable) add("tap"); if (n.editable) add("edit"); if (n.scrollable) add("scroll")
                if (n.focused) add("focused"); n.checked?.let { add(if (it) "on" else "off") }
            }
            lines += "  ".repeat(n.depth.coerceAtMost(6)) + "[${n.id}] ${n.cls.substringAfterLast('.')}" +
                (if (label.isNotBlank()) " \"" + label.replace('\n', ' ').take(160) + "\"" else "") +
                (if (flags.isNotEmpty()) " (" + flags.joinToString(",") + ")" else "") + " @${(n.left + n.right) / 2},${(n.top + n.bottom) / 2}"
            if (lines.size >= max) { lines += "…(more nodes cut)"; break }
        }
        return "app: $pkg\n" + if (lines.isEmpty()) "(nothing readable on screen)" else lines.joinToString("\n")
    }

    /** The node to act on: by number, else the best text match (exact > starts with > contains), never a password field. */
    fun find(nodes: List<ScreenNode>, node: Int?, target: String?): ScreenNode? {
        if (node != null) return nodes.firstOrNull { it.id == node }
        val t = target?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        fun label(n: ScreenNode) = (n.text ?: n.desc ?: "").trim().lowercase()
        val cands = nodes.filter { !it.password && label(it).isNotEmpty() }
        return cands.firstOrNull { label(it) == t } ?: cands.firstOrNull { label(it).startsWith(t) } ?: cands.firstOrNull { label(it).contains(t) }
    }
}

// ------------------------------------------------------------------------------------------------ notifications

data class SeenNotification(val pkg: String, val app: String, val title: String, val text: String, val time: Long)

object NotifFilter {
    const val MAX_KEEP = 100
    /** Whether a posted notification may be kept for read_notifications: ability on, app chosen, never Armanx's own. */
    fun keep(pkg: String, c: PhoneChoices): Boolean = c.on(Ability.NOTIF_READ) && pkg != ScreenGuard.SELF && pkg in c.notifApps

    fun add(buf: MutableList<SeenNotification>, n: SeenNotification) {
        val m = n.copy(title = n.title.take(200), text = n.text.take(600))
        buf.removeAll { it.pkg == m.pkg && it.title == m.title && it.text == m.text }
        buf.add(0, m)
        while (buf.size > MAX_KEEP) buf.removeAt(buf.size - 1)
    }

    fun select(buf: List<SeenNotification>, c: PhoneChoices, app: String?, limit: Int): List<SeenNotification> =
        buf.filter { it.pkg in c.notifApps && (app.isNullOrBlank() || it.pkg == app) }.take(limit.coerceIn(1, 50))
}

// ------------------------------------------------------------------------------------------------ reminders

data class Reminder(val id: String, val text: String, val at: Long, val created: Long) {
    fun json(): org.json.JSONObject = org.json.JSONObject().put("id", id).put("text", text).put("at", at).put("created", created)
    companion object { fun from(o: org.json.JSONObject) = Reminder(o.optString("id"), o.optString("text"), o.optLong("at"), o.optLong("created")) }
}

/** Armanx's own reminders (pure list operations; the store keeps them in filesDir/reminders.json). */
object ReminderBook {
    const val MAX = 200
    fun add(list: List<Reminder>, r: Reminder): List<Reminder> = (list.filter { it.id != r.id } + r).sortedBy { it.at }.takeLast(MAX)
    fun cancel(list: List<Reminder>, id: String): Pair<List<Reminder>, Boolean> { val out = list.filter { it.id != id }; return out to (out.size != list.size) }
    fun pending(list: List<Reminder>, now: Long): List<Reminder> = list.filter { it.at > now }.sortedBy { it.at }
    fun due(list: List<Reminder>, now: Long): List<Reminder> = list.filter { it.at <= now }
    fun newId(now: Long, list: List<Reminder>): String { var n = 1; while (list.any { it.id == "r$n" }) n++; return "r$n" }
    fun toJson(list: List<Reminder>): String = org.json.JSONArray().also { a -> list.forEach { a.put(it.json()) } }.toString()
    fun fromJson(s: String?): List<Reminder> = runCatching {
        val a = org.json.JSONArray(s ?: "[]"); (0 until a.length()).map { Reminder.from(a.getJSONObject(it)) }.filter { it.id.isNotBlank() }
    }.getOrDefault(emptyList())
}

// ------------------------------------------------------------------------------------------------ redaction

/**
 * 3.3: personal data out of run logs and crash reports (on by default; «پنهان کردن اطلاعات شخصی در گزارش‌ها»):
 * phone numbers, e-mail addresses, message / clipboard / typed text in phone-tool arguments, and the whole result of
 * tools that return personal data (contacts, notifications, clipboard, screen, location, calendar). Names and numbers
 * a phone tool saw are remembered for this process and masked wherever they show up later.
 */
object PersonalRedactor {
    const val PHONE = "‹phone›"; const val EMAIL = "‹email›"; const val NAME = "‹name›"; const val TEXT = "‹text›"
    @Volatile var enabled: Boolean = true
    private val known = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    private const val D = "[0-9۰-۹٠-٩]"
    /** +98 912 345 6789, 0912-345-6789, 00989123456789, (021) 8888 7777, 09123456789 … */
    private val PHONE_RE = Regex("(?<![0-9۰-۹٠-٩A-Za-z_/.:])(?:\\+|[0۰٠]{1,2}|[(][0۰٠])$D?[0-9۰-۹٠-٩ ()\\-.]{6,20}$D(?![0-9۰-۹٠-٩A-Za-z_])")
    private val EMAIL_RE = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val DATE_LIKE = Regex("^[0-9۰-۹]{4}[-/.][0-9۰-۹]{1,2}[-/.][0-9۰-۹]{1,2}")

    fun remember(value: String?) {
        val v = value?.trim() ?: return
        if (v.length < 3) return
        known += v
        if (known.size > 500) synchronized(known) { known.remove(known.first()) }
    }
    fun forgetAll() = known.clear()

    fun text(s: String): String {
        if (!enabled || s.isEmpty()) return s
        var t = s
        synchronized(known) { known.sortedByDescending { it.length }.forEach { k -> if (t.contains(k)) t = t.replace(k, if (PhoneNumbers.clean(k) != null) PHONE else NAME) } }
        t = EMAIL_RE.replace(t, EMAIL)
        t = PHONE_RE.replace(t) { m ->
            val v = m.value.trim()
            val digits = v.count { it.isDigit() }
            if (digits < 7 || digits > 15 || DATE_LIKE.containsMatchIn(PhoneTime.latin(v.trimStart('('))) ) m.value else PHONE
        }
        return t
    }

    /** A phone tool's arguments (JSON text) with the personal fields masked. */
    fun args(tool: String?, argsText: String): String {
        if (!enabled || argsText.isBlank()) return argsText
        val t = tool?.let { PhoneTools.get(it) } ?: return text(argsText)
        if (t.personalArgs.isEmpty()) return text(argsText)
        val o = runCatching { org.json.JSONObject(argsText) }.getOrNull() ?: return TEXT
        for (k in t.personalArgs) if (o.has(k)) o.put(k, if (k == "to" || k == "number") PHONE else if (k == "name") NAME else TEXT)
        val json = runCatching { o.toString(1) }.getOrDefault(o.toString()).replace("\\u2039", "‹").replace("\\u203a", "›") // some org.json builds escape ‹ ›
        return text(json)
    }

    fun result(tool: String?, result: String): String {
        if (!enabled || result.isBlank()) return result
        val t = tool?.let { PhoneTools.get(it) }
        if (t != null && t.personalResult && !result.startsWith("Error") && !result.startsWith("Refused") && !result.startsWith("Denied"))
            return "‹${result.length} chars of personal data hidden›"
        return text(result)
    }

    private val TOOL_IN_LINE = Regex("\\b(" + PhoneTools.ALL.filter { it.personalArgs.isNotEmpty() }.joinToString("|") { Regex.escape(it.name) } + ")\\b\\s*(\\{[\\s\\S]*)$")

    /** A run-log line: arguments of personal phone tools are cut, then numbers / e-mails masked. */
    fun logLine(line: String): String {
        if (!enabled) return line
        val m = TOOL_IN_LINE.find(line)
        val cut = if (m != null) line.substring(0, m.range.first) + m.groupValues[1] + " ‹arguments hidden›" else line
        return text(cut)
    }
}

// ------------------------------------------------------------------------------------------------ prompt

object PhonePrompt {
    /** Compact exact schema of a tool: name {"param": type*, …} — * = required. */
    fun signature(s: ToolSpec): String = s.name + " {" + s.params.joinToString(", ") { "\"${it.name}\": ${it.type}" + (if (it.required) "*" else "") } + "}"

    /** The system-prompt block for the phone tools the model has (empty when none). [now] = phone local time text. */
    fun block(tools: List<ToolSpec>, now: String, online: Boolean = false): String {
        val phone = tools.filter { PhoneTools.isPhone(it.name) }
        if (phone.isEmpty()) return ""
        val byAbility = phone.groupBy { PhoneTools.get(it.name)!!.ability }
        return buildString {
            append("\n\nPHONE ABILITIES (the user turned these on; they act on the user's real Android phone").append(if (online) ", through `armanx-phone`" else "").append("):\n")
            for ((a, list) in byAbility.toSortedMap(compareBy { it.ordinal })) {
                append("- ").append(a.key).append(": ")
                append(list.joinToString("; ") { signature(it) + " — " + it.desc }).append('\n')
            }
            append("Phone local time now: ").append(now).append(". Use it for alarms, reminders and calendar times.\n")
            append("Rules: use phone tools only when the task needs them. ")
            if (byAbility.containsKey(Ability.COMMS)) append("compose_sms and dial only OPEN the app with the number/text filled in — the user decides to send or call; never say a message was sent or a call made. ")
            if (byAbility.containsKey(Ability.SCREEN)) append("Screen control: screen_read first, then one screen_act at a time; banking, payment and password apps are blocked; never type passwords. ")
            append("Never read out or store personal data (numbers, messages, location) unless the task asks for it. ")
            append("If a phone tool says a permission or the ability is off, tell the user, in the language they wrote in, to turn it on in Settings → Advanced → Phone abilities («توانایی‌های گوشی»).")
        }
    }

    /** AGENTS.md section for online OpenCode models (only with «اجازه به مدل آنلاین»). */
    fun agentsSection(tools: List<ToolSpec>): String {
        if (tools.isEmpty()) return ""
        return buildString {
            append("\n## Phone abilities (Armanx, allowed by the user for online models)\n\n")
            append("Run `armanx-phone list` to see the enabled tools with their JSON schemas, and `armanx-phone call <tool> '<json args>'` to use one,\n")
            append("e.g. `armanx-phone call device_status '{}'`. Some calls wait for the user's approval on the phone. compose_sms / dial only open the app\n")
            append("with the text filled in; the user presses send / call. Use them only when the user's task needs them.\n\n")
            for (t in tools) append("- `").append(signature(t)).append("` — ").append(t.desc).append('\n')
        }
    }
}
