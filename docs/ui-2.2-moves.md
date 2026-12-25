# Armanx 2.2 — what moved where (simpler UI)

Nothing was removed; every 2.1 feature is still reachable.

## Main menu (chats list, ⋮)
| 2.1 | 2.2 |
|---|---|
| Refresh | Pull the list down (swipe-to-refresh, as before) |
| Built-in server | ⋮ › ابزارها › لینوکس داخلی |
| Terminal | ⋮ › ابزارها › ترمینال |
| Automation | ⋮ › ابزارها › کارهای زمان‌دار |
| Built APKs | ⋮ › ابزارها › اپ‌های ساخته‌شده |
| APK build tools | ⋮ › ابزارها › ساخت اپ اندروید |
| App settings | ⋮ › تنظیمات |
| Connection settings | ⋮ › ابزارها › اتصال به سرور خودم (external mode) · تنظیمات › پیشرفته › محل اجرای عامل |
| Language (English/فارسی) | تنظیمات › زبان برنامه |
| — (new) | ⋮ › ابزارها › مدل آفلاین / گفتگوی آفلاین |

## Chat screen
| 2.1 | 2.2 |
|---|---|
| Chips: model, agent, stop, new, compact, undo, files, copy, share, commands | Visible: model, stop (while working), new chat, «⋯ بیشتر» |
| Agent chip | ⋯ بیشتر › حالت عامل |
| Compact / Undo / Files / Copy answer / Share / Commands | ⋯ بیشتر |
| ⋮ Changes, Help, Refresh | ⋯ بیشتر (Files = changes, Help, Refresh) |
| ⋮ New chat | «＋ گفتگوی تازه» chip |
| ⋮ Rename, Chats, Settings | ⋮ (unchanged) |
| — (new) | ⋯ بیشتر › گفتگوی آفلاین (when a model is downloaded); notice in chat when auto-fallback resends a message |

## Settings
Visible: theme, chat text size, app language, notifications, «اجرای کارها بدون پرسیدن» (auto-approve), Offline model, Tools.
Under «پیشرفته»: where the agent runs (built-in / own server) + connection screen, auto-connect, start automatically,
keep working with the screen off (wake lock), shared /sdcard/Armanx folder, hard-link emulation (link2symlink),
voice-input language, download sources and proxy (rootfs, npm, apt, proxy, SDK, Gradle, GitHub, Maven, Hugging Face),
storage size + free up space, background permission (battery).

## Built-in Linux (was «سرور داخلی»)
Visible: status, one button (روشن کردن ↔ خاموش کردن), battery permission card while it is missing.
Under «پیشرفته»: restart, update OpenCode, log (copy/clear), start over from scratch (reset).
Removed shortcut buttons to Toolchain / APKs / Terminal / Automation / Settings (all in «ابزارها»).

## Android app build tools (was «نصب ابزار ساخت APK»)
Visible: one-sentence intro, state, sizes, one button (نصب / ادامه); step checklist only while installing or after an error.
Under «پیشرفته»: the technical component list, first-build note, repair, uninstall, download sources, sources note.

## Built apps (APKs)
Install is the big button; Share and Copy path are under «⋯». The list refreshes whenever the screen opens (no Refresh button).

## Scheduled tasks (was «اتوماسیون»)
One primary «＋ وظیفهٔ جدید»; each task shows Run now + «⋯» (Edit, History, Delete); tapping a task opens Edit.

## Own server (Connection screen)
The "how to start a server" and help cards moved under «پیشرفته».

## First run
Step 1 «شروع» (built-in Linux, nothing to choose; «سرور OpenCode خودم را دارم» as a small link; download sources under
«پیشرفته») → step 2 install progress → step 3 «آماده است» + «رفتن به گفتگو».

## Look
Calmer indigo accent, no outlines on cards, chips, search box and composer; section titles in muted grey; consistent 20dp
screen padding; a single «پیشرفته ▾» row per screen.
