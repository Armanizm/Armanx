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

/** 5.18: the light «وب بدون کلید» skill Nova picks herself; no key, no account, public web only. */
class Keyless518Test {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun keylessWebSkillIsValidLightAndSelfDescribing() {
        val s = SkillStarters.KEYLESS_WEB
        assertNull(SkillValidate.check(s))
        assertTrue(s in SkillStarters.ALL)
        // when to use it, and when not to, are in the text Nova reads
        assertTrue(s.description.contains("بدون کلید"))
        assertTrue(s.steps.contains("دانش عمومی"))
        assertTrue(s.steps.contains("دادهٔ نامطمئن"))
        assertTrue(s.steps.contains("جست‌وجوی داخلی خودت"))
        assertTrue(s.steps.length < 2_000)
        assertEquals(setOf("keyless.py"), s.scripts.keys)
    }

    @Test fun scriptHasFallbackChainCapsAndInternalAddressGuard() {
        val py = SkillStarters.KEYLESS_WEB.scripts.getValue("keyless.py")
        // ordered chains: several search engines, direct then reader then archive for pages
        for (mark in listOf("html.duckduckgo.com", "www.bing.com", "www.mojeek.com", "r.jina.ai", "web.archive.org"))
            assertTrue(mark, py.contains(mark))
        // caps so tokens and quota do not burn
        assertTrue(py.contains("MAX_OUT = 12_000"))
        assertTrue(py.contains("MAX_BYTES = 2_000_000"))
        assertTrue(py.contains("DEADLINE = 25"))
        // public web only: private, loopback, link-local and carrier-grade NAT are refused,
        // redirects are re-checked, and no key or account is read anywhere
        for (mark in listOf("is_private", "is_loopback", "is_link_local", "100.64.0.0/10", "GuardedRedirect"))
            assertTrue(mark, py.contains(mark))
        assertTrue(!py.contains("API_KEY") && !py.contains("os.environ"))
        // honest Persian failure that sends Nova back to her own web tools
        assertTrue(py.contains("سرویس‌های بدون کلید ممکن است موقتاً خوابیده باشند"))
    }

    @Test fun keylessWebIsPickedForWebTasksAndNamedInPrompt() {
        val budget = SkillSelect.budget(8192)
        val picked = SkillSelect.select(
            SkillStarters.ALL, "خبر امروز و قیمت دلار را در وب جست‌وجو کن و این لینک را بخوان", budget,
        )
        assertEquals("keyless-web", picked.first().name)
        val block = SkillSelect.block(picked, canSave = false, totalEnabled = SkillStarters.ALL.size)!!
        assertTrue(block.contains("keyless-web"))
        // the online agent is told in AGENTS.md too, in one short line
        assertTrue(GuestSetup.SKILLS_SECTION.contains("`keyless-web`"))
        assertTrue(GuestSetup.SKILLS_SECTION.contains("no key, no account"))
    }

    @Test fun existingInstallsGetKeylessWebOnceAndDeletionIsRespected() {
        val root = File(tmp.root, "skills").apply { mkdirs() }
        // an install from 5.17: starters and project-work already seeded, no keyless-web yet
        File(root, SkillStore.STARTERS_MARKER).writeText("1")
        File(root, SkillStore.PROJECT_WORK_MARKER).writeText("1")
        val s = SkillStore(root, clock = { 5000L })
        // 5.19/5.20 seed test-built-app and deep-read on the same path, so a 5.17 install gets all once
        assertEquals(8, s.seedStarters())
        val got = s.get("keyless-web")!!
        assertEquals("وب بدون کلید", got.title)
        assertEquals("starter", got.source)
        assertTrue(got.enabled && got.reviewed)
        assertTrue(got.scripts.containsKey("keyless.py"))
        // seeded once only, and deleting it is respected
        assertEquals(0, s.seedStarters())
        assertTrue(s.delete("keyless-web"))
        assertEquals(0, s.seedStarters())
        assertNull(s.get("keyless-web"))
    }
}
