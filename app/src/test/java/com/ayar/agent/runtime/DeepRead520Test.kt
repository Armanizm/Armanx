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

/** 5.20: «خواندن عمیق اینترنت», the no-login Agent Reach channels Nova picks herself. */
class DeepRead520Test {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun deepReadSkillIsValidLightAndSelfDescribing() {
        val s = SkillStarters.DEEP_READ
        assertNull(SkillValidate.check(s))
        assertTrue(s in SkillStarters.ALL)
        // when to use it, and when not to, are in the text Nova reads
        assertTrue(s.description.contains("بدون ورود به حساب"))
        assertTrue(s.steps.contains("گفت‌وگوی ساده"))
        assertTrue(s.steps.contains("دادهٔ نامطمئن"))
        assertTrue(s.steps.contains("وب بدون کلید"))
        assertTrue(s.steps.length < 2_000)
        assertEquals(setOf("reach.py"), s.scripts.keys)
    }

    @Test fun scriptCoversPublicChannelsCapsAndInternalAddressGuard() {
        val py = SkillStarters.DEEP_READ.scripts.getValue("reach.py")
        // the public channels that came in: YouTube, GitHub, Bilibili, V2EX
        for (mark in listOf("youtube.com/oembed", "captionTracks", "api.github.com", "raw.githubusercontent.com",
                            "api.bilibili.com", "v2ex.com/api"))
            assertTrue(mark, py.contains(mark))
        // caps so tokens and quota do not burn, and the video itself is never downloaded
        assertTrue(py.contains("MAX_OUT = 12_000"))
        assertTrue(py.contains("MAX_BYTES = 2_000_000"))
        assertTrue(py.contains("DEADLINE = 30"))
        assertTrue(py.contains("ویدیو دانلود نمی‌شود"))
        // public web only: private, loopback, link-local and carrier-grade NAT are refused,
        // redirects are re-checked, and no key or account is read anywhere
        for (mark in listOf("is_private", "is_loopback", "is_link_local", "100.64.0.0/10", "GuardedRedirect"))
            assertTrue(mark, py.contains(mark))
        assertTrue(!py.contains("API_KEY") && !py.contains("os.environ") && !py.contains("Cookie"))
        // honest Persian failure that sends Nova back to keyless-web
        assertTrue(py.contains("با مهارت «وب بدون کلید» ادامه بده"))
    }

    @Test fun loginChannelsAreNotActive() {
        val py = SkillStarters.DEEP_READ.scripts.getValue("reach.py")
        // login hosts are named only to refuse them, with the clear Persian message
        for (host in listOf("twitter.com", "reddit.com", "instagram.com", "facebook.com",
                            "xiaohongshu.com", "linkedin.com"))
            assertTrue(host, py.contains(host))
        assertTrue(py.contains("نیازمند ورود به حساب است و در نوا فعال نیست"))
        assertTrue(py.contains("هیچ حسابی خوانده یا خواسته نمی‌شود"))
        // and the steps Nova reads say the same, so she never asks for an account or a cookie
        assertTrue(SkillStarters.DEEP_READ.steps.contains("حساب و کوکی نخواه"))
        assertTrue(GuestSetup.SKILLS_SECTION.contains("no account or cookie is ever asked for"))
    }

    @Test fun deepReadIsPickedForYoutubeAndGithubTasksAndNamedInPrompt() {
        val budget = SkillSelect.budget(8192)
        val picked = SkillSelect.select(
            SkillStarters.ALL, "این لینک یوتیوب را بخوان و زیرنویسش را خلاصه کن", budget,
        )
        assertEquals("deep-read", picked.first().name)
        val block = SkillSelect.block(picked, canSave = false, totalEnabled = SkillStarters.ALL.size)!!
        assertTrue(block.contains("deep-read"))
        // the online agent is told in AGENTS.md too, in one short line
        assertTrue(GuestSetup.SKILLS_SECTION.contains("`deep-read`"))
        assertTrue(GuestSetup.SKILLS_SECTION.contains("no login, no key"))
    }

    @Test fun existingInstallsGetDeepReadOnceAndDeletionIsRespected() {
        val root = File(tmp.root, "skills").apply { mkdirs() }
        // an install from 5.19: every earlier starter already seeded, no deep-read yet
        File(root, SkillStore.STARTERS_MARKER).writeText("1")
        File(root, SkillStore.PROJECT_WORK_MARKER).writeText("1")
        File(root, SkillStore.KEYLESS_WEB_MARKER).writeText("1")
        File(root, SkillStore.TEST_BUILT_APP_MARKER).writeText("1")
        val s = SkillStore(root, clock = { 5000L })
        assertEquals(1, s.seedStarters())
        val got = s.get("deep-read")!!
        assertEquals("خواندن عمیق اینترنت", got.title)
        assertEquals("starter", got.source)
        assertTrue(got.enabled && got.reviewed)
        assertTrue(got.scripts.containsKey("reach.py"))
        // seeded once only, and deleting it is respected
        assertEquals(0, s.seedStarters())
        assertTrue(s.delete("deep-read"))
        assertEquals(0, s.seedStarters())
        assertNull(s.get("deep-read"))
    }
}
