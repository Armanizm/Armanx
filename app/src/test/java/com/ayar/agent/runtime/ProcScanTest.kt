package com.ayar.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 3.5: llama-server shutdown is judged by its PID and RSS (fake /proc). */
class ProcScanTest {
    private fun proc(root: File, pid: Int, cmd: List<String>, rssKb: Long, state: Char = 'S') {
        val d = File(root, pid.toString()).apply { mkdirs() }
        File(d, "cmdline").writeBytes(cmd.joinToString("\u0000", postfix = "\u0000").toByteArray())
        File(d, "status").writeText("Name:\tx\nState:\t$state (sleeping)\nVmRSS:\t  $rssKb kB\nThreads:\t4\n")
        File(d, "stat").writeText("$pid (llama server) $state 1 2 3 4")
    }

    @Test fun findsTheServerOnItsPortOnly() {
        val root = createTempDir("proc")
        try {
            proc(root, 100, listOf("/data/app/libproot.so", "-r", "/x", "/bin/sh", "-c", "cd /opt/llama && exec ./llama-server -m m.gguf --port 8090"), 4_000)
            proc(root, 101, listOf("./llama-server", "-m", "m.gguf", "--host", "127.0.0.1", "--port", "8090"), 2_900_000)
            proc(root, 102, listOf("./llama-server", "--embedding", "--port", "8091"), 300_000) // the memory embedder: another port
            proc(root, 103, listOf("./llama-server", "--port", "8090"), 10, state = 'Z') // a zombie is not alive
            proc(root, 7, listOf("./llama-server", "--port", "8090"), 10) // ourselves
            File(root, "self").mkdirs(); File(root, "meminfo").writeText("x")
            val m = ProcScan.matching(root, ProcScan.llamaNeedles(8090), self = 7)
            assertEquals(listOf(100, 101), m.map { it.pid })
            assertEquals(2_904_000L, m.sumOf { it.rssKb })
            assertEquals(2835L, ProcScan.mb(m.sumOf { it.rssKb }))
            assertTrue(ProcScan.alive(root, 101))
            assertFalse(ProcScan.alive(root, 103))
            assertFalse(ProcScan.alive(root, 999))
            File(root, "101").deleteRecursively()
            assertEquals(listOf(100), ProcScan.survivors(root, listOf(100, 101)))
            assertEquals('S', ProcScan.state(root, 100))
            assertEquals(0L, ProcScan.rssKb(root, 999))
        } finally { root.deleteRecursively() }
    }
}
