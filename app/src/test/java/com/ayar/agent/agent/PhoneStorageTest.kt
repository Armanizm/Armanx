package com.ayar.agent.agent

import com.ayar.agent.runtime.PhoneStorage
import com.ayar.agent.runtime.ProotCommand
import com.ayar.agent.runtime.ProotOptions
import com.ayar.agent.runtime.ProotPaths
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.0.1: the agent and the Linux see the phone storage (Downloads = /sdcard/Download) when "All files access" is granted. */
class PhoneStorageTest {
    private val paths = ProotPaths("/n/libproot.so", "/n/libproot-loader.so", null, "/n", "/h", "/t", "/files/linux/rootfs", "/f")

    @Test fun prootBindsPhoneStorageWhenGranted() {
        val a = ProotCommand.args(paths, ProotOptions(phoneStorageDir = "/storage/emulated/0"), emptyMap(), listOf("true"))
        val binds = a.withIndex().filter { it.value == "-b" }.map { a[it.index + 1] }
        assertTrue(binds.contains("/storage/emulated/0:/sdcard"))
        assertTrue(binds.contains("/storage/emulated/0:/storage/emulated/0"))
        assertTrue(binds.contains("/storage/emulated/0:/root/storage"))
        // binds come before the working dir / command
        assertTrue(a.indexOf("/storage/emulated/0:/sdcard") < a.indexOf("-w"))
    }

    @Test fun noBindWithoutPermission() {
        val a = ProotCommand.args(paths, ProotOptions(phoneStorageDir = null), emptyMap(), listOf("true"))
        assertFalse(a.any { it.endsWith(":/sdcard") })
        assertTrue(PhoneStorage.binds("").isEmpty())
    }

    @Test fun storagePathMapping() {
        assertEquals("Download", AgentPaths.storageRel("/sdcard/Download"))
        assertEquals("Download/a.pdf", AgentPaths.storageRel("/storage/emulated/0/Download/a.pdf"))
        assertEquals("Download", AgentPaths.storageRel(AgentPaths.resolve("~/storage/Download")))
        assertEquals("", AgentPaths.storageRel("/sdcard"))
        assertNull(AgentPaths.storageRel("/sdcardX/a"))
        assertNull(AgentPaths.storageRel("/root/armanx-agent/x"))
        assertTrue(AgentPaths.isPhone("/root/storage/Download"))
        assertTrue(AgentPaths.isPhone("/storage/1234-ABCD/x")) // SD card
        assertTrue(AgentSafety.protectedPath("/root/storage"))
        assertTrue(AgentSafety.protectedPath("/sdcard"))
    }

    @Test fun phonePathsInToolCalls() {
        fun call(name: String, vararg kv: Pair<String, String>) = ToolCall("c", name, JSONObject().apply { kv.forEach { put(it.first, it.second) } })
        // Every offline file-tool operation must expose its phone path to the shared opt-in gate.
        val phone = "/sdcard/Download/item.txt"
        assertEquals("/sdcard/Download", AgentPhone.phonePathIn(call(AgentTools.LIST, "path" to "/sdcard/Download")))
        for (tool in listOf(AgentTools.READ, AgentTools.WRITE, AgentTools.DELETE, AgentTools.SEARCH)) {
            assertEquals(tool, phone, AgentPhone.phonePathIn(call(tool, "path" to phone)))
        }
        assertEquals(phone, AgentPhone.phonePathIn(call(AgentTools.MOVE, "src" to phone, "dest" to "archive/item.txt")))
        assertEquals(phone, AgentPhone.phonePathIn(call(AgentTools.COPY, "src" to "a.txt", "dest" to phone)))
        assertEquals(phone, AgentPhone.phonePathIn(call(AgentTools.COPY, "src" to phone, "dest" to "archive/item.txt")))
        // Normalization must happen before the storage policy check: traversal can resolve into phone storage.
        assertEquals("/sdcard/Download/secret.txt", AgentPhone.phonePathIn(call(AgentTools.READ,
            "path" to "/root/armanx-agent/../../sdcard/Download/secret.txt")))
        assertNull(AgentPhone.phonePathIn(call(AgentTools.READ, "path" to "notes.txt")))
        assertNull(AgentPhone.phonePathIn(call(AgentTools.RUN_SHELL, "command" to "ls /sdcard")))
        assertTrue(AgentPhone.mentionsPhone("ls -la /sdcard/Download"))
        assertTrue(AgentPhone.mentionsPhone("du -sh ~/storage/Download"))
        assertTrue(AgentPhone.mentionsPhone("find '/storage/emulated/0/DCIM' -name '*.jpg'"))
        assertTrue(AgentPhone.mentionsPhone("ls /storage/1234-ABCD/DCIM"))
        // Shell redirections and pipelines can reference phone storage without whitespace before the path.
        assertTrue(AgentPhone.mentionsPhone("cat >/sdcard/Download/out.txt"))
        assertTrue(AgentPhone.mentionsPhone("cat 2>/storage/1234-ABCD/log.txt"))
        assertTrue(AgentPhone.mentionsPhone("cat</sdcard/Download/in.txt"))
        assertTrue(AgentPhone.mentionsPhone("printf x | tee /sdcard/Download/out.txt"))
        assertTrue(AgentPhone.mentionsPhone("printf x; cat /storage/1234-ABCD/DCIM/a.jpg"))
        assertFalse(AgentPhone.mentionsPhone("ls /root/armanx-agent"))
        // Prefix lookalikes are ordinary paths, not phone-storage roots.
        assertFalse(AgentPhone.mentionsPhone("cat /storageX/private.txt"))
        assertFalse(AgentPhone.mentionsPhone("cat /sdcard-backup/private.txt"))
        assertTrue(AgentPhone.deniedMessage("/sdcard/Download").contains("اجازهٔ دسترسی به همهٔ فایل‌ها"))
    }

    @Test fun wholePhoneStorageRequiresBothIndependentGates() {
        assertTrue(AgentPhone.accessDeniedMessage("/sdcard/Download", false, true)!!.contains("whole-phone storage access is disabled"))
        assertTrue(AgentPhone.accessDeniedMessage("/sdcard/Download", true, false)!!.contains("All files access"))
        assertEquals(null, AgentPhone.accessDeniedMessage("/sdcard/Download", true, true))
        // The shared Download/Armanx mount is intentionally not classified as whole-phone storage.
        assertFalse(AgentPaths.isPhone("/root/armanx/Projects"))
        assertFalse(AgentPaths.isPhone("/root/projects/shared"))
    }

    @Test fun promptNamesTheDownloadFolder() {
        val tools = AgentTools.available(ToolEnv(python = true))
        val on = AgentPrompt.system(tools, AgentPaths.WORKSPACE, 15, null, phoneStorage = true)
        assertTrue(on.contains("/sdcard/Download"))
        assertTrue(on.contains("run_shell"))
        assertFalse(on.contains("cannot see"))
        val off = AgentPrompt.system(tools, AgentPaths.WORKSPACE, 15, null, phoneStorage = false)
        assertTrue(off.contains("NOT accessible"))
        assertTrue(off.contains("اجازهٔ دسترسی به همهٔ فایل‌ها"))
    }
}
