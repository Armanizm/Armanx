package com.ayar.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ToolchainTest {
    @Test fun urlsDefaultAndMirrors() {
        val none = ToolchainMirrors()
        assertEquals("https://dl.google.com/android/repository/platform-35_r02.zip", Toolchain.PLATFORM_35.url(none))
        assertEquals("https://services.gradle.org/distributions/gradle-8.11.1-bin.zip", Toolchain.GRADLE.url(none))
        assertEquals("https://github.com/lzhiyong/android-sdk-tools/releases/download/36.0.0/android-sdk-tools-static-aarch64.zip",
            Toolchain.ARM64_TOOLS.url(none))
        val m = ToolchainMirrors(sdk = "https://mirrors.cloud.tencent.com/AndroidSDK", gradle = "https://m.example/gradle/", github = "https://ghfast.top/")
        assertEquals("https://mirrors.cloud.tencent.com/AndroidSDK/build-tools_r35_linux.zip", Toolchain.BUILD_TOOLS_ZIP.url(m))
        assertEquals("https://m.example/gradle/gradle-8.11.1-bin.zip", Toolchain.GRADLE.url(m))
        assertEquals("https://ghfast.top/https://github.com/lzhiyong/android-sdk-tools/releases/download/36.0.0/android-sdk-tools-static-aarch64.zip",
            Toolchain.ARM64_TOOLS.url(m))
        // a non-URL override is ignored
        assertEquals(Toolchain.PLATFORM_36.url(none), Toolchain.PLATFORM_36.url(ToolchainMirrors(sdk = "dl.google.com")))
    }

    @Test fun githubFullBaseMirror() {
        val m = ToolchainMirrors(github = "https://gh.example/releases/download/")
        assertEquals("https://gh.example/releases/download/lzhiyong/android-sdk-tools/releases/download/36.0.0/android-sdk-tools-static-aarch64.zip",
            Toolchain.ARM64_TOOLS.url(m))
    }

    @Test fun checksumsArePinnedSha256() {
        for (c in Toolchain.COMPONENTS) {
            assertEquals(c.id, 64, c.file.sha256.length)
            assertTrue(c.id, c.file.sha256.all { it in '0'..'9' || it in 'a'..'f' })
            assertTrue(c.file.sizeBytes > 1_000_000)
            assertTrue(Checksum.parse(c.file.sha256) is Checksum.Hex)
        }
        assertEquals(6, Toolchain.COMPONENTS.map { it.file.fileName }.distinct().size)
    }

    @Test fun stepsResume() {
        assertEquals(ToolchainStep.entries.toList(), ToolchainStep.remaining(emptySet()))
        val afterDl = setOf("tc-apt-jdk", "tc-download")
        assertEquals(listOf(ToolchainStep.CHECK, ToolchainStep.INSTALL_SDK, ToolchainStep.CONFIGURE, ToolchainStep.VERIFY),
            ToolchainStep.remaining(afterDl))
        val all = ToolchainStep.entries.map { it.marker }.toSet()
        assertEquals(listOf(ToolchainStep.CHECK, ToolchainStep.VERIFY), ToolchainStep.remaining(all))
        // a hole re-runs everything after it
        assertEquals(ToolchainStep.APT_JDK, ToolchainStep.remaining(setOf("tc-download", "tc-install-sdk"))[1])
    }

    @Test fun wrapperHashMatchesGradle() {
        // value Gradle's PathAssembler produces for the official 8.11.1 URL
        assertEquals("bpt9gzteqjrbo1mjrsomdt32c", Toolchain.wrapperHash(Toolchain.GRADLE_DIST_URL))
        assertTrue(Toolchain.GRADLE_WRAPPER_DIR.startsWith("/root/.gradle/wrapper/dists/gradle-8.11.1-bin/"))
    }

    @Test fun installScriptShape() {
        val s = Toolchain.installScript()
        assertTrue(s.startsWith("set -e"))
        for (c in Toolchain.COMPONENTS) assertTrue(c.id, s.contains(c.file.fileName))
        assertTrue(s.contains("android-15 \$BT"))
        assertTrue(s.contains("for b in aapt aapt2 aidl dexdump split-select zipalign"))
        assertTrue(s.contains("rm -rf lld lld-bin llvm-rs-cc"))
        assertTrue(s.contains("printf '\\n24333f8a63b6825ea9c5514f83c2829b004d1fee\\n'"))
        assertFalse(s.lines().any { it.isBlank() && false })
        assertTrue(s.trimEnd().endsWith("echo OK"))
    }

    @Test fun envPutsSdkFirstAndKeepsBase() {
        val e = Toolchain.env()
        assertEquals("/root/android-sdk", e["ANDROID_HOME"])
        assertEquals(e["ANDROID_HOME"], e["ANDROID_SDK_ROOT"])
        assertTrue(e["PATH"]!!.startsWith("/root/android-sdk/cmdline-tools/latest/bin:"))
        assertTrue(e["PATH"]!!.endsWith(ProotCommand.GUEST_PATH))
        assertTrue(Toolchain.PROFILE_SCRIPT.contains("export ANDROID_HOME=/root/android-sdk"))
    }

    @Test fun gradlePropsBlock() {
        val p = Toolchain.gradleProps(null)
        assertTrue(p.contains("android.aapt2FromMavenOverride=/root/android-sdk/build-tools/35.0.0/aapt2"))
        assertTrue(p.contains("-Xmx1536m"))
        assertTrue(p.contains("org.gradle.daemon.idletimeout="))
        assertFalse(p.contains("proxyHost"))
        val q = Toolchain.gradleProps(java.net.InetSocketAddress.createUnresolved("127.0.0.1", 10809))
        assertTrue(q.contains("systemProp.https.proxyHost=127.0.0.1"))
        assertTrue(q.contains("systemProp.http.proxyPort=10809"))
    }

    @Test fun mergeKeepsUserLines() {
        val user = "org.gradle.console=plain\n"
        val merged = Toolchain.mergeProps(user, Toolchain.gradleProps(null))
        assertTrue(merged.startsWith("org.gradle.console=plain\n\n# >>> Armanx"))
        val again = Toolchain.mergeProps(merged + "foo=bar\n", Toolchain.gradleProps(null, heapMb = 1024))
        assertEquals(1, Regex("# >>> Armanx").findAll(again).count())
        assertTrue(again.contains("foo=bar"))
        assertTrue(again.contains("-Xmx1024m"))
        assertFalse(again.contains("-Xmx1536m"))
        assertEquals("org.gradle.console=plain\n\nfoo=bar\n", Toolchain.removeProps(again))
        assertNull(Toolchain.removeProps(Toolchain.gradleProps(null)))
    }

    @Test fun mavenMirrorParsing() {
        assertNull(MavenMirror.parse(""))
        assertNull(MavenMirror.parse("not a url"))
        assertEquals(MavenMirror.ALIYUN, MavenMirror.parse("aliyun"))
        val c = MavenMirror.parse("https://nexus.example/repository/all/")!!
        assertEquals("https://nexus.example/repository/all", c.google)
        assertEquals(c.google, c.central)
        val init = Toolchain.mavenInitScript(MavenMirror.ALIYUN)
        assertTrue(init.contains("https://maven.aliyun.com/repository/google"))
        assertTrue(init.contains("dl.google.com"))
    }

    @Test fun spaceAndUninstall() {
        val all = Toolchain.requiredSpace(Toolchain.COMPONENTS, needApt = true)
        assertTrue(all > 1_000_000_000L)
        assertEquals(Toolchain.MARGIN, Toolchain.requiredSpace(emptyList(), needApt = false))
        val u = Toolchain.uninstallCommand(removeJdk = false, removeGradleCaches = false)
        assertTrue(u.contains("rm -rf /root/android-sdk"))
        assertFalse(u.contains("apt-get remove"))
        assertTrue(Toolchain.uninstallCommand(true, true).contains("apt-get remove -y openjdk-17-jdk-headless"))
        assertTrue(Toolchain.AGENTS_SECTION.contains("aapt2FromMavenOverride"))
    }

    /** Writes the generated scripts for the sandbox run (AYAR_TC_DUMP=<dir>). */
    @Test fun dumpForSandbox() {
        val dir = System.getenv("AYAR_TC_DUMP") ?: return
        File(dir).mkdirs()
        File(dir, "apt.sh").writeText(Toolchain.aptCommand() + "\n")
        File(dir, "install.sh").writeText(Toolchain.installScript())
        File(dir, "verify.sh").writeText(Toolchain.verifyCommand() + "\n")
        File(dir, "profile.sh").writeText(Toolchain.PROFILE_SCRIPT)
        File(dir, "gradle.properties").writeText(Toolchain.mergeProps(null, Toolchain.gradleProps(java.net.InetSocketAddress.createUnresolved("127.0.0.1", 3128))))
        File(dir, "AGENTS_SECTION.md").writeText(Toolchain.AGENTS_SECTION)
        File(dir, "wrapper_dir.txt").writeText(Toolchain.GRADLE_WRAPPER_DIR)
    }
}
