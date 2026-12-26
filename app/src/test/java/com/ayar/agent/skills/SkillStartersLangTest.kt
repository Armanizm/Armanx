package com.ayar.agent.skills

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.2: starter skills read in the app's language; anything the user edited stays as written. */
class SkillStartersLangTest {
    private val persian = Regex("[\u0600-\u06FF]")

    @Test fun every_starter_has_english_title_and_description() {
        for (s in SkillStarters.ALL) {
            val en = SkillStarters.shown(s, fa = false)
            assertFalse(s.name, persian.containsMatchIn(en.title + en.description))
            assertEquals(s.steps, en.steps)
            assertEquals(s, SkillStarters.shown(en, fa = true).copy(steps = s.steps))
        }
    }

    @Test fun edited_skills_are_left_alone() {
        val s = SkillStarters.PDF_SUMMARY.copy(title = "My PDF helper")
        assertEquals(s, SkillStarters.shown(s, fa = false))
        val other = SkillStarters.PDF_SUMMARY.copy(name = "custom")
        assertEquals(other, SkillStarters.shown(other, fa = false))
    }

    @Test fun approval_preview_follows_the_language() {
        val diff = SkillTools.diffText("a\nb", "a\nb", fa = false)
        assertTrue(diff.contains("no change"))
        assertTrue(SkillTools.diffText("a", "a").contains("بدون تغییر"))
    }
}
