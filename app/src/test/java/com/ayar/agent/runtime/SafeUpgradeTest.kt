package com.ayar.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 4.3 safe OpenCode updates: one backup, health check, automatic rollback. The /api/agent fixtures were recorded from
 * OpenCode 2.6.7: oc2/agents-private.json with Armanx's private-mode config, oc2/agents-invalid-config.json with a
 * config 2.6.7 cannot read (it still starts, silently with its own allow-all rules).
 */
class SafeUpgradeTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun res(name: String) = javaClass.getResource("/oc2/$name")!!.readText()
    private val good = SafeUpgrade.Health("opencode v2.7.0", true, "2.7.0", true, true)

    @Test fun versions() {
        assertEquals("2.6.7", SafeUpgrade.versionOf("opencode v2.6.7"))
        assertEquals("2.6.7", SafeUpgrade.versionOf("2.6.7\n"))
        assertEquals("2.7.0-beta.1", SafeUpgrade.versionOf("v2.7.0-beta.1"))
        assertNull(SafeUpgrade.versionOf("bash: opencode: cannot execute binary file"))
        assertTrue(SafeUpgrade.sameVersion("v2.7.0", "2.7.0"))
        assertFalse(SafeUpgrade.sameVersion("2.6.7", "2.7.0"))
    }

    @Test fun verdictNamesTheFirstFailingStep() {
        assertEquals(SafeUpgrade.Verdict.Ok, SafeUpgrade.verdict("2.7.0", good))
        assertEquals(SafeUpgrade.Verdict.Ok, SafeUpgrade.verdict("2.7.0", good.copy(configAccepted = null))) // unknown ≠ failed
        fun step(h: SafeUpgrade.Health) = (SafeUpgrade.verdict("2.7.0", h) as SafeUpgrade.Verdict.Failed).step
        assertEquals(SafeUpgrade.Step.BINARY, step(good.copy(binaryVersion = "Segmentation fault", started = false)))
        assertEquals(SafeUpgrade.Step.START, step(good.copy(started = false)))
        assertEquals(SafeUpgrade.Step.VERSION, step(good.copy(apiVersion = "2.6.7")))
        assertEquals(SafeUpgrade.Step.SESSION, step(good.copy(sessionCreated = false)))
        assertEquals(SafeUpgrade.Step.CONFIG, step(good.copy(configAccepted = false)))
    }

    @Test fun rollBackOnlyOnFailureWithABackup() {
        val failed = SafeUpgrade.verdict("2.7.0", good.copy(started = false))
        assertTrue(SafeUpgrade.shouldRollBack(failed, hasBackup = true))
        assertFalse(SafeUpgrade.shouldRollBack(failed, hasBackup = false))
        assertFalse(SafeUpgrade.shouldRollBack(SafeUpgrade.Verdict.Ok, hasBackup = true))
        assertTrue(SafeUpgrade.describe(failed as SafeUpgrade.Verdict.Failed).startsWith("start:"))
    }

    @Test fun configCheckAgainstRecordedServers() {
        assertEquals(true, SafeUpgrade.configAccepted(res("agents-private.json"), privateMode = true))
        assertEquals(true, SafeUpgrade.configAccepted(res("agents-private.json"), privateMode = false))
        assertEquals("invalid config: 2.6.7 ignores it", false, SafeUpgrade.configAccepted(res("agents-invalid-config.json"), privateMode = false))
        assertNull("agent list still empty right after start", SafeUpgrade.configAccepted("""{"data":[]}""", false))
        assertNull(SafeUpgrade.configAccepted("not json", false))
        assertEquals(false, SafeUpgrade.configAccepted(
            """{"data":[{"id":"build","permissions":[{"action":"question","resource":"*","effect":"deny"}]}]}""", privateMode = true))
    }

    @Test fun oneBackupKeptAndRestored() {
        val d = tmp.newFolder("oc")
        val bin = java.io.File(d, "opencode").apply { writeText("OLD") }
        val ver = java.io.File(d, "VERSION").apply { writeText("2.6.7") }
        val bak = java.io.File(d, "opencode.bak").apply { writeText("ANCIENT") }
        val verBak = java.io.File(d, "VERSION.bak")
        assertTrue(SafeUpgrade.backup(bin, bak, ver, verBak))
        assertFalse("moved, not copied", bin.exists())
        assertEquals("only the newest backup is kept", "OLD", bak.readText())
        assertEquals("2.6.7", verBak.readText())
        // the update writes the new binary, then the health check fails
        bin.writeText("NEW"); ver.writeText("2.7.0")
        assertTrue(SafeUpgrade.restore(bin, bak, ver, verBak))
        assertEquals("OLD", bin.readText())
        assertEquals("2.6.7", ver.readText())
        assertFalse(bak.exists()); assertFalse(verBak.exists())
        assertFalse("nothing to restore twice", SafeUpgrade.restore(bin, bak, ver, verBak))
        assertFalse(SafeUpgrade.backup(java.io.File(d, "missing"), bak, ver, verBak))
        assertEquals(d.list()!!.sorted(), listOf("VERSION", "opencode"))
    }

    @Test fun backupPathsSitNextToTheBinary() {
        assertEquals(GuestSetup.OPENCODE_BIN + ".bak", SafeUpgrade.BACKUP_BIN)
        assertEquals(GuestSetup.OPENCODE_VERSION_FILE + ".bak", SafeUpgrade.BACKUP_VERSION)
    }
}
