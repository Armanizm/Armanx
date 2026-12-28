package com.ayar.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 5.12 حافظه و شناخت سلیقه: taste profile, ranking, conflict/migration commands, taste extraction. */
class TasteProfile512Test {
    private val profile = "# Profile\n- Language: Persian (فارسی)\n\n## Taste: tone\n- Friendly and playful\n\n## Taste: dislikes\n- Long formal answers\n"

    @Test fun parsesAndRendersTasteSections() {
        val taste = Memory.parseTaste(profile)
        assertEquals(listOf("Friendly and playful"), taste["tone"])
        assertEquals(listOf("Long formal answers"), taste["dislikes"])
        assertFalse(Memory.profileWithoutTaste(profile).contains("Taste:"))
        val rendered = Memory.renderProfile(profile, taste + ("interests" to listOf("Owls", "Android apps")))
        assertEquals(listOf("Owls", "Android apps"), Memory.parseTaste(rendered)["interests"])
        assertTrue(rendered.contains("- Language: Persian"))
    }

    @Test fun autoExtractionNeverOverwritesManualLines() {
        val merged = Memory.mergeTaste(profile, listOf(
            Memory.TasteEntry("tone", "Formal and distant"),          // appended, manual line stays
            Memory.TasteEntry("tone", "friendly and playful"),        // duplicate of the manual line: skipped
            Memory.TasteEntry("format", "Short answers first"),
            Memory.TasteEntry("format", "my password is hunter2"),    // secret: never stored
            Memory.TasteEntry("nope", "Unknown section"),
        ))
        val taste = Memory.parseTaste(merged)
        assertEquals(listOf("Friendly and playful", "Formal and distant"), taste["tone"])
        assertEquals(listOf("Short answers first"), taste["format"])
        assertFalse(merged.contains("hunter2"))
        // merging the same thing again changes nothing
        assertEquals(merged, Memory.mergeTaste(merged, listOf(Memory.TasteEntry("format", "Short answers first"))))
    }

    @Test fun tasteGoesFirstWithinTheSameBudget() {
        val items = (1..20).map { Memory.Item(it.toLong(), "fact", "Memory $it " + "x".repeat(60), score = 1.0 / it) }
        val r = Memory.Recall(profile, emptyList(), items)
        val res = Memory.promptResult(r, 300)
        val block = res.block!!
        assertTrue(LocalLlm.estimateTokens(block) <= 300)
        assertTrue(block.indexOf("Friendly and playful") in 0 until block.indexOf("Memory 1"))
        assertTrue(res.tasteUsed)
        assertTrue(res.used.isNotEmpty())
        // muted memories never reach the prompt
        val muted = Memory.Recall("", emptyList(), listOf(Memory.Item(9, "fact", "Muted secret plan", score = 9.0, muted = true)))
        assertEquals(null, Memory.promptResult(muted, 300).block)
    }

    @Test fun rankingTrustsFreshAndConfident() {
        val now = 1_800_000_000L
        val trusted = Memory.Item(1, "preference", "Likes tea", score = 1.0, confidence = 0.95, lastUsed = now, updated = now)
        val doubted = Memory.Item(2, "preference", "Likes coffee", score = 1.0, confidence = 0.3,
            lastUsed = now - 400L * 86400, updated = now - 400L * 86400)
        assertTrue(Memory.rankScore(trusted, now) > Memory.rankScore(doubted, now))
        // relevance still dominates a big gap
        val relevant = doubted.copy(score = 3.0)
        assertTrue(Memory.rankScore(relevant, now) > Memory.rankScore(trusted, now))
    }

    @Test fun summaryCarriesTaste() {
        val answer = """{"summary":"Talked about answers.","memories":[{"kind":"preference","text":"Likes short answers"}],
            "taste":[{"section":"format","text":"Short answers first"},{"section":"bogus","text":"x"},
            {"section":"tone","text":"password is hunter2"}]}"""
        val s = Memory.parseSummary(answer)!!
        assertEquals(listOf(Memory.TasteEntry("format", "Short answers first")), s.taste)
        assertTrue(Memory.summaryJson(s).contains("\"taste\""))
        assertTrue(Memory.SUMMARY_SYSTEM.contains("\"taste\""))
    }

    @Test fun secretGuardSparesTheSelfTestMarker() {
        // the phone self-test stores "armanx-selftest-<millis>" as a memory; the timestamp is not a card number
        assertFalse(Memory.looksSecret("armanx-selftest-1798144852645: Nova self-test entry (temporary)"))
        assertTrue(Memory.looksSecret("card 4111111111111111"))
        assertTrue(Memory.looksSecret("my password is hunter2"))
    }

    @Test fun muteAndPruneCommands() {
        assertEquals("armanx-mem --json mute 7", Memory.muteCommand(7, true))
        assertEquals("armanx-mem --json unmute 7", Memory.muteCommand(7, false))
        assertTrue(Memory.pruneCommand().contains("prune --days 180"))
        assertTrue(Memory.pruneCommand(yes = true).endsWith("--yes"))
    }

    @Test fun recallJsonCarriesConfidenceAndMuted() {
        val out = """{"profile":"","pinned":[],"items":[{"id":3,"kind":"preference","text":"Likes tea","confidence":0.3,
            "last_used":123,"muted":true,"created":100,"updated":110,"score":0.5}],"summaries":[],"files":[]}"""
        val item = Memory.parseRecall(out)!!.items.single()
        assertEquals(0.3, item.confidence, 0.001)
        assertEquals(123L, item.lastUsed)
        assertTrue(item.muted)
    }
}
