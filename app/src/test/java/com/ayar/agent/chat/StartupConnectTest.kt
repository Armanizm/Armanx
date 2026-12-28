package com.ayar.agent.chat

import com.ayar.agent.api.FailureKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 5.1: the built-in server answering "not OpenCode" while it starts must not dialog on every launch. */
class StartupConnectTest {
    @Test fun builtinStartupAnswersAreRetriedDuringGrace() {
        for (kind in listOf(FailureKind.NOT_OPENCODE, FailureKind.VERSION_MISMATCH, FailureKind.UNAUTHORIZED)) {
            assertTrue("$kind at launch", StartupConnect.retry(kind, builtin = true, elapsedMs = 0))
            assertTrue("$kind mid-start", StartupConnect.retry(kind, builtin = true, elapsedMs = StartupConnect.GRACE_MS - 1))
            assertFalse("$kind after grace", StartupConnect.retry(kind, builtin = true, elapsedMs = StartupConnect.GRACE_MS))
        }
    }

    @Test fun externalServerKeepsFatalAnswers() {
        for (kind in listOf(FailureKind.NOT_OPENCODE, FailureKind.VERSION_MISMATCH, FailureKind.UNAUTHORIZED)) {
            assertFalse("$kind external", StartupConnect.retry(kind, builtin = false, elapsedMs = 0))
        }
    }

    @Test fun unreachableAlwaysRetriesAndOthersNeverDo() {
        assertTrue(StartupConnect.retry(FailureKind.UNREACHABLE, builtin = false, elapsedMs = Long.MAX_VALUE / 2))
        assertTrue(StartupConnect.retry(FailureKind.UNREACHABLE, builtin = true, elapsedMs = Long.MAX_VALUE / 2))
        for (kind in listOf(FailureKind.NOT_FOUND, FailureKind.QUOTA, FailureKind.SERVER, FailureKind.BAD_RESPONSE)) {
            assertFalse("$kind builtin", StartupConnect.retry(kind, builtin = true, elapsedMs = 0))
            assertFalse("$kind external", StartupConnect.retry(kind, builtin = false, elapsedMs = 0))
        }
    }

    @Test fun dialogIsQuietOnlyForBuiltinStartup() {
        assertTrue(StartupConnect.quiet(FailureKind.NOT_OPENCODE, builtin = true, historyLoaded = false))
        assertFalse(StartupConnect.quiet(FailureKind.NOT_OPENCODE, builtin = true, historyLoaded = true))
        assertFalse(StartupConnect.quiet(FailureKind.NOT_OPENCODE, builtin = false, historyLoaded = false))
        assertFalse(StartupConnect.quiet(FailureKind.SERVER, builtin = true, historyLoaded = false))
    }
}
