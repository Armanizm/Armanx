package com.ayar.agent.chat

import com.ayar.agent.runtime.LocalLlm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 2.7: offline-chat attachments (kinds, budgeting, truncation) and saved chats (serialize / parse). */
class OfflineChatsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val note: (String, Int) -> String = { n, p -> "[CUT $n $p%]" }

    @Test fun kinds() {
        assertEquals(OfflineFiles.Kind.TEXT, OfflineFiles.kindOf("Main.kt", null))
        assertEquals(OfflineFiles.Kind.TEXT, OfflineFiles.kindOf("notes.md", "application/octet-stream"))
        assertEquals(OfflineFiles.Kind.TEXT, OfflineFiles.kindOf("data", "text/plain"))
        assertEquals(OfflineFiles.Kind.PDF, OfflineFiles.kindOf("book.PDF", null))
        assertEquals(OfflineFiles.Kind.PDF, OfflineFiles.kindOf("download", "application/pdf"))
        assertEquals(OfflineFiles.Kind.IMAGE, OfflineFiles.kindOf("photo.jpg", null))
        assertEquals(OfflineFiles.Kind.IMAGE, OfflineFiles.kindOf("x", "image/png"))
        assertEquals(OfflineFiles.Kind.UNSUPPORTED, OfflineFiles.kindOf("song.mp3", "audio/mpeg"))
        assertEquals(OfflineFiles.Kind.TEXT, OfflineFiles.kindOf("unknown.xyz", null, looksLikeText = true))
        assertEquals(OfflineFiles.Kind.UNSUPPORTED, OfflineFiles.kindOf("blob.bin", null, looksLikeText = false))
    }

    @Test fun decodeDropsBomAndCaps() {
        val (t, cut) = OfflineFiles.decodeText(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "a\r\nب".toByteArray())
        assertEquals("a\nب", t); assertFalse(cut)
        val (big, cut2) = OfflineFiles.decodeText(ByteArray(OfflineFiles.MAX_TEXT_CHARS + 10) { 'x'.code.toByte() })
        assertEquals(OfflineFiles.MAX_TEXT_CHARS, big.length); assertTrue(cut2)
    }

    @Test fun fenceIsLongerThanBackticksInside() {
        assertEquals("```", OfflineFiles.fenceFor("plain"))
        assertEquals("````", OfflineFiles.fenceFor("a ```kotlin\nx\n``` b"))
        val a = OfflineAttachment("README.md", OfflineAttachment.Kind.TEXT, "```\ncode\n```", 10)
        val block = OfflineFiles.block(a, a.text, null)
        assertTrue(block.startsWith("📎 README.md\n````markdown\n"))
        assertTrue(block.endsWith("\n````"))
    }

    @Test fun smallFilesGoInWhole() {
        val a = OfflineAttachment("a.kt", OfflineAttachment.Kind.TEXT, "fun a() = 1", 11)
        val c = OfflineFiles.compose("این چیست؟", listOf(a), 2000, note)
        assertTrue(c.content.contains("```kotlin\nfun a() = 1\n```"))
        assertTrue(c.content.endsWith("این چیست؟"))
        assertFalse(c.content.contains("[CUT"))
        assertEquals(listOf(1.0), c.kept)
        // no files: the message is just the text
        assertEquals("hi", OfflineFiles.compose("hi", emptyList(), 100, note).content)
    }

    @Test fun bigFileIsCutWithNoteWithinBudget() {
        val text = (1..5000).joinToString("\n") { "line $it of the log" }
        val a = OfflineAttachment("app.log", OfflineAttachment.Kind.TEXT, text, text.length.toLong())
        val budget = 1500
        val c = OfflineFiles.compose("summarize", listOf(a), budget, note)
        assertTrue(c.content.contains("[CUT app.log "))
        assertTrue(c.kept[0] < 0.5)
        assertTrue(LocalLlm.estimateTokens(c.content) <= budget + LocalLlm.estimateTokens("summarize") + 64)
        assertTrue(c.content.contains("line 1 of the log")) // the start is kept
        assertFalse(c.content.contains("line 5000 of the log"))
    }

    @Test fun budgetIsSharedFairly() {
        val small = OfflineAttachment("s.txt", OfflineAttachment.Kind.TEXT, "short", 5)
        val big1 = OfflineAttachment("b1.txt", OfflineAttachment.Kind.TEXT, "x ".repeat(20_000), 40_000)
        val big2 = OfflineAttachment("b2.txt", OfflineAttachment.Kind.TEXT, "y ".repeat(20_000), 40_000)
        val c = OfflineFiles.compose("", listOf(big1, small, big2), 3000, note)
        assertEquals(1.0, c.kept[1], 0.0) // the small one is whole
        assertTrue(c.kept[0] < 1.0 && c.kept[2] < 1.0)
        assertEquals(c.kept[0], c.kept[2], 0.05) // the two big ones get about the same share
        assertTrue(LocalLlm.estimateTokens(c.content) <= 3000 + 64)
    }

    @Test fun attachmentBudgetLeavesRoomForAnswerAndHistory() {
        val b = OfflineFiles.attachmentBudget(8192, LocalLlm.PLAIN_CHAT_SYSTEM, "hello")
        assertTrue(b in 3000..6000)
        assertTrue(OfflineFiles.attachmentBudget(2048, LocalLlm.PLAIN_CHAT_SYSTEM, "x".repeat(10_000)) >= 200)
        // the composed message survives fitHistory as the newest turn
        val text = "z ".repeat(40_000)
        val c = OfflineFiles.compose("q?", listOf(OfflineAttachment("z.txt", OfflineAttachment.Kind.TEXT, text, 80_000)), b, note)
        val fit = LocalLlm.fitHistory(listOf("user" to c.content), 8192, LocalLlm.PLAIN_CHAT_SYSTEM, LocalLlm.CHAT_MAX_TOKENS)
        assertEquals(c.content, fit.single().second)
    }

    @Test fun cutToTokensPrefersLineEnds() {
        val t = "aaaa\nbbbb\ncccc\ndddd"
        val cut = OfflineFiles.cutToTokens(t, LocalLlm.estimateTokens("aaaa\nbbbb\ncc"))
        assertTrue(cut == "aaaa\nbbbb" || cut.startsWith("aaaa\nbbbb\nc"))
        assertEquals(t, OfflineFiles.cutToTokens(t, 10_000))
    }

    @Test fun persona() {
        assertEquals(LocalLlm.PLAIN_CHAT_SYSTEM, OfflineFiles.system("  "))
        val s = OfflineFiles.system("فقط فارسی جواب بده")
        assertTrue(s.startsWith(LocalLlm.PLAIN_CHAT_SYSTEM) && s.endsWith("فقط فارسی جواب بده"))
        assertTrue(OfflineFiles.system("x".repeat(5000)).length < LocalLlm.PLAIN_CHAT_SYSTEM.length + OfflineFiles.PERSONA_MAX + 100)
    }

    @Test fun shownBubble() {
        val f = OfflineAttachment("a.pdf", OfflineAttachment.Kind.PDF, "t", 2048)
        assertEquals("سلام\n📎 a.pdf  ·  2 KB", OfflineFiles.shown("سلام", listOf(f)))
        assertEquals("📎 a.pdf  ·  2 KB", OfflineFiles.shown("", listOf(f)))
    }

    // ---------------------------------------------------------------- persistence

    private fun sample(): OfflineChat {
        val c = OfflineChat("abc123", "گفتگو «تست»", 1000L, 2000L, "be brief")
        val f = OfflineAttachment("x.kt", OfflineAttachment.Kind.TEXT, "val a = \"q\"\n\ttab", 17, cut = true)
        c.messages += OfflineMessage("user", "📎 x.kt\n```kotlin\nval a\n```\n\nwhat?", "what?", listOf(f), 1500L)
        c.messages += OfflineMessage("assistant", "It is **a**.\n```\ncode\n```", at = 1600L)
        return c
    }

    @Test fun serializeParseRoundTrip() {
        val c = sample()
        val back = OfflineChatStore.parse(OfflineChatStore.toJson(c))!!
        assertEquals(c.id, back.id); assertEquals(c.title, back.title); assertEquals(c.persona, back.persona)
        assertEquals(c.created, back.created); assertEquals(c.updated, back.updated)
        assertEquals(c.messages, back.messages)
        assertEquals(listOf("user" to c.messages[0].content, "assistant" to c.messages[1].content), back.history())
    }

    @Test fun parseIsLenient() {
        assertNull(OfflineChatStore.parse("not json"))
        assertNull(OfflineChatStore.parse("{}"))
        assertNull(OfflineChatStore.parse("{\"id\":\"../../etc\"}"))
        val c = OfflineChatStore.parse("{\"id\":\"a1\",\"messages\":[{\"role\":\"system\",\"content\":\"x\"},{\"role\":\"user\",\"content\":\"hi\"},5]}")!!
        assertEquals(1, c.messages.size)
        assertEquals("hi", c.messages[0].text)
        assertEquals("", c.persona)
    }

    @Test fun storeSavesListsAndDeletes() {
        val dir = tmp.newFolder("chats")
        val a = sample()
        val b = OfflineChat("zz9", "دومی", 3000L, 9000L)
        b.messages += OfflineMessage("user", "q")
        OfflineChatStore.save(dir, a); OfflineChatStore.save(dir, b)
        java.io.File(dir, "broken.json").writeText("{oops")
        val all = OfflineChatStore.list(dir)
        assertEquals(listOf("zz9", "abc123"), all.map { it.id }) // newest first, broken file ignored
        assertEquals(2, all[1].count)
        assertNotNull(OfflineChatStore.load(dir, "abc123"))
        assertTrue(OfflineChatStore.delete(dir, "abc123"))
        assertNull(OfflineChatStore.load(dir, "abc123"))
        assertFalse(dir.listFiles()!!.any { it.name.endsWith(".tmp") })
    }

    @Test fun titles() {
        assertEquals("چطور فایل را بخوانم؟", OfflineChatStore.titleFrom("\n  چطور   فایل را بخوانم؟\nبقیه"))
        assertEquals("", OfflineChatStore.titleFrom("📎 a.txt"))
        val long = OfflineChatStore.titleFrom("x".repeat(200))
        assertEquals(OfflineChatStore.TITLE_MAX, long.length); assertTrue(long.endsWith("…"))
        assertTrue(OfflineChat.new().id.length == 16)
    }
}
