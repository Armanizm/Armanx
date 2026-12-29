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

/** 5.22: «نصب با آینه», pip/npm/apt through the fastest healthy public mirror, picked by Nova herself. */
class MirrorInstall522Test {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun mirrorInstallSkillIsValidLightAndSelfDescribing() {
        val s = SkillStarters.MIRROR_INSTALL
        assertNull(SkillValidate.check(s))
        assertTrue(s in SkillStarters.ALL)
        // when to use it, and when not to, are in the text Nova reads
        assertTrue(s.description.contains("pip") && s.description.contains("npm") && s.description.contains("apt"))
        assertTrue(s.steps.contains("گفت‌وگوی ساده"))
        assertTrue(s.steps.contains("mirror.py install pip|npm|apt"))
        assertTrue(s.steps.contains("mirrors.json"))
        assertTrue(s.steps.length < 2_000)
        assertEquals(setOf("mirror.py"), s.scripts.keys)
    }

    @Test fun scriptHasMirrorsFallbackCapsAndInternalAddressGuard() {
        val py = SkillStarters.MIRROR_INSTALL.scripts.getValue("mirror.py")
        // known public mirrors for all three managers, Iranian ones where a working one is known
        for (m in listOf(
            "https://pypi.org/simple/", "https://pypi.devneeds.ir/simple/",
            "https://mirror-pypi.runflare.com/simple/", "https://package-mirror.liara.ir/repository/pypi/simple/",
            "https://registry.npmjs.org/", "https://package-mirror.liara.ir/repository/npm/",
            "https://registry.npmmirror.com/", "https://ports.ubuntu.com/ubuntu-ports/",
        )) assertTrue(m, py.contains(m))
        // probe, fastest first, automatic fallback, editable config, capped summary with a full log file
        assertTrue(py.contains("def probe(") && py.contains("healthy.sort()"))
        assertTrue(py.contains("سراغ آینهٔ بعدی"))
        assertTrue(py.contains("mirrors.json") && py.contains("init-config"))
        assertTrue(py.contains("MAX_OUT = 6_000") && py.contains("PROBE_TIMEOUT = 6"))
        assertTrue(py.contains("mirror-install.log"))
        // public https only: internal/private addresses refused, redirects rechecked, no key or account read
        assertTrue(py.contains("p.scheme != 'https'"))
        assertTrue(py.contains("is_private") && py.contains("is_loopback") && py.contains("100.64.0.0/10"))
        assertTrue(py.contains("198.18.0.0/15"))
        assertTrue(py.contains("GuardedRedirect"))
        assertTrue(py.contains("PIP_CONFIG_FILE") && py.contains("npm_config_userconfig"))
        // apt uses temporary sources; the phone's own apt configuration is never changed
        assertTrue(py.contains("Dir::Etc::sourcelist=") && py.contains("Signed-By"))
        // a package problem is reported as such, not blamed on mirrors
        assertTrue(py.contains("مشکل از خود بسته است"))
        // own light implementation, source and license noted; no Rust binary
        assertTrue(py.contains("pasta-engineers/ayeneh (MIT)"))
    }

    @Test fun mirrorInstallIsPickedForInstallWorkAndNamedInPrompt() {
        val budget = SkillSelect.budget(8192)
        val picked = SkillSelect.select(
            SkillStarters.ALL, "نصب بستهٔ پایتون با pip شکست خورد، شبکه کند است؛ با آینه نصبش کن", budget,
        )
        assertEquals("mirror-install", picked.first().name)
        val block = SkillSelect.block(picked, canSave = false, totalEnabled = SkillStarters.ALL.size)!!
        assertTrue(block.contains("mirror-install"))
        // the online agent is told in AGENTS.md too, in one short line
        assertTrue(GuestSetup.SKILLS_SECTION.contains("`mirror-install`"))
        assertTrue(GuestSetup.SKILLS_SECTION.contains("never for plain chat"))
    }

    @Test fun mirrorInstallIsNotPickedForPlainChat() {
        val budget = SkillSelect.budget(8192)
        val picked = SkillSelect.select(SkillStarters.ALL, "سلام نوا، امروز چطوری؟ حالت خوبه؟", budget)
        assertTrue(picked.none { it.name == "mirror-install" })
    }

    @Test fun existingInstallsGetItOnceAndDeletionIsRespected() {
        val root = File(tmp.root, "skills").apply { mkdirs() }
        // an install from 5.21: every earlier starter already seeded, no mirror-install yet
        File(root, SkillStore.STARTERS_MARKER).writeText("1")
        File(root, SkillStore.PROJECT_WORK_MARKER).writeText("1")
        File(root, SkillStore.KEYLESS_WEB_MARKER).writeText("1")
        File(root, SkillStore.TEST_BUILT_APP_MARKER).writeText("1")
        File(root, SkillStore.DEEP_READ_MARKER).writeText("1")
        File(root, SkillStore.PERSIAN_WRITING_MARKER).writeText("1")
        File(root, SkillStore.VOICE_TEXT_MARKER).writeText("1")
        val s = SkillStore(root, clock = { 5000L })
        assertEquals(3, s.seedStarters())
        val got = s.get("mirror-install")!!
        assertEquals("نصب با آینه", got.title)
        assertEquals("starter", got.source)
        assertTrue(got.enabled && got.reviewed)
        assertTrue(got.scripts.containsKey("mirror.py"))
        // seeded once only, and deleting it is respected
        assertEquals(0, s.seedStarters())
        assertTrue(s.delete("mirror-install"))
        assertEquals(0, s.seedStarters())
        assertNull(s.get("mirror-install"))
    }
}
