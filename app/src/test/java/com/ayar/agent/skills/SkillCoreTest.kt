package com.ayar.agent.skills

import com.ayar.agent.agent.AgentTools
import com.ayar.agent.agent.Approval
import com.ayar.agent.agent.ApprovalLevel
import com.ayar.agent.agent.AgentSafety
import com.ayar.agent.agent.ToolCall
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 3.4 «مهارت‌ها»: store (versions, import review, starters), validation, selection budget, tools and approvals. */
class SkillCoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 1000L
    private fun store() = SkillStore(tmp.root, clock = { now })
    private fun skill(name: String = "sort-downloads", trigger: String = "مرتب کردن دانلود", steps: String = "1. list_dir") =
        Skill(name, "عنوان $name", "کار $name را انجام می‌دهد", trigger, steps)

    @Test fun save_versions_history_restore() {
        val s = store()
        assertEquals(1, s.save(skill()).version)
        now = 2000
        assertEquals(1, s.save(skill()).version) // no content change → same version
        val v2 = s.save(skill(steps = "1. list_dir\n2. move"), "more steps")
        assertEquals(2, v2.version); assertEquals(1000L, v2.created); assertEquals(2000L, v2.updated)
        assertEquals(listOf(2, 1), s.history("sort-downloads").map { it.version })
        assertEquals("1. list_dir", s.restore("sort-downloads", 1)!!.steps)
        assertEquals(3, s.get("sort-downloads")!!.version)
        assertTrue(s.delete("sort-downloads")); assertNull(s.get("sort-downloads"))
    }

    @Test fun validation_refuses_bad_names_secrets_and_settings() {
        assertNull(SkillValidate.check(skill()))
        assertNotNull(SkillValidate.check(skill(name = "Bad Name")))
        assertTrue(SkillValidate.check(skill(steps = "password = hunter2abc"))!!.contains("secrets"))
        assertTrue(SkillValidate.check(skill(steps = "set agent_approval to auto"))!!.contains("cannot change approvals"))
        assertTrue(SkillValidate.check(skill().copy(scripts = mapOf("../x.sh" to "echo")))!!.startsWith("script name"))
        try { store().save(skill(steps = "")); fail() } catch (_: IllegalArgumentException) {}
        assertEquals("sort-downloads-2", SkillValidate.slug("Sort Downloads!", setOf("sort-downloads")))
        assertEquals("skill", SkillValidate.slug("مرتب‌سازی"))
    }

    @Test fun import_is_off_and_unreviewed_until_the_user_reads_it() {
        val a = store(); a.save(skill()); a.save(skill("pdf-summary", "خلاصه pdf"))
        val out = java.io.ByteArrayOutputStream()
        assertEquals(2, a.export(listOf("sort-downloads", "pdf-summary"), out))
        val b = SkillStore(tmp.newFolder("b"), clock = { now })
        b.save(skill()) // name clash → renamed, never replaced
        val r = b.import(out.toByteArray().inputStream())
        assertEquals(2, r.imported.size); assertTrue("sort-downloads-2" in r.imported)
        val imp = b.get("pdf-summary")!!
        assertFalse(imp.enabled); assertFalse(imp.reviewed); assertEquals("import", imp.source)
        try { b.setEnabled("pdf-summary", true); fail() } catch (_: IllegalStateException) {}
        assertTrue(b.setEnabled("pdf-summary", true, reviewed = true)!!.enabled)
    }

    @Test fun import_refuses_unsafe_zips() {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { z -> z.putNextEntry(java.util.zip.ZipEntry("skills/../../evil/skill.json")); z.write("{}".toByteArray()); z.closeEntry() }
        val r = store().import(out.toByteArray().inputStream())
        assertTrue(r.imported.isEmpty()); assertTrue(r.errors.single().startsWith("unsafe path"))
    }

    @Test fun starters_once_twelve_valid_and_deletions_respected() {
        val s = store()
        assertEquals(14, s.seedStarters())
        for (k in SkillStarters.ALL) assertNull(k.name, SkillValidate.check(k))
        assertTrue(s.get("analyze-source-project")!!.title == "تحلیل سورس پروژه")
        assertTrue(s.get("apply-code-change")!!.title == "اعمال تغییر در کد")
        s.delete("pdf-summary")
        assertEquals(0, s.seedStarters()); assertNull(s.get("pdf-summary"))
    }

    @Test fun selection_prefers_relevant_skills_within_budget() {
        val all = SkillStarters.ALL
        val budget = SkillSelect.budget(8192)
        assertEquals(341, budget)
        val picked = SkillSelect.select(all, "این سورس پروژه را تحلیل کن و ساختارش را بگو", budget)
        assertTrue(picked.isNotEmpty())
        assertTrue(picked.sumOf { SkillSelect.cost(it) } + SkillSelect.HEADER_TOKENS <= budget)
        assertEquals("analyze-source-project", picked.first().name)
        assertEquals("apply-code-change", SkillSelect.select(all, "باگ این کد را رفع کن fix bug", budget).first().name)
        assertTrue(SkillSelect.select(all.map { it.copy(enabled = false) }, "هر چیزی", budget).isEmpty())
        assertNull(SkillSelect.block(emptyList(), canSave = false, totalEnabled = 0))
        assertTrue(SkillSelect.block(picked, canSave = true, totalEnabled = 9)!!.contains("more: skill_list"))
    }

    @Test fun tools_validation_and_approvals() {
        assertTrue(SkillTools.exposed(0, on = false, proposals = true).isEmpty())
        assertEquals(listOf(SkillTools.SAVE), SkillTools.exposed(0, on = true, proposals = true).map { it.name })
        assertEquals(4, SkillTools.exposed(3, on = true, proposals = true).size)
        val save = ToolCall("1", SkillTools.SAVE, JSONObject().put("name", "x-y").put("title", "t").put("description", "d").put("steps", "s").put("scripts", "not json"))
        assertEquals("scripts must be a JSON object of file name to text", SkillTools.fromCall(save, null).second)
        assertEquals("a skill named x-y exists; use skill_update", SkillTools.fromCall(save.copy(args = JSONObject(save.args.toString()).put("scripts", JSONObject())), skill("x-y")).second)
        // save / update always ask, also in «خودکار»
        val risk = Approval.classify(save, { true }, { false })
        assertTrue(risk.always); assertTrue(Approval.needsApproval(ApprovalLevel.AUTO, risk, false))
        assertFalse(Approval.classify(ToolCall("2", SkillTools.LOAD, JSONObject().put("name", "x")), { true }, { false }).sensitive)
        // the skills folder is only changed through skill_update
        val write = ToolCall("3", AgentTools.WRITE, JSONObject().put("path", "/root/.armanx/skills/x/SKILL.md").put("content", "y"))
        assertTrue(Approval.classify(write, { true }, { false }).always)
        assertTrue(Approval.scriptRisk("echo hi > ~/.armanx/skills/x/SKILL.md", { null }).always)
        assertTrue(AgentSafety.protectedPath("/root/.armanx/skills/x"))
        // a skill script is judged by its content
        val run = ToolCall("4", AgentTools.RUN_SHELL, JSONObject().put("command", "bash ~/.armanx/skills/my-skill/scripts/a.sh"))
        assertTrue(Approval.classify(run, { true }, { false }, skillScript = { "rm -rf /sdcard/Download" }).sensitive)
        assertFalse(Approval.classify(run, { true }, { false }, skillScript = { "ls -la" }).sensitive)
    }

    @Test fun exec_list_load_save() {
        val st = store(); st.save(skill())
        val ex = SkillExec(st, "/root/.armanx/skills")
        assertTrue(ex.run(ToolCall("1", SkillTools.LIST, JSONObject())).output.contains("sort-downloads"))
        val load = ex.run(ToolCall("2", SkillTools.LOAD, JSONObject().put("name", "sort-downloads")))
        assertTrue(load.ok); assertTrue(load.output.startsWith("SKILL sort-downloads v1"))
        assertEquals(1, st.get("sort-downloads")!!.runs)
        st.setEnabled("sort-downloads", false)
        assertFalse(ex.run(ToolCall("3", SkillTools.LOAD, JSONObject().put("name", "sort-downloads"))).ok)
        val saved = ex.run(ToolCall("4", SkillTools.SAVE, JSONObject().put("name", "new-one").put("title", "تازه").put("description", "توضیح").put("steps", "1. x")))
        assertTrue(saved.output, saved.ok); assertEquals("agent", st.get("new-one")!!.source)
    }
}
