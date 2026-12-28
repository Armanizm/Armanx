package com.ayar.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Nova: every state has its own artwork file and its own spoken description. */
class NovaStateTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    @Test fun sixStatesWithDistinctArtworkAndDescriptions() {
        assertEquals(6, NovaState.entries.size)
        assertEquals(6, NovaState.entries.map { it.asset }.toSet().size)
        assertEquals(6, NovaState.entries.map { it.description }.toSet().size)
    }

    @Test fun artworkFilesExistAndAreSmall() {
        for (name in listOf("idle", "thinking", "working", "success", "error", "sleeping")) {
            val f = File(main, "assets/nova/nova_$name.webp.b64")
            assertTrue("missing ${f.path}", f.isFile)
            assertTrue("nova_$name.webp.b64 too large: ${f.length()}", f.length() in 1..110_000)
        }
    }
}
