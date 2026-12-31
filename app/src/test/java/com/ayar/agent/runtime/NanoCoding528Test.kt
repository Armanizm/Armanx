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

/** 5.28: «کدنویسی فشرده» (nano-coding), the light lean-coding skill Nova picks herself. */
class NanoCoding528Test {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun nanoCodingSkillIsValidLightAndSelfDescribing() {
        val s = SkillStarters.NANO_CODING
        assertNull(SkillValidate.check(s))
        assertTrue(s in SkillStarters.ALL)
        // when to use it, and when not to, are in the text Nova reads
        assertTrue(s.description.contains("کد"))
        assertTrue(s.description.contains("حالت پروژه"))
        assertTrue(s.description.contains("گفت‌وگوی ساده"))
        assertTrue(s.steps.contains("شعاع اثر"))
        assertTrue(s.steps.contains("فقط محدودهٔ خواسته‌شده"))
        assertTrue(s.steps.contains("نردبان بازاستفاده"))
        assertTrue(s.steps.contains("تک‌مصرفی"))
        assertTrue(s.steps.contains("ساختار تخت"))
        assertTrue(s.steps.contains("یک تست کوچک"))
        assertTrue(s.steps.contains("یک بار"))
        assertTrue(s.steps.contains("یک تا دو خط"))
        assertTrue(s.steps.contains("لینوکس"))
        // attribution in the footer, and light like the 5.21 skills
        assertTrue(s.steps.contains("NVlabs/nanolize"))
        assertTrue(s.steps.contains("Apache-2.0"))
        assertTrue(s.steps.length < 2_000)
        assertTrue(s.scripts.isEmpty())
        assertTrue(SkillStarters.EN.containsKey("nano-coding"))
    }

    @Test fun nanoCodingIsPickedForCodingTasksAndNamedInPrompt() {
        val budget = SkillSelect.budget(8192)
        val picked = SkillSelect.select(
            SkillStarters.ALL, "این کد را فشرده و تمیز بازنویسی کن", budget,
        )
        assertEquals("nano-coding", picked.first().name)
        val block = SkillSelect.block(picked, canSave = false, totalEnabled = SkillStarters.ALL.size)!!
        assertTrue(block.contains("nano-coding"))
        // the online agent is told in AGENTS.md too, in one short line
        assertTrue(GuestSetup.SKILLS_SECTION.contains("`nano-coding`"))
        assertTrue(GuestSetup.SKILLS_SECTION.contains("never for plain chat or non-code writing"))
        // and a coding task in project mode / building an Android app still selects it
        val android = SkillSelect.select(
            SkillStarters.ALL, "کد این پروژهٔ اندرویدی را داخل لینوکس فشرده و تمیز بازنویسی کن", budget,
        )
        assertEquals("nano-coding", android.first().name)
    }

    @Test fun nanoCodingIsNotPickedForPlainChatOrNonCodeWriting() {
        val budget = SkillSelect.budget(8192)
        val chat = SkillSelect.select(SkillStarters.ALL, "سلام نوا، امروز چطوری؟ حالت خوبه؟", budget)
        assertTrue(chat.none { it.name == "nano-coding" })
        val writing = SkillSelect.select(
            SkillStarters.ALL, "یک متن ادبی کوتاه برای تولد دوستم بنویس", budget,
        )
        assertTrue(writing.none { it.name == "nano-coding" })
    }

    @Test fun existingInstallsGetNanoCodingOnceAndDeletionIsRespected() {
        val root = File(tmp.root, "skills").apply { mkdirs() }
        // an install from 5.27: every earlier starter already seeded, no nano-coding yet
        for (m in listOf(
            SkillStore.STARTERS_MARKER, SkillStore.PROJECT_WORK_MARKER, SkillStore.KEYLESS_WEB_MARKER,
            SkillStore.TEST_BUILT_APP_MARKER, SkillStore.DEEP_READ_MARKER, SkillStore.PERSIAN_WRITING_MARKER,
            SkillStore.VOICE_TEXT_MARKER, SkillStore.MIRROR_INSTALL_MARKER, SkillStore.UI_DESIGN_MARKER,
            SkillStore.MY_FILES_SEARCH_MARKER,
        )) File(root, m).writeText("1")
        assertEquals(".starter-nano-coding", SkillStore.NANO_CODING_MARKER)
        val s = SkillStore(root, clock = { 5000L })
        assertEquals(1, s.seedStarters())
        val got = s.get("nano-coding")!!
        assertEquals("کدنویسی فشرده", got.title)
        assertEquals("starter", got.source)
        assertTrue(got.enabled && got.reviewed)
        assertEquals(0, s.seedStarters())
        assertTrue(s.delete("nano-coding"))
        assertEquals(0, s.seedStarters())
        assertNull(s.get("nano-coding"))
    }
}
