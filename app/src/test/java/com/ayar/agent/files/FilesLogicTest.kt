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
import java.nio.file.Files

/** 2.4: path safety and file operations of the file manager, on real temp folders. */
class PathGuardTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun names() {
        assertNull(PathGuard.checkName("app.kt"))
        assertNull(PathGuard.checkName("پروژهٔ من"))
        assertEquals(PathGuard.NameProblem.EMPTY, PathGuard.checkName("  "))
        assertEquals(PathGuard.NameProblem.DOT, PathGuard.checkName(".."))
        assertEquals(PathGuard.NameProblem.SLASH, PathGuard.checkName("a/b"))
        assertEquals(PathGuard.NameProblem.CONTROL, PathGuard.checkName("a\u0000b"))
        assertEquals(PathGuard.NameProblem.TOO_LONG, PathGuard.checkName("ب".repeat(130))) // 260 bytes
        assertEquals(PathGuard.NameProblem.RESERVED, PathGuard.checkName(".l2s.x0001"))
    }

    @Test fun resolveStaysInside() {
        val root = tmp.newFolder("root")
        File(root, "a/b").mkdirs()
        assertEquals(File(root, "a/b"), PathGuard.resolve(root, "a/b"))
        assertEquals(root, PathGuard.resolve(root, ""))
        assertNull(PathGuard.resolve(root, "../etc"))
        assertNull(PathGuard.resolve(root, "a/../../x"))
        assertNotNull(PathGuard.resolve(root, "a/new/file.txt")) // may not exist yet
    }

    @Test fun symlinkCannotEscape() {
        val root = tmp.newFolder("root")
        val outside = tmp.newFolder("outside")
        Files.createSymbolicLink(File(root, "evil").toPath(), outside.toPath())
        assertNull(PathGuard.resolve(root, "evil"))
        assertNull(PathGuard.resolve(root, "evil/secret.txt"))
        assertFalse(PathGuard.isInside(root, File(root, "evil")))
        // a link pointing inside is fine
        File(root, "real").mkdirs()
        Files.createSymbolicLink(File(root, "ok").toPath(), File(root, "real").toPath())
        assertNotNull(PathGuard.resolve(root, "ok"))
    }

    @Test fun normalizeAndRelative() {
        assertEquals("/a/c", PathGuard.normalize("/a/b/../c/."))
        assertNull(PathGuard.normalize("/../x"))
        val root = File("/r/root")
        assertEquals("x/y", PathGuard.relative(root, File("/r/root/x/y")))
        assertEquals("", PathGuard.relative(root, root))
        assertNull(PathGuard.relative(root, File("/r/rootless")))
        assertFalse(PathGuard.isInsideLexically(root, File("/r/root2/a")))
    }

    @Test fun breadcrumbs() {
        assertEquals(listOf("Armanx" to "", "Projects" to "Projects", "app" to "Projects/app"),
            PathGuard.breadcrumbs("Armanx", "Projects/app"))
        assertEquals(listOf("Root" to ""), PathGuard.breadcrumbs("Root", ""))
    }

    @Test fun freeNames() {
        val taken = setOf("a.txt", "a (2).txt", "dir")
        assertEquals("a (3).txt", PathGuard.freeName("a.txt") { it in taken })
        assertEquals("dir (2)", PathGuard.freeName("dir") { it in taken })
        assertEquals(".env (2)", PathGuard.freeName(".env") { it == ".env" })
        assertEquals("b.txt", PathGuard.freeName("b.txt") { it in taken })
    }

    @Test fun rootGuestPaths() {
        val r = FsRoot(FsRoot.SHARED, File("/sdcard/Download/Armanx"), "/root/armanx")
        assertEquals("/root/armanx/Projects/app", r.guestOf(File("/sdcard/Download/Armanx/Projects/app")))
        assertEquals("/root/armanx", r.guestOf(File("/sdcard/Download/Armanx")))
        assertNull(r.guestOf(File("/sdcard/DCIM")))
        assertNull(FsRoot(FsRoot.SHARED, File("/x"), null).guestOf(File("/x/y")))
    }
}

class FileOpsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun tree(): File {
        val root = tmp.newFolder("root")
        File(root, "src").mkdirs()
        File(root, "src/Main.kt").writeText("fun main() {}\n")
        File(root, "src/util2.kt").writeText("x")
        File(root, "src/util10.kt").writeText("xyz")
        File(root, "README.md").writeText("# hi\n")
        File(root, ".hidden").writeText("h")
        File(root, ".l2s.README.md0001").writeText("proot")
        return root
    }

    @Test fun listHidesHiddenAndProotFiles() {
        val root = tree()
        val names = FileOps.list(root, showHidden = false).map { it.name }.toSet()
        assertEquals(setOf("src", "README.md"), names)
        val all = FileOps.list(root, showHidden = true).map { it.name }.toSet()
        assertTrue(".hidden" in all)
        assertFalse(".l2s.README.md0001" in all)
    }

    @Test fun sortFoldersFirstNatural() {
        val root = tree()
        val src = FileOps.sort(FileOps.list(File(root, "src"), false), SortBy.NAME, false).map { it.name }
        assertEquals(listOf("Main.kt", "util2.kt", "util10.kt"), src)
        val top = FileOps.sort(FileOps.list(root, false), SortBy.NAME, true).map { it.name }
        assertEquals("src", top.first()) // folders first even descending
        val bySize = FileOps.sort(FileOps.list(File(root, "src"), false), SortBy.SIZE, true).map { it.name }
        assertEquals("Main.kt", bySize.first())
        assertTrue(FileOps.naturalCompare("file2", "file10") < 0)
        assertTrue(FileOps.naturalCompare("B", "a") > 0)
        assertEquals(0, FileOps.naturalCompare("Abc", "abc"))
    }

    @Test fun createRenameDelete() {
        val root = tree()
        val d = FileOps.mkdir(root, root, "نو")
        assertTrue(d.isDirectory)
        val f = FileOps.createFile(root, d, "a.txt")
        assertTrue(f.isFile)
        try { FileOps.createFile(root, d, "a.txt"); fail() } catch (e: FileOpException) { assertEquals(FileOpException.Kind.EXISTS, e.kind) }
        try { FileOps.mkdir(root, root, "../x"); fail() } catch (e: FileOpException) { assertEquals(FileOpException.Kind.BAD_NAME, e.kind) }
        val g = FileOps.rename(root, f, "b.txt")
        assertTrue(g.isFile); assertFalse(f.exists())
        try { FileOps.rename(root, g, "../../b"); fail() } catch (e: FileOpException) { assertEquals(FileOpException.Kind.BAD_NAME, e.kind) }
        assertEquals(2, FileOps.delete(root, d))
        assertFalse(d.exists())
        try { FileOps.delete(root, root); fail() } catch (e: FileOpException) { assertEquals(FileOpException.Kind.OUTSIDE_ROOT, e.kind) }
        try { FileOps.delete(root, tmp.root); fail() } catch (e: FileOpException) { assertEquals(FileOpException.Kind.OUTSIDE_ROOT, e.kind) }
    }

    @Test fun deleteNeverFollowsLinks() {
        val root = tree()
        val outside = tmp.newFolder("keep")
        File(outside, "precious.txt").writeText("!")
        Files.createSymbolicLink(File(root, "link").toPath(), outside.toPath())
        FileOps.delete(root, File(root, "link"))
        assertFalse(File(root, "link").exists())
        assertTrue(File(outside, "precious.txt").isFile)
    }

    @Test fun copyAndMove() {
        val root = tree()
        val other = tmp.newFolder("other") // a second root (Download/Armanx ↔ Linux)
        val copy = FileOps.copy(root, File(root, "src"), other, other)
        assertEquals("fun main() {}\n", File(copy, "Main.kt").readText())
        val copy2 = FileOps.copy(root, File(root, "src"), other, other)
        assertEquals("src (2)", copy2.name)
        try { FileOps.copy(root, File(root, "src"), root, File(root, "src")); fail() } catch (e: FileOpException) {
            assertEquals(FileOpException.Kind.INTO_ITSELF, e.kind)
        }
        val moved = FileOps.move(root, File(root, "README.md"), other, other)
        assertTrue(moved.isFile); assertFalse(File(root, "README.md").exists())
        try { FileOps.copy(root, File(root, "src"), other, tmp.root); fail() } catch (e: FileOpException) {
            assertEquals(FileOpException.Kind.OUTSIDE_ROOT, e.kind)
        }
        try { FileOps.copy(root, File(root, "nope"), other, other); fail() } catch (e: FileOpException) {
            assertEquals(FileOpException.Kind.NOT_FOUND, e.kind)
        }
    }

    @Test fun copyKeepsLinksAsLinks() {
        val root = tree()
        Files.createSymbolicLink(File(root, "src/ln").toPath(), File("/etc/hostname").toPath())
        val other = tmp.newFolder("o")
        val c = FileOps.copy(root, File(root, "src"), other, other)
        assertTrue(FileOps.isLink(File(c, "ln")))
    }

    @Test fun cancelStops() {
        val root = tree()
        try { FileOps.delete(root, File(root, "src")) { true }; fail() } catch (e: FileOpException) {
            assertEquals(FileOpException.Kind.CANCELLED, e.kind)
        }
        assertTrue(File(root, "src").exists())
    }

    @Test fun searchByName() {
        val root = tree()
        File(root, "node_modules/util").mkdirs()
        val hits = FileOps.search(root, "UTIL").map { it.first }
        assertEquals(listOf("src/util10.kt", "src/util2.kt"), hits.sorted())
        assertTrue(FileOps.search(root, "  ").isEmpty())
        assertEquals(1, FileOps.search(root, "kt", limit = 1).size)
    }
}

class FileKindsTest {
    @Test fun kinds() {
        assertEquals(FileKind.APK, FileKinds.kind("app-release.apk"))
        assertEquals(FileKind.CODE, FileKinds.kind("Main.KT"))
        assertEquals(FileKind.TEXT, FileKinds.kind("notes.md"))
        assertEquals(FileKind.TEXT, FileKinds.kind("Makefile"))
        assertEquals(FileKind.TEXT, FileKinds.kind(".gitignore"))
        assertEquals(FileKind.IMAGE, FileKinds.kind("a.webp"))
        assertEquals(FileKind.OTHER, FileKinds.kind("blob.bin"))
        assertEquals("application/vnd.android.package-archive", FileKinds.mime("x.apk"))
        assertEquals("text/plain", FileKinds.mime("a.kt"))
    }

    @Test fun textSniffing() {
        assertTrue(FileKinds.looksLikeText("سلام دنیا\nhello".toByteArray()))
        assertFalse(FileKinds.looksLikeText(byteArrayOf(0x50, 0x4b, 0x03, 0x04, 0, 0)))
        assertFalse(FileKinds.looksLikeText(byteArrayOf(0xC3.toByte(), 0x28, 0x41, 0x42, 0x43))) // invalid UTF-8
        val cut = "سلام".toByteArray()
        assertTrue(FileKinds.looksLikeText(cut, cut.size - 1)) // a sequence cut by the window
        assertTrue(FileKinds.looksLikeText(ByteArray(0)))
    }

    @Test fun largeFileGuard() {
        assertEquals(EditorLimits.Decision.EDIT, EditorLimits.decide(10_000, true))
        assertEquals(EditorLimits.Decision.READ_ONLY, EditorLimits.decide(2L * 1024 * 1024, true))
        assertEquals(EditorLimits.Decision.TOO_LARGE, EditorLimits.decide(5L * 1024 * 1024, true))
        assertEquals(EditorLimits.Decision.BINARY, EditorLimits.decide(10, false))
    }
}

class GuestMapTest {
    private val rootfs = File("/data/app/files/linux/rootfs")
    private val shared = File("/storage/emulated/0/Download/Armanx")

    @Test fun mapsLinuxPathsToPhonePaths() {
        assertEquals(File(rootfs, "root/projects/app"), GuestMap.hostFor("/root/projects/app", rootfs, shared))
        assertEquals(File(shared, "Projects/web"), GuestMap.hostFor("/root/projects/shared/web", rootfs, shared))
        assertEquals(File(shared, "APKs"), GuestMap.hostFor("/root/armanx/APKs", rootfs, shared))
        assertEquals(shared, GuestMap.hostFor("/root/armanx", rootfs, shared))
        // without the shared folder the bind points are plain rootfs folders
        assertEquals(File(rootfs, "root/projects/shared/web"), GuestMap.hostFor("/root/projects/shared/web", rootfs, null))
        assertNull(GuestMap.hostFor("/../etc", rootfs, shared))
    }

    @Test fun projectFolderForAFile() {
        assertEquals("/root/projects/app", GuestMap.projectDirFor("/root/projects/app/src/Main.kt", false))
        assertEquals("/root/projects/shared/web", GuestMap.projectDirFor("/root/projects/shared/web/index.html", false))
        assertEquals("/root/projects/shared/web", GuestMap.projectDirFor("/root/armanx/Projects/web/a.js", false))
        assertEquals("/root/armanx/Tasks", GuestMap.projectDirFor("/root/armanx/Tasks/r.md", false))
        assertEquals("/root/projects/app", GuestMap.projectDirFor("/root/projects/app", true))
        assertEquals("/root/projects", GuestMap.projectDirFor("/root/projects/notes.txt", false))
    }
}

class DisplayNameTest {
    @Test fun persianNamesKeepTheirExtensionAtTheEnd() {
        assertEquals("یادداشت\u200E.md", FileKinds.displayName("یادداشت.md"))
        assertEquals("notes.md", FileKinds.displayName("notes.md"))
        assertEquals("پوشه", FileKinds.displayName("پوشه"))
        assertEquals(".env", FileKinds.displayName(".env"))
        assertEquals("سلام.", FileKinds.displayName("سلام."))
    }
}
