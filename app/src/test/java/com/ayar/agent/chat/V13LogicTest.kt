package com.ayar.agent.chat

import com.ayar.agent.api.PermissionReq
import com.ayar.agent.api.SessionInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentsTest {
    @Test fun mime_and_data_url() {
        assertEquals("image/png", Attachments.mimeFor("Screenshot.PNG", null))
        assertEquals("image/jpeg", Attachments.mimeFor("a.jpg", "application/octet-stream"))
        assertEquals("text/x-kotlin", Attachments.mimeFor("a.kt", "text/x-kotlin"))
        assertEquals("application/octet-stream", Attachments.mimeFor("blob", null))
        assertEquals("data:text/plain;base64,aGk=", Attachments.dataUrl("text/plain", "hi".toByteArray()))
        val f = Attachments.create("/storage/emulated/0/notes.txt", null, "hi".toByteArray())
        assertEquals("notes.txt", f.name); assertEquals("text/plain", f.mime); assertEquals(2L, f.size)
        assertTrue(Attachments.isImage("image/webp")); assertFalse(Attachments.isImage("application/pdf"))
    }

    @Test fun limits() {
        val one = Attachments.create("a.png", "image/png", ByteArray(10))
        assertNull(Attachments.check(listOf(one), 100))
        assertEquals(Attachments.Reject.TOO_BIG, Attachments.check(emptyList(), Attachments.MAX_FILE_BYTES + 1))
        assertEquals(Attachments.Reject.TOO_MANY, Attachments.check(List(Attachments.MAX_FILES) { one }, 1))
        val big = one.copy(size = Attachments.MAX_FILE_BYTES)
        assertEquals(Attachments.Reject.TOTAL_TOO_BIG, Attachments.check(listOf(big), Attachments.MAX_FILE_BYTES))
    }

    @Test fun labels() {
        assertEquals("12 B", Attachments.formatSize(12))
        assertEquals("2 KB", Attachments.formatSize(2000))
        assertEquals("1.5 MB", Attachments.formatSize(1572864))
        val img = Attachments.create("p.jpg", "image/jpeg", ByteArray(1))
        val doc = Attachments.create("r.pdf", null, ByteArray(1))
        assertEquals("این را ببین\n🖼 p.jpg\n📎 r.pdf", Attachments.shownText("این را ببین", listOf(img, doc)))
        assertEquals("🖼 p.jpg", Attachments.shownText("  ", listOf(img)))
        assertEquals("hi", Attachments.shownText("hi", emptyList()))
    }
}

class SessionFilterTest {
    private val list = listOf(
        SessionInfo("ses_1", "رفع باگ ورود", "/root/projects/shop", 3),
        SessionInfo("ses_2", "Add dark theme", "/root/projects/ayar/", 2),
        SessionInfo("ses_3", "", null, 1),
    )

    @Test fun search_title_folder_and_words() {
        assertEquals(listOf("ses_1"), SessionFilter.filter(list, "باگ").map { it.id })
        assertEquals(listOf("ses_2"), SessionFilter.filter(list, "DARK ayar").map { it.id })
        assertEquals(listOf("ses_1"), SessionFilter.filter(list, "shop").map { it.id })
        assertEquals(3, SessionFilter.filter(list, "  ").size)
        assertTrue(SessionFilter.filter(list, "nothing").isEmpty())
        // Arabic yeh/kaf typed on another keyboard still match Persian titles
        assertEquals(listOf("ses_1"), SessionFilter.filter(listOf(SessionInfo("x", "کار", null, 0)).map { it.copy(id = "ses_1") }, "كار").map { it.id })
    }

    @Test fun folder_names() {
        assertEquals("ayar", SessionFilter.folderName("/root/projects/ayar/"))
        assertEquals("app", SessionFilter.folderName("C:\\code\\app"))
        assertNull(SessionFilter.folderName(" "))
        assertNull(SessionFilter.folderName(null))
        assertEquals("/", SessionFilter.folderName("/").let { it ?: "/" })
    }
}

class ReachabilityTest {
    @Test fun helper_only_after_ten_seconds_down() {
        val r = Reachability()
        assertFalse(r.shouldShowHelp(0))
        r.onLink(up = false, now = 1_000)
        r.onLink(up = false, now = 5_000) // still down: the clock does not restart
        assertFalse(r.shouldShowHelp(10_999))
        assertEquals(1L, r.msUntilHelp(10_999))
        assertTrue(r.shouldShowHelp(11_000))
        r.onLink(up = true, now = 12_000)
        assertFalse(r.shouldShowHelp(30_000))
        assertNull(r.msUntilHelp(30_000))
        r.onLink(up = false, now = 40_000); r.reset()
        assertFalse(r.shouldShowHelp(99_000))
    }
}

class NotifyRulesTest {
    @Test fun permission_for_session_and_summary() {
        val a = PermissionReq("p1", "ses_a", "bash", listOf("npm i", "npm test", "", "git push", "rm -rf build"), "run?")
        val b = PermissionReq("p2", "ses_b", "edit", listOf("src/App.kt"), null)
        assertEquals("p2", NotifyRules.permissionFor("ses_b", listOf(a, b))?.id)
        assertNull(NotifyRules.permissionFor("ses_c", listOf(a, b)))
        assertEquals("bash\nnpm i\nnpm test\ngit push\n…", NotifyRules.permissionSummary(a))
        assertEquals("src/App.kt", NotifyRules.permissionSummary(b.copy(action = "")))
    }
}
