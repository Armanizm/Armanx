package com.ayar.agent.runtime

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 5.8 «مرکز ارائه‌دهنده‌های رایگان»: config writing, no-key behaviour, key hygiene, probe classification. */
class FreeProvidersTest {
    private fun config(saved: Map<FreeProviders.Provider, FreeProviders.Saved>): JSONObject =
        JSONObject(GuestSetup.opencodeConfig(autoApprove = true, freeProviders = saved))

    @Test fun activeProvidersWrittenWithEnvKeyOnly() {
        val o = config(mapOf(
            FreeProviders.Provider.GEMINI to FreeProviders.Saved(hasKey = true),
            FreeProviders.Provider.ZAI to FreeProviders.Saved(hasKey = true, customModel = "glm-custom-x"),
            FreeProviders.Provider.NVIDIA to FreeProviders.Saved(hasKey = true),
            FreeProviders.Provider.COHERE to FreeProviders.Saved(hasKey = true),
            FreeProviders.Provider.SAMBANOVA to FreeProviders.Saved(hasKey = true),
        ))
        val providers = o.getJSONObject("provider")
        for (p in listOf(FreeProviders.Provider.GEMINI, FreeProviders.Provider.ZAI, FreeProviders.Provider.NVIDIA,
            FreeProviders.Provider.COHERE, FreeProviders.Provider.SAMBANOVA)) {
            val block = providers.getJSONObject(p.id)
            assertEquals("@ai-sdk/openai-compatible", block.getString("npm"))
            assertEquals(p.displayName, block.getString("name"))
            assertEquals(p.baseUrl, block.getJSONObject("options").getString("baseURL"))
            assertEquals("{env:${p.env}}", block.getJSONObject("options").getString("apiKey"))
            assertTrue(block.getJSONObject("models").length() >= 2)
        }
        // the user-typed extra model rides along, marked free like the catalogue ones
        assertTrue(providers.getJSONObject("zai-free").getJSONObject("models").has("glm-custom-x"))
        // every catalogue model name says Free, so the picker/filter treats it as free
        for (p in FreeProviders.Provider.entries) assertTrue(p.models.all { it.name.contains("Free") })
    }

    @Test fun noKeyNoProviderAndCloudflareNeedsAccountId() {
        val none = config(emptyMap())
        assertFalse(none.optJSONObject("provider")?.has("gemini-free") ?: false)
        val cfNoAccount = config(mapOf(FreeProviders.Provider.CLOUDFLARE to FreeProviders.Saved(hasKey = true)))
        assertFalse(cfNoAccount.optJSONObject("provider")?.has("cloudflare-free") ?: false)
        val cf = config(mapOf(FreeProviders.Provider.CLOUDFLARE to
            FreeProviders.Saved(hasKey = true, accountId = "acc123")))
        val block = cf.getJSONObject("provider").getJSONObject("cloudflare-free")
        assertEquals("https://api.cloudflare.com/client/v4/accounts/acc123/ai/v1",
            block.getJSONObject("options").getString("baseURL"))
        assertEquals("{env:CLOUDFLARE_API_TOKEN}", block.getJSONObject("options").getString("apiKey"))
    }

    @Test fun keysNeverInConfigTextOnlyInEnvironment() {
        val secret = "sk-test-secret-value-123456"
        val text = GuestSetup.opencodeConfig(autoApprove = true, freeProviders =
            FreeProviders.Provider.entries.associateWith { FreeProviders.Saved(hasKey = true, accountId = "acc123") })
        assertFalse(text.contains(secret))
        val env = GuestSetup.serveEnv("pw", freeKeys = mapOf(FreeProviders.Provider.GROQ to secret))
        assertEquals(secret, env["GROQ_API_KEY"])
        // blank keys stay out of the environment entirely
        assertFalse(GuestSetup.serveEnv("pw", freeKeys = mapOf(FreeProviders.Provider.GROQ to "  ")).containsKey("GROQ_API_KEY"))
    }

    @Test fun probeBodyAndClassification() {
        val body = JSONObject(FreeProviders.probeBody(FreeProviders.Provider.GEMINI, null))
        assertEquals("gemini-3.5-flash-lite", body.getString("model"))
        assertEquals(1, body.getInt("max_tokens"))
        assertEquals(FreeProviders.Test.Ok, FreeProviders.classify(200))
        assertEquals(FreeProviders.Test.BadKey, FreeProviders.classify(401))
        assertEquals(FreeProviders.Test.BadKey, FreeProviders.classify(403))
        assertEquals(FreeProviders.Test.Quota, FreeProviders.classify(429))
        assertTrue(FreeProviders.classify(500) is FreeProviders.Test.Failed)
        // no key / missing account id fail locally, without any network call
        assertEquals(FreeProviders.Test.BadKey, FreeProviders.testConnection(FreeProviders.Provider.GROQ, ""))
        assertTrue(FreeProviders.testConnection(FreeProviders.Provider.CLOUDFLARE, "k") is FreeProviders.Test.Failed)
    }

    @Test fun tenProvidersWithDistinctIdsAndEnvs() {
        assertEquals(10, FreeProviders.Provider.entries.size)
        assertEquals(10, FreeProviders.Provider.entries.map { it.id }.distinct().size)
        assertEquals(10, FreeProviders.Provider.entries.map { it.env }.distinct().size)
        assertEquals(FreeProviders.Provider.NVIDIA, FreeProviders.byId("nvidia-free"))
        assertEquals(FreeProviders.Provider.KILO, FreeProviders.byId("kilo-free"))
    }

    @Test fun keylessProvidersActiveWithoutKeyAndSendNoPlaceholderKey() {
        // Kilo works with no account/key at all; a placeholder Bearer can 401 on anonymous gateways,
        // so the config carries no apiKey until the user saves one.
        val o = config(mapOf(
            FreeProviders.Provider.KILO to FreeProviders.Saved(hasKey = false),
            FreeProviders.Provider.GEMINI to FreeProviders.Saved(hasKey = false),
        ))
        val providers = o.getJSONObject("provider")
        assertTrue(providers.has("kilo-free"))
        assertFalse(providers.has("gemini-free"))
        assertFalse(providers.getJSONObject("kilo-free").getJSONObject("options").has("apiKey"))
        val withKey = config(mapOf(FreeProviders.Provider.KILO to FreeProviders.Saved(hasKey = true)))
        assertEquals("{env:KILO_API_KEY}",
            withKey.getJSONObject("provider").getJSONObject("kilo-free").getJSONObject("options").getString("apiKey"))
    }

    @Test fun droppedProviderLeavesExistingConfig() {
        // 5.11 migration: a provider removed from the catalogue is pruned from an existing
        // opencode.json on the next config write, key reference and all; known providers stay.
        val existing = JSONObject().put("provider", JSONObject()
            .put("dropped-free", JSONObject().put("name", "Dropped")
                .put("options", JSONObject().put("apiKey", "{env:DROPPED_API_KEY}")))
            .put("my-custom", JSONObject().put("name", "Mine")))
        val o = JSONObject(GuestSetup.opencodeConfig(autoApprove = true, existing = existing.toString(),
            freeProviders = mapOf(FreeProviders.Provider.KILO to FreeProviders.Saved(hasKey = false))))
        val providers = o.getJSONObject("provider")
        assertFalse(providers.has("dropped-free"))
        assertTrue(providers.has("kilo-free"))
        assertTrue("a user's own provider is untouched", providers.has("my-custom"))
        assertFalse(o.toString().contains("DROPPED_API_KEY"))
    }
}
