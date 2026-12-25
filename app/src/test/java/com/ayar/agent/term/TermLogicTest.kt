package com.ayar.agent.term

import com.ayar.agent.runtime.ProotCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TermLogicTest {
    private val esc = "\u001b"

    @Test fun arrowsFollowCursorKeyMode() {
        assertEquals("$esc[A", ExtraKeys.bytes(ExtraKeys.Key.UP))
        assertEquals("${esc}OA", ExtraKeys.bytes(ExtraKeys.Key.UP, cursorApp = true)) // vim / less / htop
        assertEquals("$esc[D", ExtraKeys.bytes(ExtraKeys.Key.LEFT))
        assertEquals("${esc}OH", ExtraKeys.bytes(ExtraKeys.Key.HOME, cursorApp = true))
        assertEquals("$esc[F", ExtraKeys.bytes(ExtraKeys.Key.END))
    }

    @Test fun modifiedArrowsUseXtermParameters() {
        assertEquals("$esc[1;5C", ExtraKeys.bytes(ExtraKeys.Key.RIGHT, ctrl = true))
        assertEquals("$esc[1;3B", ExtraKeys.bytes(ExtraKeys.Key.DOWN, alt = true))
        assertEquals("$esc[1;7A", ExtraKeys.bytes(ExtraKeys.Key.UP, ctrl = true, alt = true, cursorApp = true))
        assertEquals("$esc[5~", ExtraKeys.bytes(ExtraKeys.Key.PGUP))
        assertEquals("$esc[6;5~", ExtraKeys.bytes(ExtraKeys.Key.PGDN, ctrl = true))
    }

    @Test fun escTabAndPrintables() {
        assertEquals(esc, ExtraKeys.bytes(ExtraKeys.Key.ESC))
        assertEquals("$esc$esc", ExtraKeys.bytes(ExtraKeys.Key.ESC, alt = true))
        assertEquals("\t", ExtraKeys.bytes(ExtraKeys.Key.TAB))
        assertEquals("|", ExtraKeys.bytes(ExtraKeys.Key.PIPE))
        assertEquals("~", ExtraKeys.bytes(ExtraKeys.Key.TILDE))
        assertEquals("${esc}/", ExtraKeys.bytes(ExtraKeys.Key.SLASH, alt = true))
        assertEquals("\u001f", ExtraKeys.bytes(ExtraKeys.Key.SLASH, ctrl = true))
        assertEquals("", ExtraKeys.bytes(ExtraKeys.Key.CTRL))
    }

    @Test fun ctrlLetters() {
        assertEquals("\u0003", ExtraKeys.printable('c', ctrl = true, alt = false)) // ^C
        assertEquals("\u0004", ExtraKeys.printable('D', ctrl = true, alt = false)) // ^D
        assertEquals("\u001a", ExtraKeys.printable('z', ctrl = true, alt = false))
        assertEquals("${esc}x", ExtraKeys.printable('x', ctrl = false, alt = true))
        assertEquals("\u0000", ExtraKeys.printable(' ', ctrl = true, alt = false))
    }

    @Test fun rowHasEveryRequestedKey() {
        val labels = ExtraKeys.ROW.map { it.label }
        for (k in listOf("ESC", "TAB", "CTRL", "ALT", "←", "→", "↑", "↓", "|", "/", "-", "~")) assertTrue(k, k in labels)
    }

    @Test fun oneShotAndLockedModifiers() {
        val m = ExtraKeys.Modifiers()
        assertFalse(m.consumeCtrl())
        m.tap(ExtraKeys.Key.CTRL)
        assertTrue(m.peekCtrl())
        assertTrue(m.consumeCtrl())
        assertFalse(m.consumeCtrl()) // one-shot cleared
        m.tap(ExtraKeys.Key.ALT); m.tap(ExtraKeys.Key.ALT) // double tap = lock
        assertEquals(ExtraKeys.Modifiers.State.LOCKED, m.alt)
        assertTrue(m.consumeAlt()); assertTrue(m.consumeAlt())
        m.tap(ExtraKeys.Key.ALT)
        assertEquals(ExtraKeys.Modifiers.State.OFF, m.alt)
        m.lock(ExtraKeys.Key.CTRL)
        assertEquals(ExtraKeys.Modifiers.State.LOCKED, m.ctrl)
        m.lock(ExtraKeys.Key.CTRL)
        assertEquals(ExtraKeys.Modifiers.State.OFF, m.ctrl)
    }

    @Test fun tabsNumberAndReuse() {
        val r = TabRegistry<String>(max = 3)
        val a = "a"; val b = "b"; val c = "c"
        assertEquals(1, r.add(a)!!.number)
        assertEquals(2, r.add(b)!!.number)
        assertEquals(1, r.current)
        assertEquals(3, r.add(c)!!.number)
        assertTrue(r.isFull)
        assertNull(r.add("d"))
        r.remove(b)
        assertEquals(1, r.current) // the tab that was current (c) moved left
        assertEquals(c, r.currentTab()!!.item)
        assertEquals(2, r.add("e")!!.number) // number 2 is free again
    }

    @Test fun removingCurrentSelectsLeftNeighbour() {
        val r = TabRegistry<String>()
        val a = "a"; val b = "b"; val c = "c"
        r.add(a); r.add(b); r.add(c)
        r.select(1)
        r.remove(b)
        assertEquals(a, r.currentTab()!!.item)
        r.remove(a)
        assertEquals(c, r.currentTab()!!.item)
        r.remove(c)
        assertEquals(-1, r.current)
        assertNull(r.currentTab())
        assertNull(r.remove("x"))
    }

    @Test fun tabLabels() {
        val r = TabRegistry<String>()
        val t = r.add("x")!!
        assertEquals("۱", r.label(t, null, persianDigits = true))
        assertEquals("1: ~/projects/app", r.label(t, "root@localhost: ~/projects/app", persianDigits = false))
        r.rename("x", "  build  ")
        assertEquals("۱: build", r.label(t, "htop", persianDigits = true))
        r.rename("x", " ")
        assertEquals("1: htop", r.label(t, "htop", persianDigits = false))
        assertEquals("…" + "a".repeat(17), TabRegistry.shortTitle("a".repeat(30)))
        assertEquals("۱۲۳", TabRegistry.toPersianDigits("123"))
    }

    @Test fun pinchSteps() {
        assertEquals(13 to 1f, TermFont.onScale(12, 1.2f))
        assertEquals(11 to 1f, TermFont.onScale(12, 0.8f))
        assertEquals(12 to 1.05f, TermFont.onScale(12, 1.05f))
        assertEquals(TermFont.MAX to 1f, TermFont.onScale(TermFont.MAX, 2f))
        assertEquals(TermFont.MIN to 1f, TermFont.onScale(TermFont.MIN, 0.5f))
    }

    @Test fun themesHaveAllColours() {
        for (night in listOf(true, false)) {
            val m = TermTheme.colors(night)
            for (i in 0..15) assertTrue(m.containsKey("color$i"))
            for (k in listOf("background", "foreground", "cursor")) assertTrue(m.getValue(k).matches(Regex("#[0-9A-F]{6}")))
        }
    }

    @Test fun terminalEnvironment() {
        val env = ProotCommand.guestEnv("UTC0", null, ProotCommand.TERMINAL_ENV)
        assertEquals("xterm-256color", env["TERM"])
        assertEquals("truecolor", env["COLORTERM"])
        assertEquals("C.UTF-8", env["LANG"])
    }
}
