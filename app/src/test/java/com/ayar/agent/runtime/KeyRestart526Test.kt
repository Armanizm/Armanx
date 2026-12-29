package com.ayar.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 5.26: a saved free-provider key never reached OpenCode when it was saved while work was running, and
 * the FreeModel probe hit a slow first model and called a busy 503 a failure.
 */
class KeyRestart526Test {
    @Test fun restartIsDeferredWhileBusyAndRunsAfterSessionsEnd() {
        val t = KeyRestart.Tracker()
        assertEquals(KeyRestart.Decision.PENDING, t.request(serverRunning = true, busySessions = 2))
        assertTrue(t.pending)
        assertFalse(t.onBusyChanged(1)) // one session still running: keep waiting
        assertTrue(t.pending)
        assertTrue(t.onBusyChanged(0)) // the last session ended: restart now, exactly once
        assertFalse(t.pending)
        assertFalse(t.onBusyChanged(0))
    }

    @Test fun keyChangeWhileIdleRestartsAtOnceAndStoppedServerNeedsNone() {
        val t = KeyRestart.Tracker()
        assertEquals(KeyRestart.Decision.NOW, t.request(serverRunning = true, busySessions = 0))
        assertFalse(t.pending)
        // server not running: the next start reads the saved key from the environment anyway
        assertEquals(KeyRestart.Decision.NONE, t.request(serverRunning = false, busySessions = 3))
        assertFalse(t.pending)
        // a pending restart is dropped when a later request finds the server stopped
        assertEquals(KeyRestart.Decision.PENDING, t.request(serverRunning = true, busySessions = 1))
        assertEquals(KeyRestart.Decision.NONE, t.request(serverRunning = false, busySessions = 0))
        assertFalse(t.pending)
    }

    @Test fun noKeyAnswerWithSavedKeyMeansKeyNotReached() {
        val msg = "Missing or invalid API key: no key reached FreeModel"
        assertTrue(KeyRestart.keyNotReached(null, msg, keySaved = true))
        assertTrue(KeyRestart.keyNotReached(401, "unauthorized", keySaved = true))
        assertTrue(KeyRestart.saysNoKey(msg))
        // no key saved on the phone: an ordinary auth error, not a pending restart
        assertFalse(KeyRestart.keyNotReached(401, msg, keySaved = false))
        // quota and other failures are not a missing key
        assertFalse(KeyRestart.keyNotReached(429, "rate limit reached", keySaved = true))
        assertFalse(KeyRestart.keyNotReached(503, "service unavailable", keySaved = true))
        assertFalse(KeyRestart.saysNoKey("unauthorized"))
    }

    @Test fun probe503IsBusyAnd401IsBadKey() {
        assertEquals(FreeProviders.Test.Busy, FreeProviders.classify(503))
        assertEquals(FreeProviders.Test.BadKey, FreeProviders.classify(401))
        val busy = ProviderHealth.classify("freemodel-free", FreeProviders.Test.Busy, 300, 1_000L)
        assertEquals(ProviderHealth.Level.YELLOW, busy.level)
        assertEquals(ProviderHealth.Reason.BUSY, busy.reason)
        // a yellow busy result never leaves the fallback chain
        assertTrue(ProviderHealth.redSkipIds(mapOf("freemodel-free" to busy), 2_000L).isEmpty())
        // the busy reason survives the stored health cache
        val back = ProviderHealth.decode(ProviderHealth.encode(mapOf("freemodel-free" to busy)))
        assertEquals(ProviderHealth.Reason.BUSY, back["freemodel-free"]?.reason)
    }

    @Test fun freemodelFirstModelIsGlmForTheProbe() {
        val p = FreeProviders.Provider.FREEMODEL
        assertEquals("glm-5.3-flash", p.models.first().id)
        val body = org.json.JSONObject(FreeProviders.probeBody(p, null))
        assertEquals("glm-5.3-flash", body.getString("model"))
    }
}
