package com.ayar.agent.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 5.15 share-to-Nova completed: ready-made actions, size/count caps, unsupported files, pending-before-setup drafts. */
class Share515Test {
    private fun sized(name: String, mime: String?, mb: Long) =
        ShareIntake.Sized(ShareIntake.Item(name, mime), mb * 1024 * 1024)

    @Test fun actionInstructionLeadsTheDraft() {
        assertEquals("Summarize this:\n\nhttps://x", ShareIntake.withAction("https://x", "Summarize this:"))
        assertEquals("https://x", ShareIntake.withAction(" https://x ", ""))
        assertEquals("Only this", ShareIntake.withAction("", "Only this"))
    }

    @Test fun capsRejectBigUnsupportedAndExtraFiles() {
        val plan = ShareIntake.plan(listOf(
            sized("a.pdf", "application/pdf", 5),
            sized("b.apk", "application/vnd.android.package-archive", 5),
            sized("c.mp4", "video/mp4", 60),
            sized("d.jpg", "image/jpeg", 1),
        ))
        assertEquals(listOf(0, 3), plan.accepted)
        assertEquals(1, plan.unsupported)
        assertEquals(1, plan.tooBig)
        assertEquals(0, plan.overCount)

        val many = ShareIntake.plan((1..13).map { sized("f$it.txt", "text/plain", 1) })
        assertEquals(ShareIntake.MAX_FILES, many.accepted.size)
        assertEquals(3, many.overCount)

        val total = ShareIntake.plan(listOf(sized("a.bin", null, 40), sized("b.bin", null, 40), sized("c.bin", null, 40)))
        assertEquals(listOf(0, 1), total.accepted)
        assertEquals(1, total.tooBig)
    }

    @Test fun unsupportedTypes() {
        assertFalse(ShareIntake.isSupported("x.apk", null))
        assertFalse(ShareIntake.isSupported("x", "application/x-msdownload"))
        assertTrue(ShareIntake.isSupported("x.pdf", "application/pdf"))
        assertTrue(ShareIntake.isSupported("x.jpg", "image/jpeg"))
        assertTrue(ShareIntake.isSupported(null, "text/plain"))
    }

    @Test fun pendingDraftMarkersFillAfterSetup() {
        val draft = "Summarize this:\n\n{{pending:a.pdf}}\n{{pending:b.jpg}}"
        val filled = ShareIntake.fillPending(draft, mapOf(
            "a.pdf" to "/root/armanx/inbox/2026-12-29/a.pdf",
            "b.jpg" to "/root/armanx/inbox/2026-12-29/b.jpg",
        ))
        assertEquals("Summarize this:\n\n/root/armanx/inbox/2026-12-29/a.pdf\n/root/armanx/inbox/2026-12-29/b.jpg", filled)
        // A file that could not move keeps its marker, so the loss is visible, never silent.
        assertTrue(ShareIntake.fillPending(draft, emptyMap()).contains("{{pending:a.pdf}}"))
    }

    @Test fun sharedTextIsCapped() {
        val t = ShareIntake.text(null, "x".repeat(ShareIntake.MAX_TEXT_CHARS + 500))
        assertEquals(ShareIntake.MAX_TEXT_CHARS, t!!.length)
    }
}
