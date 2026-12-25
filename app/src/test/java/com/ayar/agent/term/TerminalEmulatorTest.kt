package com.ayar.agent.term

import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TextStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.4: the vendored Termux emulator parses what real programs print (colours, cursor moves, clear, the alternate
 * screen vim/htop/less use, titles, scrollback) — checked on the JVM without a PTY.
 */
class TerminalEmulatorTest {
    private class Out : TerminalOutput() {
        val sent = StringBuilder()
        var title: String? = null
        override fun write(data: ByteArray, offset: Int, count: Int) { sent.append(String(data, offset, count, Charsets.UTF_8)) }
        override fun titleChanged(oldTitle: String?, newTitle: String?) { title = newTitle }
        override fun onCopyTextToClipboard(text: String?) = Unit
        override fun onPasteTextFromClipboard() = Unit
        override fun onBell() = Unit
        override fun onColorsChanged() = Unit
    }

    private object Client : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) = Unit
        override fun onTitleChanged(changedSession: TerminalSession) = Unit
        override fun onSessionFinished(finishedSession: TerminalSession) = Unit
        override fun onCopyTextToClipboard(session: TerminalSession, text: String?) = Unit
        override fun onPasteTextFromClipboard(session: TerminalSession?) = Unit
        override fun onBell(session: TerminalSession) = Unit
        override fun onColorsChanged(session: TerminalSession) = Unit
        override fun onTerminalCursorStateChange(state: Boolean) = Unit
        override fun getTerminalCursorStyle(): Int? = null
        override fun logError(tag: String?, message: String?) = Unit
        override fun logWarn(tag: String?, message: String?) = Unit
        override fun logInfo(tag: String?, message: String?) = Unit
        override fun logDebug(tag: String?, message: String?) = Unit
        override fun logVerbose(tag: String?, message: String?) = Unit
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) = Unit
        override fun logStackTrace(tag: String?, e: Exception?) = Unit
    }

    private val out = Out()
    private fun emu(cols: Int = 40, rows: Int = 10, history: Int = 100) = TerminalEmulator(out, cols, rows, history, Client)
    private fun TerminalEmulator.feed(s: String) { val b = s.toByteArray(Charsets.UTF_8); append(b, b.size) }
    private fun TerminalEmulator.line(row: Int) = screen.getSelectedText(0, row, mColumns, row).trimEnd()
    private val e = "\u001b"

    @Test fun plainTextAndNewlines() {
        val t = emu()
        t.feed("hello\r\nworld")
        assertEquals("hello", t.line(0))
        assertEquals("world", t.line(1))
        assertEquals(1, t.cursorRow); assertEquals(5, t.cursorCol)
    }

    @Test fun sgrColoursLikeLsColor() {
        val t = emu()
        // what `ls --color` prints for a folder (bold blue) and an executable (bold green)
        t.feed("$e[0m$e[01;34mprojects$e[0m  $e[01;32mbuild.sh$e[0m  $e[38;5;208mx$e[0m $e[38;2;10;20;30my")
        val folder = t.screen.getStyleAt(0, 0)
        assertEquals(4, TextStyle.decodeForeColor(folder))
        assertTrue(TextStyle.decodeEffect(folder) and TextStyle.CHARACTER_ATTRIBUTE_BOLD != 0)
        assertEquals(2, TextStyle.decodeForeColor(t.screen.getStyleAt(0, 10)))
        assertEquals(208, TextStyle.decodeForeColor(t.screen.getStyleAt(0, 20))) // 256-colour
        assertEquals(0xFF0A141E.toInt(), TextStyle.decodeForeColor(t.screen.getStyleAt(0, 22))) // 24-bit
        assertEquals("projects  build.sh  x y", t.line(0))
    }

    @Test fun cursorMovesAndErase() {
        val t = emu()
        t.feed("abcdef$e[3D")
        assertEquals(3, t.cursorCol)
        t.feed("$e[K")
        assertEquals("abc", t.line(0))
        t.feed("$e[5;10HX")
        assertEquals(4, t.cursorRow)
        assertEquals("X", t.line(4).trim())
        assertEquals(9, t.line(4).indexOf('X'))
    }

    @Test fun clearScreen() {
        val t = emu()
        t.feed("one\r\ntwo\r\n$e[H$e[2J")
        assertEquals("", t.line(0)); assertEquals("", t.line(1))
        assertEquals(0, t.cursorRow); assertEquals(0, t.cursorCol)
    }

    @Test fun alternateScreenLikeVim() {
        val t = emu()
        t.feed("prompt$ ")
        t.feed("$e[?1049h$e[H$e[2J~\r\n~\r\n$e[1;1H\"notes.txt\" 2L")
        assertTrue(t.isAlternateBufferActive)
        assertEquals("\"notes.txt\" 2L", t.line(0))
        t.feed("$e[?1049l")
        assertFalse(t.isAlternateBufferActive)
        assertEquals("prompt$", t.line(0)) // the shell screen comes back untouched
    }

    @Test fun applicationCursorKeysModeForLessAndHtop() {
        val t = emu()
        assertFalse(t.isCursorKeysApplicationMode)
        t.feed("$e[?1h")
        assertTrue(t.isCursorKeysApplicationMode)
        assertEquals("${e}OA", ExtraKeys.bytes(ExtraKeys.Key.UP, cursorApp = t.isCursorKeysApplicationMode))
        t.feed("$e[?1l")
        assertFalse(t.isCursorKeysApplicationMode)
    }

    @Test fun titleFromOsc() {
        val t = emu()
        t.feed("$e]0;root@localhost: ~/projects\u0007")
        assertEquals("root@localhost: ~/projects", t.title)
        assertEquals("~/projects", TabRegistry.shortTitle(t.title))
    }

    @Test fun scrollbackKeepsOldLines() {
        val t = emu(rows = 5, history = 50)
        for (i in 1..30) t.feed("line $i\r\n")
        assertTrue(t.screen.activeTranscriptRows >= 25)
        assertEquals("line 1", t.screen.getSelectedText(0, -t.screen.activeTranscriptRows, t.mColumns, -t.screen.activeTranscriptRows).trimEnd())
    }

    @Test fun deviceStatusReportAnswersThroughTheOutput() {
        val t = emu()
        t.feed("$e[3;7H$e[6n") // programs ask where the cursor is
        assertEquals("$e[3;7R", out.sent.toString())
    }

    @Test fun bracketedPasteWrapsPastedText() {
        val t = emu()
        t.feed("$e[?2004h")
        t.paste("ls -la")
        assertEquals("$e[200~ls -la$e[201~", out.sent.toString())
    }

    @Test fun wideCharactersTakeTwoCells() {
        val t = emu()
        t.feed("中a")
        assertEquals(3, t.cursorCol)
    }

    @Test fun resizeReflows() {
        val t = emu(cols = 20, rows = 5)
        t.feed("0123456789ABCDEFGHIJKLMNOP")
        t.resize(30, 5)
        assertEquals("0123456789ABCDEFGHIJKLMNOP", t.line(0))
    }
}
