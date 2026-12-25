package com.ayar.agent.goals

import com.ayar.agent.agent.AgentStep
import com.ayar.agent.agent.ApprovalLevel
import com.ayar.agent.agent.JsonRepair
import com.ayar.agent.agent.StepStatus
import com.ayar.agent.agent.ToolCall
import com.ayar.agent.agent.ToolParam
import com.ayar.agent.agent.ToolSpec
import com.ayar.agent.auto.Schedule
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId

/*
 * 3.2 «اهداف» (background goals): the pure logic, no Android. A goal is worked on by the offline agent (or an online
 * OpenCode model) in the background, in sessions; every session ends with a checkpoint the next one resumes from.
 * Scheduling, run conditions, guards, the state machine, the queue, checkpoints and the session → state mapping are
 * all here and unit tested (GoalCoreTest, GoalStoreTest, GoalSessionTest).
 */

// ------------------------------------------------------------------------------------------------ state machine

/** The six states the user sees as chips: در انتظار، در حال اجرا، منتظر اجازه، متوقف، انجام شد، ناموفق. */
enum class GoalState(val key: String) {
    PENDING("pending"), RUNNING("running"), WAITING_APPROVAL("approval"), PAUSED("paused"), DONE("done"), FAILED("failed");

    /** A session is (or may be) live: the goal cannot be edited or deleted before it is paused. */
    val live: Boolean get() = this == RUNNING || this == WAITING_APPROVAL

    companion object { fun from(k: String?) = entries.firstOrNull { it.key == k } ?: PENDING }
}

enum class GoalEvent {
    /** The queue starts a session. */
    START,
    /** A sensitive step waits for «اجازه»/«رد» while the session is still open. */
    NEED_APPROVAL,
    /** The user answered while the session was still waiting: it goes on. */
    APPROVED_LIVE,
    /** Nobody answered in time: the session closed (llama-server freed), the goal keeps waiting for the answer. */
    APPROVAL_HOLD,
    /** The user answered after the session closed: the next session runs (an allowed action is pre-approved). */
    APPROVAL_ANSWERED,
    SESSION_CONTINUE, SESSION_DONE, SESSION_BLOCKED, SESSION_FAILED,
    /** Battery / heat guard or unmet conditions during a session: back to waiting, resumes by itself. */
    GUARD,
    PAUSE, RESUME, CANCEL, EDIT,
    /** «شروع حالا» on a waiting, paused, finished or failed goal. */
    START_NOW,
}

object GoalMachine {
    /** The next state, or null when [e] does not apply in [s]. [repeating] goals go back to waiting after a cycle. */
    fun next(s: GoalState, e: GoalEvent, repeating: Boolean = false): GoalState? = when (e) {
        GoalEvent.START -> if (s == GoalState.PENDING) GoalState.RUNNING else null
        GoalEvent.NEED_APPROVAL -> if (s == GoalState.RUNNING) GoalState.WAITING_APPROVAL else null
        GoalEvent.APPROVED_LIVE -> if (s == GoalState.WAITING_APPROVAL) GoalState.RUNNING else null
        GoalEvent.APPROVAL_HOLD -> if (s.live) GoalState.WAITING_APPROVAL else null
        GoalEvent.APPROVAL_ANSWERED -> if (s == GoalState.WAITING_APPROVAL) GoalState.PENDING else null
        GoalEvent.SESSION_CONTINUE -> if (s.live) GoalState.PENDING else null
        GoalEvent.SESSION_DONE -> if (s.live) (if (repeating) GoalState.PENDING else GoalState.DONE) else null
        GoalEvent.SESSION_BLOCKED -> if (s.live) GoalState.PAUSED else null
        GoalEvent.SESSION_FAILED -> if (s.live) (if (repeating) GoalState.PENDING else GoalState.FAILED) else null
        GoalEvent.GUARD -> if (s.live || s == GoalState.PENDING) GoalState.PENDING else null
        GoalEvent.PAUSE -> if (s == GoalState.PENDING || s.live) GoalState.PAUSED else null
        GoalEvent.RESUME -> if (s == GoalState.PAUSED) GoalState.PENDING else null
        GoalEvent.CANCEL -> if (s == GoalState.PENDING || s.live || s == GoalState.PAUSED) GoalState.PAUSED else null
        GoalEvent.EDIT -> when (s) { GoalState.RUNNING, GoalState.WAITING_APPROVAL -> null; GoalState.PAUSED -> GoalState.PAUSED; else -> GoalState.PENDING }
        GoalEvent.START_NOW -> if (s.live) null else GoalState.PENDING
    }

    fun can(s: GoalState, e: GoalEvent) = next(s, e) != null
}

// ------------------------------------------------------------------------------------------------ schedule

/** When a goal's cycle starts: now, once at a time, daily, weekly, every N hours (the 2.x automation [Schedule]). */
sealed class GoalSchedule {
    object Now : GoalSchedule()
    data class At(val s: Schedule) : GoalSchedule()

    val repeating: Boolean get() = this is At && s !is Schedule.Once

    fun toJson(): JSONObject = when (this) { Now -> JSONObject().put("type", "now"); is At -> s.toJson() }

    companion object {
        fun fromJson(o: JSONObject?): GoalSchedule = if (o == null || o.optString("type") == "now") Now else Schedule.fromJson(o)?.let { At(it) } ?: Now
        fun everyHours(h: Int, anchor: Long) = At(Schedule.Interval(h.coerceIn(1, 24 * 7) * 60, anchor))
    }
}

// ------------------------------------------------------------------------------------------------ conditions & guards

/** What the phone is doing right now (read by GoalDevice on Android; built by hand in tests). battery -1 = unknown. */
data class DeviceState(
    val charging: Boolean = false,
    val wifi: Boolean = false,
    val online: Boolean = true,
    val battery: Int = -1,
    val screenOn: Boolean = true,
    /** PowerManager.THERMAL_STATUS_* (0 none … 6 shutdown); 0 when unknown (Android < 10). */
    val thermal: Int = 0,
)

/** The user's run conditions. A goal only starts (and only keeps running) while all of them hold. */
data class GoalConditions(
    val chargingOnly: Boolean = false,
    val wifiOnly: Boolean = false,
    /** 0 = off; otherwise the battery must be above this percentage. */
    val minBattery: Int = 0,
    /** Only while the screen is off (phone idle). */
    val idleOnly: Boolean = false,
) {
    fun unmet(d: DeviceState, needsNetwork: Boolean = false): List<String> = buildList {
        if (chargingOnly && !d.charging) add(CHARGING)
        if (wifiOnly && !d.wifi) add(WIFI)
        if (minBattery > 0 && d.battery in 0..minBattery) add(BATTERY)
        if (idleOnly && d.screenOn) add(IDLE)
        if (needsNetwork && !d.online) add(NETWORK)
    }

    fun toJson(): JSONObject = JSONObject().put("charging", chargingOnly).put("wifi", wifiOnly).put("minBattery", minBattery).put("idle", idleOnly)

    companion object {
        const val CHARGING = "charging"; const val WIFI = "wifi"; const val BATTERY = "battery"; const val IDLE = "idle"; const val NETWORK = "network"
        fun fromJson(o: JSONObject?) = if (o == null) GoalConditions() else
            GoalConditions(o.optBoolean("charging"), o.optBoolean("wifi"), o.optInt("minBattery").coerceIn(0, 95), o.optBoolean("idle"))
    }
}

/** Safety guards that hold for every goal, whatever its conditions. */
object GoalGuards {
    const val MIN_BATTERY = 15
    /** PowerManager.THERMAL_STATUS_SEVERE. */
    const val THERMAL_SEVERE = 3
    const val LOW_BATTERY = "low-battery"
    const val HOT = "thermal"

    /** Why a goal must not run now (pause / do not start), or null when it may. */
    fun trip(d: DeviceState): String? = when {
        d.battery in 0 until MIN_BATTERY && !d.charging -> LOW_BATTERY
        d.thermal >= THERMAL_SEVERE -> HOT
        else -> null
    }
}

// ------------------------------------------------------------------------------------------------ the goal

/** Which model works on the goal: the phone's offline model (default; [id] "" = the selected one) or an OpenCode model. */
data class GoalModel(val online: Boolean = false, val id: String = "") {
    fun toJson(): JSONObject = JSONObject().put("online", online).put("id", id)
    companion object { fun fromJson(o: JSONObject?) = if (o == null) GoalModel() else GoalModel(o.optBoolean("online"), o.optString("id")) }
}

data class GoalBudget(val maxSteps: Int = 15, val maxSessions: Int = 5, val maxMinutes: Int = 60) {
    fun clamp() = GoalBudget(maxSteps.coerceIn(3, 40), maxSessions.coerceIn(1, 50), maxMinutes.coerceIn(5, 24 * 60))
    fun toJson(): JSONObject = JSONObject().put("steps", maxSteps).put("sessions", maxSessions).put("minutes", maxMinutes)
    companion object {
        fun fromJson(o: JSONObject?) = if (o == null) GoalBudget() else GoalBudget(o.optInt("steps", 15), o.optInt("sessions", 5), o.optInt("minutes", 60)).clamp()
    }
}

/** A sensitive step that waits for the user (persisted, so the card and notification survive an app restart). */
data class PendingAsk(val tool: String, val args: String, val risk: String, val key: String, val askedAt: Long, val live: Boolean) {
    fun toJson(): JSONObject = JSONObject().put("tool", tool).put("args", args).put("risk", risk).put("key", key).put("at", askedAt).put("live", live)
    companion object {
        fun fromJson(o: JSONObject?) = o?.let { PendingAsk(it.optString("tool"), it.optString("args"), it.optString("risk"), it.optString("key"), it.optLong("at"), it.optBoolean("live")) }
    }
}

data class Goal(
    val id: String,
    val title: String,
    /** What to achieve, in the user's words (Persian). */
    val description: String,
    val model: GoalModel = GoalModel(),
    val approval: ApprovalLevel = ApprovalLevel.SENSITIVE,
    /** The user confirmed the warning that «خودکار» lets sensitive actions run with nobody watching. */
    val autoConfirmed: Boolean = false,
    val budget: GoalBudget = GoalBudget(),
    val schedule: GoalSchedule = GoalSchedule.Now,
    val conditions: GoalConditions = GoalConditions(),
    val state: GoalState = GoalState.PENDING,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    /** When the next session / cycle may start (null = not scheduled). */
    val nextAt: Long? = null,
    /** Cycles started so far (a repeating goal runs one cycle per occurrence). */
    val cycle: Int = 0,
    /** Sessions used in the current cycle, and their total time. */
    val sessions: Int = 0,
    val usedMs: Long = 0,
    /** Sessions in a row that ended in an error or a loop. */
    val failures: Int = 0,
    /** Why it waits / stopped (a code: see GoalNote) plus optional detail after ':'. */
    val note: String = "",
    val pending: PendingAsk? = null,
    /** The last finished cycle: done / failed (for repeating goals whose chip is back to «در انتظار»). */
    val lastResult: String = "",
    val lastRunAt: Long = 0,
    /** When the current cycle's first session started. */
    val cycleStart: Long = 0,
) {
    val repeating: Boolean get() = schedule.repeating

    /** 3.2 safety: «خودکار» only counts after the warning was confirmed; otherwise sensitive actions still ask. */
    val effectiveLevel: ApprovalLevel get() = if (approval == ApprovalLevel.AUTO && !autoConfirmed) ApprovalLevel.SENSITIVE else approval

    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("description", description)
        .put("model", model.toJson()).put("approval", approval.key).put("autoConfirmed", autoConfirmed)
        .put("budget", budget.toJson()).put("schedule", schedule.toJson()).put("conditions", conditions.toJson())
        .put("state", state.key).put("createdAt", createdAt).put("updatedAt", updatedAt).put("nextAt", nextAt ?: JSONObject.NULL)
        .put("cycle", cycle).put("sessions", sessions).put("usedMs", usedMs).put("failures", failures).put("note", note)
        .put("pending", pending?.toJson() ?: JSONObject.NULL).put("lastResult", lastResult).put("lastRunAt", lastRunAt).put("cycleStart", cycleStart)
        .put("v", 1)

    companion object {
        fun fromJson(o: JSONObject): Goal? = try {
            Goal(
                id = o.getString("id"), title = o.optString("title"), description = o.optString("description"),
                model = GoalModel.fromJson(o.optJSONObject("model")), approval = ApprovalLevel.from(o.optString("approval")),
                autoConfirmed = o.optBoolean("autoConfirmed"), budget = GoalBudget.fromJson(o.optJSONObject("budget")),
                schedule = GoalSchedule.fromJson(o.optJSONObject("schedule")), conditions = GoalConditions.fromJson(o.optJSONObject("conditions")),
                state = GoalState.from(o.optString("state")), createdAt = o.optLong("createdAt"), updatedAt = o.optLong("updatedAt"),
                nextAt = if (o.isNull("nextAt")) null else o.optLong("nextAt").takeIf { it > 0 },
                cycle = o.optInt("cycle"), sessions = o.optInt("sessions"), usedMs = o.optLong("usedMs"), failures = o.optInt("failures"),
                note = o.optString("note"), pending = PendingAsk.fromJson(o.optJSONObject("pending")),
                lastResult = o.optString("lastResult"), lastRunAt = o.optLong("lastRunAt"), cycleStart = o.optLong("cycleStart"),
            )
        } catch (_: Exception) { null }
    }
}

/** Codes in [Goal.note] (the UI turns them into Persian). */
object GoalNote {
    const val WAIT_CONDITIONS = "conditions"     // + ":charging,wifi"
    const val WAIT_GUARD = "guard"               // + ":low-battery" / ":thermal"
    const val WAIT_QUEUE = "queue"
    const val WAIT_BUSY = "busy"                 // the user's own agent run / offline chat uses the model
    const val WAIT_TAP = "tap"                   // Android refused a background start: tap the notification
    const val NEXT_SESSION = "next-session"
    const val BLOCKED = "blocked"                // + ":<the agent's reason>"
    const val CANCELLED = "cancelled"
    const val PAUSED = "paused"
    const val BUDGET = "budget"
    const val ERRORS = "errors"
    const val ERROR = "error"                    // + ":<message>"

    fun code(note: String) = note.substringBefore(':')
    fun detail(note: String) = note.substringAfter(':', "")
}

// ------------------------------------------------------------------------------------------------ checkpoints

enum class CheckpointStatus(val key: String) {
    CONTINUE("continue"), DONE("done"), BLOCKED("blocked");
    companion object {
        fun from(k: String?): CheckpointStatus? = when (k?.trim()?.lowercase()) {
            "done", "finished", "complete", "completed", "انجام شد" -> DONE
            "blocked", "stuck", "need_user", "needs_user" -> BLOCKED
            "continue", "in_progress", "progress", "partial", "more" -> CONTINUE
            else -> null
        }
    }
}

/** What one session leaves for the next: progress notes, next steps, files touched, the user's late answers. */
data class Checkpoint(
    val goalId: String,
    val cycle: Int = 1,
    /** Sessions finished in this cycle when the checkpoint was written. */
    val session: Int = 0,
    val status: CheckpointStatus = CheckpointStatus.CONTINUE,
    val progress: String = "",
    val next: List<String> = emptyList(),
    val files: List<String> = emptyList(),
    /** Keys of tool calls the user allowed after their session had closed (the next session may run them). */
    val approved: List<String> = emptyList(),
    /** Plain notes of what the user denied («رد»), so the agent does not try again. */
    val denied: List<String> = emptyList(),
    val updated: Long = 0,
    /** Run log ids of the sessions so far (for «نتایج»). */
    val runs: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().put("goalId", goalId).put("cycle", cycle).put("session", session).put("status", status.key)
        .put("progress", progress).put("next", JSONArray(next)).put("files", JSONArray(files)).put("approved", JSONArray(approved))
        .put("denied", JSONArray(denied)).put("updated", updated).put("runs", JSONArray(runs)).put("v", 1)

    /** The block the next session's task starts with. */
    fun promptBlock(): String = buildString {
        append("CHECKPOINT from session ").append(session).append(" (status ").append(status.key).append("):\n")
        append("Progress so far: ").append(progress.ifBlank { "(none written)" }).append('\n')
        if (next.isNotEmpty()) append("Next steps:\n").append(next.joinToString("\n") { "- $it" }).append('\n')
        if (files.isNotEmpty()) append("Files created/changed: ").append(files.joinToString(", ")).append('\n')
        if (approved.isNotEmpty()) append("The user has now ALLOWED these actions you asked for (you may run them): ")
            .append(approved.joinToString("; ")).append('\n')
        if (denied.isNotEmpty()) append("The user DENIED (do not try again): ").append(denied.joinToString("; ")).append('\n')
    }

    /** Merges a newer session's checkpoint over this one: files and run ids add up, answers stay. */
    fun then(n: Checkpoint): Checkpoint = n.copy(
        files = (files + n.files).distinct().takeLast(MAX_FILES),
        approved = (approved + n.approved).distinct(),
        denied = (denied + n.denied).distinct(),
        runs = (runs + n.runs).distinct(),
        progress = n.progress.ifBlank { progress },
        next = n.next.ifEmpty { if (n.status == CheckpointStatus.CONTINUE) next else emptyList() },
    )

    companion object {
        const val MAX_FILES = 200

        fun fromJson(o: JSONObject?): Checkpoint? = try {
            if (o == null) null else Checkpoint(
                o.getString("goalId"), o.optInt("cycle", 1), o.optInt("session"),
                CheckpointStatus.from(o.optString("status")) ?: CheckpointStatus.CONTINUE, o.optString("progress"),
                strings(o.opt("next")), strings(o.opt("files")), strings(o.opt("approved")), strings(o.opt("denied")),
                o.optLong("updated"), strings(o.opt("runs")),
            )
        } catch (_: Exception) { null }

        /** A list from a JSON array, a newline/semicolon separated string, or nothing. */
        fun strings(v: Any?): List<String> = when (v) {
            is JSONArray -> (0 until v.length()).mapNotNull { v.opt(it)?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() && s != "null" } }
            is String -> v.split('\n', ';').map { it.trim().removePrefix("-").removePrefix("•").trim() }.filter { it.isNotEmpty() && it != "null" }
            null -> emptyList()
            else -> listOf(v.toString())
        }

        private val TAG = Regex("(?s)<checkpoint>(.*?)(</checkpoint>|$)")

        /** From the `goal_checkpoint` tool's arguments. */
        fun fromArgs(goalId: String, cycle: Int, session: Int, a: JSONObject, now: Long): Checkpoint = Checkpoint(
            goalId, cycle, session, CheckpointStatus.from(a.optString("status")) ?: CheckpointStatus.CONTINUE,
            (a.optString("progress").takeIf { it.isNotBlank() && it != "null" } ?: a.optString("summary")).trim(),
            strings(a.opt("next_steps") ?: a.opt("next")), strings(a.opt("files")), updated = now,
        )

        /** `<checkpoint>{json}</checkpoint>` written in a final answer (the last step has no tools). Returns the text without it. */
        fun fromText(goalId: String, cycle: Int, session: Int, text: String, now: Long): Pair<String, Checkpoint?> {
            val m = TAG.find(text) ?: return text.trim() to null
            val o = JsonRepair.parseObject(m.groupValues[1]) ?: return text.replace(TAG, "").trim() to null
            return text.replace(TAG, "").trim() to fromArgs(goalId, cycle, session, o, now)
        }
    }
}

// ------------------------------------------------------------------------------------------------ prompt

object GoalPrompt {
    const val TOOL = "goal_checkpoint"

    val SPEC = ToolSpec(TOOL, "Save the progress of this background goal and END this session. Call it when the goal is fully done " +
        "(status done), when your steps are nearly used up (status continue), or when you cannot go on without the user (status blocked).",
        listOf(
            ToolParam("status", "string", "done, continue or blocked"),
            ToolParam("progress", "string", "what is finished so far and the results (Persian, short)"),
            ToolParam("next_steps", "string", "what the next session should do, one per line", required = false),
            ToolParam("files", "string", "files you created or changed, one per line", required = false),
        ))

    fun folder(goalId: String) = com.ayar.agent.agent.AgentPaths.WORKSPACE + "/goals/" + goalId

    /** Added to the agent's system prompt in goal sessions. */
    fun system(g: Goal, session: Int, steps: Int): String = buildString {
        append("\n\nBACKGROUND GOAL MODE: you work on a long goal in separate sessions while the user is away; nobody can answer questions now. ")
        append("This is session ").append(session).append(" of at most ").append(g.budget.maxSessions).append("; you have at most ").append(steps).append(" steps in it. ")
        append("Keep notes in the goal folder ").append(folder(g.id)).append(" (create it if missing). ")
        append("If there is a CHECKPOINT, continue from it and do not redo finished work. ")
        append("As soon as the goal is achieved, or before your steps run out, call ").append(TOOL)
        append(" (status done / continue / blocked, progress in Persian, next_steps, files you created or changed); that ends the session. ")
        append("If a decision only the user can make is needed, call it with status blocked and say why in Persian.")
    }

    /** The task message of a session. */
    fun task(g: Goal, ck: Checkpoint?, lastCycle: String?): String = buildString {
        append("هدف: ").append(g.title).append('\n').append(g.description.trim()).append("\n\n")
        if (ck != null && (ck.progress.isNotBlank() || ck.next.isNotEmpty() || ck.approved.isNotEmpty() || ck.denied.isNotEmpty())) append(ck.promptBlock())
        else append("This is the first session for this goal: make a short plan, then start.\n")
        if (!lastCycle.isNullOrBlank()) append("Result of the previous run of this repeating goal: ").append(lastCycle.take(600)).append('\n')
    }

    const val LAST_STEP_NOTE = "[agent note] This is your last step in this session: do not call tools. Write a short Persian answer and then " +
        "<checkpoint>{\"status\":\"continue|done|blocked\",\"progress\":\"…\",\"next_steps\":\"…\",\"files\":\"…\"}</checkpoint>"
}

// ------------------------------------------------------------------------------------------------ files

object GoalFiles {
    /** Files a session created or changed: successful write / move / copy / tts steps (their target paths, resolved). */
    fun touched(steps: List<AgentStep>): List<String> {
        val out = LinkedHashSet<String>()
        for (s in steps) {
            if (s.status != StepStatus.DONE) continue
            val a = JsonRepair.parseObject(s.args) ?: continue
            val p = when (s.tool) {
                com.ayar.agent.agent.AgentTools.WRITE -> a.optString("path")
                com.ayar.agent.agent.AgentTools.MOVE, com.ayar.agent.agent.AgentTools.COPY -> a.optString("dest")
                com.ayar.agent.agent.AgentTools.TTS -> a.optString("out")
                else -> ""
            }
            if (p.isNotBlank() && p != "null") out += com.ayar.agent.agent.AgentPaths.resolve(p)
        }
        return out.toList()
    }
}

// ------------------------------------------------------------------------------------------------ planning

/** How a session ended (the run's own reason, or what stopped it from outside). */
enum class EndKind { ANSWER, CHECKPOINT, MAX_STEPS, TIMEOUT, LOOP, ERROR, PAUSED, CANCELLED, GUARD, TIME_BUDGET, APPROVAL_HOLD }

data class SessionEnd(val kind: EndKind, val checkpoint: Checkpoint, val durationMs: Long, val detail: String = "")

/** A goal after a session, and the result to put in «نتایج» when the cycle ended. */
data class AfterSession(val goal: Goal, val event: GoalEvent, val cycleEnded: Boolean, val result: GoalState?)

object GoalPlanner {
    /** Pause between two sessions of one cycle (llama-server is stopped in between to free RAM). */
    const val SESSION_GAP_MS = 60_000L
    /** How often unmet conditions / guards are checked again. */
    const val RECHECK_MS = 15 * 60_000L
    /** Sessions in a row that may end in an error or a loop before the cycle fails. */
    const val MAX_FAILURES = 3
    /** How long a live session waits for «اجازه»/«رد» before it closes and frees the model. */
    const val APPROVAL_HOLD_MS = 10 * 60_000L

    /** The first start of a new goal (or after an edit / «شروع حالا»). */
    fun firstDue(s: GoalSchedule, now: Long, zone: ZoneId): Long? = when (s) {
        GoalSchedule.Now -> now
        is GoalSchedule.At -> s.s.next(now - 1, zone)
    }

    /** The next cycle of a repeating goal after one ended at [endedAt]; null for one-shot goals. */
    fun nextCycle(s: GoalSchedule, endedAt: Long, zone: ZoneId): Long? = if (s.repeating) (s as GoalSchedule.At).s.next(endedAt, zone) else null

    fun budgetLeft(g: Goal, sessions: Int = g.sessions, usedMs: Long = g.usedMs): Boolean =
        sessions < g.budget.maxSessions && usedMs < g.budget.maxMinutes * 60_000L

    /** Time this session may take: what is left of the cycle's time budget (at least one minute). */
    fun sessionLimitMs(g: Goal): Long = (g.budget.maxMinutes * 60_000L - g.usedMs).coerceAtLeast(60_000L)

    fun isDue(g: Goal, now: Long) = g.state == GoalState.PENDING && g.nextAt != null && g.nextAt <= now

    /** A session starts: RUNNING; a new cycle when no session of it ran yet. */
    fun begin(g: Goal, now: Long): Goal = g.copy(
        state = GoalState.RUNNING, cycle = if (g.sessions == 0) g.cycle + 1 else g.cycle, note = "", nextAt = null, lastRunAt = now, updatedAt = now,
        cycleStart = if (g.sessions == 0) now else g.cycleStart,
    )

    /** The goal after a session ended. Pure: the caller saves it, writes the checkpoint and the result. */
    fun after(g: Goal, end: SessionEnd, now: Long, zone: ZoneId): AfterSession {
        val sessions = g.sessions + 1
        val used = g.usedMs + end.durationMs.coerceAtLeast(0)
        val base = g.copy(sessions = sessions, usedMs = used, updatedAt = now, pending = null)
        fun cycleEnd(result: GoalState, note: String): AfterSession {
            val ev = if (result == GoalState.DONE) GoalEvent.SESSION_DONE else GoalEvent.SESSION_FAILED
            val st = GoalMachine.next(g.state, ev, g.repeating) ?: (if (g.repeating) GoalState.PENDING else result)
            val next = if (st == GoalState.PENDING) nextCycle(g.schedule, now, zone) else null
            return AfterSession(base.copy(state = if (st == GoalState.PENDING && next == null) result else st, nextAt = next, sessions = 0, usedMs = 0,
                failures = 0, note = note, lastResult = result.key), ev, true, result)
        }
        return when (end.kind) {
            EndKind.PAUSED -> AfterSession(base.copy(state = GoalState.PAUSED, nextAt = null, note = GoalNote.PAUSED), GoalEvent.PAUSE, false, null)
            EndKind.CANCELLED -> AfterSession(base.copy(state = GoalState.PAUSED, nextAt = null, sessions = 0, usedMs = 0, failures = 0, note = GoalNote.CANCELLED),
                GoalEvent.CANCEL, false, null)
            EndKind.GUARD -> AfterSession(base.copy(state = GoalState.PENDING, nextAt = now + RECHECK_MS,
                note = GoalNote.WAIT_GUARD + ":" + end.detail), GoalEvent.GUARD, false, null)
            EndKind.APPROVAL_HOLD -> AfterSession(base.copy(state = GoalState.WAITING_APPROVAL, nextAt = null,
                pending = g.pending?.copy(live = false), note = ""), GoalEvent.APPROVAL_HOLD, false, null)
            else -> when (end.checkpoint.status) {
                CheckpointStatus.DONE -> cycleEnd(GoalState.DONE, "")
                CheckpointStatus.BLOCKED -> AfterSession(base.copy(state = GoalState.PAUSED, nextAt = null,
                    note = GoalNote.BLOCKED + ":" + end.checkpoint.progress.take(300)), GoalEvent.SESSION_BLOCKED, false, null)
                CheckpointStatus.CONTINUE -> {
                    // a plain final answer with no checkpoint means the agent considers the task finished
                    if (end.kind == EndKind.ANSWER) return cycleEnd(GoalState.DONE, "")
                    val failures = if (end.kind == EndKind.ERROR || end.kind == EndKind.LOOP) g.failures + 1 else 0
                    when {
                        failures >= MAX_FAILURES -> cycleEnd(GoalState.FAILED, GoalNote.ERRORS + if (end.detail.isNotBlank()) ":" + end.detail.take(200) else "")
                        !budgetLeft(g, sessions, used) -> cycleEnd(GoalState.FAILED, GoalNote.BUDGET)
                        else -> AfterSession(base.copy(state = GoalState.PENDING, nextAt = now + SESSION_GAP_MS, failures = failures,
                            note = GoalNote.NEXT_SESSION), GoalEvent.SESSION_CONTINUE, false, null)
                    }
                }
            }
        }
    }

    /** The checkpoint a session leaves when the agent wrote none: its last words, the files it touched, the status from how it ended. */
    fun fallbackCheckpoint(g: Goal, session: Int, kind: EndKind, lastText: String, files: List<String>, now: Long): Checkpoint = Checkpoint(
        g.id, g.cycle.coerceAtLeast(1), session,
        if (kind == EndKind.ANSWER) CheckpointStatus.DONE else CheckpointStatus.CONTINUE,
        lastText.trim().take(1500), emptyList(), files, updated = now,
    )
}

// ------------------------------------------------------------------------------------------------ queue

/** At most [MAX_CONCURRENT] goal session at a time; due goals wait in order of their due time. */
object GoalQueue {
    const val MAX_CONCURRENT = 1

    fun due(goals: List<Goal>, now: Long): List<Goal> = goals.filter { GoalPlanner.isDue(it, now) }
        .sortedWith(compareBy<Goal>({ it.nextAt ?: Long.MAX_VALUE }, { it.createdAt }, { it.id }))

    /**
     * The goal to start now, or null: nothing when a goal session is live ([live] = goals with a live state in this
     * process) or the user's own agent run is busy; otherwise the first due goal whose conditions hold ([ready]).
     */
    fun pick(goals: List<Goal>, now: Long, liveCount: Int, agentBusy: Boolean, ready: (Goal) -> Boolean = { true }): Goal? {
        if (liveCount >= MAX_CONCURRENT || agentBusy) return null
        return due(goals, now).firstOrNull(ready)
    }

    /** 1-based place of [id] among the due goals (0 = not waiting in the queue). */
    fun position(goals: List<Goal>, now: Long, id: String): Int = due(goals, now).indexOfFirst { it.id == id } + 1

    /** Goals left RUNNING by a killed process (no live session in this process): they resume from their checkpoint. */
    fun orphans(goals: List<Goal>, liveId: String?): List<Goal> = goals.filter { it.state == GoalState.RUNNING && it.id != liveId }

    /** Goal ids whose pending approval is still marked live although no session holds it (process restart). */
    fun staleAsks(goals: List<Goal>, liveId: String?): List<Goal> = goals.filter { it.state == GoalState.WAITING_APPROVAL && it.id != liveId && it.pending?.live == true }
}

/** One finished cycle in «نتایج». */
data class GoalResult(
    val cycle: Int, val started: Long, val ended: Long, val state: GoalState, val summary: String,
    val files: List<String>, val runs: List<String>, val sessions: Int,
) {
    fun toJson(): JSONObject = JSONObject().put("cycle", cycle).put("started", started).put("ended", ended).put("state", state.key)
        .put("summary", summary).put("files", JSONArray(files)).put("runs", JSONArray(runs)).put("sessions", sessions)

    companion object {
        fun fromJson(o: JSONObject): GoalResult? = try {
            GoalResult(o.optInt("cycle"), o.optLong("started"), o.optLong("ended"), GoalState.from(o.optString("state")), o.optString("summary"),
                Checkpoint.strings(o.opt("files")), Checkpoint.strings(o.opt("runs")), o.optInt("sessions"))
        } catch (_: Exception) { null }
    }
}

/** Approval key of a call (same as the loop detector's), used to pre-approve it in the next session. */
fun ToolCall.approvalKey(): String = key


/**
 * 3.5: what a finished goal really did, for the self-test and «نتایج». A cycle that ends resets [Goal.sessions] to 0 and
 * clears the working checkpoint, so a short one-session goal looked like "sessions 0 · checkpoint ✗" although it ran.
 */
object GoalTally {
    /** Sessions of the running cycle, or of the last finished one when the goal is between cycles. */
    fun sessions(g: Goal, results: List<GoalResult>): Int =
        if (g.sessions > 0) g.sessions else results.maxByOrNull { it.ended }?.sessions ?: 0

    /** The working checkpoint, or the one that ended the last cycle. */
    fun checkpoint(current: Checkpoint?, last: Checkpoint?): Checkpoint? = current ?: last

    fun ran(g: Goal, results: List<GoalResult>, current: Checkpoint?, last: Checkpoint?): Boolean =
        sessions(g, results) > 0 || results.isNotEmpty() || checkpoint(current, last) != null
}
