package com.ayar.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader

/** 3.0.1: a command printing a huge line without a newline must not be read whole into memory. */
class BoundedLinesTest {
    private fun read(s: String, max: Int = 16): List<String> { val out = ArrayList<String>(); BoundedLines.forEach(StringReader(s), max) { out += it; true }; return out }

    @Test fun normalLines() { assertEquals(listOf("a", "bb", "", "c"), read("a\nbb\n\nc")) }
    @Test fun crlf() { assertEquals(listOf("a", "b"), read("a\r\nb\r\n")) }
    @Test fun progressCarriageReturnStaysInTheLine() { assertEquals(listOf("10%\r50%\r100%"), read("10%\r50%\r100%\n", 64)) }

    @Test fun hugeLineIsChunked() {
        val lines = read("x".repeat(100) + "\nend", 16)
        assertTrue(lines.dropLast(1).all { it.length <= 16 })
        assertEquals(100, lines.dropLast(1).sumOf { it.length })
        assertEquals("end", lines.last())
    }

    @Test fun stopsEarly() {
        val out = ArrayList<String>()
        BoundedLines.forEach(StringReader("1\n2\n3\n4\n"), 16) { out += it; out.size < 2 }
        assertEquals(listOf("1", "2"), out)
    }

    @Test fun twentyMegabytesWithoutNewlineInBoundedMemory() {
        var chunks = 0; var longest = 0
        val big = object : java.io.Reader() {
            var left = 20_000_000
            override fun read(b: CharArray, off: Int, len: Int): Int { if (left <= 0) return -1; val n = minOf(len, left); java.util.Arrays.fill(b, off, off + n, 'z'); left -= n; return n }
            override fun close() {}
        }
        BoundedLines.forEach(big) { chunks++; longest = maxOf(longest, it.length); true }
        assertTrue(longest <= BoundedLines.DEFAULT_MAX)
        assertTrue(chunks >= 20_000_000 / BoundedLines.DEFAULT_MAX)
    }
}
