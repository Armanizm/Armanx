package com.ayar.agent.runtime

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProotAndSetupTest {
    private val paths = ProotPaths(
        proot = "/n/libproot.so", loader = "/n/libproot-loader.so", loader32 = "/n/libproot-loader32.so", nativeDir = "/n",
        hostLibDir = "/f/linux/lib", tmpDir = "/f/linux/tmp", rootfs = "/f/linux/rootfs", fakeProcDir = "/f/linux/proc",
    )

    @Test fun argsShape() {
        val a = ProotCommand.args(paths, ProotOptions(fakeProc = listOf("stat")), mapOf("HOME" to "/root"), listOf("/bin/sh", "-c", "echo hi"))
        assertEquals("/n/libproot.so", a[0])
        assertTrue("--kill-on-exit" in a && "--link2symlink" in a && "--sysvipc" in a && "-0" in a)
        assertEquals("/f/linux/rootfs", a[a.indexOf("-r") + 1])
        assertTrue(a.containsAll(listOf("-b", "/dev", "/proc", "/sys", "/proc/self/fd:/dev/fd", "/f/linux/rootfs/tmp:/dev/shm")))
        assertTrue("/f/linux/proc/stat:/proc/stat" in a)
        val envAt = a.indexOf("/usr/bin/env")
        assertEquals("-i", a[envAt + 1])
        assertEquals("HOME=/root", a[envAt + 2])
        assertEquals(listOf("/bin/sh", "-c", "echo hi"), a.takeLast(3))
        assertEquals("/root", a[a.indexOf("-w") + 1])
    }

    @Test fun optionalFlags() {
        val root = "/storage/emulated/0/Download/Armanx"
        val a = ProotCommand.args(paths, ProotOptions(link2symlink = false, sharedHostDir = "$root/Projects", sharedRootDir = root, cwd = "/root/projects/x"), emptyMap(), listOf("true"))
        assertFalse("--link2symlink" in a)
        assertTrue("$root/Projects:/root/projects/shared" in a)
        assertTrue("$root:/root/armanx" in a)
        // binds come before the working dir and the guest command
        assertTrue(a.indexOf("$root:/root/armanx") < a.indexOf("-w"))
        val none = ProotCommand.args(paths, ProotOptions(), emptyMap(), listOf("true"))
        assertFalse(none.any { it.endsWith(":/root/armanx") || it.endsWith(":/root/projects/shared") })
        assertEquals("/root/projects/x", a[a.indexOf("-w") + 1])
    }

    @Test fun hostEnv() {
        val e = ProotCommand.hostEnv(paths)
        assertEquals("/f/linux/tmp", e["PROOT_TMP_DIR"])
        assertEquals("/n/libproot-loader.so", e["PROOT_LOADER"])
        assertEquals("/n/libproot-loader32.so", e["PROOT_LOADER_32"])
        assertEquals("/f/linux/lib:/n", e["LD_LIBRARY_PATH"])
        assertFalse(e.containsKey("PROOT_LOADER_32") && paths.loader32 == null)
    }

    @Test fun guestEnvAndProxy() {
        val e = ProotCommand.guestEnv("<+0330>-03:30")
        assertEquals("/root", e["HOME"]); assertEquals("noninteractive", e["DEBIAN_FRONTEND"])
        assertTrue(e["PATH"]!!.contains("/usr/local/bin"))
        assertNull(e["http_proxy"])
        val p = ProotCommand.guestEnv("UTC", "127.0.0.1:10809", mapOf("X" to "1"))
        assertEquals("http://127.0.0.1:10809", p["https_proxy"])
        assertEquals("127.0.0.1,localhost", p["no_proxy"])
        assertEquals("1", p["X"])
    }

    @Test fun redactsPasswords() {
        val s = ProotCommand.redact(listOf("env", "-i", "OPENCODE_PASSWORD=abc", "OPENCODE_SERVER_PASSWORD=abc", "HOME=/root"))
        assertFalse(s.contains("abc"))
        assertTrue(s.contains("HOME=/root"))
    }

    @Test fun posixTz() {
        assertEquals("<+0330>-03:30", ProotCommand.posixTimeZone(3 * 3600_000 + 30 * 60_000))
        assertEquals("<-0500>+05:00", ProotCommand.posixTimeZone(-5 * 3600_000))
        assertEquals("<+0000>-00:00", ProotCommand.posixTimeZone(0))
    }

    @Test fun resolvConfUsesPhoneDnsFirst() {
        assertEquals("nameserver 10.0.0.1\nnameserver 8.8.8.8\nnameserver 1.1.1.1\n", GuestSetup.resolvConf(listOf("10.0.0.1", "fe80::1%wlan0")))
        assertEquals("nameserver 8.8.8.8\nnameserver 1.1.1.1\nnameserver 9.9.9.9\n", GuestSetup.resolvConf(emptyList()))
    }

    @Test fun opencodeConfigAllowAndAsk() {
        val on = JSONObject(GuestSetup.opencodeConfig(true))
        assertFalse(on.getBoolean("autoupdate"))
        assertEquals("allow", on.getJSONObject("permission").getString("bash"))
        assertEquals("allow", on.getJSONObject("permission").getString("webfetch"))
        assertEquals(true, GuestSetup.isAutoApprove(on.toString()))
        // keeps the user's own keys when toggled off
        val off = JSONObject(GuestSetup.opencodeConfig(false, """{"model":"opencode/big-pickle","permission":{"read":"deny"}}"""))
        assertEquals("opencode/big-pickle", off.getString("model"))
        assertEquals("ask", off.getJSONObject("permission").getString("edit"))
        assertEquals("deny", off.getJSONObject("permission").getString("read"))
        assertEquals(false, GuestSetup.isAutoApprove(off.toString()))
        assertNull(GuestSetup.isAutoApprove("garbage"))
        // broken existing file is replaced, not fatal
        assertTrue(JSONObject(GuestSetup.opencodeConfig(true, "{broken")).has("permission"))
    }

    @Test fun serveCommandAndEnv() {
        val c = GuestSetup.serveCommand(4096)
        assertTrue(c.last().contains("serve --hostname 127.0.0.1 --port 4096"))
        assertTrue(c.last().startsWith("cd /root/projects"))
        val e = GuestSetup.serveEnv("pw")
        assertEquals("pw", e["OPENCODE_PASSWORD"]); assertEquals("pw", e["OPENCODE_SERVER_PASSWORD"])
    }

    @Test fun projectNames() {
        assertTrue(GuestSetup.validProjectName("my-app_2.0"))
        assertTrue(GuestSetup.validProjectName("پروژه"))
        assertFalse(GuestSetup.validProjectName(""))
        assertFalse(GuestSetup.validProjectName(".hidden"))
        assertFalse(GuestSetup.validProjectName("a/b"))
        assertFalse(GuestSetup.validProjectName("a b"))
        assertFalse(GuestSetup.validProjectName("x'; rm -rf /"))
        assertFalse(GuestSetup.validProjectName("shared"))
        assertEquals("repo", GuestSetup.repoName("https://github.com/u/repo.git"))
        assertEquals("repo", GuestSetup.repoName("git@github.com:u/repo.git"))
    }

    @Test fun gitUrlsAndCommands() {
        assertTrue(GuestSetup.validGitUrl("https://github.com/u/r.git"))
        assertTrue(GuestSetup.validGitUrl("git@github.com:u/r.git"))
        assertFalse(GuestSetup.validGitUrl("https://x/r.git; rm -rf /"))
        assertFalse(GuestSetup.validGitUrl("file:///etc"))
        assertEquals("mkdir -p '/root/projects/app' && cd '/root/projects/app' && (git init -q 2>/dev/null || true) && echo OK",
            GuestSetup.newProjectCommand("app", null))
        assertEquals("mkdir -p '/root/projects' && cd '/root/projects' && git clone --progress 'https://g/u/r.git' 'r' && echo OK",
            GuestSetup.newProjectCommand("r", "https://g/u/r.git"))
        try { GuestSetup.newProjectCommand("../x", null); fail() } catch (_: IllegalArgumentException) { }
        assertEquals("'it'\\''s'", GuestSetup.q("it's"))
    }

    @Test fun aptSourcesAndInstall() {
        val s = GuestSetup.aptSources("http://mirror.ir/ubuntu-ports", "http://ports.ubuntu.com/ubuntu-ports/")
        assertTrue(s.contains("URIs: http://mirror.ir/ubuntu-ports/\nSuites: noble noble-updates noble-backports"))
        assertTrue(s.contains("Suites: noble-security"))
        val cmd = GuestSetup.aptInstallCommand()
        for (p in listOf("ca-certificates", "git", "curl", "ripgrep", "bash")) assertTrue(cmd.contains(p))
        assertTrue(GuestSetup.APT_CONF.contains("APT::Sandbox::User \"root\""))
    }
}
