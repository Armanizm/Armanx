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

/** 5.19: the «تست اپ ساخته‌شده» skill Nova picks herself after building an Android app. */
class TestBuiltApp519Test {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun skillIsValidLightAndSelfDescribing() {
        val s = SkillStarters.TEST_BUILT_APP
        assertNull(SkillValidate.check(s))
        assertTrue(s in SkillStarters.ALL)
        // when to use it, and when not to, are in the text Nova reads
        assertTrue(s.description.contains("ساخت یا اصلاح اپ"))
        assertTrue(s.steps.contains("گفت‌وگوی ساده"))
        assertTrue(s.steps.length < 2_000)
        assertEquals(setOf("test_app.py"), s.scripts.keys)
    }

    @Test fun stepsCoverTechnicalTestHonestLimitAndInstallApproval() {
        val s = SkillStarters.TEST_BUILT_APP
        // technical test inside Linux: unit/Robolectric tests, lint and the APK check
        for (mark in listOf("test_app.py", "Robolectric", "lint", "مجوزها", "امضا", "چه سبز شد، چه قرمز"))
            assertTrue(mark, s.steps.contains(mark))
        // honest limit: the app cannot run inside the phone's Linux
        assertTrue(s.steps.contains("اجرای خود اپ داخل لینوکس گوشی شدنی نیست"))
        // installing is a clear user-approved step through the existing built-APKs screen
        assertTrue(s.steps.contains("فقط با تأیید روشن کاربر"))
        assertTrue(s.steps.contains("بدون تأیید هیچ نصبی انجام نده"))
        assertTrue(s.steps.contains("armanx://open/apk"))
    }

    @Test fun scriptRunsTestsLintAndApkCheckWithCapsAndNoInstall() {
        val py = SkillStarters.TEST_BUILT_APP.scripts.getValue("test_app.py")
        for (mark in listOf("testDebugUnitTest", "lintDebug", "aapt2", "apksigner", "test-report.log"))
            assertTrue(mark, py.contains(mark))
        // caps so tokens and time do not burn; the full log stays in the report file
        assertTrue(py.contains("MAX_OUT = 6_000"))
        assertTrue(py.contains("GRADLE_TIMEOUT = 900"))
        // the script itself never installs or runs the app, and says so
        assertTrue(!py.contains("adb install") && !py.contains("pm install"))
        assertTrue(py.contains("نصب فقط با تأیید کاربر"))
    }

    @Test fun pickedAfterBuildingAnAppAndNamedInPrompt() {
        val budget = SkillSelect.budget(8192)
        val picked = SkillSelect.select(
            SkillStarters.ALL, "اپی که ساختی رو تست کن و apk رو بررسی کن", budget,
        )
        assertEquals("test-built-app", picked.first().name)
        val block = SkillSelect.block(picked, canSave = false, totalEnabled = SkillStarters.ALL.size)!!
        assertTrue(block.contains("test-built-app"))
        // the online agent is told in AGENTS.md too, in one short line
        assertTrue(GuestSetup.SKILLS_SECTION.contains("`test-built-app`"))
        assertTrue(GuestSetup.SKILLS_SECTION.contains("clear approval"))
    }

    @Test fun existingInstallsGetItOnceAndDeletionIsRespected() {
        val root = File(tmp.root, "skills").apply { mkdirs() }
        // an install from 5.18: starters, project-work and keyless-web already seeded
        File(root, SkillStore.STARTERS_MARKER).writeText("1")
        File(root, SkillStore.PROJECT_WORK_MARKER).writeText("1")
        File(root, SkillStore.KEYLESS_WEB_MARKER).writeText("1")
        val s = SkillStore(root, clock = { 5000L })
        // 5.20 seeds deep-read on the same path, so a 5.18 install gets both once
        assertEquals(7, s.seedStarters())
        val got = s.get("test-built-app")!!
        assertEquals("تست اپ ساخته‌شده", got.title)
        assertEquals("starter", got.source)
        assertTrue(got.enabled && got.reviewed)
        assertTrue(got.scripts.containsKey("test_app.py"))
        // seeded once only, and deleting it is respected
        assertEquals(0, s.seedStarters())
        assertTrue(s.delete("test-built-app"))
        assertEquals(0, s.seedStarters())
        assertNull(s.get("test-built-app"))
    }
}
