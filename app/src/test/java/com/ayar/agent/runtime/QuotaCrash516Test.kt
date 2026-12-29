package com.ayar.agent.runtime

import com.ayar.agent.crash.CrashIssue
import com.ayar.agent.crash.ReportDoc
import com.ayar.agent.crash.ReportKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 5.16: per-provider daily quota counter + one-tap crash issue preparation. */
class QuotaCrash516Test {

    @Test fun counterAccumulatesPerProvider() {
        var map = emptyMap<String, ProviderQuota.Entry>()
        map = ProviderQuota.record(map, "groq-free", 1L, 1_000L, approx = false)
        map = ProviderQuota.record(map, "groq-free", 2L, 500L, approx = true)
        map = ProviderQuota.record(map, "kilo-free", 1L, 10L, approx = true)
        assertEquals(3L, map["groq-free"]!!.requests)
        assertEquals(1_500L, map["groq-free"]!!.tokens)
        assertTrue(map["groq-free"]!!.approx)
        assertEquals(1L, map["kilo-free"]!!.requests)
        // unknown ids and empty/negative uses never enter the counter
        assertEquals(map, ProviderQuota.record(map, "llm7-free", 5L, 5L, approx = false))
        assertEquals(map, ProviderQuota.record(map, "groq-free", 0L, 0L, approx = false))
        assertEquals(map, ProviderQuota.record(map, "groq-free", -1L, -5L, approx = false))
    }

    @Test fun dailyResetByLocalDate() {
        val map = ProviderQuota.record(emptyMap(), "requesty-free", 7L, 700L, approx = false)
        val json = ProviderQuota.encode("2026-12-29", map)
        assertEquals(7L, ProviderQuota.decode(json, "2026-12-29")["requesty-free"]!!.requests)
        // a new local day reads as empty: yesterday never leaks into today
        assertTrue(ProviderQuota.decode(json, "2026-12-30").isEmpty())
        assertTrue(ProviderQuota.decode("not json", "2026-12-29").isEmpty())
        assertTrue(ProviderQuota.decode("""{"schema":2,"day":"2026-12-29","providers":{}}""", "2026-12-29").isEmpty())
        // unknown ids in a hand-edited cache are dropped, counters are clamped
        val edited = ProviderQuota.decode(
            """{"schema":1,"day":"2026-12-29","providers":{"evil-free":{"requests":9,"tokens":9},"groq-free":{"requests":-3,"tokens":5}}}""",
            "2026-12-29")
        assertEquals(setOf("groq-free"), edited.keys)
        assertEquals(0L, edited["groq-free"]!!.requests)
    }

    @Test fun remainingOnlyForKnownSharedDailyCap() {
        val used = ProviderQuota.Entry(requests = 35L, tokens = 9_000L)
        assertEquals(165L, ProviderQuota.remainingRequests("requesty-free", used))
        assertEquals(200L, ProviderQuota.remainingRequests("requesty-free", null))
        // over the cap never goes negative
        assertEquals(0L, ProviderQuota.remainingRequests("requesty-free", ProviderQuota.Entry(requests = 500L)))
        // hourly / monthly / per-model caps are not invented into a daily remaining
        assertNull(ProviderQuota.remainingRequests("kilo-free", used))
        assertNull(ProviderQuota.remainingRequests("sambanova-free", used))
        assertNull(ProviderQuota.remainingRequests("cohere-free", used))
        assertNull(ProviderQuota.remainingTokens("requesty-free", used))
    }

    @Test fun usageDeltaCountsStepsAndDedupesV1Totals() {
        // v2 step ended: each event is one request with its own tokens
        assertEquals(1L to 300L, ProviderQuota.usageDelta("m-v2-a", 300L, accumulate = true))
        assertEquals(1L to 200L, ProviderQuota.usageDelta("m-v2-a", 200L, accumulate = true))
        // v1 message.updated: running total per message — request once, only the growth after that
        assertEquals(1L to 100L, ProviderQuota.usageDelta("m-v1-a", 100L, accumulate = false))
        assertEquals(0L to 50L, ProviderQuota.usageDelta("m-v1-a", 150L, accumulate = false))
        assertEquals(0L to 0L, ProviderQuota.usageDelta("m-v1-a", 150L, accumulate = false))
        assertEquals(1L to 10L, ProviderQuota.usageDelta("m-v1-b", 10L, accumulate = false))
    }

    @Test fun sessionProviderAttribution() {
        ProviderQuota.noteSession("ses-516", "zai-free")
        assertEquals("zai-free", ProviderQuota.sessionProvider("ses-516"))
        // unknown providers are never remembered (nothing to count them against)
        ProviderQuota.noteSession("ses-516b", "opencode")
        assertNull(ProviderQuota.sessionProvider("ses-516b"))
        assertNull(ProviderQuota.sessionProvider(null))
    }

    private fun crashDoc(log: String): ReportDoc {
        val doc = ReportDoc(ReportKind.CRASH, 1_800_000_000_000L, "java.lang.IllegalStateException: boom")
        doc.add("app", "package: com.ayar.agent\nversion: 5.16 (62)")
        doc.add("device", "device: POCO 2311DRK48G (duchamp)\nandroid: 16 (API 36)")
        doc.add("stack", log)
        return doc
    }

    @Test fun issueCarriesVersionDeviceAndRedactedLog() {
        val secret = "gsk_" + "x".repeat(40)
        val doc = crashDoc("at com.ayar.agent.Foo.bar(Foo.kt:1)\nAuthorization: Bearer $secret\napi_key=$secret")
        val prepared = CrashIssue.prepare(doc, "5.15", "Unknown", listOf(secret))
        assertTrue(prepared.title.contains("5.16"))
        assertTrue(prepared.body.contains("Nova version: 5.16 (62)"))
        assertTrue(prepared.body.contains("Phone: POCO 2311DRK48G (duchamp)"))
        assertFalse(prepared.body.contains(secret))
        assertFalse(prepared.url.contains(secret))
        assertTrue(prepared.url.startsWith("https://github.com/Armanizm/Nova_AI/issues/new?title="))
        assertFalse(prepared.truncated)
    }

    @Test fun issueUrlIsCappedAndSaysSo() {
        // not stack frames: StackText.trim keeps only 14 «at …» frames, so a frame-only log would
        // already fit the URL cap and never exercise the shortening path
        val big = (1..400).joinToString("\n") { "log line $it from com.ayar.agent.Deep with some longer text here" }
        val prepared = CrashIssue.prepare(crashDoc(big), "5.16", "POCO")
        assertTrue(prepared.url.length <= CrashIssue.MAX_URL)
        assertTrue(prepared.truncated)
        assertTrue(prepared.body.contains("shortened"))
    }

    @Test fun preparingAnIssueSendsNothing() {
        // preparation is pure text building: no network, no intent — the dialog opens the link
        // only on the user's confirmation, and dismissing clears the pending marker (CrashUi).
        val prepared = CrashIssue.prepare(crashDoc("at a.B.c(B.kt:1)"), "5.16", "POCO")
        assertTrue(prepared.url.contains("issues/new"))
        assertEquals(prepared.url, CrashIssue.url(prepared.title, prepared.body))
    }
}
