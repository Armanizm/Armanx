package com.ayar.agent.runtime

import com.ayar.agent.skills.SkillSelect
import com.ayar.agent.skills.SkillStarters
import com.ayar.agent.skills.SkillStore
import com.ayar.agent.skills.SkillValidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 5.21: «نگارش فارسی» and «متن برای صدا», the two light Persian skills Nova picks herself. */
class PersianSkills521Test {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun persianWritingSkillIsValidLightAndSelfDescribing() {
        val s = SkillStarters.PERSIAN_WRITING
        assertNull(SkillValidate.check(s))
        assertTrue(s in SkillStarters.ALL)
        // when to use it, and when not to, are in the text Nova reads
        assertTrue(s.description.contains("رسمی یا محاوره"))
        assertTrue(s.steps.contains("گفت‌وگوی ساده"))
        assertTrue(s.steps.contains("نیم‌فاصله"))
        assertTrue(s.steps.contains("نشانه‌های متن هوش مصنوعی"))
        assertTrue(s.steps.contains("راست‌به‌چپ"))
        assertTrue(s.steps.length < 2_000)
        assertTrue(s.scripts.isEmpty())
    }

    @Test fun voiceTextSkillIsValidLightAndSelfDescribing() {
        val s = SkillStarters.VOICE_TEXT
        assertNull(SkillValidate.check(s))
        assertTrue(s in SkillStarters.ALL)
        assertTrue(s.description.contains("گویندگی"))
        assertTrue(s.steps.contains("گفت‌وگوی ساده"))
        assertTrue(s.steps.contains("برای گوش بازنویسی کن"))
        assertTrue(s.steps.contains("پانزده درصد"))
        assertTrue(s.steps.contains("اعراب فقط روی واژهٔ مبهم"))
        // the three registers: casual, professional, conversational
        assertTrue(s.steps.contains("خودمانی") && s.steps.contains("حرفه‌ای") && s.steps.contains("گفت‌وگویی"))
        assertTrue(s.steps.length < 2_000)
        assertTrue(s.scripts.isEmpty())
    }

    @Test fun persianWritingIsPickedForPersianWorkAndNamedInPrompt() {
        val budget = SkillSelect.budget(8192)
        val picked = SkillSelect.select(
            SkillStarters.ALL, "این گزارش رسمی را به فارسی ویرایش کن و نیم‌فاصله‌هایش را درست کن", budget,
        )
        assertEquals("persian-writing-light", picked.first().name)
        val block = SkillSelect.block(picked, canSave = false, totalEnabled = SkillStarters.ALL.size)!!
        assertTrue(block.contains("persian-writing-light"))
        // the online agent is told in AGENTS.md too, in one short line
        assertTrue(GuestSetup.SKILLS_SECTION.contains("`persian-writing-light`"))
        assertTrue(GuestSetup.SKILLS_SECTION.contains("never for plain chat"))
    }

    @Test fun voiceTextIsPickedForVoiceWorkAndNamedInPrompt() {
        val budget = SkillSelect.budget(8192)
        val picked = SkillSelect.select(
            SkillStarters.ALL, "این متن را برای گویندگی و تبدیل متن به گفتار آماده کن", budget,
        )
        assertEquals("voice-text", picked.first().name)
        val block = SkillSelect.block(picked, canSave = false, totalEnabled = SkillStarters.ALL.size)!!
        assertTrue(block.contains("voice-text"))
        assertTrue(GuestSetup.SKILLS_SECTION.contains("`voice-text`"))
        assertTrue(GuestSetup.SKILLS_SECTION.contains("never for readable text or plain chat"))
    }

    @Test fun neitherPersianSkillIsPickedForPlainChat() {
        val budget = SkillSelect.budget(8192)
        val picked = SkillSelect.select(SkillStarters.ALL, "سلام نوا، امروز چطوری؟ حالت خوبه؟", budget)
        assertTrue(picked.none { it.name == "persian-writing-light" || it.name == "voice-text" })
    }

    @Test fun existingInstallsGetBothOnceAndDeletionIsRespected() {
        val root = File(tmp.root, "skills").apply { mkdirs() }
        // an install from 5.20: every earlier starter already seeded, neither Persian skill yet
        File(root, SkillStore.STARTERS_MARKER).writeText("1")
        File(root, SkillStore.PROJECT_WORK_MARKER).writeText("1")
        File(root, SkillStore.KEYLESS_WEB_MARKER).writeText("1")
        File(root, SkillStore.TEST_BUILT_APP_MARKER).writeText("1")
        File(root, SkillStore.DEEP_READ_MARKER).writeText("1")
        val s = SkillStore(root, clock = { 5000L })
        assertEquals(5, s.seedStarters())
        val writing = s.get("persian-writing-light")!!
        assertEquals("نگارش فارسی", writing.title)
        assertEquals("starter", writing.source)
        assertTrue(writing.enabled && writing.reviewed)
        val voice = s.get("voice-text")!!
        assertEquals("متن برای صدا", voice.title)
        assertEquals("starter", voice.source)
        assertTrue(voice.enabled && voice.reviewed)
        // seeded once only, and deleting them is respected
        assertEquals(0, s.seedStarters())
        assertTrue(s.delete("persian-writing-light"))
        assertTrue(s.delete("voice-text"))
        assertEquals(0, s.seedStarters())
        assertNull(s.get("persian-writing-light"))
        assertNull(s.get("voice-text"))
    }
}
