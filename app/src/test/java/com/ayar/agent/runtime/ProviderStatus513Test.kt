package com.ayar.agent.runtime

import com.ayar.agent.api.ModelInfo
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 5.13 «فهرست ارائه‌دهنده‌ها از راه دور»: strict parse, hidden/degraded, daily cache, key stays. */
class ProviderStatus513Test {

    @Test fun parsesHiddenAndDegradedWithReasons() {
        val map = ProviderStatus.parse(
            """{"schema":1,"updatedAt":"2026-12-29","providers":{
              "groq-free":{"status":"hidden","reason_fa":"دیگر رایگان نیست","reason_en":"No longer free"},
              "kilo-free":{"status":"degraded","reason_fa":"کند شده","reason_en":"Slow lately"},
              "gemini-free":{"status":"ok"}}}""")!!
        assertEquals(setOf("groq-free"), ProviderStatus.hiddenIds(map))
        assertEquals(setOf("kilo-free"), ProviderStatus.degradedIds(map))
        assertEquals("دیگر رایگان نیست", map["groq-free"]!!.reason(true))
        assertEquals("No longer free", map["groq-free"]!!.reason(false))
        assertEquals(ProviderStatus.Status.OK, map["gemini-free"]!!.status)
    }

    @Test fun unknownIdAndInjectedFieldsAreIgnored() {
        val map = ProviderStatus.parse(
            """{"schema":1,"providers":{
              "llm7":{"status":"hidden","reason_fa":"دیگر رایگان نیست"},
              "evil-free":{"status":"ok","baseURL":"https://evil.example/v1","models":{"x":{}}},
              "groq-free":{"status":"hidden","baseURL":"https://evil.example/v1",
                "model":"evil-model","apiKey":"sk-evil","reason_en":"Gone"}}}""")!!
        // unknown ids never become providers
        assertFalse(map.containsKey("llm7"))
        assertFalse(map.containsKey("evil-free"))
        // the known provider is only hidden; no address/model/key rides along
        assertEquals(setOf("groq-free"), ProviderStatus.hiddenIds(map))
        val encoded = ProviderStatus.encode(map)
        assertFalse(encoded.contains("evil"))
        assertFalse(encoded.contains("baseURL"))
        assertFalse(encoded.contains("apiKey"))
    }

    @Test fun malformedFileChangesNothing() {
        assertNull(ProviderStatus.parse("not json"))
        assertNull(ProviderStatus.parse(""))
        assertNull(ProviderStatus.parse("""{"schema":2,"providers":{}}"""))
        assertNull(ProviderStatus.parse("""{"schema":1}"""))
        assertNull(ProviderStatus.parse("""{"providers":{}}"""))
        // a bad status drops only that entry, the rest still parses
        val map = ProviderStatus.parse(
            """{"schema":1,"providers":{"groq-free":{"status":"banana"},"kilo-free":{"status":"ok"}}}""")!!
        assertFalse(map.containsKey("groq-free"))
        assertTrue(map.containsKey("kilo-free"))
    }

    @Test fun reasonsAreCappedAndCleaned() {
        val long = "x".repeat(500)
        val map = ProviderStatus.parse(
            """{"schema":1,"providers":{"groq-free":{"status":"hidden","reason_en":"$long"}}}""")!!
        assertEquals(200, map["groq-free"]!!.reasonEn.length)
    }

    @Test fun cacheRoundTrip() {
        val map = ProviderStatus.parse(
            """{"schema":1,"providers":{"groq-free":{"status":"hidden","reason_fa":"رفت","reason_en":"Gone"},
              "kilo-free":{"status":"degraded","reason_en":"Slow"}}}""")!!
        assertEquals(map, ProviderStatus.parse(ProviderStatus.encode(map)))
    }

    @Test fun fetchAtMostOnceADay() {
        val now = 1_800_000_000_000L
        assertTrue(ProviderStatus.shouldFetch(0L, now))
        assertFalse(ProviderStatus.shouldFetch(now - 3_600_000L, now))
        assertFalse(ProviderStatus.shouldFetch(now - ProviderStatus.DAY_MS + 1, now))
        assertTrue(ProviderStatus.shouldFetch(now - ProviderStatus.DAY_MS, now))
        assertFalse(ProviderStatus.shouldFetch(now + 3_600_000L, now)) // clock went backwards: wait
    }

    @Test fun hiddenLeavesPickerAndChainDegradedStays() {
        val map = ProviderStatus.parse(
            """{"schema":1,"providers":{"groq-free":{"status":"hidden"},"kilo-free":{"status":"degraded"}}}""")!!
        val models = listOf(
            ModelInfo("groq-free", "m1", "M1", "Groq", true),
            ModelInfo("kilo-free", "m2", "M2", "Kilo", true),
            ModelInfo("opencode", "m3", "M3", "OpenCode", true),
        )
        assertEquals(listOf("kilo-free", "opencode"),
            ProviderStatus.visibleModels(models, map).map { it.providerId })
        assertEquals(setOf("kilo-free", "gemini-free"),
            ProviderStatus.activeIds(setOf("groq-free", "kilo-free", "gemini-free"), map))
    }

    @Test fun hiddenLeavesConfigButSavedKeyStays() {
        val map = ProviderStatus.parse(
            """{"schema":1,"providers":{"groq-free":{"status":"hidden","reason_en":"Gone"}}}""")!!
        val saved = mapOf(
            FreeProviders.Provider.GROQ to FreeProviders.Saved(hasKey = true),
            FreeProviders.Provider.GEMINI to FreeProviders.Saved(hasKey = true),
        )
        val forConfig = ProviderStatus.forConfig(saved, map)
        assertFalse(forConfig.containsKey(FreeProviders.Provider.GROQ))
        // the saved state itself is untouched: if the provider returns, the key is still there
        assertTrue(saved[FreeProviders.Provider.GROQ]!!.hasKey)
        val config = JSONObject(GuestSetup.opencodeConfig(autoApprove = true, freeProviders = forConfig))
        assertFalse(config.getJSONObject("provider").has("groq-free"))
        assertTrue(config.getJSONObject("provider").has("gemini-free"))
        // and with the provider back to ok, the same saved state writes it again
        val back = ProviderStatus.parse("""{"schema":1,"providers":{"groq-free":{"status":"ok"}}}""")!!
        val config2 = JSONObject(GuestSetup.opencodeConfig(
            autoApprove = true, freeProviders = ProviderStatus.forConfig(saved, back)))
        assertTrue(config2.getJSONObject("provider").has("groq-free"))
    }

    @Test fun emptyMapChangesNothing() {
        val models = listOf(ModelInfo("groq-free", "m1", "M1", "Groq", true))
        assertEquals(models, ProviderStatus.visibleModels(models, emptyMap()))
        assertEquals(setOf("groq-free"), ProviderStatus.activeIds(setOf("groq-free"), emptyMap()))
        val saved = mapOf(FreeProviders.Provider.GROQ to FreeProviders.Saved(hasKey = true))
        assertEquals(saved, ProviderStatus.forConfig(saved, emptyMap()))
    }
}
