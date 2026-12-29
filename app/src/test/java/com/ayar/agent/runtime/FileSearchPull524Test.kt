package com.ayar.agent.runtime

import com.ayar.agent.files.PhoneFileSearch
import com.ayar.agent.project.GithubSync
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

/** 5.24, two in one version: «جست‌وجوی فایل‌های من» and GitHub pull with honest conflicts. */
class FileSearchPull524Test {
    @get:Rule val tmp = TemporaryFolder()

    // ---- 1. my-files-search skill ----

    @Test fun myFilesSkillIsValidLightAndSelfDescribing() {
        val s = SkillStarters.MY_FILES_SEARCH
        assertNull(SkillValidate.check(s))
        assertTrue(s in SkillStarters.ALL)
        assertTrue(s.steps.contains("memory_search"))
        assertTrue(s.steps.contains("گفت‌وگوی ساده"))
        assertTrue(s.steps.contains("نامطمئن"))
        assertTrue(s.steps.length < 2_000)
        assertTrue(s.scripts.isEmpty())
        assertTrue(SkillStarters.EN.containsKey("my-files-search"))
    }

    @Test fun myFilesIsPickedForOwnDocumentsAndNamedInPrompt() {
        val budget = SkillSelect.budget(8192)
        val picked = SkillSelect.select(
            SkillStarters.ALL, "داخل فایل های من و اسکرین شات ها دنبال قرارداد اجاره بگرد", budget,
        )
        assertEquals("my-files-search", picked.first().name)
        val block = SkillSelect.block(picked, canSave = false, totalEnabled = SkillStarters.ALL.size)!!
        assertTrue(block.contains("my-files-search"))
        assertTrue(GuestSetup.SKILLS_SECTION.contains("`my-files-search`"))
        assertTrue(GuestSetup.SKILLS_SECTION.contains("Never index a folder yourself"))
    }

    @Test fun myFilesIsNotPickedForPlainChat() {
        val budget = SkillSelect.budget(8192)
        val picked = SkillSelect.select(SkillStarters.ALL, "سلام نوا، امروز چطوری؟ حالت خوبه؟", budget)
        assertTrue(picked.none { it.name == "my-files-search" })
    }

    @Test fun existingInstallsGetMyFilesOnceAndDeletionIsRespected() {
        val root = File(tmp.root, "skills").apply { mkdirs() }
        for (m in listOf(
            SkillStore.STARTERS_MARKER, SkillStore.PROJECT_WORK_MARKER, SkillStore.KEYLESS_WEB_MARKER,
            SkillStore.TEST_BUILT_APP_MARKER, SkillStore.DEEP_READ_MARKER, SkillStore.PERSIAN_WRITING_MARKER,
            SkillStore.VOICE_TEXT_MARKER, SkillStore.MIRROR_INSTALL_MARKER, SkillStore.UI_DESIGN_MARKER,
        )) File(root, m).writeText("1")
        val s = SkillStore(root, clock = { 5000L })
        assertEquals(1, s.seedStarters())
        val got = s.get("my-files-search")!!
        assertEquals("جست‌وجوی فایل‌های من", got.title)
        assertEquals("starter", got.source)
        assertTrue(got.enabled && got.reviewed)
        assertEquals(0, s.seedStarters())
        assertTrue(s.delete("my-files-search"))
        assertEquals(0, s.seedStarters())
        assertNull(s.get("my-files-search"))
    }

    // ---- 1b. phone-file index rules: permission, caps, kinds ----

    @Test fun phoneFilesNeedExplicitPermissionAndStayCapped() {
        // off by default: nothing is allowed until the user switches it on and picks the folder
        assertFalse(PhoneFileSearch.allowed(false, listOf("content://tree/a"), "content://tree/a"))
        assertFalse(PhoneFileSearch.allowed(true, emptyList(), "content://tree/a"))
        assertFalse(PhoneFileSearch.allowed(true, listOf("content://tree/b"), "content://tree/a"))
        assertTrue(PhoneFileSearch.allowed(true, listOf("content://tree/a"), "content://tree/a"))
        assertTrue(PhoneFileSearch.withinCaps(1024, 0))
        assertFalse(PhoneFileSearch.withinCaps(PhoneFileSearch.MAX_BYTES + 1, 0))
        assertFalse(PhoneFileSearch.withinCaps(1024, PhoneFileSearch.MAX_FILES))
        assertEquals("phone://Screenshots/a.png", PhoneFileSearch.displayPath("Screenshots", "a.png"))
        assertTrue(PhoneFileSearch.displayPath("", "x.txt").startsWith(PhoneFileSearch.PREFIX))
    }

    @Test fun phoneFileKindsCoverDocumentsPdfAndScreenshots() {
        assertEquals(PhoneFileSearch.Kind.TEXT, PhoneFileSearch.kindOf("note.md", null))
        assertEquals(PhoneFileSearch.Kind.PDF, PhoneFileSearch.kindOf("contract.pdf", null))
        assertEquals(PhoneFileSearch.Kind.PDF, PhoneFileSearch.kindOf("scan", "application/pdf"))
        assertEquals(PhoneFileSearch.Kind.IMAGE, PhoneFileSearch.kindOf("shot.png", null))
        assertEquals(PhoneFileSearch.Kind.IMAGE, PhoneFileSearch.kindOf("img", "image/jpeg"))
        assertEquals(PhoneFileSearch.Kind.SKIP, PhoneFileSearch.kindOf("app.apk", null))
        assertEquals(PhoneFileSearch.Kind.SKIP, PhoneFileSearch.kindOf("movie.mp4", "video/mp4"))
    }

    @Test fun memoryCommandsIndexTextAndWipeOnlyPhoneChunks() {
        val idx = Memory.indexTextCommand("phone://Screenshots/a.png", "/tmp/nova-fs-text.txt")
        assertTrue(idx.contains("index-text"))
        assertTrue(idx.contains("phone://Screenshots/a.png"))
        val wipe = Memory.unindexCommand(PhoneFileSearch.PREFIX)
        assertTrue(wipe.contains("unindex"))
        assertTrue(wipe.contains("phone://"))
    }

    // ---- 2. GitHub pull and conflicts ----

    @Test fun pullNeverForcesAndCarriesNoToken() {
        val pull = GithubSync.pullCommand("/root/projects/demo", "main")
        assertTrue(pull.contains("pull --no-rebase --no-edit origin 'main'"))
        assertFalse(pull.contains("--force"))
        assertFalse(pull.contains("reset"))
        assertFalse(pull.contains("ghp_"))
        assertTrue(pull.contains("NOVA_GH_TOKEN"))
        val abort = GithubSync.abortMergeCommand("/root/projects/demo")
        assertTrue(abort.contains("merge --abort"))
        assertFalse(abort.contains("--force"))
    }

    @Test fun conflictsAreListedPlainlyAndCapped() {
        assertEquals(listOf("a.txt", "dir/b.md"), GithubSync.parseConflicts("a.txt\ndir/b.md\n"))
        assertEquals(emptyList<String>(), GithubSync.parseConflicts(""))
        assertEquals(listOf("a.txt"), GithubSync.parseConflicts("a.txt\na.txt\n"))
        val many = (1..80).joinToString("\n") { "f$it.txt" }
        assertEquals(50, GithubSync.parseConflicts(many).size)
        assertTrue(GithubSync.conflictsCommand("/root/projects/demo").contains("--diff-filter=U"))
        assertTrue(GithubSync.mergeStateCommand("/root/projects/demo").contains("MERGE_HEAD"))
    }
}
