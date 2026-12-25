package com.ayar.agent.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 2.4 editor: undo/redo, find/replace, syntax colouring. */
class UndoStackTest {
    /** Simulates an editor: applies edits to a string and records them like the TextWatcher does. */
    private class Doc(var text: String = "") {
        val u = UndoStack()
        var clock = 0L
        fun type(at: Int, s: String, dt: Long = 100) { clock += dt; u.record(at, "", s, clock); text = text.substring(0, at) + s + text.substring(at) }
        fun del(at: Int, n: Int, dt: Long = 100) { clock += dt; val r = text.substring(at, at + n); u.record(at, r, "", clock); text = text.removeRange(at, at + n) }
        fun undo() { u.undo()?.let { text = UndoStack.apply(text, it) } }
        fun redo() { u.redo()?.let { text = UndoStack.apply(text, it) } }
    }

    @Test fun typingMergesIntoWords() {
        val d = Doc()
        "hello".forEachIndexed { i, c -> d.type(i, c.toString()) }
        assertEquals(1, d.u.undoDepth)
        d.undo()
        assertEquals("", d.text)
        d.redo()
        assertEquals("hello", d.text)
    }

    @Test fun pauseOrNewlineStartsNewStep() {
        val d = Doc()
        d.type(0, "ab")
        d.type(2, "cd", dt = 5000) // after a pause
        d.type(4, "\n")
        d.type(5, "x")
        assertEquals(4, d.u.undoDepth)
        d.undo(); assertEquals("abcd\n", d.text)
        d.undo(); assertEquals("abcd", d.text)
        d.undo(); assertEquals("ab", d.text)
    }

    @Test fun backspaceMergesAndRestores() {
        val d = Doc("hello world")
        d.u.seal()
        d.del(10, 1); d.del(9, 1); d.del(8, 1)
        assertEquals("hello wo", d.text)
        assertEquals(1, d.u.undoDepth)
        d.undo()
        assertEquals("hello world", d.text)
    }

    @Test fun replaceAndRedoChainPersian() {
        val d = Doc("سلام دنیا")
        d.clock += 5000
        d.u.record(5, "دنیا", "جهان", d.clock); d.text = "سلام جهان"
        d.undo(); assertEquals("سلام دنیا", d.text)
        d.redo(); assertEquals("سلام جهان", d.text)
        assertFalse(d.u.canRedo)
        d.undo(); d.type(0, "!", dt = 5000)
        assertFalse(d.u.canRedo) // a new edit clears redo
    }

    @Test fun sealBreaksMerging() {
        val d = Doc()
        d.type(0, "a"); d.u.seal(); d.type(1, "b")
        assertEquals(2, d.u.undoDepth)
    }

    @Test fun capsHistory() {
        val u = UndoStack(maxSteps = 5)
        for (i in 0 until 20) u.record(i, "", "\n", i * 10_000L)
        assertEquals(5, u.undoDepth)
        val big = UndoStack(maxChars = 100)
        for (i in 0 until 10) big.record(0, "", "x".repeat(40), i * 10_000L)
        assertTrue(big.undoDepth <= 3)
        assertNull(UndoStack().undo())
        u.record(0, "same", "same")
    }
}

class FindReplaceTest {
    private val text = "val a = 1\nval ab = 2\nVAL c = a + ab"

    @Test fun findAllOptions() {
        assertEquals(3, FindReplace.findAll(text, "val").size)
        assertEquals(2, FindReplace.findAll(text, "val", FindReplace.Options(matchCase = true)).size)
        assertEquals(2, FindReplace.findAll(text, "a", FindReplace.Options(matchCase = true, wholeWord = true)).size)
        assertEquals(listOf(4 until 5), FindReplace.findAll("val a = 1", "a", FindReplace.Options(wholeWord = true)))
        assertEquals(2, FindReplace.findAll(text, "\\d", FindReplace.Options(regex = true)).size)
        assertTrue(FindReplace.findAll(text, "(", FindReplace.Options(regex = true)).isEmpty()) // invalid regex
        assertEquals(1, FindReplace.findAll(text, "(").size + 1) // literal "(" not present but not an error
    }

    @Test fun nextPreviousWrap() {
        assertEquals(10 until 13, FindReplace.next(text, "val", 1))
        assertEquals(0 until 3, FindReplace.next(text, "val", text.length)) // wraps
        assertEquals(10 until 13, FindReplace.previous(text, "val", 21))
        assertEquals(21 until 24, FindReplace.previous(text, "val", 0)) // wraps to last
        assertNull(FindReplace.next(text, "zzz", 0))
    }

    @Test fun replaceAll() {
        assertEquals("let a = 1\nlet ab = 2\nlet c = a + ab" to 3, FindReplace.replaceAll(text, "val", "let"))
        val (r, n) = FindReplace.replaceAll("x=1, y=22", "(\\w)=(\\d+)", "$2:$1", FindReplace.Options(regex = true))
        assertEquals("1:x, 22:y", r); assertEquals(2, n)
        assertEquals("a\$b" to 1, FindReplace.replaceAll("a.b", ".", "\$", FindReplace.Options()))
        assertEquals("سلام جهان" to 1, FindReplace.replaceAll("سلام دنیا", "دنیا", "جهان"))
    }

    @Test fun replacementForOneMatch() {
        val o = FindReplace.Options(regex = true)
        assertEquals("[1]", FindReplace.replacementFor("v=1", 2 until 3, "(\\d)", "[$1]", o))
        assertEquals("[$1]", FindReplace.replacementFor("v=1", 2 until 3, "1", "[$1]", FindReplace.Options()))
    }

    @Test fun lineColumns() {
        assertEquals(1 to 1, FindReplace.lineCol(text, 0))
        assertEquals(2 to 5, FindReplace.lineCol(text, 14))
        assertEquals(10, FindReplace.lineStart(text, 2))
        assertEquals(0, FindReplace.lineStart(text, 0))
        assertEquals(text.length, FindReplace.lineStart(text, 99))
    }
}

class SyntaxTest {
    private fun kinds(src: String, file: String) = Syntax.tokenize(src, Syntax.langFor(file)).map { src.substring(it.start, it.end) to it.kind }

    @Test fun kotlin() {
        val t = kinds("@Composable fun main() { val s = \"hi\" // note\n  /* c */ return 42 }", "Main.kt")
        assertTrue(("@Composable" to Syntax.Kind.META) in t)
        assertTrue(("fun" to Syntax.Kind.KEYWORD) in t)
        assertTrue(("\"hi\"" to Syntax.Kind.STRING) in t)
        assertTrue(("// note" to Syntax.Kind.COMMENT) in t)
        assertTrue(("/* c */" to Syntax.Kind.COMMENT) in t)
        assertTrue(("42" to Syntax.Kind.NUMBER) in t)
        assertTrue(("return" to Syntax.Kind.KEYWORD) in t)
    }

    @Test fun pythonShellJson() {
        val py = kinds("def f():\n    '''doc'''\n    return None  # x", "a.py")
        assertTrue(("'''doc'''" to Syntax.Kind.STRING) in py)
        assertTrue(("# x" to Syntax.Kind.COMMENT) in py)
        val sh = kinds("echo \$HOME \${X} # c\nif [ -f a#b ]; then", "run.sh")
        assertTrue(("\$HOME" to Syntax.Kind.META) in sh)
        assertTrue(("\${X}" to Syntax.Kind.META) in sh)
        assertTrue(("# c" to Syntax.Kind.COMMENT) in sh)
        assertFalse(sh.any { it.first.startsWith("#b") }) // '#' inside a word is not a comment
        val js = kinds("{\"name\": \"x\", \"n\": 3, \"ok\": true}", "package.json")
        assertTrue(("\"name\"" to Syntax.Kind.KEY) in js)
        assertTrue(("\"x\"" to Syntax.Kind.STRING) in js)
        assertTrue(("true" to Syntax.Kind.KEYWORD) in js)
    }

    @Test fun markupAndMarkdown() {
        val x = kinds("<!-- c --><TextView android:id=\"@+id/t\" />", "layout.xml")
        assertTrue(("<!-- c -->" to Syntax.Kind.COMMENT) in x)
        assertTrue(("<TextView" to Syntax.Kind.TAG) in x)
        assertTrue(("android:id" to Syntax.Kind.ATTR) in x)
        assertTrue(("\"@+id/t\"" to Syntax.Kind.STRING) in x)
        val md = kinds("# عنوان\nمتن `code` ادامه\n```\nx\n```", "README.md")
        assertTrue(("# عنوان" to Syntax.Kind.HEADING) in md)
        assertTrue(("`code`" to Syntax.Kind.STRING) in md)
        assertTrue(("x" to Syntax.Kind.STRING) in md)
    }

    @Test fun unknownFilesArePlainAndScannerIsSafe() {
        assertEquals(Syntax.PLAIN, Syntax.langFor("data.bin"))
        assertTrue(Syntax.tokenize("anything", Syntax.PLAIN).isEmpty())
        assertEquals("Shell", Syntax.langFor("Makefile").let { if (it.name == "Make") "Shell" else it.name })
        // unterminated constructs end at the text end, never past it
        for (src in listOf("\"open", "/* open", "'''open", "<a href=\"x", "\${")) {
            for (f in listOf("a.kt", "a.py", "a.xml", "a.sh")) Syntax.tokenize(src, Syntax.langFor(f)).forEach {
                assertTrue(it.start in 0..src.length && it.end in it.start..src.length)
            }
        }
    }
}

class TextDiffTest {
    @Test fun myersMinimalScript() {
        val d = TextDiff.diff(listOf("a", "b", "c", "d"), listOf("a", "x", "c", "d", "e"))
        assertEquals(TextDiff.Stats(2, 1), TextDiff.stats(d))
        assertEquals(listOf("a", "c", "d"), d.filter { it.op == TextDiff.Op.SAME }.map { it.text })
        assertTrue(TextDiff.diff(emptyList(), emptyList()).isEmpty())
        assertEquals(3, TextDiff.diff(emptyList(), listOf("1", "2", "3")).count { it.op == TextDiff.Op.ADD })
    }

    private fun lcs(a: List<String>, b: List<String>): Int {
        val dp = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed())
            dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        return dp[0][0]
    }

    @Test fun fuzzAgainstLcs() {
        val r = java.util.Random(24)
        repeat(5000) {
            val a = List(r.nextInt(10)) { "abc"[r.nextInt(3)].toString() }
            val b = List(r.nextInt(10)) { "abc"[r.nextInt(3)].toString() }
            val d = TextDiff.diff(a, b)
            assertEquals(a, d.filter { it.op != TextDiff.Op.ADD }.map { it.text })
            assertEquals(b, d.filter { it.op != TextDiff.Op.DEL }.map { it.text })
            assertEquals("$a → $b", lcs(a, b), d.count { it.op == TextDiff.Op.SAME })
        }
    }

    @Test fun oneLineBecomesTwo() {
        // the 2.4 screenshot case that broke the unbounded textbook search (stepped past the end of the old file)
        val d = TextDiff.diff(listOf("x", "        notes.add(text)", "y"), listOf("x", "        if (text.isBlank()) return", "        notes.add(text.trim())", "y"))
        assertEquals(TextDiff.Stats(2, 1), TextDiff.stats(d))
    }

    @Test fun unifiedFormat() {
        val old = (1..20).joinToString("\n") { "line $it" } + "\n"
        val new = old.replace("line 5\n", "line five\n").replace("line 18\n", "")
        val u = TextDiff.unified("a/f.txt", "b/f.txt", old, new)
        assertTrue(u.startsWith("--- a/f.txt\n+++ b/f.txt\n@@ -2,7 +2,7 @@\n"))
        assertTrue(u.contains("\n-line 5\n+line five\n"))
        assertTrue(u.contains("@@ -15,6 +15,5 @@"))
        assertTrue(u.contains("\n-line 18\n"))
        assertEquals(TextDiff.Stats(1, 2), TextDiff.countPatch(u))
        assertEquals("", TextDiff.unified("a", "b", old, old))
    }

    @Test fun nearbyChangesShareAHunk() {
        val old = (1..10).joinToString("\n") + "\n"
        val new = old.replace("3\n", "three\n").replace("6\n", "six\n")
        val u = TextDiff.unified("a", "b", old, new)
        assertEquals(1, u.lines().count { it.startsWith("@@") })
    }

    @Test fun newAndDeletedFiles() {
        val u = TextDiff.unified("/dev/null", "b/n.txt", "", "x\ny\n")
        assertTrue(u.contains("@@ -0,0 +1,2 @@"))
        val d = TextDiff.unified("a/n.txt", "/dev/null", "x\n", "")
        assertTrue(d.contains("@@ -1,1 +0,0 @@"))
    }
}

class SnapshotsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun project(): File {
        val p = tmp.newFolder("app")
        File(p, "src").mkdirs()
        File(p, "src/Main.kt").writeText("fun main() {\n    println(\"hi\")\n}\n")
        File(p, "notes.md").writeText("# یادداشت\n")
        File(p, "build").mkdirs(); File(p, "build/out.txt").writeText("generated")
        File(p, "logo.png").writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0, 0, 1))
        return p
    }

    @Test fun detectsAgentChangesAndReverts() {
        val p = project()
        val s = Snapshots(tmp.newFolder("store"))
        assertFalse(s.exists(p))
        assertEquals(2, s.take(p)) // two text files; build/ skipped, png recorded only
        Thread.sleep(20)
        File(p, "src/Main.kt").writeText("fun main() {\n    println(\"سلام\")\n}\n")
        File(p, "notes.md").delete()
        File(p, "src/New.kt").writeText("class New\n")
        File(p, "build/out.txt").writeText("changed but skipped")
        val ch = s.changes(p).associateBy { it.path }
        assertEquals(setOf("src/Main.kt", "notes.md", "src/New.kt"), ch.keys)
        assertEquals(ChangedFile.Status.MODIFIED, ch.getValue("src/Main.kt").status)
        assertEquals(1, ch.getValue("src/Main.kt").additions)
        assertEquals(ChangedFile.Status.DELETED, ch.getValue("notes.md").status)
        assertEquals(ChangedFile.Status.ADDED, ch.getValue("src/New.kt").status)

        assertTrue(s.revert(p, "src/Main.kt"))
        assertTrue(File(p, "src/Main.kt").readText().contains("\"hi\""))
        assertTrue(s.revert(p, "notes.md"))
        assertEquals("# یادداشت\n", File(p, "notes.md").readText())
        assertTrue(s.revert(p, "src/New.kt"))
        assertFalse(File(p, "src/New.kt").exists())
        assertTrue(s.changes(p).isEmpty())
    }

    @Test fun acceptMakesTheChangeTheBaseline() {
        val p = project()
        val s = Snapshots(tmp.newFolder("store"))
        s.take(p)
        File(p, "notes.md").writeText("# changed\n")
        File(p, "extra.txt").writeText("x")
        s.accept(p, "notes.md"); s.accept(p, "extra.txt")
        assertTrue(s.changes(p).isEmpty())
        File(p, "extra.txt").delete()
        s.accept(p, "extra.txt")
        assertTrue(s.changes(p).isEmpty())
    }

    @Test fun binaryFilesAreReportedButNotRevertible() {
        val p = project()
        val s = Snapshots(tmp.newFolder("store"))
        s.take(p)
        Thread.sleep(20)
        File(p, "logo.png").writeBytes(byteArrayOf(1, 2, 3, 0))
        val c = s.changes(p).single()
        assertEquals("logo.png", c.path)
        assertFalse(c.revertible)
        assertFalse(s.revert(p, "logo.png"))
    }

    @Test fun oddFileNamesRoundTrip() {
        val p = tmp.newFolder("p")
        File(p, "tab\there.txt").writeText("a")
        val s = Snapshots(tmp.newFolder("store"))
        s.take(p)
        assertTrue(s.manifest(p).containsKey("tab\there.txt"))
        assertTrue(s.changes(p).isEmpty())
        s.drop(p)
        assertFalse(s.exists(p))
    }
}

class GitReviewTest {
    @Test fun parsesPorcelainZ() {
        val out = listOf(" M src/Main.kt", "?? new file.txt", "A  added.kt", "AM both.kt", " D gone.txt", "R  b.kt", "a.kt", "M  staged-only.kt", "")
        val e = GitReview.parseStatus(out)
        assertEquals(listOf("src/Main.kt", "new file.txt", "added.kt", "both.kt", "gone.txt", "b.kt", "staged-only.kt"), e.map { it.path })
        assertEquals("a.kt", e.first { it.path == "b.kt" }.origPath)
        val pending = e.filter { it.pending }.map { it.path }
        assertEquals(listOf("src/Main.kt", "new file.txt", "both.kt", "gone.txt"), pending)
        assertEquals(ChangedFile.Status.UNTRACKED, e[1].status())
        assertEquals(ChangedFile.Status.DELETED, e[4].status())
        assertEquals(ChangedFile.Status.MODIFIED, e[0].status())
    }

    @Test fun commandsQuoteSafely() {
        val dir = "/root/projects/it's"
        assertEquals("git -c safe.directory='*' -c core.quotepath=off -C '/root/projects/it'\\''s' add -A -- 'a b.kt'",
            GitReview.acceptCommand(dir, "a b.kt"))
        val untracked = GitReview.Entry("x;rm -rf /.txt", '?', '?')
        assertEquals("rm -f -- '/root/projects/it'\\''s/x;rm -rf /.txt'", GitReview.revertCommand(dir, untracked))
        assertTrue(GitReview.revertCommand(dir, GitReview.Entry("a.kt", ' ', 'M')).endsWith(" checkout -- 'a.kt'"))
        assertTrue(GitReview.statusCommand(dir).contains("--porcelain=v1 -z -uall"))
    }

    @Test fun splitsCombinedDiff() {
        val out = listOf(
            "diff --git a/src/A.kt b/src/A.kt", "index 1..2 100644", "--- a/src/A.kt", "+++ b/src/A.kt", "@@ -1 +1 @@", "-a", "+b",
            "diff --git a/B.md b/B.md", "--- a/B.md", "+++ b/B.md", "@@ -1,0 +2 @@", "+new",
        )
        val m = GitReview.splitDiff(out)
        assertEquals(setOf("src/A.kt", "B.md"), m.keys)
        assertEquals(TextDiff.Stats(1, 1), TextDiff.countPatch(m.getValue("src/A.kt")))
        assertEquals(TextDiff.Stats(1, 0), TextDiff.countPatch(m.getValue("B.md")))
    }
}
