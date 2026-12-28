package com.ayar.agent.auto

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * 4.6 «کارهای زمان‌بندی‌شده / Scheduled jobs», built on the 2.x automations ([AutoTask], [Schedule], AlarmManager).
 * Everything here is pure and unit-tested (JobsTest): plain-words schedule parsing (Persian + English), the plain
 * Persian/English description of a schedule, the permission policy of a running job, the runtime/approval clock, the
 * daily cap, the request a chat model writes through the MCP tool, and the one-tap templates.
 */

/** What a job may do without asking (chosen on the confirmation card / form). */
object JobPerms {
    const val READ = "read"
    const val EDIT = "edit"
    const val BASH = "bash"
    const val WEB = "web"
    const val TOOLS = "tools"
    /** Legacy (≤ 4.5) automations that were saved with «answer permissions automatically». */
    const val ALL = "*"
    val KINDS = listOf(READ, EDIT, BASH, WEB, TOOLS)

    /** The kind an OpenCode permission request belongs to (null = unknown → always asks). */
    fun kindOf(action: String): String? {
        val a = action.lowercase()
        return when {
            a == "bash" || a == "shell" -> BASH
            a in setOf("read", "list", "glob", "grep", "lsp", "codesearch") -> READ
            a in setOf("edit", "write", "patch", "multiedit", "todowrite") -> EDIT
            a in setOf("webfetch", "websearch", "fetch") -> WEB
            a.startsWith("armanx_") || a.startsWith("mcp") -> TOOLS
            else -> null
        }
    }

    fun clean(perms: Collection<String>): Set<String> = perms.map { it.trim().lowercase() }.filter { it in KINDS || it == ALL }.toSet()
}

enum class JobDecision { APPROVE, REJECT, ASK }

object JobPolicy {
    private val DELETE_ACTION = Regex("(^|_)(delete|remove|rm|unlink|trash)($|_)", RegexOption.IGNORE_CASE)

    /** A request that deletes something: a shell delete command, or a tool whose name says delete. */
    fun isDeletion(action: String, resources: List<String>): Boolean =
        com.ayar.agent.runtime.PrivateMode.isDeletion(action, resources) || DELETE_ACTION.containsMatchIn(action)

    /**
     * A running job never gets more than it was confirmed with: deletions are always declined, a kind the user allowed
     * on the card is approved once (never «always»), everything else waits for the user (notification).
     */
    fun decide(action: String, resources: List<String>, allow: Set<String>): JobDecision = when {
        isDeletion(action, resources) -> JobDecision.REJECT
        JobPerms.ALL in allow -> JobDecision.APPROVE
        JobPerms.kindOf(action)?.let { it in allow } == true -> JobDecision.APPROVE
        else -> JobDecision.ASK
    }
}

/**
 * Runtime of one run: time spent waiting for the user's approval does not count against [maxRunMs], but a single wait
 * longer than [approvalTimeoutMs] fails the run.
 */
class JobClock(private val maxRunMs: Long, private val approvalTimeoutMs: Long, start: Long) {
    enum class Expired { RUNTIME, APPROVAL }

    private var last = start
    private var active = 0L
    private var waitingSince: Long? = null

    fun tick(now: Long, waiting: Boolean): Expired? {
        if (waiting) {
            if (waitingSince == null) { active += (now - last).coerceAtLeast(0); waitingSince = now }
        } else {
            if (waitingSince == null) active += (now - last).coerceAtLeast(0)
            waitingSince = null
        }
        last = now
        val ws = waitingSince
        return when {
            ws != null && now - ws >= approvalTimeoutMs -> Expired.APPROVAL
            active >= maxRunMs -> Expired.RUNTIME
            else -> null
        }
    }

    val activeMs: Long get() = active
}

object JobCaps {
    const val DEFAULT_MAX_MINUTES = 10
    const val MAX_MAX_MINUTES = 120
    const val DEFAULT_DAILY_CAP = 12
    val DAILY_CAP_CHOICES = listOf(3, 6, 12, 24, 48)
    const val APPROVAL_TIMEOUT_MS = 30 * 60_000L

    /** Automatic runs started on [now]'s local day (manual «run now» and skipped runs do not count). */
    fun runsToday(history: List<RunRecord>, now: Long, zone: ZoneId): Int {
        val day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return history.count { !it.manual && it.status != RunStatus.SKIPPED && Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate() == day }
    }

    fun capReached(history: List<RunRecord>, now: Long, zone: ZoneId, cap: Int): Boolean = runsToday(history, now, zone) >= cap.coerceAtLeast(1)
}

/** Persian ↔ Latin digits. */
object Digits {
    fun latin(s: String): String = buildString(s.length) {
        for (c in s) append(when (c) { in '۰'..'۹' -> '0' + (c - '۰'); in '٠'..'٩' -> '0' + (c - '٠'); else -> c })
    }
    fun persian(s: String): String = buildString(s.length) { for (c in s) append(if (c in '0'..'9') '۰' + (c - '0') else c) }
}

/** Plain-words schedule → [Schedule]. Handles the usual Persian and English phrasings; null when it cannot tell. */
object PhraseParser {
    // longest names first so «شنبه» does not swallow «یکشنبه»
    private val FA_DAYS = listOf(
        "سه‌شنبه" to DayOfWeek.TUESDAY, "سه شنبه" to DayOfWeek.TUESDAY, "سهشنبه" to DayOfWeek.TUESDAY,
        "چهارشنبه" to DayOfWeek.WEDNESDAY, "چهار شنبه" to DayOfWeek.WEDNESDAY,
        "پنجشنبه" to DayOfWeek.THURSDAY, "پنج‌شنبه" to DayOfWeek.THURSDAY, "پنج شنبه" to DayOfWeek.THURSDAY,
        "یکشنبه" to DayOfWeek.SUNDAY, "یک‌شنبه" to DayOfWeek.SUNDAY, "یک شنبه" to DayOfWeek.SUNDAY,
        "دوشنبه" to DayOfWeek.MONDAY, "دو‌شنبه" to DayOfWeek.MONDAY, "دو شنبه" to DayOfWeek.MONDAY,
        "جمعه" to DayOfWeek.FRIDAY, "شنبه" to DayOfWeek.SATURDAY,
    )
    private val EN_DAYS = listOf(
        "monday" to DayOfWeek.MONDAY, "tuesday" to DayOfWeek.TUESDAY, "wednesday" to DayOfWeek.WEDNESDAY,
        "thursday" to DayOfWeek.THURSDAY, "friday" to DayOfWeek.FRIDAY, "saturday" to DayOfWeek.SATURDAY, "sunday" to DayOfWeek.SUNDAY,
    )
    private val FA_NUM = mapOf("یک" to 1, "دو" to 2, "سه" to 3, "چهار" to 4, "پنج" to 5, "شش" to 6, "شیش" to 6, "هفت" to 7,
        "هشت" to 8, "نه" to 9, "ده" to 10, "یازده" to 11, "دوازده" to 12)

    private val EVERY_HOURS = Regex("""(?:هر|every)\s*(\d{1,3})?\s*(?:ساعت|(?:hours?|hrs?|h)\b)(?!\s*\d)""")
    private val EVERY_HOURS_FA_WORD = Regex("""هر\s+(یک|دو|سه|چهار|پنج|شش|شیش|هفت|هشت|نه|ده|یازده|دوازده)\s+ساعت(?!\s*\d)""")
    private val TIME_COLON = Regex("""(\d{1,2})\s*[:٫.]\s*(\d{2})""")
    private val TIME_FA = Regex("""ساعت\s*(\d{1,2})(?:\s*و\s*(نیم|ربع|(\d{1,2})\s*دقیقه))?""")
    private val TIME_FA_WORD = Regex("""ساعت\s*(یازده|دوازده|یک|دو|سه|چهار|پنج|شش|شیش|هفت|هشت|نه|ده)(?:\s*و\s*(نیم|ربع))?""")
    private val TIME_EN = Regex("""\b(?:at\s*)?(\d{1,2})\s*(am|pm|a\.m\.|p\.m\.)""")
    private val TIME_AT = Regex("""\bat\s*(\d{1,2})\b""")

    fun parse(raw: String, now: Long, zone: ZoneId): Schedule? {
        val s = Digits.latin(raw).lowercase().replace('\u200c', ' ').replace(Regex("\\s+"), " ").trim()
        if (s.isBlank()) return null
        // every N hours
        val eh = EVERY_HOURS_FA_WORD.find(s)?.let { FA_NUM[it.groupValues[1]] }
            ?: EVERY_HOURS.find(s)?.let { m -> m.groupValues[1].toIntOrNull() ?: if (!TIME_FA.containsMatchIn(s.substring(m.range.first))) 1 else null }
        if (eh != null && eh in 1..168) return Schedule.Interval(eh * 60, now)
        if (Regex("""\bhourly\b""").containsMatchIn(s)) return Schedule.Interval(60, now)

        val night = Regex("""شب|امشب|night|tonight|\bpm\b|p\.m\.""").containsMatchIn(s)
        val evening = Regex("""عصر|بعد ?از ?ظهر|بعدازظهر|غروب|evening|afternoon""").containsMatchIn(s)
        val morning = Regex("""صبح|بامداد|morning|\bam\b|a\.m\.""").containsMatchIn(s)
        val noon = Regex("""ظهر(?! ?از)|\bnoon\b""").containsMatchIn(s) && !evening
        val time = time(s, night, evening, morning, noon)

        val days = LinkedHashSet<DayOfWeek>()
        var rest = s
        for ((n, d) in FA_DAYS) if (rest.contains(n)) { days += d; rest = rest.replace(n, " ") }
        for ((n, d) in EN_DAYS) if (Regex("""\b${n}s?\b|\b${n.take(3)}\b""").containsMatchIn(s)) days += d
        val weekly = Regex("""هر هفته|هفتگی|هفته ای|weekly|every week""").containsMatchIn(s) ||
            (days.isNotEmpty() && Regex("""ها(?:\s|$|،)|هر |every|\b\w+days\b|\bon\b""").containsMatchIn(s))
        val daily = Regex("""هر روز|هر شب|هر صبح|هر ظهر|هر عصر|روزانه|شبانه|هرروز|هرشب|every day|every night|every morning|every evening|daily|nightly|each day""")
            .containsMatchIn(s)
        val defTime = time ?: when {
            night -> LocalTime.of(22, 0)
            evening -> LocalTime.of(18, 0)
            noon -> LocalTime.of(12, 0)
            morning -> LocalTime.of(8, 0)
            else -> null
        }
        if (days.isNotEmpty() && (weekly || !Regex("""فردا|tomorrow|امروز|today""").containsMatchIn(s))) {
            return defTime?.let { Schedule.Weekly(days, it) }
        }
        if (daily) return defTime?.let { Schedule.Daily(it) }
        if (weekly) return null // weekly without days
        val t = defTime ?: return null
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val date = when {
            Regex("""پس ?فردا|day after tomorrow""").containsMatchIn(s) -> today.plusDays(2)
            Regex("""فردا|tomorrow""").containsMatchIn(s) -> today.plusDays(1)
            else -> {
                val at = LocalDateTime.of(today, t).atZone(zone).toInstant().toEpochMilli()
                if (at > now) today else today.plusDays(1)
            }
        }
        return Schedule.Once(LocalDateTime.of(date, t))
    }

    private fun time(s: String, night: Boolean, evening: Boolean, morning: Boolean, noon: Boolean): LocalTime? {
        var h: Int; var m = 0
        val c = TIME_COLON.find(s)
        val fa = TIME_FA.find(s)
        val faw = TIME_FA_WORD.find(s)
        val en = TIME_EN.find(s)
        val at = TIME_AT.find(s)
        when {
            c != null -> { h = c.groupValues[1].toInt(); m = c.groupValues[2].toInt() }
            fa != null -> {
                h = fa.groupValues[1].toInt()
                m = when { fa.groupValues[2] == "نیم" -> 30; fa.groupValues[2] == "ربع" -> 15; else -> fa.groupValues[3].toIntOrNull() ?: 0 }
            }
            faw != null -> { h = FA_NUM[faw.groupValues[1]] ?: return null; m = when (faw.groupValues[2]) { "نیم" -> 30; "ربع" -> 15; else -> 0 } }
            en != null -> {
                h = en.groupValues[1].toInt()
                if (h > 12) return null
                return LocalTime.of(if (en.groupValues[2].startsWith("p")) (if (h == 12) 12 else h + 12) else (if (h == 12) 0 else h), 0)
            }
            at != null -> { h = at.groupValues[1].toInt() }
            else -> return null
        }
        if (h > 23 || m > 59) return null
        val explicit24 = h >= 13 || (c != null && c.groupValues[1].startsWith("0"))
        if (!explicit24 && h <= 12) {
            if (night) h = when { h == 12 -> 0; h <= 4 -> h; else -> h + 12 }       // «۱۱ شب» = 23, «۲ شب» = 2, «۱۲ شب» = 0
            else if (evening && h < 12) h += 12
            else if (morning && h == 12) h = 0
            else if (noon && h in 1..4) h += 12
        }
        return LocalTime.of(h % 24, m)
    }
}

/** The schedule in plain words (Persian digits in Persian). */
object SchedulePhrase {
    private val FA_DAY = mapOf(DayOfWeek.SATURDAY to "شنبه", DayOfWeek.SUNDAY to "یکشنبه", DayOfWeek.MONDAY to "دوشنبه",
        DayOfWeek.TUESDAY to "سه‌شنبه", DayOfWeek.WEDNESDAY to "چهارشنبه", DayOfWeek.THURSDAY to "پنجشنبه", DayOfWeek.FRIDAY to "جمعه")
    /** Iranian week order (Saturday first). */
    val WEEK = listOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY, DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)

    fun faTime(t: LocalTime): String = Digits.persian("%d:%02d".format(t.hour, t.minute))

    fun enTime(t: LocalTime): String = "%02d:%02d".format(t.hour, t.minute)

    fun describe(s: Schedule, fa: Boolean): String = if (fa) when (s) {
        is Schedule.Once -> "یک بار، " + Digits.persian(s.at.toLocalDate().toString().replace('-', '/')) + " ساعت " + faTime(s.at.toLocalTime())
        is Schedule.Daily -> (if (s.time.hour >= 19 || s.time.hour < 4) "هر شب" else "هر روز") + " ساعت " + faTime(s.time)
        is Schedule.Weekly -> WEEK.filter { it in s.days }.joinToString("، ") { FA_DAY.getValue(it) + "‌ها" } + " ساعت " + faTime(s.time)
        is Schedule.Interval -> if (s.minutes % 60 == 0) (if (s.minutes == 60) "هر ساعت" else "هر " + Digits.persian((s.minutes / 60).toString()) + " ساعت")
            else "هر " + Digits.persian(s.minutes.toString()) + " دقیقه"
    } else when (s) {
        is Schedule.Once -> "Once, " + s.at.toLocalDate() + " at " + enTime(s.at.toLocalTime())
        is Schedule.Daily -> "Every day at " + enTime(s.time)
        is Schedule.Weekly -> "Every " + WEEK.filter { it in s.days }.joinToString(", ") { it.name.lowercase().replaceFirstChar(Char::uppercase) } + " at " + enTime(s.time)
        is Schedule.Interval -> if (s.minutes % 60 == 0) (if (s.minutes == 60) "Every hour" else "Every ${s.minutes / 60} hours") else "Every ${s.minutes} minutes"
    }
}

/** A job waiting for the user's Confirm (from the chat model, a template, or plain words). */
data class JobDraft(
    val title: String,
    val prompt: String,
    val schedule: Schedule,
    val offline: Boolean = false,
    val allow: Set<String> = emptySet(),
    val maxMinutes: Int = JobCaps.DEFAULT_MAX_MINUTES,
    val source: String = "form",
) {
    fun toTask(id: String, now: Long): AutoTask = AutoTask(
        id = id, name = title, prompt = prompt, directory = "", modelKey = "", schedule = schedule,
        enabled = true, autoApprove = false, timeoutMinutes = maxMinutes.coerceIn(1, JobCaps.MAX_MAX_MINUTES), createdAt = now,
        offline = offline, allow = JobPerms.clean(allow) - JobPerms.ALL, source = source,
    )
}

/** A request file written by the MCP tool (`schedule_create` / `schedule_delete`). */
sealed class JobRequest {
    abstract val requestId: String
    data class Create(override val requestId: String, val draft: JobDraft) : JobRequest()
    data class Delete(override val requestId: String, val jobId: String) : JobRequest()
    data class Invalid(override val requestId: String, val reason: String) : JobRequest()

    companion object {
        private val DAY = mapOf("mon" to DayOfWeek.MONDAY, "tue" to DayOfWeek.TUESDAY, "wed" to DayOfWeek.WEDNESDAY,
            "thu" to DayOfWeek.THURSDAY, "fri" to DayOfWeek.FRIDAY, "sat" to DayOfWeek.SATURDAY, "sun" to DayOfWeek.SUNDAY)

        fun parse(json: String, now: Long, zone: ZoneId): JobRequest {
            val o = try { JSONObject(json) } catch (_: Exception) { return Invalid("", "bad-json") }
            val rid = o.optString("request")
            return when (o.optString("op", "create")) {
                "delete" -> o.optString("id").takeIf { it.isNotBlank() }?.let { Delete(rid, it) } ?: Invalid(rid, "no-id")
                "create" -> {
                    val title = o.optString("title").trim().take(80)
                    val prompt = o.optString("prompt").trim().take(4000)
                    if (title.isBlank() || prompt.isBlank()) return Invalid(rid, "no-title-or-prompt")
                    val sch = o.optJSONObject("schedule")?.let { structured(it, now, zone) }
                        ?: o.optString("when").takeIf { it.isNotBlank() }?.let { PhraseParser.parse(it, now, zone) }
                        ?: return Invalid(rid, "no-schedule")
                    val perms = o.optJSONArray("permissions")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                    Create(rid, JobDraft(title, prompt, sch, o.optString("mode") == "offline", JobPerms.clean(perms) - JobPerms.ALL,
                        o.optInt("max_minutes", JobCaps.DEFAULT_MAX_MINUTES).coerceIn(1, JobCaps.MAX_MAX_MINUTES), "chat"))
                }
                else -> Invalid(rid, "unknown-op")
            }
        }

        fun structured(o: JSONObject, now: Long, zone: ZoneId): Schedule? { return try {
            val t = o.optString("time").takeIf { it.isNotBlank() }?.let { LocalTime.parse(Digits.latin(it).padStart(5, '0')) }
            when (o.optString("type")) {
                "daily" -> Schedule.Daily(t!!)
                "weekly" -> {
                    val a = o.getJSONArray("days")
                    Schedule.Weekly((0 until a.length()).mapNotNull { DAY[a.getString(it).lowercase().take(3)] }.toSet().ifEmpty { return null }, t!!)
                }
                "every_hours" -> o.getInt("hours").takeIf { it in 1..168 }?.let { Schedule.Interval(it * 60, now) }
                "once" -> {
                    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
                    val d = o.optString("date").takeIf { it.isNotBlank() }?.let { LocalDate.parse(Digits.latin(it)) }
                        ?: if (LocalDateTime.of(today, t!!).atZone(zone).toInstant().toEpochMilli() > now) today else today.plusDays(1)
                    Schedule.Once(LocalDateTime.of(d, t!!))
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        } }
    }
}

/** One-tap ready jobs (generic prompts; the user still confirms the card). */
object JobTemplates {
    data class Template(val key: String, val titleFa: String, val titleEn: String, val prompt: String, val schedule: Schedule, val allow: Set<String>)

    val ALL = listOf(
        Template("storage", "گزارش شبانهٔ فضای گوشی", "Nightly storage report",
            "Check this phone's free storage and report briefly: run `df -h /sdcard /data 2>/dev/null; du -sh /root 2>/dev/null` " +
                "(read-only; never delete anything). Answer in the user's language with free space, the biggest folders you saw and one " +
                "suggestion if space is below 10%.",
            Schedule.Daily(LocalTime.of(23, 0)), setOf(JobPerms.BASH, JobPerms.READ)),
        Template("updates", "بررسی هفتگی به‌روزرسانی آرمانکس و OpenCode", "Weekly Armanx / OpenCode update check",
            "Check for updates, read-only: fetch https://raw.githubusercontent.com/Armanizm/Armanx/main/version.json and the latest " +
                "OpenCode release (https://api.github.com/repos/sst/opencode/releases/latest), compare with the installed versions " +
                "(`opencode --version`) and report in two lines what is new. Do not install anything.",
            Schedule.Weekly(setOf(DayOfWeek.FRIDAY), LocalTime.of(10, 0)), setOf(JobPerms.WEB, JobPerms.BASH)),
        Template("morning", "خلاصهٔ صبحگاهی یادداشت‌ها و کارها", "Morning summary of notes and to-dos",
            "Give me a short morning summary: search my saved memory notes for open to-dos, reminders and recent notes " +
                "(memory_search with queries like \"to-do\", \"remind\", \"note\") and list what needs attention today in a few bullets. " +
                "Do not change or delete anything.",
            Schedule.Daily(LocalTime.of(8, 0)), setOf(JobPerms.TOOLS, JobPerms.READ)),
    )

    fun draft(t: Template, fa: Boolean): JobDraft = JobDraft(if (fa) t.titleFa else t.titleEn, t.prompt, t.schedule, false, t.allow, JobCaps.DEFAULT_MAX_MINUTES, "template")
}

/** `jobs.json` for the MCP `schedule_list` tool (written by the app whenever jobs change). */
object JobsMirror {
    fun encode(tasks: List<AutoTask>, next: (String) -> Long?, last: (String) -> RunRecord?, zone: ZoneId): String =
        JSONArray(tasks.map { t ->
            JSONObject().put("id", t.id).put("title", t.name).put("when", SchedulePhrase.describe(t.schedule, fa = false))
                .put("enabled", t.enabled).put("mode", if (t.offline) "offline" else "online")
                .put("next", next(t.id)?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime().withNano(0).toString() } ?: JSONObject.NULL)
                .put("last", last(t.id)?.let { it.status.name.lowercase() + ": " + it.summary.take(120) } ?: JSONObject.NULL)
        }).toString(2)
}
