package com.ayar.agent.runtime

import com.ayar.agent.api.ProjectInfo
import com.ayar.agent.api.V1Client
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 2.6.1 «پروژه‌های من» list + the online-default and AGENTS.md fixes for the slow-online report. */
class ProjectListTest {
    private val root = "/root/projects"

    @Test fun skipsSharedApkOutAndDotFolders() {
        val l = ProjectList.build(listOf(
            ProjectList.LocalDir("shared", null, 9), ProjectList.LocalDir("apk-out", null, 9), ProjectList.LocalDir(".cache", null, 9),
            ProjectList.LocalDir("notes", ProjectTemplate.ANDROID_NOTES, 5),
        ), emptyList(), null)
        assertEquals(listOf("$root/notes"), l.map { it.dir })
        assertEquals(ProjectTemplate.ANDROID_NOTES, l[0].template)
        assertTrue(l[0].local)
    }

    @Test fun newestFirstAndCurrentMarked() {
        val l = ProjectList.build(listOf(
            ProjectList.LocalDir("old", null, 1), ProjectList.LocalDir("new", ProjectTemplate.WEB, 3), ProjectList.LocalDir("mid", null, 2),
        ), emptyList(), "$root/mid/")
        assertEquals(listOf("new", "mid", "old"), l.map { it.name })
        assertEquals(listOf(false, true, false), l.map { it.current })
    }

    @Test fun mergesServerProjectsWithoutDuplicates() {
        val l = ProjectList.build(listOf(ProjectList.LocalDir("game", ProjectTemplate.WEB_GAME, 10)), listOf(
            ProjectInfo("a", "$root/game/", "game"), // same folder → once, the local entry wins
            ProjectInfo("b", "/", null), // OpenCode's global project
            ProjectInfo("c", root, null), // the projects root itself
            ProjectInfo("d", "$root/shared", null), // skipped on purpose
            ProjectInfo("e", "/home/me/work/api", "api-server"),
        ), "/home/me/work/api")
        assertEquals(listOf("$root/game", "/home/me/work/api"), l.map { it.dir })
        val s = l[1]
        assertEquals("api-server", s.name); assertFalse(s.local); assertTrue(s.current); assertNull(s.template)
    }

    @Test fun emptyTemplateCountsAsPlainFolder() {
        val l = ProjectList.build(listOf(ProjectList.LocalDir("x", ProjectTemplate.EMPTY, 1)), emptyList(), "")
        assertNull(l[0].template)
        assertFalse(l[0].current)
    }

    @Test fun scanReadsMarkerAndSkips() {
        val d = Files.createTempDirectory("proj").toFile()
        File(d, "app1").mkdirs(); File(d, "app1/${ProjectTemplates.MARKER}").writeText("android-tabs")
        File(d, "plain").mkdirs(); File(d, "plain/README.md").writeText("x")
        File(d, "shared").mkdirs(); File(d, ".hidden").mkdirs(); File(d, "AGENTS.md").writeText("x")
        val s = ProjectList.scan(d).sortedBy { it.name }
        assertEquals(listOf("app1", "plain"), s.map { it.name })
        assertEquals(ProjectTemplate.ANDROID_TABS, s[0].template)
        assertNull(s[1].template)
        assertTrue(s[1].modified > 0)
        d.deleteRecursively()
    }

    // ---- slow online: «پیش‌فرض» must not fall to the on-phone model (OpenCode 1.19.6 defaultModel, see docs/perf-2.6.1.md)

    private val providersWithLocal = """{"providers":[
        {"id":"opencode","name":"OpenCode Zen","models":{"big-pickle":{"id":"big-pickle","name":"Big Pickle","cost":{"input":0,"output":0}}}},
        {"id":"armanx-local","name":"offline","models":{"qwen3-4b-instruct":{"id":"qwen3-4b-instruct","name":"Qwen3 4B"}}}],
        "default":{"opencode":"big-pickle","armanx-local":"qwen3-4b-instruct"}}"""

    @Test fun onlineDefaultSkipsLocalProvider() {
        val m = V1Client.parseOnlineDefault(providersWithLocal)!!
        assertEquals("opencode", m.providerId); assertEquals("big-pickle", m.modelId); assertEquals("Big Pickle", m.name)
    }

    @Test fun onlineDefaultLocalListedFirst() {
        val body = """{"providers":[{"id":"armanx-local","models":{"q":{"id":"q"}}},{"id":"anthropic","name":"Anthropic","models":{"claude":{"id":"claude"}}}],
            "default":{"armanx-local":"q","anthropic":"claude"}}"""
        assertEquals("anthropic/claude", V1Client.parseOnlineDefault(body)!!.let { it.providerId + "/" + it.modelId })
    }

    @Test fun onlineDefaultNullWithoutLocalOrOnlyLocal() {
        assertNull(V1Client.parseOnlineDefault("""{"providers":[{"id":"opencode","models":{"a":{"id":"a"}}}],"default":{"opencode":"a"}}"""))
        assertNull(V1Client.parseOnlineDefault("""{"providers":[{"id":"armanx-local","models":{"q":{"id":"q"}}}],"default":{"armanx-local":"q"}}"""))
        assertNull(V1Client.parseOnlineDefault("not json"))
    }

    @Test fun oldProjectAgentsCopyRecognised() {
        assertTrue(Toolchain.isOurProjectAgents(Toolchain.PROJECT_AGENTS_HEAD + "\n" + Toolchain.AGENTS_SECTION))
        assertFalse(Toolchain.isOurProjectAgents("# My own notes\n"))
        assertFalse(Toolchain.isOurProjectAgents(null))
    }

    @Test fun trashForEveryProjectFolderIncludingServerEntries() { // 4.2
        assertTrue(ProjectList.deletable("/root/projects/app"))
        assertTrue(ProjectList.deletable("/root/projects/app/"))
        val e = ProjectList.build(emptyList(), listOf(com.ayar.agent.api.ProjectInfo("p1", "/root/projects/gone", null)), null).single()
        assertFalse(e.local)
        assertTrue("a server entry pointing into /root/projects gets the trash too", ProjectList.deletable(e.dir))
        assertFalse(ProjectList.deletable("/root/projects"))
        assertFalse(ProjectList.deletable("/root/projects/"))
        assertFalse(ProjectList.deletable("/root/projects/shared"))
        assertFalse(ProjectList.deletable("/root/projects/.hidden"))
        assertFalse(ProjectList.deletable("/root/projects/a/b"))
        assertFalse(ProjectList.deletable("/root/projects/.."))
        assertFalse(ProjectList.deletable("/home/me/app"))
    }
}
