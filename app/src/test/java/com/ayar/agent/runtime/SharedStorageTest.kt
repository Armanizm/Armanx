package com.ayar.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId

class SharedStorageTest {
    private val sd = File("/storage/emulated/0")

    private fun tmp(): File = Files.createTempDirectory("armanx-mig").toFile()
    private fun File.put(rel: String, text: String): File = File(this, rel).apply { parentFile.mkdirs(); writeText(text) }

    @Test fun defaultIsDownloadArmanx() {
        assertEquals("/storage/emulated/0/Download/Armanx", SharedLayout.defaultRoot(sd).path)
        assertEquals("/storage/emulated/0/Download/Armanx", SharedLayout.resolveRoot("", sd).path)
        assertEquals("/storage/emulated/0/Download/Armanx", SharedLayout.resolveRoot(null, sd).path)
        assertEquals("Download/Armanx", SharedLayout.displayPath(SharedLayout.defaultRoot(sd), sd))
        assertEquals("primary:Download/Armanx", SharedLayout.documentId(SharedLayout.defaultRoot(sd), sd))
        assertNull(SharedLayout.documentId(File("/data/x"), sd))
    }

    @Test fun guestPaths() {
        assertEquals("/root/projects/shared", SharedLayout.GUEST_PROJECTS)
        assertEquals("/root/armanx/APKs", SharedLayout.GUEST_APKS)
        assertEquals("/root/armanx/Tasks", SharedLayout.GUEST_TASKS)
        assertEquals(listOf("Projects", "APKs", "Tasks"), SharedLayout.SUBFOLDERS)
    }

    @Test fun customPathValidation() {
        assertNull(SharedLayout.validateCustom("/storage/emulated/0/Documents/Armanx", sd))
        assertNull(SharedLayout.validateCustom("/storage/emulated/0/Download/کار من/", sd))
        assertEquals(SharedLayout.PathError.NOT_ABSOLUTE, SharedLayout.validateCustom("Download/Armanx", sd))
        assertEquals(SharedLayout.PathError.STORAGE_ROOT, SharedLayout.validateCustom("/storage/emulated/0/", sd))
        assertEquals(SharedLayout.PathError.OUTSIDE_STORAGE, SharedLayout.validateCustom("/data/data/x", sd))
        assertEquals(SharedLayout.PathError.OUTSIDE_STORAGE, SharedLayout.validateCustom("/storage/emulated/01/x", sd))
        assertEquals(SharedLayout.PathError.APP_PRIVATE, SharedLayout.validateCustom("/storage/emulated/0/Android/data/x", sd))
        assertEquals(SharedLayout.PathError.BAD_CHARS, SharedLayout.validateCustom("/storage/emulated/0/a/../../etc", sd))
        assertEquals(SharedLayout.PathError.BAD_CHARS, SharedLayout.validateCustom("/storage/emulated/0/a:b", sd))
        // invalid custom path falls back to the default
        assertEquals(SharedLayout.defaultRoot(sd).path, SharedLayout.resolveRoot("/data/x", sd).path)
        assertEquals("/storage/emulated/0/Documents/A", SharedLayout.resolveRoot(" /storage/emulated/0//Documents/A/ ", sd).path)
    }

    @Test fun legacySourcesSkipEmptyAndTarget() {
        val root = tmp()
        File(root, "Ayar").mkdirs() // empty: nothing to move
        root.put("Armanx/notes/a.txt", "x")
        val newRoot = SharedLayout.defaultRoot(root)
        assertEquals(listOf(File(root, "Armanx")), SharedLayout.legacySources(root, newRoot))
        // a custom path pointing at the old folder itself is not "legacy"
        assertTrue(SharedLayout.legacySources(root, File(root, "Armanx")).isEmpty())
        assertTrue(SharedLayout.legacySources(root, File(root, "Armanx/sub")).isEmpty())
        root.deleteRecursively()
    }

    @Test fun targetMapping() {
        val r = File("/n")
        assertEquals("/n/APKs", SharedLayout.targetFor("apk", true, r).path)
        assertEquals("/n/APKs", SharedLayout.targetFor("APK", true, r).path)
        assertEquals("/n/Projects/apk", SharedLayout.targetFor("apk", false, r).path)
        assertEquals("/n/Projects/myapp", SharedLayout.targetFor("myapp", true, r).path)
    }

    @Test fun migrationCopiesVerifiesAndRemovesOld() {
        val root = tmp()
        val old = File(root, "Armanx")
        old.put("myapp/src/Main.kt", "fun main() {}")
        old.put("myapp/README.md", "hi")
        old.put("apk/notes-1.0-debug.apk", "PK-apk-bytes")
        old.put("loose.txt", "loose")
        val ayar = File(root, "Ayar"); ayar.put("old-project/x.py", "print(1)")
        val newRoot = SharedLayout.defaultRoot(root)
        val r = SharedMigration.migrate(SharedLayout.legacySources(root, newRoot), newRoot)
        assertTrue(r.failed.toString(), r.clean)
        assertEquals(5, r.copied)
        assertEquals("fun main() {}", File(newRoot, "Projects/myapp/src/Main.kt").readText())
        assertEquals("PK-apk-bytes", File(newRoot, "APKs/notes-1.0-debug.apk").readText())
        assertEquals("loose", File(newRoot, "Projects/loose.txt").readText())
        assertEquals("print(1)", File(newRoot, "Projects/old-project/x.py").readText())
        assertTrue(File(newRoot, "Tasks").isDirectory)
        assertFalse(old.exists()); assertFalse(ayar.exists())
        assertEquals(2, r.removedSources.size)
        root.deleteRecursively()
    }

    @Test fun migrationNeverOverwritesAndIsRerunnable() {
        val root = tmp()
        val newRoot = SharedLayout.defaultRoot(root)
        newRoot.put("Projects/p/same.txt", "same")
        newRoot.put("Projects/p/conflict.txt", "NEW version")
        val old = File(root, "Armanx")
        old.put("p/same.txt", "same")
        old.put("p/conflict.txt", "old version")
        val r = SharedMigration.migrate(listOf(old), newRoot)
        assertEquals(1, r.alreadyThere); assertEquals(1, r.copied)
        assertEquals("NEW version", File(newRoot, "Projects/p/conflict.txt").readText())
        assertEquals("old version", File(newRoot, "Projects/p/conflict-from-Armanx.txt").readText())
        assertEquals(1, r.renamed.size)
        assertFalse(old.exists())
        // running again with nothing left is harmless
        assertEquals(0, SharedMigration.migrate(SharedLayout.legacySources(root, newRoot), newRoot).files)
        root.deleteRecursively()
    }

    @Test fun migrationKeepsWhatItCouldNotVerify() {
        val root = tmp()
        val newRoot = SharedLayout.defaultRoot(root)
        val old = File(root, "Armanx")
        old.put("p/ok.txt", "ok")
        val target = old.put("p/real.txt", "r")
        Files.createSymbolicLink(File(old, "p/link.txt").toPath(), target.toPath())
        val r = SharedMigration.migrate(listOf(old), newRoot)
        assertEquals(1, r.failed.size) // the symlink
        assertTrue(r.keptSources.contains(old.path))
        assertTrue(File(old, "p/link.txt").let { Files.isSymbolicLink(it.toPath()) })
        assertFalse(File(old, "p/ok.txt").exists()) // verified copy → removed
        assertEquals("ok", File(newRoot, "Projects/p/ok.txt").readText())
        root.deleteRecursively()
    }

    @Test fun dryRunDeletesNothing() {
        val root = tmp()
        val old = File(root, "Ayar"); old.put("a/b.txt", "b")
        val r = SharedMigration.migrate(listOf(old), SharedLayout.defaultRoot(root), deleteSources = false)
        assertEquals(1, r.copied)
        assertTrue(File(old, "a/b.txt").isFile)
        root.deleteRecursively()
    }

    @Test fun uniqueNames() {
        val d = tmp()
        val f = d.put("x.apk", "1")
        assertEquals("x-from-Ayar.apk", SharedMigration.uniqueName(f, "Ayar").name)
        d.put("x-from-Ayar.apk", "2")
        assertEquals("x-from-Ayar-2.apk", SharedMigration.uniqueName(f, "Ayar").name)
        assertEquals("Makefile-from-Ayar", SharedMigration.uniqueName(File(d, "Makefile"), "Ayar").name)
        d.deleteRecursively()
    }

    @Test fun migrationReportRoundTrip() {
        val r = SharedMigration.Result(copied = 3, alreadyThere = 1, keptSources = listOf("/sdcard/Ayar"), bytes = 10)
        val p = StorageMigrator.parse(StorageMigrator.report(r))!!
        assertEquals(4, p.files); assertEquals(10L, p.bytes); assertEquals(listOf("/sdcard/Ayar"), p.kept)
        assertNull(StorageMigrator.parse(""))
        assertNotNull(StorageMigrator.parse("0|0|"))
        assertTrue(StorageMigrator.parse("0|0|")!!.kept.isEmpty())
    }

    @Test fun taskReports() {
        assertEquals("گزارش روزانه", TaskReports.folderName("  گزارش   روزانه ", "t1"))
        assertEquals("a_b_c", TaskReports.folderName("a/b:c", "t1"))
        assertEquals("task-t1", TaskReports.folderName("///", "t1"))
        assertEquals("task-abc", TaskReports.folderName("   ", "a-b-c"))
        assertEquals("2025-12-18_17-37-05.md", TaskReports.fileName(1_766_079_425_000L, ZoneId.of("UTC")))
        val md = TaskReports.render("Daily", "check deps", "SUCCEEDED", 0, 65_000, "ses_1", "all good", ZoneId.of("UTC"))
        assertTrue(md.startsWith("# Daily"))
        assertTrue(md.contains("- Duration: 65 s"))
        assertTrue(md.contains("## Result\n\nall good"))
    }

    @Test fun agentsGuideNamesNewFolders() {
        val g = GuestSetup.agentsMd(false)
        assertTrue(g.contains("Download/Armanx/Projects"))
        assertTrue(g.contains("/root/armanx/APKs"))
        assertTrue(g.contains("/root/armanx/Tasks"))
    }
}
