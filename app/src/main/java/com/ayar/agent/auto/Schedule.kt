package com.ayar.agent.auto

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** When an automation runs. All computations are pure (now + zone in, epoch millis out) and unit-tested. */
sealed class Schedule {
    /** One run at a local date-time. */
    data class Once(val at: LocalDateTime) : Schedule()
    data class Daily(val time: LocalTime) : Schedule()
    /** Every N minutes, counted from [anchorMillis] (creation / last edit), so runs stay on a fixed grid. */
    data class Interval(val minutes: Int, val anchorMillis: Long) : Schedule()
    data class Weekly(val days: Set<DayOfWeek>, val time: LocalTime) : Schedule()

    /**
     * First run strictly after [afterMillis], or null when there is none (a past one-shot, a weekly task with no days).
     */
    fun next(afterMillis: Long, zone: ZoneId): Long? = when (this) {
        is Once -> at.atZone(zone).toInstant().toEpochMilli().takeIf { it > afterMillis }
        is Daily -> nextAtTime(afterMillis, zone, time) { true }
        is Weekly -> if (days.isEmpty()) null else nextAtTime(afterMillis, zone, time) { it.dayOfWeek in days }
        is Interval -> {
            val step = minutes.coerceAtLeast(MIN_INTERVAL_MINUTES) * 60_000L
            if (afterMillis < anchorMillis) anchorMillis + step
            else anchorMillis + ((afterMillis - anchorMillis) / step + 1) * step
        }
    }

    private fun nextAtTime(after: Long, zone: ZoneId, t: LocalTime, dayOk: (LocalDate) -> Boolean): Long? {
        val start = Instant.ofEpochMilli(after).atZone(zone).toLocalDate()
        for (i in 0..8) {
            val d = start.plusDays(i.toLong())
            if (!dayOk(d)) continue
            // atZone resolves DST gaps forward and overlaps to the earlier offset
            val ms = ZonedDateTime.of(d, t, zone).toInstant().toEpochMilli()
            if (ms > after) return ms
        }
        return null
    }

    fun toJson(): JSONObject = when (this) {
        is Once -> JSONObject().put("type", "once").put("at", at.toString())
        is Daily -> JSONObject().put("type", "daily").put("time", time.toString())
        is Interval -> JSONObject().put("type", "interval").put("minutes", minutes).put("anchor", anchorMillis)
        is Weekly -> JSONObject().put("type", "weekly").put("time", time.toString())
            .put("days", JSONArray(days.sortedBy { it.value }.map { it.value }))
    }

    companion object {
        /** Android doze makes shorter repeats unreliable, and each run starts a whole agent session. */
        const val MIN_INTERVAL_MINUTES = 15

        fun fromJson(o: JSONObject?): Schedule? = try {
            when (o?.optString("type")) {
                "once" -> Once(LocalDateTime.parse(o.getString("at")))
                "daily" -> Daily(LocalTime.parse(o.getString("time")))
                "interval" -> Interval(o.getInt("minutes"), o.getLong("anchor"))
                "weekly" -> {
                    val a = o.getJSONArray("days")
                    Weekly((0 until a.length()).map { DayOfWeek.of(a.getInt(it)) }.toSet(), LocalTime.parse(o.getString("time")))
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }
}

/** Optional run conditions; a run that does not meet them is skipped and recorded as such. */
data class Conditions(val wifiOnly: Boolean = false, val chargingOnly: Boolean = false) {
    fun unmet(onWifi: Boolean, charging: Boolean): List<String> = buildList {
        if (wifiOnly && !onWifi) add("wifi")
        if (chargingOnly && !charging) add("charging")
    }
}

data class AutoTask(
    val id: String,
    val name: String,
    val prompt: String,
    /** Project folder (server-side path); blank = server default. */
    val directory: String,
    /** `provider/model` key, blank = server default. */
    val modelKey: String,
    val schedule: Schedule,
    val conditions: Conditions = Conditions(),
    val enabled: Boolean = true,
    /** Answer the agent's permission requests automatically during this run. */
    val autoApprove: Boolean = true,
    /** Give up (abort the session) after this many minutes. */
    val timeoutMinutes: Int = 60,
    val createdAt: Long = 0,
    /** 4.6: run on the offline (on-phone) model instead of the online one with its fallback chain. */
    val offline: Boolean = false,
    /** 4.6: what the job may do without asking ([JobPerms]); legacy auto-approve tasks get [JobPerms.ALL]. */
    val allow: Set<String> = if (autoApprove) setOf(JobPerms.ALL) else emptySet(),
    /** 4.6: where it came from: form, chat, template. */
    val source: String = "form",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("prompt", prompt).put("directory", directory).put("model", modelKey)
        .put("schedule", schedule.toJson())
        .put("wifi", conditions.wifiOnly).put("charging", conditions.chargingOnly)
        .put("enabled", enabled).put("autoApprove", autoApprove).put("timeout", timeoutMinutes).put("created", createdAt)
        .put("offline", offline).put("allow", JSONArray(allow.sorted())).put("source", source)

    companion object {
        fun fromJson(o: JSONObject): AutoTask? {
            val s = Schedule.fromJson(o.optJSONObject("schedule")) ?: return null
            val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
            val auto = o.optBoolean("autoApprove", true)
            val allow = o.optJSONArray("allow")?.let { a -> JobPerms.clean((0 until a.length()).map { a.optString(it) }) }
                ?: if (auto) setOf(JobPerms.ALL) else emptySet() // ≤ 4.5: what the user confirmed then
            return AutoTask(
                id, o.optString("name"), o.optString("prompt"), o.optString("directory"), o.optString("model"), s,
                Conditions(o.optBoolean("wifi"), o.optBoolean("charging")),
                o.optBoolean("enabled", true), auto, o.optInt("timeout", 60).coerceIn(1, 24 * 60),
                o.optLong("created"), o.optBoolean("offline"), allow, o.optString("source", "form").ifBlank { "form" },
            )
        }
    }
}

enum class RunStatus { RUNNING, SUCCESS, FAILED, SKIPPED, TIMEOUT }

data class RunRecord(
    val taskId: String,
    val startedAt: Long,
    val durationMs: Long,
    val status: RunStatus,
    val sessionId: String?,
    val summary: String,
    val manual: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().put("task", taskId).put("start", startedAt).put("dur", durationMs)
        .put("status", status.name).put("session", sessionId ?: JSONObject.NULL).put("summary", summary).put("manual", manual)

    companion object {
        fun fromJson(o: JSONObject): RunRecord? = try {
            RunRecord(
                o.getString("task"), o.getLong("start"), o.optLong("dur"), RunStatus.valueOf(o.getString("status")),
                o.optString("session").takeIf { it.isNotBlank() && it != "null" }, o.optString("summary"), o.optBoolean("manual"),
            )
        } catch (_: Exception) {
            null
        }
    }
}

/** Pure (de)serialization of the task list and the history, with the history cap. */
object AutoCodec {
    const val HISTORY_PER_TASK = 30

    fun encodeTasks(tasks: List<AutoTask>): String = JSONArray(tasks.map { it.toJson() }).toString()
    fun decodeTasks(s: String?): List<AutoTask> = try {
        val a = JSONArray(s ?: "[]"); (0 until a.length()).mapNotNull { AutoTask.fromJson(a.getJSONObject(it)) }
    } catch (_: Exception) {
        emptyList()
    }

    fun encodeHistory(runs: List<RunRecord>): String = JSONArray(runs.map { it.toJson() }).toString()
    fun decodeHistory(s: String?): List<RunRecord> = try {
        val a = JSONArray(s ?: "[]"); (0 until a.length()).mapNotNull { RunRecord.fromJson(a.getJSONObject(it)) }
    } catch (_: Exception) {
        emptyList()
    }

    /** Adds/replaces (same task + start) a record, newest first, keeping [HISTORY_PER_TASK] per task. */
    fun addRun(history: List<RunRecord>, r: RunRecord): List<RunRecord> {
        val merged = (listOf(r) + history.filterNot { it.taskId == r.taskId && it.startedAt == r.startedAt }).sortedByDescending { it.startedAt }
        val perTask = HashMap<String, Int>()
        return merged.filter { (perTask.merge(it.taskId, 1, Int::plus) ?: 0) <= HISTORY_PER_TASK }
    }

    /** Short result for the notification: the last assistant text, single-spaced, ≤ [max] chars. */
    fun summarize(text: String?, max: Int = 280): String {
        val t = text?.replace(Regex("```[\\s\\S]*?```"), " [code] ")?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        return if (t.length <= max) t else t.take(max - 1).trimEnd() + "…"
    }
}

/** OpenCode 1 `GET /session/status` → `{ "<sid>": {"type": "busy"|"retry"|"idle"} }`; idle sessions may be absent. */
object SessionStatusParser {
    fun busy(json: String, sid: String): Boolean? = try {
        val o = JSONObject(json)
        when (o.optJSONObject(sid)?.optString("type")) {
            null, "", "idle" -> false
            "busy", "retry" -> true
            else -> null
        }
    } catch (_: Exception) {
        null
    }
}
