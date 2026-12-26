package com.ayar.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeSourcesTest {
    @Test fun pickPrefersDeviceOrder() {
        assertEquals(Abi.ARM64, Abi.pick(listOf("arm64-v8a", "armeabi-v7a", "armeabi")))
        assertEquals(Abi.X86_64, Abi.pick(listOf("x86_64", "x86", "arm64-v8a")))
        assertNull(Abi.pick(listOf("armeabi-v7a", "armeabi")))
        assertNull(Abi.pick(emptyList()))
    }

    @Test fun nativeDirNames() {
        assertEquals(Abi.ARM64, Abi.fromNativeDirName("arm64"))
        assertEquals(Abi.X86_64, Abi.fromNativeDirName("x86_64"))
        assertNull(Abi.fromNativeDirName("arm"))
    }

    @Test fun assetNamesAreGlibcBuilds() {
        // 4.1: OpenCode 2 (scoped package); not the -musl one: Ubuntu is glibc
        assertEquals("@opencode/cli-linux-arm64", Abi.ARM64.opencodePackage)
        assertEquals("opencode-linux-arm64.tar.gz", Abi.ARM64.githubAsset)
        assertEquals("@opencode/cli-linux-x64-baseline", Abi.X86_64.opencodePackage)
        assertTrue(Installer.FALLBACK_VERSION.startsWith("2."))
        assertFalse(Abi.entries.any { it.opencodePackage.contains("musl") })
    }

    @Test fun rootfsPinned() {
        val r = RuntimeSources.rootfs(Abi.ARM64)
        assertEquals("ubuntu-base-24.04.5-base-arm64.tar.gz", r.fileName)
        assertEquals(64, r.sha256.length)
        assertEquals(29_936_675L, r.sizeBytes)
        assertTrue(RuntimeSources.rootfs(Abi.X86_64).fileName.endsWith("amd64.tar.gz"))
    }

    @Test fun rootfsUrlMirrors() {
        val r = RuntimeSources.rootfs(Abi.ARM64)
        assertEquals(RootfsImage.DEFAULT_BASE + r.fileName, r.url(null))
        assertEquals(RootfsImage.DEFAULT_BASE + r.fileName, r.url("  "))
        assertEquals("https://m.example/ub/" + r.fileName, r.url("https://m.example/ub"))
        assertEquals("https://m.example/ub/" + r.fileName, r.url("https://m.example/ub/"))
        assertEquals("https://x.ir/file.tar.gz", r.url("https://x.ir/file.tar.gz"))
    }

    @Test fun npmUrls() {
        assertEquals("https://registry.npmjs.org/@opencode%2fcli-linux-arm64/latest", RuntimeSources.npmMetadataUrl(null, Abi.ARM64))
        assertEquals("https://registry.npmmirror.com/@opencode%2fcli-linux-arm64/1.2.3", RuntimeSources.npmMetadataUrl("https://registry.npmmirror.com/", Abi.ARM64, "1.2.3"))
        assertEquals("https://registry.npmjs.org/@opencode%2fcli-linux-x64-baseline/latest", RuntimeSources.npmMetadataUrl(null, Abi.X86_64))
        assertEquals(RuntimeSources.NPM_REGISTRY, RuntimeSources.normalizeRegistry("not a url"))
    }

    @Test fun githubUrlIsPinnedNeverLatest() {
        val u = RuntimeSources.githubUrl(Abi.ARM64, "v1.19.6")
        assertEquals("https://github.com/anomalyco/opencode/releases/download/v1.19.6/opencode-linux-arm64.tar.gz", u)
        assertFalse(u.contains("latest"))
    }

    @Test fun parsesNpmMetadata() {
        val json = """{"name":"opencode-linux-arm64","version":"1.19.6","dist":{"shasum":"x","tarball":"https://registry.npmjs.org/opencode-linux-arm64/-/opencode-linux-arm64-1.19.6.tgz","integrity":"sha512-AAAA","unpackedSize":212651141}}"""
        val d = NpmMeta.parse(json)!!
        assertEquals("1.19.6", d.version)
        assertEquals("sha512-AAAA", d.integrity)
        assertEquals(212651141L, d.unpackedSize)
        assertNull(NpmMeta.parse("{}"))
        assertNull(NpmMeta.parse("<html>"))
    }

    @Test fun tarballRewrittenToMirror() {
        val d = NpmDist("1.19.6", "https://registry.npmjs.org/opencode-linux-arm64/-/opencode-linux-arm64-1.19.6.tgz", null, null)
        assertEquals(d.tarball, NpmMeta.tarballVia(null, d))
        assertEquals("https://npm.example.ir/opencode-linux-arm64/-/opencode-linux-arm64-1.19.6.tgz", NpmMeta.tarballVia("https://npm.example.ir", d))
        // 4.1: the scope survives the rewrite (real 2.6.7 tarball URL)
        val v2 = NpmDist("2.6.7", "https://registry.npmjs.org/@opencode/cli-linux-arm64/-/cli-linux-arm64-2.6.7.tgz", null, null)
        assertEquals("https://registry.npmmirror.com/@opencode/cli-linux-arm64/-/cli-linux-arm64-2.6.7.tgz", NpmMeta.tarballVia("https://registry.npmmirror.com", v2))
        assertTrue(NpmMeta.newer("2.6.7", "1.19.6")) // 1.x installs are offered the 2.x update
    }

    @Test fun versionCompare() {
        assertTrue(NpmMeta.newer("1.19.10", "1.19.6"))
        assertTrue(NpmMeta.newer("2.0.0", "1.99.99"))
        assertFalse(NpmMeta.newer("1.19.6", "1.19.6"))
        assertFalse(NpmMeta.newer("1.19.5", "v1.19.6"))
        assertTrue(NpmMeta.newer("1.0.0", null))
    }

    @Test fun downloadSizeShownUpFront() {
        val total = RuntimeSources.totalDownload(Abi.ARM64)
        assertTrue(total in 120_000_000L..250_000_000L)
        assertTrue(RuntimeSources.REQUIRED_FREE > RuntimeSources.INSTALLED_APPROX)
    }
}
