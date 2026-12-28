package com.ayar.agent.auto

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** 4.6 scheduled jobs: plain-words parsing, next run in Tehran time, policy, clock, caps, requests, templates. */
class JobsTest {
    private val teh = ZoneId.of("Asia/Tehran")
    private fun at(s: String) = LocalDateTime.parse(s).atZone(teh).toInstant().toEpochMilli()
    private val now = at("2026-12-28T09:12:00") // a Monday
    private fun p(s: String) = PhraseParser.parse(s, now, teh)

    @Test fun persianPlainWords() {
        assertEquals(Schedule.Daily(LocalTime.of(23, 0)), p("هر شب ساعت ۱۱ فضای گوشی رو بررسی کن و گزارش بده"))
        assertEquals(Schedule.Daily(LocalTime.of(8, 0)), p("هر روز ساعت ۸ صبح"))
        assertEquals(Schedule.Daily(LocalTime.of(8, 30)), p("هر روز ساعت ۸ و نیم صبح"))
        assertEquals(Schedule.Daily(LocalTime.of(17, 0)), p("هر روز ساعت ۵ عصر"))
        assertEquals(Schedule.Daily(LocalTime.of(0, 0)), p("هر شب ساعت ۱۲ شب"))
        assertEquals(Schedule.Daily(LocalTime.of(21, 45)), p("هر شب ساعت ۲۱:۴۵"))
        assertEquals(Schedule.Daily(LocalTime.of(22, 0)), p("هر شب ساعت ده"))
        assertEquals(Schedule.Interval(180, now), p("هر ۳ ساعت یک بار"))
        assertEquals(Schedule.Interval(120, now), p("هر دو ساعت"))
        assertEquals(Schedule.Interval(60, now), p("هر ساعت"))
        assertEquals(Schedule.Weekly(setOf(DayOfWeek.SATURDAY), LocalTime.of(9, 0)), p("شنبه‌ها ساعت ۹ صبح"))
        assertEquals(Schedule.Weekly(setOf(DayOfWeek.SUNDAY, DayOfWeek.WEDNESDAY), LocalTime.of(20, 0)), p("هر هفته یکشنبه و چهارشنبه ساعت ۸ شب"))
        assertEquals(Schedule.Weekly(setOf(DayOfWeek.TUESDAY), LocalTime.of(10, 0)), p("سه‌شنبه‌ها ساعت ۱۰"))
        assertEquals(Schedule.Once(LocalDateTime.parse("2026-12-29T10:00")), p("فردا ساعت ۱۰"))
        assertEquals(Schedule.Once(LocalDateTime.parse("2026-12-28T23:00")), p("امشب ساعت ۱۱"))
        assertNull(p("فضای گوشی رو بررسی کن"))
        assertNull(p("هر هفته")) // weekly without a day
    }

    @Test fun englishPlainWords() {
        assertEquals(Schedule.Daily(LocalTime.of(19, 0)), p("every day at 7pm"))
        assertEquals(Schedule.Daily(LocalTime.of(23, 0)), p("every night at 11"))
        assertEquals(Schedule.Daily(LocalTime.of(6, 30)), p("daily at 06:30"))
        assertEquals(Schedule.Interval(360, now), p("every 6 hours"))
        assertEquals(Schedule.Weekly(setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), LocalTime.of(9, 0)), p("every Monday and Friday at 9am"))
        assertEquals(Schedule.Once(LocalDateTime.parse("2026-12-29T07:00")), p("tomorrow at 7am"))
        assertEquals(Schedule.Once(LocalDateTime.parse("2026-12-29T08:00")), p("at 8am")) // 08:00 already passed today
    }

    @Test fun nextRunInTehranTime() {
        // Iran has no DST since 2022: the offset stays +03:30 all year
        val d = Schedule.Daily(LocalTime.of(23, 0))
        assertEquals(at("2026-12-28T23:00:00"), d.next(now, teh))
        assertEquals(at("2026-12-29T23:00:00"), d.next(at("2026-12-28T23:00:00"), teh))
        assertEquals(at("2027-03-22T23:00:00"), d.next(at("2027-03-22T12:00:00"), teh))
        assertEquals(at("2027-06-22T23:00:00") - at("2027-06-21T23:00:00"), 24 * 3600_000L)
        val w = Schedule.Weekly(setOf(DayOfWeek.SATURDAY), LocalTime.of(9, 0))
        assertEquals(at("2027-01-02T09:00:00"), w.next(now, teh))
        val i = Schedule.Interval(180, now)
        assertEquals(now + 3 * 3600_000L, i.next(now, teh))
        assertEquals(now + 6 * 3600_000L, i.next(now + 3 * 3600_000L, teh))
        assertNull(Schedule.Once(LocalDateTime.parse("2026-12-28T08:00")).next(now, teh))
        assertEquals("+03:30", teh.rules.getOffset(java.time.Instant.ofEpochMilli(at("2027-06-01T12:00:00"))).id)
    }

    @Test fun plainPersianDescription() {
        assertEquals("هر شب ساعت ۲۳:۰۰", SchedulePhrase.describe(Schedule.Daily(LocalTime.of(23, 0)), true))
        assertEquals("هر روز ساعت ۸:۰۰", SchedulePhrase.describe(Schedule.Daily(LocalTime.of(8, 0)), true))
        assertEquals("هر ۳ ساعت", SchedulePhrase.describe(Schedule.Interval(180, 0), true))
        assertEquals("شنبه‌ها، چهارشنبه‌ها ساعت ۹:۰۰",
            SchedulePhrase.describe(Schedule.Weekly(setOf(DayOfWeek.WEDNESDAY, DayOfWeek.SATURDAY), LocalTime.of(9, 0)), true))
        assertEquals("یک بار، ۲۰۲۶/۱۲/۲۹ ساعت ۱۰:۰۰", SchedulePhrase.describe(Schedule.Once(LocalDateTime.parse("2026-12-29T10:00")), true))
        assertEquals("Every Saturday, Wednesday at 09:00",
            SchedulePhrase.describe(Schedule.Weekly(setOf(DayOfWeek.WEDNESDAY, DayOfWeek.SATURDAY), LocalTime.of(9, 0)), false))
        assertEquals("Every 3 hours", SchedulePhrase.describe(Schedule.Interval(180, 0), false))
    }

    @Test fun policyNeverGoesBeyondWhatWasConfirmed() {
        val allow = setOf(JobPerms.BASH, JobPerms.READ)
        assertEquals(JobDecision.APPROVE, JobPolicy.decide("bash", listOf("df -h"), allow))
        assertEquals(JobDecision.APPROVE, JobPolicy.decide("read", listOf("/root/a.txt"), allow))
        assertEquals(JobDecision.ASK, JobPolicy.decide("edit", listOf("/root/a.txt"), allow))
        assertEquals(JobDecision.ASK, JobPolicy.decide("webfetch", listOf("https://x"), allow))
        assertEquals(JobDecision.ASK, JobPolicy.decide("something_new", emptyList(), allow))
        assertEquals(JobDecision.ASK, JobPolicy.decide("bash", listOf("ls"), emptySet()))
        // deletions are always declined, even for a legacy «approve everything» task
        assertEquals(JobDecision.REJECT, JobPolicy.decide("bash", listOf("rm -rf /sdcard/DCIM"), allow))
        assertEquals(JobDecision.REJECT, JobPolicy.decide("bash", listOf("rm x"), setOf(JobPerms.ALL)))
        assertEquals(JobDecision.REJECT, JobPolicy.decide("armanx_schedule_delete", emptyList(), setOf(JobPerms.TOOLS)))
        assertEquals(JobDecision.APPROVE, JobPolicy.decide("armanx_memory_search", emptyList(), setOf(JobPerms.TOOLS)))
        assertEquals(JobDecision.APPROVE, JobPolicy.decide("edit", listOf("a"), setOf(JobPerms.ALL)))
    }

    @Test fun approvalPausesTheRuntimeClockAndTimesOut() {
        val c = JobClock(maxRunMs = 10 * 60_000L, approvalTimeoutMs = 30 * 60_000L, start = 0)
        assertNull(c.tick(5 * 60_000L, waiting = false))
        assertNull(c.tick(6 * 60_000L, waiting = true))            // paused: waiting for the user
        assertNull(c.tick(30 * 60_000L, waiting = true))           // 24 min of waiting does not count
        assertNull(c.tick(31 * 60_000L, waiting = false))          // answered → resumes
        assertEquals(6 * 60_000L, c.activeMs)
        assertEquals(JobClock.Expired.RUNTIME, c.tick(36 * 60_000L, waiting = false))
        val c2 = JobClock(10 * 60_000L, 30 * 60_000L, 0)
        c2.tick(60_000L, waiting = true)
        assertEquals(JobClock.Expired.APPROVAL, c2.tick(31 * 60_000L, waiting = true))
    }

    @Test fun dailyCapCountsAutomaticRunsOfToday() {
        val today = now - 3600_000L
        val yesterday = at("2026-12-27T22:00:00")
        val h = listOf(
            RunRecord("a", today, 1, RunStatus.SUCCESS, null, ""),
            RunRecord("b", today + 1, 1, RunStatus.FAILED, null, ""),
            RunRecord("a", today + 2, 1, RunStatus.SUCCESS, null, "", manual = true), // run now: not counted
            RunRecord("a", today + 3, 0, RunStatus.SKIPPED, null, "daily-cap"),       // skipped: not counted
            RunRecord("a", yesterday, 1, RunStatus.SUCCESS, null, ""),
        )
        assertEquals(2, JobCaps.runsToday(h, now, teh))
        assertTrue(JobCaps.capReached(h, now, teh, 2))
        assertFalse(JobCaps.capReached(h, now, teh, 3))
        assertEquals(10, JobCaps.DEFAULT_MAX_MINUTES)
    }

    @Test fun requestFromTheChatModelIsOnlyADraft() {
        val json = """{"op":"create","request":"r1","title":"گزارش فضا","prompt":"df -h","schedule":{"type":"daily","time":"23:00"},
            "mode":"online","permissions":["bash","read","*","rm"],"max_minutes":500}"""
        val r = JobRequest.parse(json, now, teh) as JobRequest.Create
        assertEquals(Schedule.Daily(LocalTime.of(23, 0)), r.draft.schedule)
        assertEquals(setOf("bash", "read"), r.draft.allow) // "*" can never come from the model
        assertEquals(120, r.draft.maxMinutes)
        assertEquals("chat", r.draft.source)
        val t = r.draft.toTask("id1", now)
        assertFalse(t.autoApprove)
        assertEquals(setOf("bash", "read"), t.allow)
        assertEquals(t, AutoTask.fromJson(t.toJson()))
        val w = JobRequest.parse("""{"title":"x","prompt":"y","when":"هر شب ساعت ۱۱","mode":"offline"}""", now, teh) as JobRequest.Create
        assertEquals(Schedule.Daily(LocalTime.of(23, 0)), w.draft.schedule)
        assertTrue(w.draft.offline)
        val wk = JobRequest.parse("""{"title":"x","prompt":"y","schedule":{"type":"weekly","days":["sat","wed"],"time":"9:00"}}""", now, teh) as JobRequest.Create
        assertEquals(Schedule.Weekly(setOf(DayOfWeek.SATURDAY, DayOfWeek.WEDNESDAY), LocalTime.of(9, 0)), wk.draft.schedule)
        val eh = JobRequest.parse("""{"title":"x","prompt":"y","schedule":{"type":"every_hours","hours":4}}""", now, teh) as JobRequest.Create
        assertEquals(Schedule.Interval(240, now), eh.draft.schedule)
        val once = JobRequest.parse("""{"title":"x","prompt":"y","schedule":{"type":"once","time":"08:00"}}""", now, teh) as JobRequest.Create
        assertEquals(Schedule.Once(LocalDateTime.parse("2026-12-29T08:00")), once.draft.schedule)
        assertTrue(JobRequest.parse("""{"title":"x","prompt":"y"}""", now, teh) is JobRequest.Invalid)
        assertTrue(JobRequest.parse("""{"title":"","prompt":"y","when":"daily at 9"}""", now, teh) is JobRequest.Invalid)
        assertTrue(JobRequest.parse("not json", now, teh) is JobRequest.Invalid)
        assertEquals(JobRequest.Delete("r9", "abc"), JobRequest.parse("""{"op":"delete","request":"r9","id":"abc"}""", now, teh))
    }

    @Test fun legacyTasksKeepWhatTheyWereConfirmedWith() {
        val legacy = JSONObject("""{"id":"t1","name":"n","prompt":"p","schedule":{"type":"daily","time":"09:00"},"autoApprove":true}""")
        val t = AutoTask.fromJson(legacy)!!
        assertEquals(setOf(JobPerms.ALL), t.allow)
        assertFalse(t.offline)
        val off = AutoTask.fromJson(JSONObject("""{"id":"t2","schedule":{"type":"daily","time":"09:00"},"autoApprove":false}"""))!!
        assertTrue(off.allow.isEmpty())
    }

    @Test fun templatesAreGenericAndSafe() {
        assertEquals(listOf("storage", "updates", "morning"), JobTemplates.ALL.map { it.key })
        JobTemplates.ALL.forEach { t ->
            assertFalse(JobPerms.ALL in t.allow)
            assertFalse(t.allow.contains(JobPerms.EDIT))
            val d = JobTemplates.draft(t, fa = true)
            assertEquals("template", d.source)
            assertEquals(JobCaps.DEFAULT_MAX_MINUTES, d.maxMinutes)
        }
    }

    @Test fun mirrorForScheduleList() {
        val t = JobDraft("گزارش", "p", Schedule.Daily(LocalTime.of(23, 0))).toTask("j1", now)
        val out = org.json.JSONArray(JobsMirror.encode(listOf(t), { at("2026-12-28T23:00:00") }, { null }, teh))
        val o = out.getJSONObject(0)
        assertEquals("j1", o.getString("id"))
        assertEquals("Every day at 23:00", o.getString("when"))
        assertEquals("2026-12-28T23:00", o.getString("next"))
        assertEquals("online", o.getString("mode"))
    }
}
