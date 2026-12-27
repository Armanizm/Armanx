package com.ayar.agent.share

import com.ayar.agent.share.ShareIntake.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 4.4 «اشتراک با آرمانکس»: shared intents turned into inbox paths and composer text. */
class ShareIntakeTest {
    @Test fun inboxIsPerDayUnderArmanx() = assertEquals("/root/armanx/inbox/2026-12-27", ShareIntake.inboxDir(LocalDate.of(2026, 12, 27)))

    @Test fun kinds() {
        assertEquals(Kind.IMAGE, ShareIntake.kindOf("x", "image/jpeg"))
        assertEquals(Kind.AUDIO, ShareIntake.kindOf("voice.opus", "audio/ogg"))
        assertEquals(Kind.AUDIO, ShareIntake.kindOf("PTT-2026.opus", "application/octet-stream"))
        assertEquals(Kind.PDF, ShareIntake.kindOf("a", "application/pdf"))
        assertEquals(Kind.IMAGE, ShareIntake.kindOf("scan.JPG", "*/*"))
        assertEquals(Kind.IMAGE, ShareIntake.kindOf(null, "image/*"))
        assertEquals(Kind.VIDEO, ShareIntake.kindOf("v.mp4", null))
        assertEquals(Kind.TEXT, ShareIntake.kindOf("notes.md", null))
        assertEquals(Kind.FILE, ShareIntake.kindOf("a.apk", "application/vnd.android.package-archive"))
    }

    @Test fun safeNames() {
        assertEquals("a.jpg", ShareIntake.safeName("../../etc/a.jpg", "image/jpeg", 0))
        assertEquals("shared-3.png", ShareIntake.safeName(null, "image/png", 2))
        assertEquals("shared-1", ShareIntake.safeName("", null, 0))
        assertEquals("photo.jpg", ShareIntake.safeName("photo", "image/jpeg", 0))
        assertEquals("x_y_z.txt", ShareIntake.safeName("x\$y;z.txt", "text/plain", 0))
        assertEquals("hidden", ShareIntake.safeName(".hidden", null, 0))
        assertEquals("عکس رسید.jpg", ShareIntake.safeName("عکس رسید.jpg", "image/jpeg", 0))
        val long = ShareIntake.safeName("a".repeat(300) + ".pdf", null, 0)
        assertTrue(long.length <= 100); assertTrue(long.endsWith(".pdf"))
        assertFalse(ShareIntake.safeName("a/b\\c.png", null, 0).contains('/'))
    }

    @Test fun uniqueNames() {
        val taken = setOf("a.jpg", "a-2.jpg", "b")
        assertEquals("c.jpg", ShareIntake.unique("c.jpg") { it in taken })
        assertEquals("a-3.jpg", ShareIntake.unique("a.jpg") { it in taken })
        assertEquals("b-2", ShareIntake.unique("b") { it in taken })
    }

    @Test fun subjectAndText() {
        assertEquals("Title\nhttps://x", ShareIntake.text("Title", "https://x"))
        assertEquals("see Title here", ShareIntake.text("Title", "see Title here"))
        assertEquals(null, ShareIntake.text(" ", null))
    }

    private val hint = { k: Kind, many: Boolean -> "HINT-$k-$many" }

    @Test fun composerText() {
        assertEquals("just text", ShareIntake.composer(" just text ", emptyList(), hint))
        val one = ShareIntake.composer(null, listOf("/root/armanx/inbox/2026-12-27/a.jpg" to Kind.IMAGE), hint)
        assertEquals("/root/armanx/inbox/2026-12-27/a.jpg\nHINT-IMAGE-false", one)
        val two = ShareIntake.composer("look", listOf("/i/a.jpg" to Kind.IMAGE, "/i/b.jpg" to Kind.IMAGE), hint)
        assertEquals("look\n\n/i/a.jpg\n/i/b.jpg\nHINT-IMAGE-true", two)
        assertTrue(ShareIntake.composer(null, listOf("/i/a.jpg" to Kind.IMAGE, "/i/b.mp3" to Kind.AUDIO), hint).endsWith("HINT-FILE-true"))
        assertTrue(ShareIntake.Shared(null, emptyList()).isEmpty)
    }
}
