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
        assertEquals(6, NovaState.entries.map { it.art }.toSet().size)
        assertEquals(6, NovaState.entries.map { it.description }.toSet().size)
    }

    @Test fun artworkFilesExistAndAreSmall() {
        for (name in listOf("idle", "thinking", "working", "success", "error", "sleeping")) {
            val f = File(main, "res/drawable-nodpi/nova_$name.webp")
            assertTrue("missing ${f.path}", f.isFile)
            assertTrue("nova_$name.webp too large: ${f.length()}", f.length() in 1..80_000)
        }
    }
}
