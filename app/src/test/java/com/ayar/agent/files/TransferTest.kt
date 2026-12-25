package com.ayar.agent.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** 2.7: bulk copy / move with conflicts and progress, zip / unzip and the zip-slip guard, restricted folders. */
class TransferTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(dir: File, rel: String, text: String): File = File(dir, rel).apply { parentFile.mkdirs(); writeText(text) }
    private val never: (String, Boolean) -> Transfer.Answer = { n, _ -> fail("unexpected conflict on $n"); throw IllegalStateException() }

    @Test fun conflictNaming() {
        val d = tmp.newFolder("d")
        assertEquals("a.txt", Transfer.freeName(d, "a.txt"))
        file(d, "a.txt", "1")
        assertEquals("a (2).txt", Transfer.freeName(d, "a.txt"))
        file(d, "a (2).txt", "2")
        assertEquals("a (3).txt", Transfer.freeName(d, "a.txt"))
        File(d, "folder").mkdirs()
        assertEquals("folder (2)", Transfer.freeName(d, "folder"))
        assertEquals(".bashrc (2)", PathGuard.freeName(".bashrc") { it == ".bashrc" })
        assertEquals("archive.tar (2).gz", PathGuard.freeName("archive.tar.gz") { it == "archive.tar.gz" })
    }

    @Test fun copyBetweenRootsWithProgress() {
        val a = tmp.newFolder("a"); val b = tmp.newFolder("b")
        file(a, "p/x.txt", "hello"); file(a, "p/sub/y.kt", "fun main() {}"); file(a, "z.bin", "0123456789")
        val seen = ArrayList<Transfer.Progress>()
        val r = Transfer.run(listOf(File(a, "p"), File(a, "z.bin")), a, b, b, move = false, ask = never, progress = { seen += it })
        assertEquals("hello", File(b, "p/x.txt").readText())
        assertEquals("fun main() {}", File(b, "p/sub/y.kt").readText())
        assertEquals("0123456789", File(b, "z.bin").readText())
        assertTrue(File(a, "p/x.txt").exists()) // copy keeps the source
        assertEquals(2, r.outputs.size)
        val last = seen.last()
        assertEquals(3, last.filesTotal); assertEquals(3, last.filesDone)
        assertEquals(5L + 13 + 10, last.bytesTotal); assertEquals(last.bytesTotal, last.bytesDone)
        assertFalse(b.listFiles()!!.any { it.name.startsWith(".armanx-part-") })
    }

    @Test fun moveRenamesAndRemovesSource() {
        val a = tmp.newFolder("a"); val b = tmp.newFolder("b")
        file(a, "dir/f.txt", "x")
        Transfer.run(listOf(File(a, "dir")), a, b, b, move = true, ask = never)
        assertTrue(File(b, "dir/f.txt").isFile)
        assertFalse(File(a, "dir").exists())
    }

    @Test fun copyIntoSameFolderKeepsBoth() {
        val a = tmp.newFolder("a")
        file(a, "n.txt", "1")
        Transfer.run(listOf(File(a, "n.txt")), a, a, a, move = false, ask = never)
        assertEquals("1", File(a, "n (2).txt").readText())
        // moving into the folder it is already in does nothing
        val r = Transfer.run(listOf(File(a, "n.txt")), a, a, a, move = true, ask = never)
        assertEquals(1, r.skipped)
        assertTrue(File(a, "n.txt").isFile)
    }

    @Test fun conflictReplaceKeepSkipAndApplyToAll() {
        val a = tmp.newFolder("a"); val b = tmp.newFolder("b")
        file(a, "1.txt", "new1"); file(a, "2.txt", "new2"); file(a, "3.txt", "new3")
        file(b, "1.txt", "old1"); file(b, "2.txt", "old2"); file(b, "3.txt", "old3")
        val answers = ArrayDeque(listOf(Transfer.Answer(Transfer.Choice.REPLACE), Transfer.Answer(Transfer.Choice.SKIP, applyToAll = true)))
        var asked = 0
        val r = Transfer.run(listOf("1.txt", "2.txt", "3.txt").map { File(a, it) }, a, b, b, move = false,
            ask = { _, _ -> asked++; answers.removeFirst() })
        assertEquals(2, asked) // the third conflict reused «skip (for all)»
        assertEquals("new1", File(b, "1.txt").readText())
        assertEquals("old2", File(b, "2.txt").readText())
        assertEquals("old3", File(b, "3.txt").readText())
        assertEquals(2, r.skipped)

        Transfer.run(listOf(File(a, "2.txt")), a, b, b, move = false, ask = { _, _ -> Transfer.Answer(Transfer.Choice.KEEP_BOTH) })
        assertEquals("new2", File(b, "2 (2).txt").readText())
        assertEquals("old2", File(b, "2.txt").readText())
    }

    @Test fun folderConflictMerges() {
        val a = tmp.newFolder("a"); val b = tmp.newFolder("b")
        file(a, "p/new.txt", "n"); file(a, "p/same.txt", "src")
        file(b, "p/keep.txt", "k"); file(b, "p/same.txt", "dst")
        val asked = ArrayList<Pair<String, Boolean>>()
        Transfer.run(listOf(File(a, "p")), a, b, b, move = true, ask = { n, d ->
            asked += n to d
            if (d) Transfer.Answer(Transfer.Choice.REPLACE) else Transfer.Answer(Transfer.Choice.REPLACE)
        })
        assertEquals(listOf("p" to true, "same.txt" to false), asked)
        assertEquals("k", File(b, "p/keep.txt").readText())
        assertEquals("n", File(b, "p/new.txt").readText())
        assertEquals("src", File(b, "p/same.txt").readText())
        assertFalse(File(a, "p").exists())
    }

    @Test fun cancelStops() {
        val a = tmp.newFolder("a"); val b = tmp.newFolder("b")
        file(a, "big.bin", "x".repeat(400_000))
        try {
            Transfer.run(listOf(File(a, "big.bin")), a, b, b, move = false, ask = never, cancelled = { true })
            fail("should cancel")
        } catch (e: FileOpException) {
            assertEquals(FileOpException.Kind.CANCELLED, e.kind)
        }
        assertFalse(File(b, "big.bin").exists())
    }

    @Test fun guards() {
        val a = tmp.newFolder("a"); val b = tmp.newFolder("b")
        file(a, "p/q/f.txt", "x")
        try { Transfer.run(listOf(File(a, "p")), a, a, File(a, "p/q"), move = false, ask = never); fail() }
        catch (e: FileOpException) { assertEquals(FileOpException.Kind.INTO_ITSELF, e.kind) }
        try { Transfer.run(listOf(File(b, "nope")), a, b, b, move = false, ask = never); fail() }
        catch (e: FileOpException) { assertEquals(FileOpException.Kind.OUTSIDE_ROOT, e.kind) }
        try { Transfer.run(listOf(a), a, b, b, move = false, ask = never); fail() } // the root itself
        catch (e: FileOpException) { assertEquals(FileOpException.Kind.OUTSIDE_ROOT, e.kind) }
    }

    @Test fun measureCounts() {
        val a = tmp.newFolder("a")
        file(a, "1.txt", "abc"); file(a, "d/2.txt", "de")
        val t = Transfer.measure(listOf(a))
        assertEquals(2, t.files); assertEquals(2, t.dirs); assertEquals(5L, t.bytes)
    }

    // ---------------------------------------------------------------- zip

    @Test fun zipSlipGuard() {
        val d = tmp.newFolder("out")
        assertNotNull(Transfer.safeEntry(d, "a/b.txt"))
        assertEquals(File(d, "a/b.txt"), Transfer.safeEntry(d, "./a/b.txt"))
        assertNull(Transfer.safeEntry(d, "../evil.txt"))
        assertNull(Transfer.safeEntry(d, "a/../../evil.txt"))
        assertNull(Transfer.safeEntry(d, "/etc/passwd"))
        assertNull(Transfer.safeEntry(d, "..\\..\\evil.txt"))
        assertNull(Transfer.safeEntry(d, "C:/Windows/x"))
        assertNull(Transfer.safeEntry(d, "a/\u0000b"))
        assertNull(Transfer.safeEntry(d, ""))
        assertNull(Transfer.safeEntry(d, "./"))
    }

    private fun zipWith(f: File, vararg entries: Pair<String, String>) {
        ZipOutputStream(FileOutputStream(f)).use { zo ->
            for ((n, t) in entries) { zo.putNextEntry(ZipEntry(n)); zo.write(t.toByteArray()); zo.closeEntry() }
        }
    }

    @Test fun unzipRefusesSlipAndWritesNothing() {
        val z = File(tmp.root, "evil.zip")
        zipWith(z, "ok.txt" to "fine", "../../escaped.txt" to "bad")
        val out = File(tmp.root, "x/out")
        try { Transfer.unzip(z, out); fail("zip-slip not detected") } catch (e: Transfer.ZipSlipException) {
            assertEquals("../../escaped.txt", e.entry)
        }
        assertFalse(File(tmp.root, "escaped.txt").exists())
        assertFalse(File(out, "ok.txt").exists()) // validated before anything is written
    }

    @Test fun zipAndUnzipRoundTrip() {
        val a = tmp.newFolder("a")
        file(a, "proj/src/Main.kt", "fun main() = println(\"سلام\")"); file(a, "proj/README.md", "# hi"); file(a, "note.txt", "n")
        val z = File(a, "out.zip")
        val n = Transfer.zip(listOf(File(a, "proj"), File(a, "note.txt")), z)
        assertEquals(3, n)
        ZipFile(z).use { zf -> assertNotNull(zf.getEntry("proj/src/Main.kt")); assertNotNull(zf.getEntry("note.txt")) }
        val out = File(a, "x")
        assertEquals(3, Transfer.unzip(z, out))
        assertEquals("fun main() = println(\"سلام\")", File(out, "proj/src/Main.kt").readText())
        // extracting again: conflicts asked, «keep both» by default
        Transfer.unzip(z, out)
        assertTrue(File(out, "note (2).txt").isFile)
    }

    @Test fun restrictedAndroidFolders() {
        val vol = tmp.newFolder("emulated0")
        assertTrue(PathGuard.isRestricted(vol, File(vol, "Android/data")))
        assertTrue(PathGuard.isRestricted(vol, File(vol, "Android/obb/com.game/main.obb")))
        assertFalse(PathGuard.isRestricted(vol, File(vol, "Android")))
        assertFalse(PathGuard.isRestricted(vol, File(vol, "Android/media")))
        assertFalse(PathGuard.isRestricted(vol, File(vol, "Download/data")))
        val phone = FsRoot(FsRoot.PHONE, vol, null)
        assertTrue(phone.isVolume)
        assertTrue(phone.restricted(File(vol, "Android/data/x")))
        assertFalse(FsRoot(FsRoot.SHARED, vol, null).restricted(File(vol, "Android/data/x")))
        assertTrue(FsRoot(FsRoot.VOLUME_PREFIX + "1234-ABCD", vol, null).isVolume)
    }
}
