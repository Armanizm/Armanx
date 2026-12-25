package com.ayar.agent.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 3.0.1: crash report building, redaction, trimming, retention and exit-reason classification. */
class CrashCoreTest {
    // ---------------------------------------------------------------- redaction

    @Test fun redactsBearerAndAuthorization() {
        val r = Redactor.redact("Authorization: Bearer abcdef123456XYZ and header bearer qwertyuiop12345")
        assertFalse(r, r.contains("abcdef123456XYZ"))
        assertFalse(r, r.contains("qwertyuiop12345"))
        assertTrue(r.contains(Redactor.MASK))
    }

    @Test fun redactsKeyValueSecrets() {
        val r = Redactor.redact("""api_key=SECRET1234 "password": "hunter2hunter" storePassword=jksPass99 keyPassword: kp-777777 token=tok_ABCDEF access_token":"zzz999zzz"""")
        for (s in listOf("SECRET1234", "hunter2hunter", "jksPass99", "kp-777777", "tok_ABCDEF", "zzz999zzz")) assertFalse("$s in $r", r.contains(s))
    }

    @Test fun redactsWellKnownKeyShapes() {
        val r = Redactor.redact("keys sk-proj-AAAAAAAAAAAAAAAAAAAAAA ghp_abcdefghijklmnopqrstuvwxyz0123 AIzaSyA1234567890abcdefghijklmnopqrstu eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abcdefghijk")
        assertFalse(r.contains("sk-proj-AAAA")); assertFalse(r.contains("ghp_abc")); assertFalse(r.contains("AIzaSy")); assertFalse(r.contains("eyJhbGci"))
    }

    @Test fun redactsKnownSecretsAndUrlPasswords() {
        val r = Redactor.redact("connect https://opencode:pa55word@127.0.0.1:4096 with key Zx81-offline-key", listOf("Zx81-offline-key"))
        assertFalse(r.contains("pa55word")); assertFalse(r.contains("Zx81-offline-key"))
        assertTrue(r.contains("https://opencode:"))
    }

    @Test fun fileContentsBecomeLengthNotes() {
        val content = "x".repeat(500)
        val r = Redactor.redact("""step 3: approval asked write_file {"path":"/root/a.txt","content":"$content"}""")
        assertFalse(r.contains(content))
        assertTrue(r, r.contains("‹500 chars›"))
        assertTrue(r.contains("/root/a.txt")) // paths are fine
    }

    @Test fun ordinaryStackTextIsUntouched() {
        val s = "java.lang.IllegalStateException: boom\n\tat com.ayar.agent.agent.AgentRunner.start(AgentRunner.kt:120)"
        assertEquals(s, Redactor.redact(s))
    }

    // ---------------------------------------------------------------- stack

    @Test fun stackTextHasCausesAndSuppressed() {
        val root = IllegalArgumentException("root cause")
        val mid = RuntimeException("middle", root)
        mid.addSuppressed(IllegalStateException("suppressed one"))
        val top = IllegalStateException("top", mid)
        val t = StackText.of(top)
        assertTrue(t.startsWith("java.lang.IllegalStateException: top"))
        assertTrue(t.contains("Caused by: java.lang.RuntimeException: middle"))
        assertTrue(t.contains("Caused by: java.lang.IllegalArgumentException: root cause"))
        assertTrue(t.contains("Suppressed: java.lang.IllegalStateException: suppressed one"))
        assertEquals(root, StackText.rootCause(top))
    }

    @Test fun trimKeepsOwnFramesAndCountsTheRest() {
        val frames = (1..60).map { "\tat androidx.recyclerview.widget.RecyclerView.f$it(RecyclerView.java:$it)" }.toMutableList()
        frames[40] = "\tat com.ayar.agent.ui.ChatAdapter.refresh(ChatAdapter.kt:99)"
        val stack = "java.lang.IllegalArgumentException: Called attach on a child which is not detached\n" + frames.joinToString("\n")
        val t = StackText.trim(stack, keep = 10)
        assertTrue(t.contains("ChatAdapter.refresh"))
        assertTrue(t.contains("Called attach on a child"))
        assertTrue(t.contains(" frames"))
        assertTrue(t.lines().size < 20)
    }

    // ---------------------------------------------------------------- report text

    private fun bigDoc(): ReportDoc {
        val doc = ReportDoc(ReportKind.CRASH, 1_766_480_000_000L, "java.lang.OutOfMemoryError: Failed to allocate")
        doc.add("app", "version: 3.0.1 (19)")
        doc.add("device", "device: Xiaomi 23122PCD1G")
        doc.add("stack", "java.lang.OutOfMemoryError: x\n" + (1..400).joinToString("\n") { "\tat a.b.C.m$it(C.java:$it)" })
        doc.add("logcat", (1..300).joinToString("\n") { "12-23 13:55:0$it I armanx: line $it " + "y".repeat(80) })
        doc.add("agent log", (1..30).joinToString("\n") { "step $it: run_shell ok" })
        return doc
    }

    @Test fun compactIsCappedAndKeepsTheEssentials() {
        val doc = bigDoc()
        val full = doc.full()
        val c = doc.compact()
        assertTrue(full.length > ReportText.COMPACT_CAP)
        assertTrue(c.length <= ReportText.COMPACT_CAP)
        assertTrue(c.contains("OutOfMemoryError"))
        assertTrue(c.contains("version: 3.0.1 (19)"))
        assertTrue(c.contains("Xiaomi"))
        assertTrue(c.contains("line 300")) // tail of the log, not the head
        assertFalse(c.contains("line 1 "))
        assertTrue(doc.compact(3000).length <= 3000)
    }

    @Test fun parseRoundTrip() {
        val doc = bigDoc()
        val back = ReportDoc.parse(doc.full())
        assertEquals(ReportKind.CRASH, back.kind)
        assertEquals(doc.headline, back.headline)
        assertEquals(doc.time / 1000, back.time / 1000)
        assertEquals(doc.sections.map { it.first }, back.sections.map { it.first })
        assertEquals(doc.compact(), back.compact())
    }

    @Test fun cutAndTail() {
        val s = "a".repeat(1000) + "b".repeat(1000)
        val c = ReportText.cut(s, 300)
        assertTrue(c.length <= 300); assertTrue(c.startsWith("a")); assertTrue(c.endsWith("b")); assertTrue(c.contains("chars cut"))
        val t = ReportText.tailLines((1..100).joinToString("\n") { "l$it" }, 5, 1000)
        assertTrue(t.contains("95 earlier lines")); assertTrue(t.endsWith("l100")); assertFalse(t.contains("l95\n"))
        val ll = ReportText.logLines(listOf("short", "z".repeat(1000) + " token=abc123secret"), 10, 50)
        assertTrue(ll.lines()[1].length < 60)
    }

    // ---------------------------------------------------------------- store

    @Test fun retentionKeepsTheNewest20AndPendingMarker() {
        val dir = Files.createTempDirectory("crash").toFile()
        val store = ReportStore(dir)
        for (i in 0 until 25) store.save(ReportDoc(if (i == 24) ReportKind.CRASH else ReportKind.NONFATAL, 1_700_000_000_000L + i * 1000L, "h$i"))
        val list = store.list()
        assertEquals(20, list.size)
        assertEquals("h24", list.first().headline)
        assertEquals("h5", list.last().headline)
        assertEquals(ReportKind.CRASH, list.first().kind)
        val p = store.pending()
        assertNotNull(p)
        assertEquals(list.first().file.name, p!!.name)
        store.clearPending()
        assertNull(store.pending())
        // a status report never asks for the dialog
        store.save(ReportDoc(ReportKind.STATUS, 1_800_000_000_000L, "s"))
        assertNull(store.pending())
        store.deleteAll()
        assertTrue(store.list().isEmpty())
        dir.deleteRecursively()
    }

    @Test fun parsedEntryReadsKindTimeAndHeadline() {
        val dir = Files.createTempDirectory("crash2").toFile()
        val f = ReportStore(dir).save(ReportDoc(ReportKind.MEMORY, 1_766_480_100_000L, "previous run ended: SIGNALED (signal 9)"))
        val e = ReportStore.parse(f)
        assertEquals(ReportKind.MEMORY, e.kind)
        assertEquals("previous run ended: SIGNALED (signal 9)", e.headline)
        assertEquals(1_766_480_100_000L / 1000, e.time / 1000)
        dir.deleteRecursively()
    }

    // ---------------------------------------------------------------- exit reasons

    @Test fun exitReasonClassification() {
        assertEquals(ReportKind.CRASH, ExitReasons.classify(ExitReasons.CRASH, 0, 100, false))
        assertEquals(ReportKind.NATIVE, ExitReasons.classify(ExitReasons.CRASH_NATIVE, 11, 100, false))
        assertEquals(ReportKind.ANR, ExitReasons.classify(ExitReasons.ANR, 0, 100, false))
        assertEquals(ReportKind.MEMORY, ExitReasons.classify(ExitReasons.LOW_MEMORY, 0, 125, false))
        assertEquals(ReportKind.KILLED, ExitReasons.classify(ExitReasons.LOW_MEMORY, 0, 400, false))
        assertEquals(ReportKind.MEMORY, ExitReasons.classify(ExitReasons.LOW_MEMORY, 0, 400, wasBusy = true))
        // HyperOS kills with SIGKILL: while the agent ran = memory, in the background = a plain system kill
        assertEquals(ReportKind.MEMORY, ExitReasons.classify(ExitReasons.SIGNALED, 9, 400, wasBusy = true))
        assertEquals(ReportKind.KILLED, ExitReasons.classify(ExitReasons.SIGNALED, 9, 400, wasBusy = false))
        assertEquals(ReportKind.MEMORY, ExitReasons.classify(ExitReasons.EXCESSIVE_RESOURCE_USAGE, 0, 100, false))
        assertNull(ExitReasons.classify(ExitReasons.USER_REQUESTED, 0, 100, true))
        assertNull(ExitReasons.classify(ExitReasons.PACKAGE_UPDATED, 0, 100, true))
        assertNull(ExitReasons.classify(ExitReasons.EXIT_SELF, 0, 100, false))
        assertTrue(ReportKind.MEMORY.showsDialog); assertFalse(ReportKind.KILLED.showsDialog); assertFalse(ReportKind.STATUS.showsDialog)
        assertTrue(ExitReasons.alreadyReported(1000_000, listOf(1020_000)))
        assertFalse(ExitReasons.alreadyReported(1000_000, listOf(1200_000)))
        assertNotNull(ExitReasons.memoryNote(ReportKind.MEMORY, ExitReasons.SIGNALED))
    }

    @Test fun tombstoneStrings() {
        val bytes = byteArrayOf(0, 1, 2) + "libllama.so ggml_abort".toByteArray() + byteArrayOf(0, 0, 0, 5) + "abc".toByteArray() + byteArrayOf(0)
        assertTrue(Printable.looksBinary(bytes))
        val s = Printable.strings(bytes)
        assertTrue(s.contains("libllama.so ggml_abort")); assertFalse(s.contains("abc"))
        assertFalse(Printable.looksBinary("----- pid 123 at 2026 -----\n\"main\" prio=5".toByteArray()))
    }

    @Test fun tempFileIsNotLeft() {
        val dir = Files.createTempDirectory("crash3").toFile()
        ReportStore(dir).save(ReportDoc(ReportKind.STATUS, 1L, "x"))
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(".tmp") })
        dir.deleteRecursively()
        assertFalse(File(dir, "x").exists())
    }
}
