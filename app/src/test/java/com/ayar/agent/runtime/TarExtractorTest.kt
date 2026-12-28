package com.ayar.agent.runtime

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class TarExtractorTest {
    private lateinit var dir: File

    /** java.nio stand-in for android.system.Os. */
    private val fs = object : FsOps {
        override fun symlink(target: String, link: File) { Files.createSymbolicLink(link.toPath(), File(target).toPath()) }
        override fun hardLink(existing: File, link: File): Boolean = runCatching { Files.createLink(link.toPath(), existing.toPath()) }.isSuccess
        override fun chmod(file: File, mode: Int) {
            file.setExecutable(mode and 0x40 != 0, true)
        }
    }

    @Before fun setUp() { dir = Files.createTempDirectory("tar").toFile() }
    @After fun tearDown() { dir.deleteRecursively() }

    /** Tiny ustar writer for tests. */
    private class TarWriter {
        val out = ByteArrayOutputStream()
        private fun header(name: String, type: Char, size: Int, mode: Int = 420, link: String = "") {
            val h = ByteArray(512)
            fun put(off: Int, s: String) { s.toByteArray().copyInto(h, off) }
            fun oct(off: Int, len: Int, v: Long) = put(off, v.toString(8).padStart(len - 1, '0'))
            put(0, name.take(100))
            oct(100, 8, mode.toLong()); oct(108, 8, 0); oct(116, 8, 0); oct(124, 12, size.toLong()); oct(136, 12, 0)
            h[156] = type.code.toByte()
            put(157, link)
            put(257, "ustar"); h[262] = 0; put(263, "00")
            for (i in 148 until 156) h[i] = ' '.code.toByte()
            val sum = h.sumOf { it.toInt() and 0xFF }
            put(148, sum.toString(8).padStart(6, '0')); h[154] = 0; h[155] = ' '.code.toByte()
            out.write(h)
        }
        private fun data(b: ByteArray) { out.write(b); val pad = (512 - b.size % 512) % 512; out.write(ByteArray(pad)) }
        fun file(name: String, content: String, mode: Int = 420) { val b = content.toByteArray(); header(name, '0', b.size, mode); data(b) }
        fun dir(name: String) = header(name, '5', 0, 493)
        fun symlink(name: String, target: String) = header(name, '2', 0, 511, target)
        fun hardlink(name: String, target: String) = header(name, '1', 0, 420, target)
        fun longName(name: String, content: String) {
            val n = (name + "\u0000").toByteArray(); header("././@LongLink", 'L', n.size); data(n)
            val b = content.toByteArray(); header(name.take(100), '0', b.size); data(b)
        }
        fun bytes(): ByteArray { out.write(ByteArray(1024)); return out.toByteArray() }
        fun gz(): ByteArray = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(bytes()) } }.toByteArray()
    }

    @Test fun extractsFilesDirsLinks() {
        val t = TarWriter().apply {
            dir("./"); dir("./usr/"); dir("./usr/bin/")
            file("./usr/bin/tool", "#!/bin/sh\necho hi\n", 493)
            symlink("./bin", "usr/bin")
            hardlink("./usr/bin/tool2", "./usr/bin/tool")
            file("./etc/hostname", "box\n")
        }
        val n = TarExtractor(fs).extractAll(ByteArrayInputStream(t.bytes()), dir)
        assertEquals(6, n) // the "./" root entry is not counted
        assertEquals("box\n", File(dir, "etc/hostname").readText())
        assertTrue(File(dir, "usr/bin/tool").canExecute())
        assertTrue(Files.isSymbolicLink(File(dir, "bin").toPath()))
        assertEquals("usr/bin", Files.readSymbolicLink(File(dir, "bin").toPath()).toString())
        assertEquals(File(dir, "usr/bin/tool").readText(), File(dir, "usr/bin/tool2").readText())
    }

    @Test fun gnuLongNames() {
        val long = "./" + "a".repeat(120) + "/file.txt"
        val t = TarWriter().apply { longName(long, "deep") }
        TarExtractor(fs).extractAll(ByteArrayInputStream(t.bytes()), dir)
        assertEquals("deep", File(dir, long.removePrefix("./")).readText())
    }

    @Test fun refusesPathTraversal() {
        val t = TarWriter().apply { file("../evil", "x") }
        try {
            TarExtractor(fs).extractAll(ByteArrayInputStream(t.bytes()), dir)
            fail("must refuse ..")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("outside"))
        }
        assertFalse(File(dir.parentFile, "evil").exists())
    }

    @Test fun safeRelative() {
        assertEquals(null, TarExtractor.safeRelative("./"))
        assertEquals("a/b", TarExtractor.safeRelative("./a/b/"))
        try { TarExtractor.safeRelative("/etc/passwd"); fail() } catch (_: IOException) { }
    }

    @Test fun corruptHeaderDetected() {
        val b = TarWriter().apply { file("x", "1") }.bytes()
        b[0] = 'Z'.code.toByte() // breaks the header checksum
        try { TarExtractor(fs).extractAll(ByteArrayInputStream(b), dir); fail() } catch (e: IOException) { assertTrue(e.message!!.contains("Corrupt")) }
    }

    @Test fun extractSingleFromNpmLayout() {
        val t = TarWriter().apply {
            file("package/package.json", "{}")
            file("package/bin/opencode", "ELF-binary", 493)
        }
        val target = File(dir, "usr/local/lib/opencode/bin/opencode")
        assertTrue(TarExtractor(fs).extractSingle(GZIPInputStream(ByteArrayInputStream(t.gz())), "opencode", target))
        assertEquals("ELF-binary", target.readText())
        assertTrue(target.canExecute())
    }

    @Test fun extractSingleFromGithubLayoutAndMissing() {
        val gh = TarWriter().apply { file("opencode", "bin2", 493) }
        val target = File(dir, "oc")
        assertTrue(TarExtractor(fs).extractSingle(ByteArrayInputStream(gh.bytes()), "opencode", target))
        assertEquals("bin2", target.readText())
        val none = TarWriter().apply { file("README", "x") }
        assertFalse(TarExtractor(fs).extractSingle(ByteArrayInputStream(none.bytes()), "opencode", File(dir, "none")))
    }

    @Test fun deleteTreeDoesNotFollowLinks() {
        val outside = File(dir, "outside").apply { mkdirs(); File(this, "keep.txt").writeText("k") }
        val root = File(dir, "root").apply { mkdirs() }
        Files.createSymbolicLink(File(root, "link").toPath(), outside.toPath())
        File(root, "sub").mkdirs(); File(root, "sub/f").writeText("abc")
        assertEquals(3L, treeSize(root))
        deleteTree(root)
        assertFalse(root.exists())
        assertTrue(File(outside, "keep.txt").exists())
    }

    // ---- 4.8 hardening ----

    @Test fun refusesWritingThroughSymlinkParentThatEscapes() {
        val outside = Files.createTempDirectory("outside").toFile()
        try {
            // relative link climbing out of the root is never created
            val t1 = TarWriter().apply { symlink("evil", "../../../../" + outside.path.trimStart('/')); file("evil/pwned", "x") }
            val root1 = File(dir, "r1")
            try { TarExtractor(fs).extractAll(ByteArrayInputStream(t1.bytes()), root1) } catch (_: IOException) { }
            assertFalse(File(outside, "pwned").exists())
            // absolute link: kept, but interpreted inside the rootfs, so the file lands in root/<outside>/pwned
            val t2 = TarWriter().apply { symlink("abs", outside.path); file("abs/pwned", "y") }
            val root2 = File(dir, "r2")
            TarExtractor(fs).extractAll(ByteArrayInputStream(t2.bytes()), root2)
            assertFalse(File(outside, "pwned").exists())
            assertEquals("y", File(root2, outside.path.trimStart('/') + "/pwned").readText())
            assertTrue(Files.isSymbolicLink(File(root2, "abs").toPath()))
        } finally { outside.deleteRecursively() }
    }

    @Test fun ubuntuStyleAbsoluteAndRelativeLinksStillWork() {
        val t = TarWriter().apply {
            dir("usr/"); dir("usr/bin/"); symlink("bin", "usr/bin"); file("usr/bin/dash", "#!dash", 493)
            symlink("usr/bin/sh", "/bin/dash"); dir("etc/"); dir("etc/alternatives/")
            symlink("etc/alternatives/awk", "/usr/bin/dash"); symlink("usr/bin/awk", "/etc/alternatives/awk")
            file("bin/true", "t", 493) // written through the relative bin → usr/bin link
            hardlink("usr/bin/dash2", "usr/bin/dash")
        }
        val ex = TarExtractor(fs)
        ex.extractAll(ByteArrayInputStream(t.bytes()), dir)
        assertEquals("t", File(dir, "usr/bin/true").readText())
        assertEquals("/bin/dash", Files.readSymbolicLink(File(dir, "usr/bin/sh").toPath()).toString())
        assertEquals("#!dash", File(dir, "usr/bin/dash2").readText())
        assertEquals(0, ex.skippedLinks)
        assertEquals(File(dir, "usr/bin"), TarExtractor.resolveInside(dir, "bin"))
        assertEquals(File(dir, "usr/bin"), TarExtractor.resolveInside(dir, "etc/alternatives/awk/..").let { it })
    }

    @Test fun linkEscapeRules() {
        assertFalse(TarExtractor.linkEscapes("usr/bin/sh", "/bin/dash"))
        assertFalse(TarExtractor.linkEscapes("usr/lib/x", "../../lib/y"))
        assertTrue(TarExtractor.linkEscapes("usr/lib/x", "../../../etc"))
        assertTrue(TarExtractor.linkEscapes("a", "../b"))
        assertTrue(TarExtractor.linkEscapes("a", ""))
        assertEquals(null, TarExtractor.resolveInside(dir, "../x"))
    }

    @Test fun dotDotAndCapsRefused() {
        try { TarExtractor(fs).extractAll(ByteArrayInputStream(TarWriter().apply { file("a/../../x", "x") }.bytes()), dir); fail() } catch (_: IOException) { }
        val many = TarWriter().apply { for (i in 0 until 5) file("f$i", "x") }
        try { TarExtractor(fs, maxEntries = 3).extractAll(ByteArrayInputStream(many.bytes()), File(dir, "m")); fail() } catch (e: IOException) { assertTrue(e.message!!.contains("entries")) }
        val big = TarWriter().apply { file("a", "12345"); file("b", "12345") }
        try { TarExtractor(fs, maxBytes = 8).extractAll(ByteArrayInputStream(big.bytes()), File(dir, "b")); fail() } catch (e: IOException) { assertTrue(e.message!!.contains("larger")) }
    }
}
