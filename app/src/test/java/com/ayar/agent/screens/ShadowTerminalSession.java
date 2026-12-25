package com.ayar.agent.screens;

import com.ayar.agent.term.TermManager;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;

import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;

import java.lang.reflect.Field;
import java.util.ArrayDeque;

/**
 * 2.4 screenshot renders only: Robolectric cannot open a PTY (libtermux.so is an Android binary), so a terminal tab's
 * emulator is fed bytes captured from real programs (bash + ls --color, htop) in the build sandbox. Everything after
 * the PTY (Termux's real emulator, view, renderer and the Armanx terminal screen) runs unchanged.
 */
@Implements(TerminalSession.class)
public class ShadowTerminalSession {
    /** Captured output for the next sessions that start, in order. */
    public static final ArrayDeque<byte[]> DEMO = new ArrayDeque<>();
    public static int lastColumns, lastRows;

    @RealObject private TerminalSession real;
    /** This session's captured output, replayed after a resize (as a program redraws on SIGWINCH). */
    private byte[] demo;

    private static void set(Object o, String name, Object v) throws Exception {
        Field f = TerminalSession.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(o, v);
    }

    @Implementation
    public void initializeEmulator(int columns, int rows) throws Exception {
        lastColumns = columns; lastRows = rows;
        TerminalEmulator e = new TerminalEmulator(real, columns, rows, TermManager.SCROLLBACK, TermManager.INSTANCE.getClient());
        set(real, "mEmulator", e);
        set(real, "mShellPid", 4242);
        if (demo == null) demo = DEMO.poll();
        if (demo != null) e.append(demo, demo.length);
    }

    @Implementation
    public void updateSize(int columns, int rows) throws Exception {
        TerminalEmulator e = real.getEmulator();
        if (e == null || e.mColumns != columns || e.mRows != rows) initializeEmulator(columns, rows);
    }

    @Implementation
    public void write(byte[] data, int offset, int count) { }

    @Implementation
    public void finishIfRunning() { }
}
