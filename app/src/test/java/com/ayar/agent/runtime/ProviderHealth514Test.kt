package com.ayar.agent.runtime

import com.ayar.agent.api.ModelInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** 5.14 «چک سلامت ارائه‌دهنده‌ها»: classification, fresh-red skip + expiry, manual pick, storage hygiene. */
class ProviderHealth514Test {
    private val now = 1_800_000_000_000L

    private fun entry(id: String, level: ProviderHealth.Level, checkedAt: Long = now) =
        ProviderHealth.Entry(id, level, ProviderHealth.Reason.OK, 500L, checkedAt)

    @Test fun classificationGreenYellowRed() {
        fun c(test: FreeProviders.Test, latency: Long) =
            ProviderHealth.classify("groq-free", test, latency, now)
        assertEquals(ProviderHealth.Level.GREEN, c(FreeProviders.Test.Ok, 850).level)
        assertEquals(ProviderHealth.Reason.OK, c(FreeProviders.Test.Ok, 850).reason)
        // slow but answering, and quota / temporary limit: yellow
        assertEquals(ProviderHealth.Level.YELLOW, c(FreeProviders.Test.Ok, ProviderHealth.SLOW_MS + 1).level)
        assertEquals(ProviderHealth.Reason.SLOW, c(FreeProviders.Test.Ok, ProviderHealth.SLOW_MS + 1).reason)
        assertEquals(ProviderHealth.Level.YELLOW, c(FreeProviders.Test.Quota, 300).level)
        assertEquals(ProviderHealth.Reason.QUOTA, c(FreeProviders.Test.Quota, 300).reason)
        // key refused, server error, no connection, timeout: red with a short reason code
        assertEquals(ProviderHealth.Reason.BAD_KEY, c(FreeProviders.Test.BadKey, 300).reason)
        assertEquals(ProviderHealth.Level.RED, c(FreeProviders.Test.BadKey, 300).level)
        assertEquals(ProviderHealth.Reason.SERVER, c(FreeProviders.Test.Failed("HTTP 503"), 300).reason)
        assertEquals(ProviderHealth.Reason.NETWORK, c(FreeProviders.Test.Failed("UnknownHostException"), 300).reason)
        assertEquals(ProviderHealth.Reason.TIMEOUT, c(FreeProviders.Test.Failed("SocketTimeoutException"), 300).reason)
        assertEquals(ProviderHealth.Reason.FAILED, c(FreeProviders.Test.Failed("SSLException"), 300).reason)
        // latency and time are kept for the card; a negative latency never shows
        assertEquals(850L, c(FreeProviders.Test.Ok, 850).latencyMs)
        assertEquals(0L, c(FreeProviders.Test.Ok, -5).latencyMs)
        assertEquals(now, c(FreeProviders.Test.Ok, 850).checkedAt)
    }

    @Test fun onlyActiveAndNotHiddenAreChecked() {
        val saved = mapOf(
            FreeProviders.Provider.GROQ to FreeProviders.Saved(hasKey = true),
            FreeProviders.Provider.GEMINI to FreeProviders.Saved(hasKey = false), // no key: off, not probed
            FreeProviders.Provider.KILO to FreeProviders.Saved(hasKey = false), // keyless: probed
            FreeProviders.Provider.CLOUDFLARE to FreeProviders.Saved(hasKey = true), // no account id: not probed
            FreeProviders.Provider.ZAI to FreeProviders.Saved(hasKey = true),
        )
        val remote = ProviderStatus.parse(
            """{"schema":1,"providers":{"zai-free":{"status":"hidden","reason_en":"Gone"},
              "groq-free":{"status":"degraded","reason_en":"Slow"}}}""")!!
        val targets = ProviderHealth.checkable(saved, remote).map { it.id }
        // hidden from afar never enters the check; degraded still does
        assertEquals(listOf("groq-free", "kilo-free"), targets)
    }

    @Test fun freshRedSkipsFallbackThenExpires() {
        val map = mapOf(
            "groq-free" to entry("groq-free", ProviderHealth.Level.RED),
            "kilo-free" to entry("kilo-free", ProviderHealth.Level.YELLOW),
            "gemini-free" to entry("gemini-free", ProviderHealth.Level.GREEN),
        )
        val active = setOf("groq-free", "kilo-free", "gemini-free")
        // fresh red is out of the chain; yellow and green stay
        assertEquals(setOf("kilo-free", "gemini-free"), ProviderHealth.fallbackIds(active, map, now))
        assertEquals(setOf("groq-free"), ProviderHealth.redSkipIds(map, now + ProviderHealth.RED_SKIP_MS - 1))
        // after the skip window the provider is tried again by itself
        assertEquals(active, ProviderHealth.fallbackIds(active, map, now + ProviderHealth.RED_SKIP_MS))
        // a new green check brings it back at once
        val back = map + ("groq-free" to entry("groq-free", ProviderHealth.Level.GREEN, now + 60_000L))
        assertEquals(active, ProviderHealth.fallbackIds(active, back, now + 60_000L))
    }

    @Test fun manualPickIsNeverBlocked() {
        // a red provider's models stay in the picker: only the fallback chain skips it
        val models = listOf(
            ModelInfo("groq-free", "m1", "M1", "Groq", true),
            ModelInfo("kilo-free", "m2", "M2", "Kilo", true),
        )
        assertEquals(models, ProviderStatus.visibleModels(models, emptyMap()))
        val map = mapOf("groq-free" to entry("groq-free", ProviderHealth.Level.RED))
        assertEquals(setOf("kilo-free"),
            ProviderHealth.fallbackIds(setOf("groq-free", "kilo-free"), map, now))
        // and the stored result itself carries nothing but level/reason/latency/time
        val encoded = ProviderHealth.encode(map)
        assertFalse(encoded.contains("key", ignoreCase = true))
        assertFalse(encoded.contains("Bearer"))
    }

    @Test fun storageRoundTripAndMalformedCache() {
        val map = mapOf(
            "groq-free" to ProviderHealth.Entry("groq-free", ProviderHealth.Level.YELLOW,
                ProviderHealth.Reason.QUOTA, 1_200L, now),
            "kilo-free" to entry("kilo-free", ProviderHealth.Level.GREEN),
        )
        assertEquals(map, ProviderHealth.decode(ProviderHealth.encode(map)))
        // malformed cache = no health shown, nothing skipped, never a crash
        assertTrue(ProviderHealth.decode("not json").isEmpty())
        assertTrue(ProviderHealth.decode("").isEmpty())
        assertTrue(ProviderHealth.decode("""{"schema":2,"providers":{}}""").isEmpty())
        // unknown ids and bad levels drop out; the rest survives
        val mixed = ProviderHealth.decode(
            """{"schema":1,"providers":{
              "llm7":{"level":"red","reason":"failed","latencyMs":1,"checkedAt":$now},
              "groq-free":{"level":"banana","reason":"ok","latencyMs":1,"checkedAt":$now},
              "kilo-free":{"level":"green","reason":"ok","latencyMs":42,"checkedAt":$now}}}""")
        assertEquals(setOf("kilo-free"), mixed.keys)
        assertEquals(42L, mixed["kilo-free"]!!.latencyMs)
    }

    @Test fun staleResultStopsShowing() {
        val fresh = entry("groq-free", ProviderHealth.Level.GREEN)
        assertTrue(ProviderHealth.displayable(fresh, now))
        assertTrue(ProviderHealth.displayable(fresh, now + ProviderHealth.DISPLAY_MS - 1))
        assertFalse(ProviderHealth.displayable(fresh, now + ProviderHealth.DISPLAY_MS))
        assertFalse(ProviderHealth.displayable(null, now))
    }

    @Test fun checkAllRunsBoundedAndSurvivesAThrow() {
        val inFlight = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val ids = (1..9).map { "groq-free" } // same id: the map keeps one, the bound is what matters
        val out = ProviderHealth.checkAll(ids, concurrency = 3) { id ->
            val n = inFlight.incrementAndGet()
            peak.updateAndGet { maxOf(it, n) }
            try {
                Thread.sleep(30)
                if (n == 2) throw IllegalStateException("boom")
                entry(id, ProviderHealth.Level.GREEN)
            } finally {
                inFlight.decrementAndGet()
            }
        }
        assertTrue("peak concurrency ${peak.get()} over the cap", peak.get() <= 3)
        assertEquals(setOf("groq-free"), out.keys)
        assertTrue(ProviderHealth.checkAll(emptyList()) { entry(it, ProviderHealth.Level.GREEN) }.isEmpty())
    }
}
