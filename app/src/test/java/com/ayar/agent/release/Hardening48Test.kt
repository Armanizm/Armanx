package com.ayar.agent.release

import com.ayar.agent.crash.NonFatalGate
import com.ayar.agent.files.SafeShare
import com.ayar.agent.runtime.Abi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 4.8: 32-bit detection, non-fatal rate limit + redaction, share copy, no silent empty catches. */
class Hardening48Test {
    private val src = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    @Test fun abiDetection() {
        assertTrue(Abi.has64Bit(listOf("arm64-v8a", "armeabi-v7a", "armeabi")))
        assertTrue(Abi.has64Bit(listOf("x86_64", "x86")))
        assertFalse(Abi.has64Bit(listOf("armeabi-v7a", "armeabi")))
        assertFalse(Abi.has64Bit(listOf("x86")))
        assertFalse(Abi.has64Bit(emptyList()))
    }

    @Test fun nonFatalRateLimit() {
        val g = NonFatalGate(windowMs = 60_000, maxPlaces = 2)
        assertTrue(g.allow("a", 0)); assertFalse(g.allow("a", 1_000)); assertTrue(g.allow("a", 61_000))
        assertTrue(g.allow("b", 61_000)); assertFalse(g.allow("c", 61_500)) // table full, nothing old enough
        assertTrue(g.allow("c", 200_000))
    }

    @Test fun nonFatalLineIsRedacted() {
        val secret = "sk-or-v1-abcdef1234567890abcdef1234567890"
        val line = NonFatalGate.line("chat", IllegalStateException("token $secret and pass hunter2pass"), listOf("hunter2pass", secret))
        assertFalse(line, line.contains(secret)); assertFalse(line, line.contains("hunter2pass"))
        assertTrue(line.startsWith("non-fatal in chat: IllegalStateException"))
        assertTrue(NonFatalGate.line("x", RuntimeException("y".repeat(1000))).length < 260)
    }

    @Test fun shareCopyWithProgressAndCancel() {
        val d = Files.createTempDirectory("share").toFile()
        try {
            val f = File(d, "big.bin").apply { writeBytes(ByteArray(600_000) { it.toByte() }) }
            var last = 0L
            assertTrue(SafeShare.copyWithProgress(f, File(d, "out/a.bin")) { last = it })
            assertEquals(600_000L, last); assertTrue(File(d, "out/a.bin").readBytes().contentEquals(f.readBytes()))
            assertFalse(SafeShare.copyWithProgress(f, File(d, "out/b.bin"), { true }))
            assertFalse(File(d, "out/b.bin").exists())
            val cache = File(d, "cache")
            assertEquals(0L, SafeShare.copyBytes(cache, listOf(File(cache, "apks/x.apk"))))
            assertEquals(600_000L, SafeShare.copyBytes(cache, listOf(f)))
        } finally { d.deleteRecursively() }
    }

    @Test fun noEmptyCatchBlocks() {
        val empty = Regex("""catch\s*\([^)]*\)\s*\{\s*\}""")
        val bad = File(src, "java").walkTopDown().filter { it.extension == "kt" }
            .filter { empty.containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertEquals(emptyList<String>(), bad)
    }
}
