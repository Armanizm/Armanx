package com.ayar.agent.runtime

import com.ayar.agent.api.FailureKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 5.25 «سرور راه دور»: https-only remote OpenCode, encrypted password, built-in fallback, phone stays local. */
class RemoteServer525Test {
    private fun src(path: String): File =
        listOf(File("src/main/java/$path"), File("app/src/main/java/$path")).first { it.exists() }
    private fun repo(path: String): File =
        listOf(File(path), File("app/$path"), File("../$path")).first { it.exists() }

    @Test fun httpsOnlyUrlValidation() {
        assertTrue(RemoteServer.validUrl("https://t-ab12cd34.go.altare.global"))
        assertTrue(RemoteServer.validUrl("https://example.org:8443/opencode"))
        assertFalse(RemoteServer.validUrl("http://t-ab12cd34.go.altare.global"))
        assertFalse(RemoteServer.validUrl("192.168.1.5:4096"))
        assertFalse(RemoteServer.validUrl("https://user:pass@example.org"))
        assertFalse(RemoteServer.validUrl("https://example.org/?token=x"))
        assertFalse(RemoteServer.validUrl(""))
        assertFalse(RemoteServer.validUrl("https://exa mple.org"))
        assertNull(RemoteServer.parseUrl("http://127.0.0.1:4096"))
    }

    @Test fun remoteConnectionIsHttpsAndMarkedRemote() {
        val c = RemoteServer.connection("https://t-ab12cd34.go.altare.global", "pw")!!
        assertTrue(c.remote)
        // OkHttp omits the default https port in the printed URL
        assertEquals("https://t-ab12cd34.go.altare.global/", c.baseUrl().toString())
        assertEquals(443, c.baseUrl()!!.port)
        assertEquals("opencode", c.username)
        assertEquals(RemoteServer.DEFAULT_DIRECTORY, c.directory)
        val prefixed = RemoteServer.connection("https://example.org:8443/oc/", "pw")!!
        assertEquals("https://example.org:8443/oc/", prefixed.baseUrl().toString())
        assertNull(RemoteServer.connection("http://example.org", "pw"))
    }

    @Test fun fallbackOnlyOnUnreachableOr5xx() {
        assertTrue(RemoteServer.fallbackable(FailureKind.UNREACHABLE, null))
        assertTrue(RemoteServer.fallbackable(FailureKind.SERVER, 502))
        assertTrue(RemoteServer.fallbackable(FailureKind.SERVER, 503))
        assertFalse(RemoteServer.fallbackable(FailureKind.UNAUTHORIZED, 401))
        assertFalse(RemoteServer.fallbackable(FailureKind.NOT_OPENCODE, 404))
        assertFalse(RemoteServer.fallbackable(FailureKind.QUOTA, 429))
    }

    @Test fun phoneToolsNeverRoutedRemote() {
        assertFalse(RemoteServer.phoneToolsAllowed(remoteInUse = true))
        assertTrue(RemoteServer.phoneToolsAllowed(remoteInUse = false))
        val goal = src("com/ayar/agent/goals/GoalOnline.kt").readText()
        assertTrue("goal phone tools gated on remote", "phoneToolsAllowed" in goal)
    }

    @Test fun settingsPersistEncryptedAndOffByDefault() {
        val s = src("com/ayar/agent/data/Settings.kt").readText()
        assertTrue("off by default", "getBoolean(\"remote_on\", false)" in s)
        assertTrue("password encrypted like the keys", "remote_pw" in s && "encrypt(v)" in s)
        assertTrue("remote preferred, built-in stays fallback", "remoteConnection()" in s && "builtinConnection()" in s)
        val hub = src("com/ayar/agent/AgentHub.kt").readText()
        assertTrue("automatic fallback with one notice", "remoteFallbackNotice = true" in hub && "fallbackable" in hub)
        assertTrue("badge state tracked", "remoteInUse = cfg.remote" in hub)
    }

    @Test fun serverScriptAndGuideAreSafe() {
        val script = repo("scripts/remote/setup-altare.sh").readText()
        assertTrue("lean agents", "armanx-main" in script && "armanx-fast" in script)
        assertTrue("keys only as env refs", "{env:GEMINI_API_KEY}" in script)
        assertTrue("never without auth", "Refusing to start OpenCode without a password" in script)
        assertTrue("loopback only behind the tunnel", "--hostname 127.0.0.1" in script)
        assertTrue("tunnel documented", "altr tunnel" in script)
        val guide = repo("docs/REMOTE-SERVER-fa.md").readText()
        assertTrue("idle auto-stop noted", "خودکار متوقف" in guide)
        assertTrue("phone abilities stay local", "روی خود گوشی" in guide)
    }

    @Test fun agentsMdKnowsRemoteMode() {
        assertTrue("Remote server mode" in GuestSetup.agentsMd(false))
        assertTrue("phone abilities" in GuestSetup.agentsMd(false))
    }
}
