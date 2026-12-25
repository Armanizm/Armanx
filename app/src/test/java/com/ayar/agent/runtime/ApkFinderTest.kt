package com.ayar.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ApkFinderTest {
    private fun tree(): File {
        val root = Files.createTempDirectory("apks").toFile()
        fun put(rel: String, t: Long) = File(root, rel).apply { parentFile.mkdirs(); writeBytes(ByteArray(10)); setLastModified(t) }
        put("hello/app/build/outputs/apk/debug/app-debug.apk", 2_000_000L)
        put("hello/app/build/outputs/apk/release/app-release-unsigned.apk", 3_000_000L)
        put("hello/app/build/intermediates/apk/debug/app-debug.apk", 4_000_000L) // skipped folder
        put("game/app/build/outputs/apk/debug/game-debug.apk", 5_000_000L)
        put("apk-out/game-1.0-debug.apk", 6_000_000L)
        put("node/node_modules/x/y.apk", 7_000_000L)
        put("hello/notes.txt", 8_000_000L)
        return root
    }

    @Test fun findsInstallableApksNewestFirst() {
        val root = tree()
        val found = ApkFinder.scan(root, "/root/projects")
        assertEquals(listOf("game-1.0-debug.apk", "game-debug.apk", "app-debug.apk"), found.map { it.name })
        assertEquals(listOf("apk-out", "game", "hello"), found.map { it.project })
        assertEquals("/root/projects/hello/app/build/outputs/apk/debug/app-debug.apk", found.last().guestPath)
        assertTrue(found.all { it.size == 10L })
    }

    @Test fun skipsSymlinksAndRespectsDepthAndLimit() {
        val root = tree()
        Files.createSymbolicLink(File(root, "loop").toPath(), root.toPath())
        assertEquals(3, ApkFinder.scan(root, "/r").size)
        assertEquals(1, ApkFinder.scan(root, "/r", maxDepth = 1).size) // only apk-out/…
        assertEquals(2, ApkFinder.scan(root, "/r", limit = 2).size)
        assertTrue(ApkFinder.scan(File(root, "missing"), "/r").isEmpty())
    }

    @Test fun freshAndAnnounce() {
        val found = ApkFinder.scan(tree(), "/root/projects")
        val fresh = ApkFinder.fresh(found, emptySet(), 4_000_000L)
        assertEquals(2, fresh.size)
        val announced = fresh.map { ApkFinder.announceKey(it) }.toSet()
        assertTrue(ApkFinder.fresh(found, announced, 4_000_000L).isEmpty())
        assertFalse(ApkFinder.installable("x-unsigned.apk"))
        assertTrue(ApkFinder.installable("X.APK"))
        assertEquals(found.size, ApkFinder.merge(found, found).size)
    }

    @Test fun sharedApkFolderIsInDownloads() {
        // 2.3.1: the agent copies APKs to Download/Armanx/APKs, seen inside Linux at /root/armanx/APKs
        assertEquals("/root/armanx/APKs", Toolchain.SHARED_APK_DIR)
        assertTrue(Toolchain.AGENTS_SECTION.contains("Download/Armanx/APKs"))
        assertFalse(Toolchain.AGENTS_SECTION.contains("/sdcard/Armanx"))
    }

    @Test fun agentsGuideCarriesToolchainSection() {
        assertFalse(GuestSetup.agentsMd(false).contains("aapt2FromMavenOverride"))
        assertTrue(GuestSetup.agentsMd(true).contains("aapt2FromMavenOverride"))
        assertTrue(GuestSetup.agentsMd(true).startsWith("# Environment (written by the Armanx app)"))
    }
}
