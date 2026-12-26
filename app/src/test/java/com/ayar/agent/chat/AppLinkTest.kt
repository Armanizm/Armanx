package com.ayar.agent.chat

import com.ayar.agent.runtime.GuestSetup
import com.ayar.agent.runtime.OpenCodeUpdates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.1: in-chat buttons (armanx:// links), the OpenCode 1 → 2 move and the weekly check. */
class AppLinkTest {
    @Test fun parsesScreensAndActions() {
        val t = AppLink.parse("armanx://open/project?dir=/root/projects/todo%20app")!!
        assertEquals("open", t.kind); assertEquals("project", t.name)
        assertEquals("/root/projects/todo app", t.params["dir"])
        assertEquals("update-opencode", AppLink.parse("armanx://do/update-opencode")!!.name)
        assertEquals("offline-model", AppLink.parse("ARMANX://open/offline-model/")!!.name)
        assertNull(AppLink.parse("armanx://open/rm-rf"))
        assertNull(AppLink.parse("armanx://do/delete-everything"))
        assertNull(AppLink.parse("https://example.com"))
        assertNull(AppLink.parse(null))
    }

    @Test fun chipsFromAnAnswer() {
        val text = "ساختمش ✅\n\n[باز کردن پروژه todo](armanx://open/project?dir=/root/projects/todo) و " +
            "[باز کردن پروژه todo](armanx://open/project?dir=/root/projects/todo) و armanx://open/toolchain. " +
            "[bad](armanx://open/nope) [web](https://x.ir)"
        val c = AppLink.chips(text)
        assertEquals(2, c.size)
        assertEquals("باز کردن پروژه todo", c[0].label)
        assertEquals("armanx://open/toolchain", c[1].url)
        assertEquals("", c[1].label)
        assertTrue(AppLink.chips("hello").isEmpty())
    }

    @Test fun projectDirsStayInsideProjects() {
        assertEquals("/root/projects/todo", AppLink.safeProjectDir("/root/projects/todo/"))
        assertNull(AppLink.safeProjectDir("/root/projects"))
        assertNull(AppLink.safeProjectDir("/root/projects/../etc"))
        assertNull(AppLink.safeProjectDir("/root/projects/a/b"))
        assertNull(AppLink.safeProjectDir("/etc"))
        assertNull(AppLink.safeProjectDir("/root/projects/.hidden"))
        assertEquals("todo/src", AppLink.safeProjectsPath("/root/projects/todo/src"))
        assertEquals("", AppLink.safeProjectsPath("/root/projects"))
        assertNull(AppLink.safeProjectsPath("/root/projects/x/../../etc"))
    }

    @Test fun agentsKnowTheButtons() {
        val md = GuestSetup.agentsMd(false)
        assertTrue(md.contains("armanx://open/project?dir=/root/projects/"))
        assertTrue(md.contains("armanx://do/update-opencode"))
        assertTrue(md.contains("apt-get upgrade -y"))
        // every link the guide names is one the app accepts
        Regex("armanx://[a-z/-]+").findAll(md).forEach { assertTrue(it.value, AppLink.parse(it.value) != null) }
        Regex("armanx://[a-z/-]+").findAll(AppLink.PROMPT_SHORT).forEach { assertTrue(it.value, AppLink.parse(it.value) != null) }
        assertTrue(com.ayar.agent.runtime.LocalLlm.PLAIN_CHAT_SYSTEM.contains("armanx://"))
    }

    @Test fun openCode1MovesTo2() {
        assertTrue(OpenCodeUpdates.needsMajorUpgrade("1.19.6"))
        assertTrue(OpenCodeUpdates.needsMajorUpgrade("v1.0.0"))
        assertTrue(OpenCodeUpdates.needsMajorUpgrade(null))
        assertTrue(OpenCodeUpdates.needsMajorUpgrade(""))
        assertFalse(OpenCodeUpdates.needsMajorUpgrade("2.6.7"))
        assertFalse(OpenCodeUpdates.needsMajorUpgrade("10.0.1"))
    }

    @Test fun weeklyAndIdle() {
        val now = 1_800_000_000_000L
        assertTrue(OpenCodeUpdates.weeklyDue(0L, now))
        assertFalse(OpenCodeUpdates.weeklyDue(now - 3 * 86_400_000L, now))
        assertTrue(OpenCodeUpdates.weeklyDue(now - OpenCodeUpdates.WEEK_MS, now))
        assertTrue(OpenCodeUpdates.weeklyDue(now + 86_400_000L, now)) // clock moved back
        assertTrue(OpenCodeUpdates.idle(0, false, false))
        assertFalse(OpenCodeUpdates.idle(1, false, false))
        assertFalse(OpenCodeUpdates.idle(0, true, false))
    }

    @Test fun configAndEnvForOpenCode2() {
        val o = org.json.JSONObject(GuestSetup.opencodeConfig(true))
        assertEquals("deny", o.getJSONObject("permission").getString("question"))
        val env = GuestSetup.serveEnv("pw", " sk-or-v1-abc ")
        assertEquals("pw", env["OPENCODE_PASSWORD"])
        assertEquals("sk-or-v1-abc", env["OPENROUTER_API_KEY"])
        assertFalse(GuestSetup.serveEnv("pw").containsKey("OPENROUTER_API_KEY"))
        assertFalse(com.ayar.agent.runtime.ProotCommand.redact(listOf("OPENROUTER_API_KEY=sk-or-v1-abc")).contains("abc"))
    }
}
