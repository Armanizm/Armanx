package com.ayar.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * Opt-in end-to-end check on a Linux aarch64 host (skipped unless AYAR_SANDBOX_IT=1): unpacks the real Ubuntu Base
 * tarball with [TarExtractor] (hard links forced to the copy fallback, like Android), writes the [GuestSetup] files,
 * runs apt and OpenCode through the exact [ProotCommand] argv, starts `opencode serve` and checks its health.
 * Needs: AYAR_IT_PROOT (a Linux build of termux/proot), AYAR_IT_LOADER, AYAR_IT_ROOTFS_TGZ, AYAR_IT_OPENCODE_TGZ.
 */
class SandboxIntegrationTest {
    private val env = System.getenv()

    @Test fun fullStackUnderProot() {
        assumeTrue(env["AYAR_SANDBOX_IT"] == "1")
        val base = Files.createTempDirectory("ayar-it").toFile()
        val rootfs = File(base, "rootfs")
        val fs = object : FsOps {
            override fun symlink(target: String, link: File) { Files.createSymbolicLink(link.toPath(), File(target).toPath()) }
            override fun hardLink(existing: File, link: File) = false // Android: link() denied → copy
            override fun chmod(file: File, mode: Int) {
                runCatching { Files.setPosixFilePermissions(file.toPath(), perms(mode)) }
            }
        }
        val n = File(env["AYAR_IT_ROOTFS_TGZ"]!!).inputStream().buffered().use { TarExtractor(fs).extractAll(GZIPInputStream(it), rootfs) }
        assertTrue(n > 1000)
        // configure exactly like Installer.configure
        File(rootfs, "etc/resolv.conf").let { TarExtractor.deleteNoFollow(it); it.writeText(GuestSetup.resolvConf(emptyList())) }
        File(rootfs, "etc/hosts").writeText(GuestSetup.HOSTS)
        File(rootfs, "etc/apt/apt.conf.d/99-ayar").writeText(GuestSetup.APT_CONF)
        File(rootfs, "etc/apt/sources.list.d/ubuntu.sources").writeText(GuestSetup.aptSources(RuntimeSources.defaultAptMirror(Abi.ARM64), RuntimeSources.securityMirror(Abi.ARM64)))
        File(rootfs, "root/projects").mkdirs()
        File(rootfs, "root/.config/opencode").mkdirs()
        File(rootfs, GuestSetup.CONFIG_PATH.removePrefix("/")).writeText(GuestSetup.opencodeConfig(true))
        File(rootfs, "tmp").mkdirs()

        val paths = ProotPaths(env["AYAR_IT_PROOT"]!!, env["AYAR_IT_LOADER"]!!, null, "/nonexistent", File(base, "lib").absolutePath,
            File(base, "tmp").apply { mkdirs() }.absolutePath, rootfs.absolutePath, File(base, "proc").absolutePath)
        val proxy = env["HTTPS_PROXY"] ?: env["https_proxy"]

        fun run(cmd: List<String>, extra: Map<String, String> = emptyMap(), l2s: Boolean = true, timeoutS: Long = 600): Pair<Int, String> {
            val args = ProotCommand.args(paths, ProotOptions(link2symlink = l2s, cwd = "/root"), ProotCommand.guestEnv("UTC", proxy, extra), cmd)
            val p = ProcessBuilder(args).redirectErrorStream(true).apply {
                environment().clear(); environment().putAll(ProotCommand.hostEnv(paths)); environment()["PATH"] = "/usr/bin:/bin"
            }.start()
            val out = StringBuilder()
            val t = Thread { p.inputStream.bufferedReader().forEachLine { out.appendLine(it) } }.apply { start() }
            if (!p.waitFor(timeoutS, TimeUnit.SECONDS)) p.destroyForcibly()
            t.join(2000)
            return (if (p.isAlive) -1 else p.exitValue()) to out.toString()
        }

        val (aptRc, aptOut) = run(listOf("/bin/sh", "-c", GuestSetup.aptInstallCommand()))
        assertEquals(aptOut.takeLast(2000), 0, aptRc)

        val bin = File(rootfs, GuestSetup.OPENCODE_BIN.removePrefix("/"))
        File(env["AYAR_IT_OPENCODE_TGZ"]!!).inputStream().buffered().use { assertTrue(TarExtractor(fs).extractSingle(GZIPInputStream(it), "opencode", bin)) }
        val (vRc, vOut) = run(listOf("/bin/bash", "-c", GuestSetup.OPENCODE_BIN + " --version && git --version && rg --version | head -1"), l2s = false)
        assertEquals(vOut, 0, vRc)
        println("IT versions:\n$vOut")

        // the server, as ServerController starts it
        val args = ProotCommand.args(paths, ProotOptions(link2symlink = true, cwd = GuestSetup.PROJECTS),
            ProotCommand.guestEnv("UTC", proxy, GuestSetup.serveEnv("itpass")), GuestSetup.serveCommand(4199))
        val server = ProcessBuilder(args).redirectErrorStream(true).redirectOutput(File(base, "serve.log")).apply {
            environment().clear(); environment().putAll(ProotCommand.hostEnv(paths)); environment()["PATH"] = "/usr/bin:/bin"
        }.start()
        try {
            var ok = false
            val client = okhttp3.OkHttpClient()
            for (i in 0 until 60) {
                Thread.sleep(1000)
                try {
                    client.newCall(okhttp3.Request.Builder().url("http://127.0.0.1:4199/global/health")
                        .header("Authorization", okhttp3.Credentials.basic("opencode", "itpass")).build()).execute().use { r ->
                        if (r.code == 200 && r.body!!.string().contains("healthy")) ok = true
                    }
                } catch (_: Exception) { }
                if (ok) break
            }
            assertTrue(File(base, "serve.log").readText().takeLast(2000), ok)
            println("IT serve.log: " + File(base, "serve.log").readText().take(500))
        } finally {
            server.destroy(); server.waitFor(5, TimeUnit.SECONDS); server.destroyForcibly()
            if (env["AYAR_IT_KEEP"] != "1") deleteTree(base) else println("IT kept $base")
        }
    }

    private fun perms(mode: Int): Set<java.nio.file.attribute.PosixFilePermission> {
        val P = java.nio.file.attribute.PosixFilePermission.values().toList()
        // OWNER_READ is bit 8 … OTHERS_EXECUTE bit 0, in enum order
        return P.filterIndexed { i, _ -> mode and (1 shl (8 - i)) != 0 }.toSet()
    }
}
