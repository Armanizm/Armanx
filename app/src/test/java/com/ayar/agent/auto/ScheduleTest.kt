package com.ayar.agent.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class ScheduleTest {
    private val tehran = ZoneId.of("Asia/Tehran")
    private val ny = ZoneId.of("America/New_York")
    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int, z: ZoneId = tehran) = ZonedDateTime.of(y, mo, d, h, mi, 0, 0, z).toInstant().toEpochMilli()
    private fun at(millis: Long?, z: ZoneId = tehran) = millis?.let { java.time.Instant.ofEpochMilli(it).atZone(z).toLocalDateTime() }

    @Test fun dailyLaterTodayOrTomorrow() {
        val s = Schedule.Daily(LocalTime.of(9, 0))
        assertEquals(LocalDateTime.of(2026, 12, 17, 9, 0), at(s.next(ms(2026, 12, 17, 8, 59), tehran)))
        assertEquals(LocalDateTime.of(2026, 12, 18, 9, 0), at(s.next(ms(2026, 12, 17, 9, 0), tehran))) // strictly after
        assertEquals(LocalDateTime.of(2026, 12, 18, 9, 0), at(s.next(ms(2026, 12, 17, 12, 0), tehran)))
    }

    @Test fun weeklyPicksNextChosenDay() {
        // 2026-12-17 is a Thursday
        val s = Schedule.Weekly(setOf(DayOfWeek.SATURDAY, DayOfWeek.MONDAY), LocalTime.of(18, 30))
        assertEquals(LocalDateTime.of(2026, 12, 19, 18, 30), at(s.next(ms(2026, 12, 17, 10, 0), tehran)))
        assertEquals(LocalDateTime.of(2026, 12, 21, 18, 30), at(s.next(ms(2026, 12, 19, 18, 30), tehran)))
        val thu = Schedule.Weekly(setOf(DayOfWeek.THURSDAY), LocalTime.of(8, 0))
        assertEquals(LocalDateTime.of(2026, 12, 24, 8, 0), at(thu.next(ms(2026, 12, 17, 9, 0), tehran))) // a week later
        assertNull(Schedule.Weekly(emptySet(), LocalTime.NOON).next(0, tehran))
    }

    @Test fun intervalStaysOnGrid() {
        val anchor = ms(2026, 12, 17, 10, 0)
        val s = Schedule.Interval(90, anchor)
        assertEquals(anchor + 90 * 60_000L, s.next(anchor, tehran))
        assertEquals(anchor + 90 * 60_000L, s.next(anchor - 5_000, tehran))
        assertEquals(anchor + 3 * 90 * 60_000L, s.next(anchor + 2 * 90 * 60_000L + 1, tehran))
        // below the minimum is clamped to 15 min
        assertEquals(anchor + 15 * 60_000L, Schedule.Interval(1, anchor).next(anchor, tehran))
    }

    @Test fun onceInPastIsNull() {
        val s = Schedule.Once(LocalDateTime.of(2026, 12, 20, 7, 15))
        assertEquals(ms(2026, 12, 20, 7, 15), s.next(ms(2026, 12, 17, 0, 0), tehran))
        assertNull(s.next(ms(2026, 12, 21, 0, 0), tehran))
    }

    @Test fun dstGapAndOverlap() {
        // New York springs forward 2027-03-14 02:00 → 03:00: 02:30 does not exist, runs at 03:30
        val s = Schedule.Daily(LocalTime.of(2, 30))
        val n = s.next(ms(2027, 3, 13, 12, 0, ny), ny)
        assertEquals(LocalDateTime.of(2027, 3, 14, 3, 30), at(n, ny))
        // falls back 2027-11-07: 01:30 happens twice, runs once (the earlier)
        val f = Schedule.Daily(LocalTime.of(1, 30)).next(ms(2027, 11, 6, 12, 0, ny), ny)!!
        val second = Schedule.Daily(LocalTime.of(1, 30)).next(f, ny)!!
        assertEquals(LocalDateTime.of(2027, 11, 8, 1, 30), at(second, ny))
    }

    @Test fun jsonRoundTrip() {
        val list = listOf(
            Schedule.Once(LocalDateTime.of(2027, 1, 2, 3, 4)),
            Schedule.Daily(LocalTime.of(23, 59)),
            Schedule.Interval(120, 123456789L),
            Schedule.Weekly(setOf(DayOfWeek.FRIDAY, DayOfWeek.SATURDAY), LocalTime.of(6, 0)),
        )
        for (s in list) assertEquals(s, Schedule.fromJson(s.toJson()))
        assertNull(Schedule.fromJson(org.json.JSONObject("{\"type\":\"nope\"}")))
        assertNull(Schedule.fromJson(null))
    }

    @Test fun taskRoundTripAndConditions() {
        val t = AutoTask("id1", "Nightly", "run tests", "/root/projects/app", "opencode/big-pickle",
            Schedule.Daily(LocalTime.of(2, 0)), Conditions(wifiOnly = true, chargingOnly = true), true, true, 30, 5)
        val back = AutoCodec.decodeTasks(AutoCodec.encodeTasks(listOf(t)))
        assertEquals(listOf(t), back)
        assertEquals(listOf("wifi", "charging"), t.conditions.unmet(onWifi = false, charging = false))
        assertTrue(t.conditions.unmet(onWifi = true, charging = true).isEmpty())
        assertTrue(Conditions().unmet(false, false).isEmpty())
        assertEquals(emptyList<AutoTask>(), AutoCodec.decodeTasks("not json"))
    }

    @Test fun historyCapAndReplace() {
        var h = emptyList<RunRecord>()
        repeat(40) { h = AutoCodec.addRun(h, RunRecord("a", it.toLong(), 1, RunStatus.SUCCESS, "s$it", "ok")) }
        h = AutoCodec.addRun(h, RunRecord("b", 100, 1, RunStatus.FAILED, null, "x"))
        assertEquals(AutoCodec.HISTORY_PER_TASK, h.count { it.taskId == "a" })
        assertEquals(100L, h.first().startedAt) // newest first
        // RUNNING record replaced by its final state (same task + start)
        h = AutoCodec.addRun(h, RunRecord("c", 200, 0, RunStatus.RUNNING, null, ""))
        h = AutoCodec.addRun(h, RunRecord("c", 200, 5000, RunStatus.SUCCESS, "ses", "done"))
        assertEquals(1, h.count { it.taskId == "c" })
        assertEquals(RunStatus.SUCCESS, h.first { it.taskId == "c" }.status)
        assertEquals(h, AutoCodec.decodeHistory(AutoCodec.encodeHistory(h)))
    }

    @Test fun summarize() {
        assertEquals("a b", AutoCodec.summarize("a\n\n  b"))
        assertEquals("see [code] now", AutoCodec.summarize("see ```kotlin\nval x = 1\n``` now"))
        val long = AutoCodec.summarize("x".repeat(500), 100)
        assertEquals(100, long.length); assertTrue(long.endsWith("…"))
        assertEquals("", AutoCodec.summarize(null))
    }

    @Test fun sessionStatus() {
        assertEquals(true, SessionStatusParser.busy("""{"s1":{"type":"busy"}}""", "s1"))
        assertEquals(true, SessionStatusParser.busy("""{"s1":{"type":"retry","attempt":1}}""", "s1"))
        assertEquals(false, SessionStatusParser.busy("""{"s2":{"type":"busy"}}""", "s1"))
        assertEquals(false, SessionStatusParser.busy("""{"s1":{"type":"idle"}}""", "s1"))
        assertNull(SessionStatusParser.busy("<html>", "s1"))
    }
}
