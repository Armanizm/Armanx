package com.ayar.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerLogicTest {
    @Test fun logRingKeepsLast500() {
        val r = LogRing(500)
        repeat(750) { r.add("line $it") }
        assertEquals(500, r.size())
        assertEquals("line 250", r.snapshot().first())
        assertEquals("line 749", r.snapshot().last())
        val v = r.changeCount
        r.add("x".repeat(5000))
        assertTrue(r.snapshot().last().length < 2100)
        assertNotEquals(v, r.changeCount)
        r.clear(); assertEquals(0, r.size())
    }

    @Test fun restartBackoffAndGiveUp() {
        val p = RestartPolicy(maxCrashes = 3, windowMs = 60_000)
        assertEquals(2000L, p.onCrash(0))
        assertEquals(4000L, p.onCrash(1000))
        assertEquals(8000L, p.onCrash(2000))
        assertNull(p.onCrash(3000)) // 4th crash within a minute: stop looping
        p.onHealthy()
        assertEquals(2000L, p.onCrash(4000))
    }

    @Test fun oldCrashesExpire() {
        val p = RestartPolicy(maxCrashes = 2, windowMs = 10_000)
        p.onCrash(0); p.onCrash(1000)
        assertEquals(2000L, p.onCrash(50_000)) // earlier ones fell out of the window
        assertEquals(1, p.recentCrashes)
    }

    @Test fun classifiesStartFailures() {
        assertEquals(StartFailure.Kind.PORT_IN_USE, StartFailure.classify(listOf("error: EADDRINUSE: address already in use 127.0.0.1:4096"), 1))
        assertEquals(StartFailure.Kind.EXEC_DENIED, StartFailure.classify(listOf("proot error: execve(\"/x\"): Permission denied"), 1))
        assertEquals(StartFailure.Kind.NOT_INSTALLED, StartFailure.classify(listOf("/bin/sh: /usr/local/lib/opencode/bin/opencode: No such file or directory"), 127))
        assertEquals(StartFailure.Kind.TIMEOUT, StartFailure.classify(listOf("…"), null))
        assertEquals(StartFailure.Kind.CRASHED, StartFailure.classify(listOf("Segmentation fault"), 139))
    }

    @Test fun passwords() {
        val a = Passwords.random(); val b = Passwords.random()
        assertEquals(32, a.length)
        assertNotEquals(a, b)
        assertTrue(a.all { it.isLetterOrDigit() })
    }

    @Test fun sizes() {
        assertEquals("29.9 MB", Sizes.format(29_936_675, false))
        assertEquals("1.2 GB", Sizes.format(1_200_000_000, false))
        assertEquals("750 MB", Sizes.format(750_000_000, false))
        assertEquals("12 B", Sizes.format(12, false))
        assertEquals("۲۹٫۹ مگابایت", Sizes.format(29_936_675, true))
    }

    @Test fun installPlanResumes() {
        assertEquals(InstallStep.entries.toList(), InstallStep.remaining(emptySet()))
        val afterApt = setOf("rootfs-download", "rootfs-extract", "configure", "apt-basics")
        assertEquals(listOf(InstallStep.CHECK, InstallStep.DOWNLOAD_OPENCODE, InstallStep.INSTALL_OPENCODE, InstallStep.VERIFY), InstallStep.remaining(afterApt))
        val all = InstallStep.entries.map { it.marker }.toSet()
        assertEquals(listOf(InstallStep.CHECK, InstallStep.VERIFY), InstallStep.remaining(all))
        // a hole re-runs everything after it
        assertEquals(InstallStep.EXTRACT_ROOTFS, InstallStep.remaining(setOf("rootfs-download", "configure"))[1])
    }

    @Test fun spaceBudgetShrinksAsStepsFinish() {
        val full = SpaceBudget.required(InstallStep.remaining(emptySet()))
        val late = SpaceBudget.required(InstallStep.remaining(setOf("rootfs-download", "rootfs-extract", "configure", "apt-basics")))
        assertTrue(full > late)
        assertTrue(full in 800_000_000L..1_300_000_000L)
    }

    @Test fun errorHeuristics() {
        assertTrue(InstallErrors.looksLikeNetwork(listOf("Err:1 http://ports.ubuntu.com noble InRelease", "  Temporary failure resolving 'ports.ubuntu.com'")))
        assertTrue(InstallErrors.looksLikeNoSpace(listOf("dpkg: error: No space left on device")))
        assertTrue(!InstallErrors.looksLikeNetwork(listOf("E: Unable to locate package foo")))
        assertEquals(InstallErrorKind.CHECKSUM, InstallErrors.fromDownload(DownloadException(DownloadError.SIZE, null)).kind)
        assertEquals(InstallErrorKind.NETWORK, InstallErrors.fromDownload(DownloadException(DownloadError.NETWORK, null)).kind)
    }

    @Test fun proxyParsing() {
        assertEquals(null, Installer.proxyOf(""))
        assertEquals(null, Installer.proxyOf("nohostport"))
        val p = Installer.proxyOf("http://127.0.0.1:10809/")!!
        assertEquals(java.net.Proxy.Type.HTTP, p.type())
        assertTrue(p.address().toString().contains("10809"))
    }
}
