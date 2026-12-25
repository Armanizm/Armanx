package com.ayar.agent.selftest

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.4 «خودآزمایی»: the runner isolates checks (failures, throws, timeouts, dependencies, stop) and always cleans up. */
class SelfTestCoreTest {
    private fun check(id: String, level: TestLevel = TestLevel.QUICK, timeout: Long = 2_000, needs: List<String> = emptyList(), body: suspend CheckScope.() -> Outcome) =
        SelfCheck(id, "fa $id", "en $id", level, timeout, needs, body = body)

    @Test fun statuses_errors_timeouts_and_dependencies() = runBlocking {
        val updates = ArrayList<List<CheckResult>>()
        val r = SelfTestRunner(listOf(
            check("ok") { note("hello"); Outcome.pass("fine") },
            check("warn") { Outcome.warn("careful") },
            check("boom") { throw IllegalStateException("kaput") },
            check("oom") { throw OutOfMemoryError("big") },
            check("slow", timeout = 200) { delay(5_000); Outcome.pass() },
            check("after", needs = listOf("boom")) { Outcome.pass() },
            check("after-ok", needs = listOf("warn")) { Outcome.pass() },
            check("full", level = TestLevel.FULL) { Outcome.pass() },
        ), SelfTestOptions(TestLevel.QUICK), onUpdate = { updates += it }, io = Dispatchers.Default).run()
        val by = r.associateBy { it.id }
        assertEquals(CheckStatus.PASS, by["ok"]!!.status); assertEquals(listOf("hello"), by["ok"]!!.notes)
        assertEquals(CheckStatus.WARN, by["warn"]!!.status)
        assertEquals(CheckStatus.FAIL, by["boom"]!!.status); assertTrue(by["boom"]!!.detail.contains("kaput")); assertTrue(by["boom"]!!.error!!.isNotBlank())
        assertEquals(CheckStatus.FAIL, by["oom"]!!.status) // an Error does not escape
        assertEquals(CheckStatus.FAIL, by["slow"]!!.status); assertTrue(by["slow"]!!.detail.startsWith("timeout"))
        assertEquals(CheckStatus.SKIP, by["after"]!!.status); assertTrue(by["after"]!!.detail.startsWith("needs boom"))
        assertEquals(CheckStatus.PASS, by["after-ok"]!!.status)
        assertEquals(SelfTestRunner.ONLY_FULL, by["full"]!!.detail)
        assertTrue(updates.any { u -> u.any { it.status == CheckStatus.RUNNING } })
    }

    @Test fun stop_skips_the_rest_and_still_cleans_up() = runBlocking {
        var cleaned = false
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val runner = SelfTestRunner(listOf(
            check("one") { cleanup.add("tmp") { cleaned = true }; Outcome.pass() },
            check("two", timeout = 10_000) { started.complete(Unit); delay(10_000); Outcome.pass() },
            check("three") { Outcome.pass() },
        ), SelfTestOptions(), io = Dispatchers.Default)
        val job = async(Dispatchers.Default) { runCatching { runner.run() } }
        started.await(); delay(50)
        job.cancel(); runCatching { job.await() }
        delay(300)
        assertTrue(runner.stopped)
        val s = runner.snapshot().associateBy { it.id }
        assertEquals(CheckStatus.PASS, s["one"]!!.status)
        assertEquals(CheckStatus.SKIP, s["three"]!!.status); assertEquals(SelfTestRunner.STOPPED, s["three"]!!.detail)
        assertTrue(cleaned); assertEquals(listOf("✓ tmp"), runner.cleanupLines)
    }

    @Test fun cleanup_runs_newest_first_and_survives_failures() = runBlocking {
        val c = Cleanup(); val order = ArrayList<String>()
        c.add("a") { order += "a" }; c.add("b") { throw RuntimeException("no") }; c.add("c") { order += "c" }
        val lines = c.runAll(dispatcher = Dispatchers.Default)
        assertEquals(listOf("c", "a"), order)
        assertTrue(lines[1].startsWith("✗ b: RuntimeException"))
        assertEquals(0, c.size)
    }

    @Test fun report_redacts_addresses_and_user_files_but_keeps_versions() {
        val t = SelfTestRedact.text("ip 192.168.1.20 loop 127.0.0.1 mac aa:bb:cc:dd:ee:ff version 1.2.3.4 /sdcard/Download/secret-plan.pdf /sdcard/Download/Armanx/selftest/a.txt serial=XYZ123")
        assertTrue(t.contains("‹ip›")); assertTrue(t.contains("127.0.0.1")); assertTrue(t.contains("‹mac›"))
        assertTrue(t.contains("version 1.2.3.4")); assertFalse(t.contains("secret-plan")); assertTrue(t.contains("Armanx/selftest/a.txt"))
        assertFalse(t.contains("XYZ123"))
    }

    @Test fun report_counts_and_headline() {
        val res = listOf(CheckResult("a", "", "", CheckStatus.PASS), CheckResult("b", "", "", CheckStatus.FAIL, "x"), CheckResult("c", "", "", CheckStatus.SKIP))
        val rep = SelfTestReport(TestLevel.FULL, 0, 1000, res, listOf("app" to "3.4"), emptyList(), stopped = true)
        assertEquals("self-test full: ✓ 1 pass · ⚠ 0 warning · ✗ 1 failed · ⏭ 1 skipped (stopped)", rep.headline)
        assertTrue(rep.short().length <= com.ayar.agent.crash.ReportText.COMPACT_CAP)
    }
}
