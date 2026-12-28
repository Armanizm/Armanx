# Nova (نوا) — the owl

Nova is the app itself since 5.4 (formerly Armanx, originally Ayar): an independent, capable owl agent that remembers its user and learns their taste. Name and concept approved by Arman on 2026-12-28.

## States

| State | Meaning | Artwork |
|---|---|---|
| `IDLE` | waiting / greeting | `res/drawable-nodpi/nova_idle.webp` |
| `THINKING` | model is reasoning / searching | `nova_thinking.webp` |
| `WORKING` | tools, terminal, building | `nova_working.webp` |
| `SUCCESS` | job finished | `nova_success.webp` |
| `ERROR` | confused, needs the user's guidance | `nova_error.webp` |
| `SLEEPING` | offline / resting / night | `nova_sleeping.webp` |
| `LISTENING` | voice mode is listening | `nova_listening.webp` |
| `SPEAKING` | voice mode is speaking the answer | `nova_speaking.webp` |

Code: `ui/Nova.kt` — `NovaState` (artwork + spoken description per state), `novaStateFor`
(face from the run status) and `NovaView` (gentle bob only in the live thinking/working states,
still otherwise and when system animations are off; circular clip in the header, rounded corners
as the large greeting, so the artwork's light backdrop does not glare on the dark theme).
Screens switch state only; they never reference artwork directly.

## Wired so far

- Empty chat greets with Nova (`IDLE`, rounded clip) instead of the old `ill_chat_empty` illustration.
- 5.1: Nova lives at the top centre of the chat header — between the «چت»/«پروژه‌ها» tabs in the
  main chat (online + offline, `MainTabs.nova`), in the header row of any other chat
  (`ChatHeader.nova`) — and no longer beside assistant messages (Arman's request, like Muse's
  avatar). Her face follows the real status: `THINKING` while the live turn thinks/streams,
  `WORKING` while a tool/agent run runs, `SUCCESS` on the finished latest answer, `ERROR` on a
  failed turn or a server that never came up, `SLEEPING` while the built-in server / offline
  model is stopped or still waking, `IDLE` otherwise.

- 5.2: header Nova is as big as the bar can hold — 72dp centred over the tabs in the main chat
  (gear at the edge, tabs stretched to both sides, Nova overlaying a Nova-sized gap), 56dp in
  other chats' header row.

## Next steps (not in this change)

1. Nova in the empty offline chat greeting too (today only the online empty chat greets with her).
2. Transparent-background artwork per state (current crops keep the concept-sheet backdrop;
   the circular/rounded clip hides the square meanwhile).
3. Nova in onboarding and as the notification / home-screen presence.

- 5.7: living avatar — new soft-3D artwork (sheet v2) as base64 assets in `assets/nova2`,
  an animation per state (blink/breathe, sway, bounce, celebrate, shake, sleep drift,
  listening pulse, speaking bob), tap reaction, and Nova's face in the voice screen.
  Details: `docs/5.7-notes.md`.
