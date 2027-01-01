package com.ayar.agent.data

import com.ayar.agent.runtime.GuestSetup
import com.ayar.agent.runtime.LinuxRuntime
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #37: auto-approve off by default, one-time choice for existing installs, private-mode and phone-storage defaults. */
class SecurityDefaultsTest {
    @Test fun freshInstallAutoApproveIsOff() {
        assertFalse(SecurityDefaults.effectiveAutoApprove(stored = null, choiceDone = false))
        assertFalse(SecurityDefaults.needsChoice(existingUser = false, choiceDone = false, stored = null))
    }

    @Test fun existingInstallWithoutChoiceReadsOffAndIsAskedOnce() {
        // stored absent = the old on-by-default was in effect; stored true = maybe conscious, maybe inherited
        for (stored in listOf<Boolean?>(null, true)) {
            assertFalse(SecurityDefaults.effectiveAutoApprove(stored, choiceDone = false))
            assertTrue(SecurityDefaults.needsChoice(existingUser = true, choiceDone = false, stored = stored))
            // after answering, never asked again
            assertFalse(SecurityDefaults.needsChoice(existingUser = true, choiceDone = true, stored = stored))
        }
    }

    @Test fun explicitChoiceIsRespected() {
        assertTrue(SecurityDefaults.effectiveAutoApprove(stored = true, choiceDone = true)) // kept on
        assertFalse(SecurityDefaults.effectiveAutoApprove(stored = false, choiceDone = true)) // turned off
        // already off before the update: no dialog needed
        assertFalse(SecurityDefaults.needsChoice(existingUser = true, choiceDone = false, stored = false))
    }

    @Test fun privateModeDefaultsOnOnlyWithFullFileAccess() {
        assertTrue(SecurityDefaults.privateModeDefault(stored = null, allFilesAccess = true))
        assertFalse(SecurityDefaults.privateModeDefault(stored = null, allFilesAccess = false))
        assertFalse(SecurityDefaults.privateModeDefault(stored = false, allFilesAccess = true)) // explicit off wins
        assertTrue(SecurityDefaults.privateModeDefault(stored = true, allFilesAccess = false))
    }

    @Test fun phoneStorageInGuestIsOptInByDefault() {
        assertFalse(LinuxRuntime.Prefs(link2symlink = true, sharedFolder = true, proxy = null).phoneStorage)
    }

    @Test fun configAsksWhenOffAndAllowsOnlyWhenExplicitlyOn() {
        val off = JSONObject(GuestSetup.opencodeConfig(autoApprove = false)).getJSONObject("permission")
        for (k in listOf("bash", "edit", "external_directory")) assertEquals(k, "ask", off.getString(k))
        val on = JSONObject(GuestSetup.opencodeConfig(autoApprove = true)).getJSONObject("permission")
        for (k in listOf("bash", "edit", "webfetch", "websearch", "external_directory")) assertEquals(k, "allow", on.getString(k))
        // toggling off rewrites an existing allow config back to ask, keeping the rest
        val rewritten = JSONObject(GuestSetup.opencodeConfig(autoApprove = false, existing = GuestSetup.opencodeConfig(autoApprove = true)))
        assertEquals("ask", rewritten.getJSONObject("permission").getString("bash"))
        assertEquals(false, GuestSetup.isAutoApprove(rewritten.toString()))
    }

    @Test fun searchNeverAsksButFetchFollowsTheSwitch() {
        // with autoApprove off, search is allowed but fetching a model-chosen URL asks (private mode too),
        // and shell/file actions still ask (private mode: pattern map whose `*` base is ask)
        for (privateMode in listOf(false, true)) {
            val p = JSONObject(GuestSetup.opencodeConfig(autoApprove = false, privateMode = privateMode)).getJSONObject("permission")
            assertEquals("allow", p.getString("websearch"))
            assertEquals("ask", p.getString("webfetch"))
            assertEquals("ask", com.ayar.agent.runtime.PrivateMode.baseOf(p.opt("bash")))
            assertEquals("ask", p.getString("edit"))
            assertEquals("ask", com.ayar.agent.runtime.PrivateMode.baseOf(p.opt("external_directory")))
        }
        // a 5.27 config (webfetch=allow while asking) is tightened on rewrite
        val old = """{"permission":{"bash":"ask","edit":"ask","webfetch":"allow","external_directory":"ask"}}"""
        val p = JSONObject(GuestSetup.opencodeConfig(autoApprove = false, existing = old)).getJSONObject("permission")
        assertEquals("ask", p.getString("webfetch"))
        assertEquals("allow", p.getString("websearch"))
        assertEquals("ask", p.getString("bash"))
    }
}
