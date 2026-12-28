package com.ayar.agent.release

import com.ayar.agent.api.ConnectionConfig
import com.ayar.agent.files.SafeShare
import com.ayar.agent.phone.PhoneBridge
import com.ayar.agent.update.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/** 4.7 hardening: token file mode, updater checks, https base URLs, FileProvider paths. */
class Hardening47Test {
    private val src = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    @Test fun phoneTokenIsOwnerOnly() {
        val f = File.createTempFile("phone", ".json"); f.writeText("{}")
        f.setReadable(true, false); f.setWritable(true, false)
        PhoneBridge.ownerOnly(f)
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(f.toPath())))
        f.delete()
    }

    @Test fun updateUrlsMustBeHttpsGithub() {
        assertTrue(AppUpdater.urlAllowed("https://github.com/Armanizm/Nova_AI/raw/main/apk/Armanx-4.7.apk"))
        assertTrue(AppUpdater.urlAllowed("https://raw.githubusercontent.com/Armanizm/Nova_AI/main/apk/a.apk"))
        assertTrue(AppUpdater.urlAllowed("https://objects.githubusercontent.com/x"))
        assertFalse(AppUpdater.urlAllowed("http://github.com/a.apk"))
        assertFalse(AppUpdater.urlAllowed("https://evil.example/a.apk"))
        assertFalse(AppUpdater.urlAllowed("https://github.com.evil.example/a.apk"))
        assertFalse(AppUpdater.urlAllowed("https://user@github.com/a.apk"))
        assertFalse(AppUpdater.urlAllowed("not a url"))
    }

    @Test fun shaIsRequired() {
        assertTrue(AppUpdater.shaValid("a".repeat(64)))
        assertFalse(AppUpdater.shaValid(""))
        assertFalse(AppUpdater.shaValid("abcd"))
        assertFalse(AppUpdater.shaValid("g".repeat(64)))
    }

    @Test fun certMustMatch() {
        assertTrue(AppUpdater.certsMatch(setOf("x"), setOf("x")))
        assertFalse(AppUpdater.certsMatch(setOf("x"), setOf("y")))
        assertFalse(AppUpdater.certsMatch(setOf("x"), emptySet()))
        assertFalse(AppUpdater.certsMatch(emptySet(), emptySet()))
        assertFalse(AppUpdater.certsMatch(setOf("x"), setOf("x", "y")))
    }

    @Test fun baseUrlKeepsHttps() {
        assertEquals("https://example.org:8443/", ConnectionConfig("https://example.org", 8443, "").baseUrl().toString())
        assertEquals("http://192.168.1.5:4096/", ConnectionConfig("192.168.1.5", 4096, "").baseUrl().toString())
        assertEquals("http://127.0.0.1:4096/", ConnectionConfig("http://127.0.0.1/", 4096, "").baseUrl().toString())
        assertFalse(ConnectionConfig("127.0.0.1", 4096, "").cleartextRemote)
        assertFalse(ConnectionConfig("localhost", 4096, "").cleartextRemote)
        assertTrue(ConnectionConfig("192.168.1.5", 4096, "").cleartextRemote)
        assertFalse(ConnectionConfig("https://example.org", 443, "").cleartextRemote)
    }

    @Test fun shareCopiesOutsideCache() {
        val cache = Files.createTempDirectory("cache").toFile()
        assertNull(SafeShare.copyTarget(cache, File(cache, "apks/a.apk"), "1"))
        assertNull(SafeShare.copyTarget(cache, File(cache, "shared/1/x.txt"), "2"))
        val t = SafeShare.copyTarget(cache, File("/sdcard/Download/Armanx/x.txt"), "7")
        assertNotNull(t); assertEquals(File(cache.canonicalFile, "shared/7/x.txt"), t)
        assertNotNull(SafeShare.copyTarget(cache, File(cache, "skills/a.zip"), "3"))
        assertNotNull(SafeShare.copyTarget(cache, File(cache, "apks/../secret"), "4"))
    }

    @Test fun providerPathsAreNarrow() {
        val x = File(src, "res/xml/file_paths.xml").readText()
        assertFalse(x.contains("root-path")); assertFalse(x.contains("external-path")); assertFalse(x.contains("files-path"))
        assertTrue(x.contains("<cache-path name=\"shared\" path=\"shared/\""))
        assertTrue(File(src, "AndroidManifest.xml").readText().contains("android:allowBackup=\"false\""))
    }
}
