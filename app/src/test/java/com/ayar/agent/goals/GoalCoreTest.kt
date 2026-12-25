package com.ayar.agent.goals

import com.ayar.agent.agent.AgentStep
import com.ayar.agent.agent.ApprovalLevel
import com.ayar.agent.agent.StepStatus
import com.ayar.agent.auto.Schedule
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** 3.2 «اهداف»: scheduling, conditions, guards, the state machine, the queue, checkpoints and the session → state mapping. */
class GoalCoreTest {
    private val tehran = ZoneId.of("Asia/Tehran")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0) = ZonedDateTime.of(y, mo, d, h, mi, 0, 0, tehran).toInstant().toEpochMilli()
    private val now = at(2026, 12, 23, 22, 14)
    private fun goal(id: String = "g1", schedule: GoalSchedule = GoalSchedule.Now, state: GoalState = GoalState.PENDING, nextAt: Long? = now,
                     budget: GoalBudget = GoalBudget(), created: Long = 1, sessions: Int = 0, usedMs: Long = 0, failures: Int = 0) =
        Goal(id, "مرتب کردن", "پوشهٔ دانلود را مرتب کن", schedule = schedule, state = state, nextAt = nextAt, budget = budget, createdAt = created,
            sessions = sessions, usedMs = usedMs, failures = failures, cycle = 1)
    private fun end(kind: EndKind, status: CheckpointStatus = CheckpointStatus.CONTINUE, dur: Long = 60_000, progress: String = "نیمی انجام شد") =
        SessionEnd(kind, Checkpoint("g1", 1, 1, status, progress), dur)

    // ------------------------------------------------------------------ scheduling

    @Test fun now_is_due_immediately() = assertEquals(now, GoalPlanner.firstDue(GoalSchedule.Now, now, tehran))

    @Test fun once_in_future_and_past() {
        val s = GoalSchedule.At(Schedule.Once(LocalDateTime.of(2026, 12, 24, 3, 0)))
        assertEquals(at(2026, 12, 24, 3), GoalPlanner.firstDue(s, now, tehran))
        assertNull(GoalPlanner.firstDue(GoalSchedule.At(Schedule.Once(LocalDateTime.of(2026, 12, 23, 9, 0))), now, tehran))
        assertFalse(s.repeating)
        assertNull("one-shot has no next cycle", GoalPlanner.nextCycle(s, now, tehran))
    }

    @Test fun daily_tonight_then_tomorrow() {
        val s = GoalSchedule.At(Schedule.Daily(LocalTime.of(23, 30)))
        assertEquals(at(2026, 12, 23, 23, 30), GoalPlanner.firstDue(s, now, tehran))
        assertEquals(at(2026, 12, 24, 23, 30), GoalPlanner.nextCycle(s, at(2026, 12, 23, 23, 45), tehran))
        assertTrue(s.repeating)
    }

    @Test fun daily_time_exactly_now_is_due_now() {
        val s = GoalSchedule.At(Schedule.Daily(LocalTime.of(22, 14)))
        assertEquals(now, GoalPlanner.firstDue(s, now, tehran))
    }

    @Test fun weekly_picks_next_listed_day() {
        // 2026-12-23 is a Wednesday
        val s = GoalSchedule.At(Schedule.Weekly(setOf(DayOfWeek.SATURDAY, DayOfWeek.MONDAY), LocalTime.of(8, 0)))
        assertEquals(at(2026, 12, 26, 8), GoalPlanner.firstDue(s, now, tehran))
        assertEquals(at(2026, 12, 28, 8), GoalPlanner.nextCycle(s, at(2026, 12, 26, 8, 30), tehran))
    }

    @Test fun every_n_hours_on_a_grid() {
        val s = GoalSchedule.everyHours(6, now)
        assertEquals(now + 6 * 3600_000L, GoalPlanner.nextCycle(s, now + 1, tehran))
        assertEquals(now + 12 * 3600_000L, GoalPlanner.nextCycle(s, now + 7 * 3600_000L, tehran))
        assertEquals(24 * 7 * 60, (GoalSchedule.everyHours(10_000, now).s as Schedule.Interval).minutes)
    }

    @Test fun schedule_json_roundtrip() {
        for (s in listOf(GoalSchedule.Now, GoalSchedule.At(Schedule.Daily(LocalTime.of(7, 5))), GoalSchedule.everyHours(3, 42),
            GoalSchedule.At(Schedule.Weekly(setOf(DayOfWeek.FRIDAY), LocalTime.NOON)), GoalSchedule.At(Schedule.Once(LocalDateTime.of(2027, 1, 1, 0, 0))))) {
            val back = GoalSchedule.fromJson(JSONObject(s.toJson().toString()))
            assertEquals(s.toJson().toString(), back.toJson().toString())
        }
        assertEquals(GoalSchedule.Now, GoalSchedule.fromJson(JSONObject().put("type", "bogus")))
    }

    // ------------------------------------------------------------------ conditions & guards

    @Test fun conditions_each_one() {
        val c = GoalConditions(chargingOnly = true, wifiOnly = true, minBattery = 50, idleOnly = true)
        assertEquals(listOf("charging", "wifi", "battery", "idle"), c.unmet(DeviceState(charging = false, wifi = false, battery = 40, screenOn = true)))
        assertTrue(c.unmet(DeviceState(charging = true, wifi = true, battery = 51, screenOn = false)).isEmpty())
        assertEquals(listOf("battery"), c.unmet(DeviceState(true, true, battery = 50, screenOn = false)))
    }

    @Test fun no_conditions_always_ok_and_unknown_battery_does_not_block() {
        assertTrue(GoalConditions().unmet(DeviceState()).isEmpty())
        assertTrue(GoalConditions(minBattery = 80).unmet(DeviceState(battery = -1)).isEmpty())
    }

    @Test fun online_goal_needs_network() {
        assertEquals(listOf("network"), GoalConditions().unmet(DeviceState(online = false), needsNetwork = true))
        assertTrue(GoalConditions().unmet(DeviceState(online = false), needsNetwork = false).isEmpty())
    }

    @Test fun conditions_json_roundtrip_and_clamp() {
        val c = GoalConditions(true, false, 70, true)
        assertEquals(c, GoalConditions.fromJson(JSONObject(c.toJson().toString())))
        assertEquals(95, GoalConditions.fromJson(JSONObject().put("minBattery", 400)).minBattery)
    }

    @Test fun guard_low_battery_only_without_charger() {
        assertEquals(GoalGuards.LOW_BATTERY, GoalGuards.trip(DeviceState(battery = 14, charging = false)))
        assertNull(GoalGuards.trip(DeviceState(battery = 14, charging = true)))
        assertNull(GoalGuards.trip(DeviceState(battery = 15, charging = false)))
        assertNull(GoalGuards.trip(DeviceState(battery = -1)))
    }

    @Test fun guard_thermal_severe_and_above() {
        assertNull(GoalGuards.trip(DeviceState(thermal = 2)))
        assertEquals(GoalGuards.HOT, GoalGuards.trip(DeviceState(thermal = 3)))
        assertEquals(GoalGuards.HOT, GoalGuards.trip(DeviceState(thermal = 6, charging = true, battery = 90)))
    }

    // ------------------------------------------------------------------ state machine

    @Test fun machine_happy_path_once() {
        var s = GoalState.PENDING
        s = GoalMachine.next(s, GoalEvent.START)!!; assertEquals(GoalState.RUNNING, s)
        s = GoalMachine.next(s, GoalEvent.NEED_APPROVAL)!!; assertEquals(GoalState.WAITING_APPROVAL, s)
        s = GoalMachine.next(s, GoalEvent.APPROVED_LIVE)!!; assertEquals(GoalState.RUNNING, s)
        s = GoalMachine.next(s, GoalEvent.SESSION_CONTINUE)!!; assertEquals(GoalState.PENDING, s)
        s = GoalMachine.next(s, GoalEvent.START)!!
        assertEquals(GoalState.DONE, GoalMachine.next(s, GoalEvent.SESSION_DONE, repeating = false))
        assertEquals(GoalState.PENDING, GoalMachine.next(s, GoalEvent.SESSION_DONE, repeating = true))
    }

    @Test fun machine_failure_blocked_hold() {
        assertEquals(GoalState.FAILED, GoalMachine.next(GoalState.RUNNING, GoalEvent.SESSION_FAILED))
        assertEquals(GoalState.PENDING, GoalMachine.next(GoalState.RUNNING, GoalEvent.SESSION_FAILED, repeating = true))
        assertEquals(GoalState.PAUSED, GoalMachine.next(GoalState.RUNNING, GoalEvent.SESSION_BLOCKED))
        assertEquals(GoalState.WAITING_APPROVAL, GoalMachine.next(GoalState.WAITING_APPROVAL, GoalEvent.APPROVAL_HOLD))
        assertEquals(GoalState.PENDING, GoalMachine.next(GoalState.WAITING_APPROVAL, GoalEvent.APPROVAL_ANSWERED))
        assertNull(GoalMachine.next(GoalState.PENDING, GoalEvent.APPROVAL_ANSWERED))
    }

    @Test fun machine_user_controls() {
        for (s in listOf(GoalState.PENDING, GoalState.RUNNING, GoalState.WAITING_APPROVAL)) assertEquals(GoalState.PAUSED, GoalMachine.next(s, GoalEvent.PAUSE))
        assertNull(GoalMachine.next(GoalState.DONE, GoalEvent.PAUSE))
        assertEquals(GoalState.PENDING, GoalMachine.next(GoalState.PAUSED, GoalEvent.RESUME))
        assertNull(GoalMachine.next(GoalState.PENDING, GoalEvent.RESUME))
        assertEquals(GoalState.PAUSED, GoalMachine.next(GoalState.RUNNING, GoalEvent.CANCEL))
        assertNull(GoalMachine.next(GoalState.DONE, GoalEvent.CANCEL))
        for (s in listOf(GoalState.PENDING, GoalState.PAUSED, GoalState.DONE, GoalState.FAILED)) assertEquals(GoalState.PENDING, GoalMachine.next(s, GoalEvent.START_NOW))
        assertNull(GoalMachine.next(GoalState.RUNNING, GoalEvent.START_NOW))
    }

    @Test fun machine_edit_never_while_live() {
        assertNull(GoalMachine.next(GoalState.RUNNING, GoalEvent.EDIT))
        assertNull(GoalMachine.next(GoalState.WAITING_APPROVAL, GoalEvent.EDIT))
        assertEquals(GoalState.PAUSED, GoalMachine.next(GoalState.PAUSED, GoalEvent.EDIT))
        assertEquals(GoalState.PENDING, GoalMachine.next(GoalState.DONE, GoalEvent.EDIT))
    }

    @Test fun machine_start_only_from_pending() {
        for (s in GoalState.entries) assertEquals(s == GoalState.PENDING, GoalMachine.can(s, GoalEvent.START))
        assertEquals(GoalState.PENDING, GoalMachine.next(GoalState.RUNNING, GoalEvent.GUARD))
    }

    // ------------------------------------------------------------------ planner: session → state

    @Test fun begin_starts_a_cycle_only_on_first_session() {
        val b = GoalPlanner.begin(goal(), now)
        assertEquals(GoalState.RUNNING, b.state); assertEquals(2, b.cycle); assertNull(b.nextAt); assertEquals(now, b.cycleStart)
        val b2 = GoalPlanner.begin(goal(sessions = 2).copy(cycleStart = 5), now)
        assertEquals(1, b2.cycle); assertEquals(5, b2.cycleStart)
    }

    @Test fun continue_schedules_next_session_after_gap() {
        val a = GoalPlanner.after(goal(state = GoalState.RUNNING), end(EndKind.CHECKPOINT), now, tehran)
        assertEquals(GoalState.PENDING, a.goal.state)
        assertEquals(now + GoalPlanner.SESSION_GAP_MS, a.goal.nextAt)
        assertEquals(1, a.goal.sessions); assertEquals(60_000, a.goal.usedMs)
        assertFalse(a.cycleEnded); assertEquals(GoalEvent.SESSION_CONTINUE, a.event)
    }

    @Test fun done_once_ends_and_records_result() {
        val a = GoalPlanner.after(goal(state = GoalState.RUNNING, sessions = 1), end(EndKind.CHECKPOINT, CheckpointStatus.DONE), now, tehran)
        assertEquals(GoalState.DONE, a.goal.state); assertTrue(a.cycleEnded); assertEquals(GoalState.DONE, a.result)
        assertEquals(0, a.goal.sessions); assertNull(a.goal.nextAt); assertEquals("done", a.goal.lastResult)
    }

    @Test fun done_repeating_waits_for_next_occurrence() {
        val g = goal(schedule = GoalSchedule.At(Schedule.Daily(LocalTime.of(23, 30))), state = GoalState.RUNNING, sessions = 2, usedMs = 99)
        val a = GoalPlanner.after(g, end(EndKind.ANSWER), now, tehran)
        assertEquals(GoalState.PENDING, a.goal.state); assertEquals(at(2026, 12, 23, 23, 30), a.goal.nextAt)
        assertEquals(0, a.goal.sessions); assertEquals(0, a.goal.usedMs); assertTrue(a.cycleEnded)
    }

    @Test fun plain_answer_means_done() {
        assertEquals(GoalState.DONE, GoalPlanner.after(goal(state = GoalState.RUNNING), end(EndKind.ANSWER), now, tehran).goal.state)
    }

    @Test fun blocked_pauses_with_reason() {
        val a = GoalPlanner.after(goal(state = GoalState.RUNNING), end(EndKind.CHECKPOINT, CheckpointStatus.BLOCKED, progress = "رمز لازم است"), now, tehran)
        assertEquals(GoalState.PAUSED, a.goal.state); assertEquals("blocked:رمز لازم است", a.goal.note); assertFalse(a.cycleEnded)
    }

    @Test fun session_budget_exhausted_fails_once_goal() {
        val g = goal(state = GoalState.RUNNING, sessions = 4, budget = GoalBudget(15, 5, 60))
        val a = GoalPlanner.after(g, end(EndKind.MAX_STEPS), now, tehran)
        assertEquals(GoalState.FAILED, a.goal.state); assertEquals(GoalNote.BUDGET, a.goal.note); assertEquals(GoalState.FAILED, a.result)
    }

    @Test fun time_budget_exhausted() {
        val g = goal(state = GoalState.RUNNING, usedMs = 59 * 60_000L, budget = GoalBudget(15, 50, 60))
        assertEquals(GoalState.FAILED, GoalPlanner.after(g, end(EndKind.TIME_BUDGET, dur = 120_000), now, tehran).goal.state)
        assertEquals(60_000L, GoalPlanner.sessionLimitMs(g))
        assertEquals(60 * 60_000L, GoalPlanner.sessionLimitMs(goal()))
    }

    @Test fun repeated_errors_fail_the_cycle() {
        var g = goal(state = GoalState.RUNNING, budget = GoalBudget(15, 50, 600))
        repeat(2) { g = GoalPlanner.after(g, end(EndKind.ERROR), now, tehran).goal.copy(state = GoalState.RUNNING) }
        assertEquals(2, g.failures)
        val a = GoalPlanner.after(g, end(EndKind.ERROR), now, tehran)
        assertEquals(GoalState.FAILED, a.goal.state); assertTrue(a.goal.note.startsWith(GoalNote.ERRORS))
        // a good session in between resets the count
        val ok = GoalPlanner.after(goal(state = GoalState.RUNNING, failures = 2), end(EndKind.MAX_STEPS), now, tehran)
        assertEquals(0, ok.goal.failures)
    }

    @Test fun guard_returns_to_waiting_and_rechecks() {
        val a = GoalPlanner.after(goal(state = GoalState.RUNNING), SessionEnd(EndKind.GUARD, Checkpoint("g1"), 1000, GoalGuards.LOW_BATTERY), now, tehran)
        assertEquals(GoalState.PENDING, a.goal.state); assertEquals(now + GoalPlanner.RECHECK_MS, a.goal.nextAt)
        assertEquals("guard:low-battery", a.goal.note); assertEquals(1, a.goal.sessions)
    }

    @Test fun pause_and_cancel_from_session() {
        assertEquals(GoalState.PAUSED, GoalPlanner.after(goal(state = GoalState.RUNNING), end(EndKind.PAUSED), now, tehran).goal.state)
        val c = GoalPlanner.after(goal(state = GoalState.RUNNING, sessions = 3, usedMs = 5), end(EndKind.CANCELLED), now, tehran).goal
        assertEquals(GoalState.PAUSED, c.state); assertEquals(0, c.sessions); assertEquals(GoalNote.CANCELLED, c.note)
    }

    @Test fun approval_hold_keeps_waiting_and_marks_ask_not_live() {
        val g = goal(state = GoalState.WAITING_APPROVAL).copy(pending = PendingAsk("delete_path", "{}", "delete", "k", now, live = true))
        val a = GoalPlanner.after(g, end(EndKind.APPROVAL_HOLD), now, tehran)
        assertEquals(GoalState.WAITING_APPROVAL, a.goal.state)
        assertFalse(a.goal.pending!!.live); assertNull(a.goal.nextAt)
    }

    @Test fun effective_level_needs_confirmed_auto() {
        assertEquals(ApprovalLevel.SENSITIVE, goal().copy(approval = ApprovalLevel.AUTO, autoConfirmed = false).effectiveLevel)
        assertEquals(ApprovalLevel.AUTO, goal().copy(approval = ApprovalLevel.AUTO, autoConfirmed = true).effectiveLevel)
        assertEquals(ApprovalLevel.ALWAYS, goal().copy(approval = ApprovalLevel.ALWAYS).effectiveLevel)
    }

    @Test fun budget_clamp() {
        assertEquals(GoalBudget(3, 1, 5), GoalBudget(0, 0, 0).clamp())
        assertEquals(GoalBudget(40, 50, 1440), GoalBudget(999, 999, 99_999).clamp())
    }

    // ------------------------------------------------------------------ queue

    @Test fun queue_caps_at_one_and_orders_by_due_time() {
        val a = goal("a", nextAt = now - 10, created = 5); val b = goal("b", nextAt = now - 100, created = 9); val c = goal("c", nextAt = now + 1000)
        val all = listOf(a, b, c)
        assertEquals(listOf("b", "a"), GoalQueue.due(all, now).map { it.id })
        assertEquals("b", GoalQueue.pick(all, now, 0, false)?.id)
        assertNull("one live session at a time", GoalQueue.pick(all, now, 1, false))
        assertNull("the user's agent run comes first", GoalQueue.pick(all, now, 0, true))
        assertEquals("a", GoalQueue.pick(all, now, 0, false) { it.id != "b" }?.id)
        assertEquals(2, GoalQueue.position(all, now, "a")); assertEquals(0, GoalQueue.position(all, now, "c"))
        assertEquals(1, GoalQueue.MAX_CONCURRENT)
    }

    @Test fun queue_ignores_paused_and_unscheduled() {
        val all = listOf(goal("p", state = GoalState.PAUSED), goal("n", nextAt = null), goal("d", state = GoalState.DONE))
        assertTrue(GoalQueue.due(all, now).isEmpty())
    }

    @Test fun orphans_and_stale_asks_after_a_kill() {
        val r = goal("r", state = GoalState.RUNNING); val live = goal("live", state = GoalState.RUNNING)
        val w = goal("w", state = GoalState.WAITING_APPROVAL).copy(pending = PendingAsk("x", "", "", "k", 1, live = true))
        assertEquals(listOf("r"), GoalQueue.orphans(listOf(r, live, w), "live").map { it.id })
        assertEquals(listOf("w"), GoalQueue.staleAsks(listOf(r, w), null).map { it.id })
    }

    // ------------------------------------------------------------------ checkpoints

    @Test fun checkpoint_json_roundtrip() {
        val c = Checkpoint("g1", 2, 3, CheckpointStatus.BLOCKED, "۲۰ فایل منتقل شد", listOf("بقیه"), listOf("/sdcard/Download/Images"),
            listOf("k1"), listOf("delete_path x"), 77, listOf("run-1"))
        assertEquals(c, Checkpoint.fromJson(JSONObject(c.toJson().toString())))
        assertNull(Checkpoint.fromJson(JSONObject().put("x", 1)))
    }

    @Test fun checkpoint_from_tool_args_accepts_strings_and_arrays() {
        val a = JSONObject().put("status", "DONE").put("progress", "تمام").put("next_steps", "یک\n- دو").put("files", org.json.JSONArray().put("a.txt").put("b.txt"))
        val c = Checkpoint.fromArgs("g", 1, 2, a, 5)
        assertEquals(CheckpointStatus.DONE, c.status); assertEquals(listOf("یک", "دو"), c.next); assertEquals(listOf("a.txt", "b.txt"), c.files)
        assertEquals(CheckpointStatus.CONTINUE, Checkpoint.fromArgs("g", 1, 1, JSONObject().put("status", "??"), 0).status)
        assertEquals("خلاصه", Checkpoint.fromArgs("g", 1, 1, JSONObject().put("summary", "خلاصه"), 0).progress)
    }

    @Test fun checkpoint_from_text_tag_even_unclosed() {
        val (clean, c) = Checkpoint.fromText("g", 1, 1, "کار ادامه دارد.\n<checkpoint>{\"status\":\"continue\",\"progress\":\"نیمه\",\"next_steps\":\"بقیه\"}</checkpoint>", 9)
        assertEquals("کار ادامه دارد.", clean); assertEquals("نیمه", c!!.progress); assertEquals(listOf("بقیه"), c.next)
        val (_, c2) = Checkpoint.fromText("g", 1, 1, "x <checkpoint>{\"status\":\"done\",\"progress\":\"ok\"", 9)
        assertEquals(CheckpointStatus.DONE, c2!!.status)
        assertNull(Checkpoint.fromText("g", 1, 1, "no tag", 0).second)
    }

    @Test fun checkpoint_merge_keeps_files_runs_and_answers() {
        val a = Checkpoint("g", 1, 1, progress = "p1", next = listOf("n1"), files = listOf("a"), denied = listOf("d"), runs = listOf("r1"))
        val b = Checkpoint("g", 1, 2, progress = "", files = listOf("b", "a"), runs = listOf("r2"))
        val m = a.then(b)
        assertEquals(listOf("a", "b"), m.files); assertEquals(listOf("r1", "r2"), m.runs); assertEquals(listOf("d"), m.denied)
        assertEquals("p1", m.progress); assertEquals(listOf("n1"), m.next); assertEquals(2, m.session)
        assertTrue(a.then(b.copy(status = CheckpointStatus.DONE)).next.isEmpty())
    }

    @Test fun resume_prompt_carries_the_checkpoint() {
        val ck = Checkpoint("g1", 1, 1, progress = "۱۰ فایل منتقل شد", next = listOf("بقیهٔ PDFها"), files = listOf("/sdcard/Download/Docs"),
            approved = listOf("delete_path:{path=x}"), denied = listOf("run_shell rm -rf"))
        val t = GoalPrompt.task(goal(), ck, "دیروز ۵ فایل")
        assertTrue(t.startsWith("هدف: مرتب کردن"))
        assertTrue("CHECKPOINT from session 1" in t); assertTrue("۱۰ فایل منتقل شد" in t); assertTrue("- بقیهٔ PDFها" in t)
        assertTrue("ALLOWED" in t && "delete_path:{path=x}" in t); assertTrue("DENIED" in t)
        assertTrue("previous run" in t && "دیروز ۵ فایل" in t)
        assertTrue("first session" in GoalPrompt.task(goal(), null, null))
    }

    @Test fun system_prompt_names_session_budget_and_tool() {
        val s = GoalPrompt.system(goal(budget = GoalBudget(12, 4, 30)), 2, 12)
        assertTrue("session 2 of at most 4" in s); assertTrue("12 steps" in s); assertTrue(GoalPrompt.TOOL in s)
        assertTrue("/root/armanx-agent/goals/g1" in s)
        assertEquals(GoalPrompt.TOOL, GoalPrompt.SPEC.json().getJSONObject("function").getString("name"))
    }

    @Test fun files_touched_by_successful_writes_moves_copies() {
        fun st(tool: String, args: String, status: StepStatus = StepStatus.DONE) = AgentStep(1, status, tool = tool, args = args)
        val steps = listOf(st("write_file", "{\"path\":\"report.md\"}"), st("move_path", "{\"src\":\"/sdcard/Download/a.jpg\",\"dest\":\"/sdcard/Download/Images/a.jpg\"}"),
            st("copy_path", "{\"src\":\"a\",\"dest\":\"b\"}", StepStatus.FAILED), st("read_file", "{\"path\":\"x\"}"), st("write_file", "{\"path\":\"report.md\"}"))
        assertEquals(listOf("/root/armanx-agent/report.md", "/sdcard/Download/Images/a.jpg"), GoalFiles.touched(steps))
    }

    @Test fun fallback_checkpoint_status_from_end_kind() {
        assertEquals(CheckpointStatus.DONE, GoalPlanner.fallbackCheckpoint(goal(), 1, EndKind.ANSWER, "x", emptyList(), 0).status)
        assertEquals(CheckpointStatus.CONTINUE, GoalPlanner.fallbackCheckpoint(goal(), 1, EndKind.MAX_STEPS, "x", listOf("f"), 0).status)
    }

    @Test fun goal_json_roundtrip_and_bad_json() {
        val g = goal(schedule = GoalSchedule.everyHours(2, 10)).copy(model = GoalModel(true, "deepseek/deepseek-chat"), approval = ApprovalLevel.AUTO,
            autoConfirmed = true, conditions = GoalConditions(true, true, 30, false), note = "guard:thermal", lastResult = "done", cycleStart = 4,
            pending = PendingAsk("t", "a", "r", "k", 3, false))
        assertEquals(g.toJson().toString(), Goal.fromJson(JSONObject(g.toJson().toString()))!!.toJson().toString())
        assertNull(Goal.fromJson(JSONObject().put("title", "no id")))
        assertNotNull(Goal.fromJson(JSONObject().put("id", "x")))
        assertEquals(GoalState.PENDING, GoalState.from("weird"))
    }
}
