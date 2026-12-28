package com.ayar.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Nova: every state has its own artwork file and its own spoken description. */
class NovaStateTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    @Test fun eightStatesWithDistinctArtworkAndDescriptions() {
        assertEquals(8, NovaState.entries.size)
        assertEquals(8, NovaState.entries.map { it.asset }.toSet().size)
        assertEquals(8, NovaState.entries.map { it.description }.toSet().size)
    }

    @Test fun everyStateHasItsOwnMotion() {
        assertEquals(NovaState.entries.size, NovaState.entries.map { novaMotionFor(it) }.toSet().size)
        assertEquals(NovaMotion.BREATHE_BLINK, novaMotionFor(NovaState.IDLE))
        assertEquals(NovaMotion.CELEBRATE, novaMotionFor(NovaState.SUCCESS))
        assertEquals(NovaMotion.SLEEP_DRIFT, novaMotionFor(NovaState.SLEEPING))
    }

    @Test fun voiceStatesMapToNovaFaces() {
        assertEquals(NovaState.LISTENING, novaStateForVoice("LISTENING"))
        assertEquals(NovaState.SPEAKING, novaStateForVoice("SPEAKING"))
        assertEquals(NovaState.THINKING, novaStateForVoice("TRANSCRIBING"))
        assertEquals(NovaState.ERROR, novaStateForVoice("APPROVAL"))
        assertEquals(NovaState.IDLE, novaStateForVoice("STOPPED"))
    }

    @Test fun faceFollowsTheRun() {
        // live turn: thinking, or working while a tool runs
        assertEquals(NovaState.THINKING, novaStateFor(busy = true, latest = true, runningTool = false, toolError = false, hasAnswer = false))
        assertEquals(NovaState.WORKING, novaStateFor(busy = true, latest = true, runningTool = true, toolError = false, hasAnswer = true))
        // finished latest answer: success; a failed turn: error
        assertEquals(NovaState.SUCCESS, novaStateFor(busy = false, latest = true, runningTool = false, toolError = false, hasAnswer = true))
        assertEquals(NovaState.ERROR, novaStateFor(busy = false, latest = true, runningTool = false, toolError = true, hasAnswer = true))
        // history stays calm
        assertEquals(NovaState.IDLE, novaStateFor(busy = false, latest = false, runningTool = false, toolError = false, hasAnswer = true))
        assertEquals(NovaState.IDLE, novaStateFor(busy = true, latest = false, runningTool = false, toolError = false, hasAnswer = true))
    }

    @Test fun artworkFilesExistAndAreSmall() {
        for (name in listOf("idle", "thinking", "working", "success", "error", "sleeping")) {
            val f = File(main, "res/drawable-nodpi/nova_$name.webp")
            assertTrue("missing ${f.path}", f.isFile)
            assertTrue("nova_$name.webp too large: ${f.length()}", f.length() in 1..80_000)
        }
    }

    @Test fun newArtworkAssetsDecodeAndStaySmall() {
        var total = 0L
        for (state in NovaState.entries) {
            val f = File(main, "assets/nova2/${state.asset}.webp.b64")
            assertTrue("missing ${f.path}", f.isFile)
            val bytes = java.util.Base64.getMimeDecoder().decode(f.readText())
            assertTrue("${state.asset} not webp", bytes.size > 12 &&
                String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP")
            assertTrue("${state.asset} too large: ${bytes.size}", bytes.size in 1..40_000)
            total += bytes.size
        }
        assertTrue("nova2 artwork too large: $total", total < 200_000)
    }
}
