# Third-party code added in Armanx 2.4

## Termux terminal-emulator and terminal-view v0.118.1

- What: VT100/xterm terminal emulator (`com.termux.terminal`), its Android view (`com.termux.view`) and the small
  JNI helper `libtermux.so` that opens a PTY (`/dev/ptmx`, `grantpt`/`unlockpt`, `fork`, `setsid`, `execvp`).
- Source: https://github.com/termux/termux-app (tag v0.118.1), folders `terminal-emulator/` and `terminal-view/`.
- Binaries used: the AARs JitPack built from that tag, vendored in `app/libs/`:
  - `termux-terminal-emulator-v0.118.1.aar` SHA-256 `01694f2ef838e475c36da49104566845b9971cd44552700a04fd80ba2db81561`
  - `termux-terminal-view-v0.118.1.aar` SHA-256 `1f0e8992d35e18c2143316dcf09f858194aa6ed27b5acdc1316f4d51d8f2e889`
- License: Apache License 2.0 (the termux-app repository is GPLv3 except these two libraries, which come from
  Jack Palevich's Android-Terminal-Emulator and stay under Apache 2.0 — see the repository's LICENSE.md).
  Full text: `docs/licenses/Apache-2.0.txt`; shipped in the APK as `assets/licenses/termux-terminal-NOTICE.txt`.
- Not modified.

## 3.1
- Lucide icons (line icons, `res/drawable/ic_l_*.xml`, sources in `docs/icons-lucide/`) — ISC License, © Lucide Icons and Contributors: `docs/licenses/Lucide-ISC.txt` (also in the APK: `assets/licenses/lucide-ISC.txt`).
- Vazirmatn v33.003 Medium added (SIL OFL 1.1, same licence file `docs/fonts/OFL-Vazirmatn.txt`).
