package com.ayar.agent.runtime

import com.ayar.agent.chat.AppLink
import com.ayar.agent.project.GithubSync
import com.ayar.agent.project.WebPreview
import com.ayar.agent.skills.SkillSelect
import com.ayar.agent.skills.SkillStarters
import com.ayar.agent.skills.SkillStore
import com.ayar.agent.skills.SkillValidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 5.23, three in one version: «طراحی رابط» skill, live web preview, GitHub project backup. */
class DesignPreviewGithub523Test {
    @get:Rule val tmp = TemporaryFolder()

    // ---- 1. ui-design skill ----

    @Test fun uiDesignSkillIsValidLightAndSelfDescribing() {
        val s = SkillStarters.UI_DESIGN
        assertNull(SkillValidate.check(s))
        assertTrue(s in SkillStarters.ALL)
        assertTrue(s.steps.contains("کنتراست"))
        assertTrue(s.steps.contains("راست‌به‌چپ"))
        assertTrue(s.steps.contains("گفت‌وگوی ساده"))
        assertTrue(s.steps.length < 2_000)
        assertTrue(s.scripts.isEmpty())
        assertTrue(SkillStarters.EN.containsKey("ui-design"))
    }

    @Test fun uiDesignIsPickedForInterfaceWorkAndNamedInPrompt() {
        val budget = SkillSelect.budget(8192)
        val picked = SkillSelect.select(
            SkillStarters.ALL, "یه صفحهٔ فرود با طراحی رابط کاربری زیبا و چیدمان درست بساز", budget,
        )
        assertEquals("ui-design", picked.first().name)
        val block = SkillSelect.block(picked, canSave = false, totalEnabled = SkillStarters.ALL.size)!!
        assertTrue(block.contains("ui-design"))
        assertTrue(GuestSetup.SKILLS_SECTION.contains("`ui-design`"))
        assertTrue(GuestSetup.SKILLS_SECTION.contains("armanx://open/preview"))
        assertTrue(GuestSetup.SKILLS_SECTION.contains("armanx://open/github-sync"))
        assertTrue(GuestSetup.SKILLS_SECTION.contains("never ask for a token in chat"))
    }

    @Test fun uiDesignIsNotPickedForPlainChat() {
        val budget = SkillSelect.budget(8192)
        val picked = SkillSelect.select(SkillStarters.ALL, "سلام نوا، امروز چطوری؟ حالت خوبه؟", budget)
        assertTrue(picked.none { it.name == "ui-design" })
    }

    @Test fun existingInstallsGetUiDesignOnceAndDeletionIsRespected() {
        val root = File(tmp.root, "skills").apply { mkdirs() }
        // an install from 5.22: every earlier starter already seeded, no ui-design yet
        for (m in listOf(
            SkillStore.STARTERS_MARKER, SkillStore.PROJECT_WORK_MARKER, SkillStore.KEYLESS_WEB_MARKER,
            SkillStore.TEST_BUILT_APP_MARKER, SkillStore.DEEP_READ_MARKER, SkillStore.PERSIAN_WRITING_MARKER,
            SkillStore.VOICE_TEXT_MARKER, SkillStore.MIRROR_INSTALL_MARKER,
        )) File(root, m).writeText("1")
        val s = SkillStore(root, clock = { 5000L })
        assertEquals(2, s.seedStarters())
        val got = s.get("ui-design")!!
        assertEquals("طراحی رابط", got.title)
        assertEquals("starter", got.source)
        assertTrue(got.enabled && got.reviewed)
        assertEquals(0, s.seedStarters())
        assertTrue(s.delete("ui-design"))
        assertEquals(0, s.seedStarters())
        assertNull(s.get("ui-design"))
    }

    // ---- 2. live web preview ----

    @Test fun previewServesOnlyInsideTheProject() {
        val project = File(tmp.root, "site").apply { mkdirs() }
        File(project, "index.html").writeText("<h1>سلام</h1>")
        File(project, "style.css").writeText("body{}")
        File(tmp.root, "secret.txt").writeText("no")
        assertEquals("index.html", WebPreview.entryFile(project)?.name)
        assertEquals("${WebPreview.ORIGIN}/index.html", WebPreview.entryUrl(project))
        assertEquals("style.css", WebPreview.fileFor(project, "${WebPreview.ORIGIN}/style.css")?.name)
        assertEquals("index.html", WebPreview.fileFor(project, WebPreview.ORIGIN)?.name)
        // leaving the project is refused, however it is spelled
        assertNull(WebPreview.fileFor(project, "${WebPreview.ORIGIN}/../secret.txt"))
        assertNull(WebPreview.fileFor(project, "${WebPreview.ORIGIN}/%2e%2e/secret.txt"))
        assertNull(WebPreview.fileFor(project, "file:///etc/passwd"))
        assertNull(WebPreview.fileFor(project, "https://example.com/index.html"))
        assertNull(WebPreview.fileFor(project, "${WebPreview.ORIGIN}/missing.html"))
        assertEquals("text/html", WebPreview.mime("a.html"))
        assertEquals("text/css", WebPreview.mime("a.css"))
        assertTrue(WebPreview.isExternal("https://example.com/"))
        assertFalse(WebPreview.isExternal("${WebPreview.ORIGIN}/index.html"))
        // a project with no page previews nothing
        val empty = File(tmp.root, "empty").apply { mkdirs() }
        assertNull(WebPreview.entryFile(empty))
    }

    @Test fun previewAndGithubSyncChipsOpenOnlySafeProjects() {
        assertEquals("preview", AppLink.parse("armanx://open/preview?dir=/root/projects/site")?.name)
        assertEquals("github-sync", AppLink.parse("armanx://open/github-sync?dir=/root/projects/site")?.name)
        assertEquals("/root/projects/site", AppLink.safeProjectDir("/root/projects/site"))
        assertNull(AppLink.safeProjectDir("/root/projects/../etc"))
        assertNull(AppLink.safeProjectDir("/etc"))
    }

    // ---- 3. GitHub backup ----

    @Test fun repoParsingAcceptsOnlyOwnerRepo() {
        assertEquals("Armanizm/Nova_AI", GithubSync.parseRepo("Armanizm/Nova_AI"))
        assertEquals("Armanizm/Nova_AI", GithubSync.parseRepo("https://github.com/Armanizm/Nova_AI.git"))
        assertEquals("a/b", GithubSync.parseRepo(" git@github.com:a/b "))
        assertNull(GithubSync.parseRepo("justname"))
        assertNull(GithubSync.parseRepo("a/b/c"))
        assertNull(GithubSync.parseRepo("../etc"))
        assertNull(GithubSync.parseRepo("https://example.com/a/b"))
        assertEquals("https://github.com/Armanizm/Nova_AI.git", GithubSync.remoteUrl("Armanizm/Nova_AI"))
    }

    @Test fun tokenNeverReachesCommandsOrLogs() {
        val token = "ghp_exampletokenvalue"
        for (cmd in listOf(
            GithubSync.connectCommand("/root/projects/site", "a/b"),
            GithubSync.fetchCommand("/root/projects/site", "main"),
            GithubSync.pushCommand("/root/projects/site", "main", "Nova backup"),
        )) {
            assertFalse(cmd, cmd.contains(token))
            assertFalse(cmd, cmd.contains("x-access-token:"))
        }
        // the token is read from the environment by the credential helper, and scrubbed from output
        assertTrue(GithubSync.pushCommand("/root/projects/site", "main", "m").contains("NOVA_GH_TOKEN"))
        assertEquals("failed ••• here", GithubSync.scrub("failed $token here", token))
        // no force push, ever
        assertFalse(GithubSync.pushCommand("/root/projects/site", "main", "m").contains("--force"))
    }

    @Test fun divergedHistoryIsReportedNotOverwritten() {
        assertEquals(3 to 0, GithubSync.parseCounts("3\t0"))
        assertEquals(1 to 2, GithubSync.parseCounts("1 2"))
        assertNull(GithubSync.parseCounts("fatal: bad revision"))
        assertFalse(GithubSync.diverged(3, 0))
        assertTrue(GithubSync.diverged(0, 1))
        assertTrue(GithubSync.diverged(2, 1))
    }
}
