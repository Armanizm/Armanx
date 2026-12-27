package com.ayar.agent.runtime

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.3 «حالت خصوصی». The config shape and every decision below were checked against the real OpenCode 2.6.7
 * (linux-arm64) with a stub model calling read / glob / grep / shell (2026-12-27, storage root mirrored at a test
 * folder): DCIM files and folders → "Permission denied: external_directory"; glob/grep over the storage root →
 * denied; Music → read; `ls <root>/DCIM/…` and `find <root> …` → "Permission denied: shell"; `rm x`, `/bin/rm x`,
 * `sh -c "rm x"`, `find … -delete` → approval card even with allow-all; an agent with its own permission block (the
 * offline agents) reads DCIM again. OpenCode's matcher is mirrored by [PrivateMode.matches] (last match wins).
 */
class PrivateModeTest {
    private fun cfg(auto: Boolean, private: Boolean, existing: String? = null, local: LocalLlm.ProviderSpec? = null) =
        JSONObject(GuestSetup.opencodeConfig(auto, existing, local, privateMode = private))

    private val spec = LocalLlm.ProviderSpec(listOf(LocalLlm.DEFAULT_MODEL), 8765, "k", 8192)

    @Test fun offByDefaultConfigUnchangedShape() {
        val p = cfg(true, false).getJSONObject("permission")
        assertEquals("allow", p.getString("bash"))
        assertEquals("allow", p.getString("external_directory"))
        assertFalse(p.has("read"))
        assertFalse(PrivateMode.isOn(GuestSetup.opencodeConfig(true)))
    }

    @Test fun onWritesPatternMapsWithTheSwitchValueFirst() {
        for (auto in listOf(true, false)) {
            val base = if (auto) "allow" else "ask"
            val text = GuestSetup.opencodeConfig(auto, privateMode = true)
            val p = JSONObject(text).getJSONObject("permission")
            assertEquals(base, p.getJSONObject("bash").getString("*"))
            assertEquals(base, p.getJSONObject("external_directory").getString("*"))
            assertEquals("deny", p.getJSONObject("external_directory").getString("/sdcard/DCIM"))
            assertEquals("deny", p.getJSONObject("external_directory").getString("/storage/emulated/0/Android/*"))
            assertEquals("deny", p.getJSONObject("read").getString("/root/storage/WhatsApp/*"))
            assertFalse("OpenCode's own *.env read rule must stay in force", p.getJSONObject("read").has("*"))
            assertEquals("ask", p.getJSONObject("bash").getString("rm *"))
            assertEquals("deny", p.getString("question"))
            assertEquals(base, p.getString("edit"))
            // «Run actions without asking» still reads back right with the map
            assertEquals(auto, GuestSetup.isAutoApprove(text))
            assertTrue(PrivateMode.isOn(text))
        }
    }

    @Test fun turningOffPutsThePlainValuesBack() {
        val on = GuestSetup.opencodeConfig(true, local = spec, privateMode = true)
        val off = cfg(true, false, on, spec)
        val p = off.getJSONObject("permission")
        assertEquals("allow", p.getString("bash"))
        assertEquals("allow", p.getString("external_directory"))
        assertFalse(p.has("read"))
        assertFalse(off.getJSONObject("agent").getJSONObject(LocalLlm.AGENT_ID).has("permission"))
        assertTrue(off.getJSONObject("provider").has(LocalLlm.PROVIDER_ID))
    }

    @Test fun theUsersOwnReadRuleSurvivesBothWays() {
        val mine = """{"permission":{"read":"deny"}}"""
        val on = GuestSetup.opencodeConfig(true, mine, privateMode = true)
        assertEquals("deny", JSONObject(on).getJSONObject("permission").getJSONObject("read").getString("*"))
        assertEquals("deny", cfg(true, false, on).getJSONObject("permission").getString("read"))
        assertEquals("deny", cfg(true, false, mine).getJSONObject("permission").getString("read"))
    }

    @Test fun offlineAgentsKeepThePlainRules() {
        val o = cfg(false, true, local = spec)
        for (id in listOf(LocalLlm.AGENT_ID, LocalLlm.CHAT_AGENT_ID)) {
            val p = o.getJSONObject("agent").getJSONObject(id).getJSONObject("permission")
            assertEquals("ask", p.getString("bash"))
            assertEquals("ask", p.getString("external_directory"))
            assertEquals("allow", p.getString("read"))
        }
    }

    // ---- decisions (mirrors OpenCode 2.6.7: last matching rule wins)

    private val ext = PrivateMode.externalDirectoryRules("allow")
    private val sh = PrivateMode.shellRules("allow")
    private val read = PrivateMode.readRules()

    @Test fun matcherBehavesLikeOpenCode() {
        assertTrue(PrivateMode.matches("/sdcard/DCIM/Camera/*", "/sdcard/DCIM/*"))
        assertTrue(PrivateMode.matches("rm -f x", "rm *"))
        assertTrue(PrivateMode.matches("rm", "rm *")) // trailing " *" is optional
        assertFalse(PrivateMode.matches("/sdcard/*", "/sdcard/?*/*"))
        assertTrue(PrivateMode.matches("/sdcard/Music/*", "/sdcard/?*/*"))
        assertFalse(PrivateMode.matches("npm install", "rm *"))
    }

    @Test fun personalFoldersDeniedEverywhereOtherFoldersAllowed() {
        // external_directory resources are "<folder>/*" (a file → its parent folder), as recorded from 2.6.7
        for (r in PrivateMode.ROOTS) {
            for (f in listOf("DCIM", "DCIM/Camera", "Pictures/Screenshots", "Download", "Documents/x", "WhatsApp/Media",
                "Telegram", "Android/data/com.whatsapp", "Android/media/com.whatsapp/WhatsApp/Media", "Android"))
                assertEquals("$r/$f", "deny", PrivateMode.evaluate(ext, "$r/$f/*"))
            assertEquals("storage root sweep (glob/grep/cd)", "deny", PrivateMode.evaluate(ext, "$r/*"))
            assertEquals("allow", PrivateMode.evaluate(ext, "$r/Music/*"))
            assertEquals("allow", PrivateMode.evaluate(ext, "$r/Movies/Clips/*"))
        }
        assertEquals("allow", PrivateMode.evaluate(ext, "/root/armanx/*")) // Download/Armanx through the app's own path
        assertEquals("allow", PrivateMode.evaluate(ext, "/root/projects/shared/app/*"))
        assertEquals("allow", PrivateMode.evaluate(ext, "/etc/*"))
        assertEquals("deny", PrivateMode.evaluate(read, "/sdcard/DCIM/Camera/a.jpg"))
        assertNull("no rule: OpenCode's defaults decide", PrivateMode.evaluate(read, "/sdcard/Music/s.mp3"))
    }

    @Test fun shellPathsAndDeletions() {
        assertEquals("deny", PrivateMode.evaluate(sh, "ls /sdcard/DCIM/Camera"))
        assertEquals("deny", PrivateMode.evaluate(sh, "cp /storage/emulated/0/Download/a.pdf ."))
        assertEquals("deny", PrivateMode.evaluate(sh, "find /sdcard -name *.jpg"))
        assertEquals("deny", PrivateMode.evaluate(sh, "du -sh /sdcard/"))
        assertEquals("allow", PrivateMode.evaluate(sh, "cat /sdcard/Music/s.txt"))
        assertEquals("allow", PrivateMode.evaluate(sh, "ls /root/armanx/APKs"))
        assertEquals("allow", PrivateMode.evaluate(sh, "npm install"))
        assertEquals("allow", PrivateMode.evaluate(sh, "git commit -m 'confirm'"))
        for (c in listOf("rm /root/projects/a", "rm -rf build", "/bin/rm g2", "rmdir x", "unlink f", "shred -u f",
            "find /root/projects -name g3 -delete", "git clean -fdx", "sh -c \"rm /tmp/x\"", "bash -c 'rm -r y'"))
            assertEquals(c, "ask", PrivateMode.evaluate(sh, c))
        // deletions come last, so even one inside a personal folder shows the approval card (the user decides)
        assertEquals("ask", PrivateMode.evaluate(sh, "rm /sdcard/DCIM/a.jpg"))
        assertEquals("ask", PrivateMode.evaluate(PrivateMode.shellRules("ask"), "rm x"))
    }

    @Test fun deletionRequestsAreRecognisedForScheduledTasks() {
        assertTrue(PrivateMode.isDeletion("shell", listOf("ls", "rm -f f2")))
        assertTrue(PrivateMode.isDeletion("shell", listOf("/bin/rm g2")))
        assertTrue(PrivateMode.isDeletion("shell", listOf("find . -name x -delete")))
        assertFalse(PrivateMode.isDeletion("shell", listOf("npm install", "echo confirm")))
        assertFalse(PrivateMode.isDeletion("edit", listOf("rm.txt")))
    }

    @Test fun baseOfReadsBothShapes() {
        assertEquals("ask", PrivateMode.baseOf("ask"))
        assertEquals("allow", PrivateMode.baseOf(JSONObject().put("*", "allow").put("rm *", "ask")))
        assertNull(PrivateMode.baseOf(null))
    }
}
