Raw PTY output used only by the 2.4 screenshot renders (ScreensTest.terminal_dark), fed into Termux's emulator
because Robolectric cannot open a PTY. Captured in the aarch64 build sandbox with Python's `pty` at 54×48 (the size the
terminal view gets in the render), TERM=xterm-256color:
- ls.bin: `bash --norc -i` with an Ubuntu-style PS1, then `ls -la --color=auto`, `git status -sb`, a coloured echo,
  in a demo project folder; the sandbox user name was replaced with "root" (proot shows root).
- htop.bin: Debian's htop 3.4.1 (arm64) `htop -p <pids>` limited to four demo processes, after two refreshes.
