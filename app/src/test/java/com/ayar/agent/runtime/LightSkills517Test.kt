package com.ayar.agent.runtime

import com.ayar.agent.chat.ModelFallback
import com.ayar.agent.skills.SkillSelect
import com.ayar.agent.skills.SkillStarters
import com.ayar.agent.skills.SkillStore
import com.ayar.agent.skills.SkillValidate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 5.17: FreeModel as an optional free provider, and the light «کار پروژه» skill Nova picks herself. */
class LightSkills517Test {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun freemodelIsOptionalKeyedAndEnvOnly() {
        val p = FreeProviders.byId("freemodel-free")!!
        assertEquals(FreeProviders.Provider.FREEMODEL, p)
        assertEquals("https://freemodel.in/v1", p.baseUrl)
        assertFalse(p.keyOptional)
        assertFalse(FreeProviders.Saved(hasKey = false).active(p))
        assertTrue(FreeProviders.Saved(hasKey = true).active(p))
        // catalogue checked on freemodel.in 2026-12-29; no Claude model (Arman's rule)
        assertEquals(
            listOf("glm-5.3-flash", "deepseek-v4.1-flash-1017", "gpt-6-luna", "grok-4.7", "gpt-6.2-astra"),
            p.models.map { it.id },
        )
        assertTrue(p.models.none { it.id.contains("claude", ignoreCase = true) })
        val o = JSONObject(GuestSetup.opencodeConfig(
            autoApprove = true,
            freeProviders = mapOf(p to FreeProviders.Saved(hasKey = true)),
        ))
        val block = o.getJSONObject("provider").getJSONObject("freemodel-free")
        assertEquals("https://freemodel.in/v1", block.getJSONObject("options").getString("baseURL"))
        assertEquals("{env:FREEMODEL_API_KEY}", block.getJSONObject("options").getString("apiKey"))
        // no key saved → the provider stays out of the config entirely
        val none = JSONObject(GuestSetup.opencodeConfig(autoApprove = true, freeProviders = emptyMap()))
        assertFalse(none.optJSONObject("provider")?.has("freemodel-free") ?: false)
        // FreeModel answers 402 when the monthly free tokens are used up: that is quota, not a bad key
        assertEquals(FreeProviders.Test.Quota, FreeProviders.classify(402))
    }

    @Test fun freemodelJoinsFallbackOrderAndOldOrdersKeepTheirShape() {
        val order = ModelFallback.parseOrder("zen,kilo-free,gemini-free,offline")
        assertEquals(ModelFallback.DEFAULT_ORDER.toSet(), order.toSet())
        // the new group seats itself at its default place, after Requesty
        assertEquals(
            ModelFallback.DEFAULT_ORDER.indexOf(ModelFallback.Group.REQUESTY) + 1,
            ModelFallback.DEFAULT_ORDER.indexOf(ModelFallback.Group.FREEMODEL),
        )
        assertTrue(order.indexOf(ModelFallback.Group.FREEMODEL) > order.indexOf(ModelFallback.Group.GEMINI))
    }

    @Test fun projectWorkSkillIsValidShortAndSelfDescribing() {
        val s = SkillStarters.PROJECT_WORK
        assertNull(SkillValidate.check(s))
        assertTrue(s in SkillStarters.ALL)
        // when to use it, and when not to, are in the text Nova reads
        assertTrue(s.description.contains("صفحه"))
        assertTrue(s.steps.contains("گفت‌وگوی ساده"))
        assertTrue(s.steps.contains("چک‌لیستی"))
        assertTrue(s.steps.contains("تست قبل از تحویل"))
        assertTrue(s.steps.contains("قالبی"))
        // light: the whole skill stays far below the step cap, so loading it costs little
        assertTrue(s.steps.length < 2_000)
    }

    @Test fun projectWorkIsPickedForProjectTasksNotPlainChat() {
        val budget = SkillSelect.budget(8192)
        val picked = SkillSelect.select(
            SkillStarters.ALL, "یه صفحهٔ ساده برای معرفی اپم بساز و تستش کن", budget,
        )
        assertEquals("project-work", picked.first().name)
        // the prompt block names it, so Nova knows it exists before she starts
        val block = SkillSelect.block(picked, canSave = false, totalEnabled = SkillStarters.ALL.size)!!
        assertTrue(block.contains("project-work"))
        // the online agent is told in AGENTS.md too, in one short line
        assertTrue(GuestSetup.SKILLS_SECTION.contains("`project-work`"))
        assertTrue(GuestSetup.SKILLS_SECTION.contains("never for plain chat"))
    }

    @Test fun existingInstallsGetProjectWorkOnceAndDeletionIsRespected() {
        val root = File(tmp.root, "skills").apply { mkdirs() }
        // an install from before 5.17: starters already seeded, no project-work yet
        File(root, SkillStore.STARTERS_MARKER).writeText("1")
        val s = SkillStore(root, clock = { 5000L })
        // 5.18-5.21 seed keyless-web, test-built-app, deep-read and the two Persian skills on the same path, so an old install gets all once
        assertEquals(10, s.seedStarters())
        val got = s.get("project-work")!!
        assertEquals("کار پروژه", got.title)
        assertEquals("starter", got.source)
        assertTrue(got.enabled && got.reviewed)
        // seeded once only, and deleting it is respected
        assertEquals(0, s.seedStarters())
        assertTrue(s.delete("project-work"))
        assertEquals(0, s.seedStarters())
        assertNull(s.get("project-work"))
    }
}
