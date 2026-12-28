# Nova (نوا) — the Armanx owl

Nova is Armanx's character: an independent, capable owl agent that remembers its user and
learns their taste. Name and concept approved by Arman on 2026-12-28.

## States

| State | Meaning | Artwork |
|---|---|---|
| `IDLE` | waiting / greeting | `res/drawable-nodpi/nova_idle.webp` |
| `THINKING` | model is reasoning / searching | `nova_thinking.webp` |
| `WORKING` | tools, terminal, building | `nova_working.webp` |
| `SUCCESS` | job finished | `nova_success.webp` |
| `ERROR` | confused, needs the user's guidance | `nova_error.webp` |
| `SLEEPING` | offline / resting / night | `nova_sleeping.webp` |

Code: `ui/Nova.kt` — `NovaState` (artwork + spoken description per state), `novaStateFor`
(face from the run status) and `NovaView` (gentle bob while awake, still when sleeping or when
system animations are off; circular clip as chat avatar, rounded corners as the large greeting,
so the artwork's light backdrop does not glare on the dark theme).
Screens switch state only; they never reference artwork directly.

## Wired so far

- Empty chat greets with Nova (`IDLE`, rounded clip) instead of the old `ill_chat_empty` illustration.
- Nova is the agent avatar beside assistant messages in chat (online + offline, shared
  `ChatAdapter`; first row of a run, grouping unchanged), replacing the old launcher-logo avatar.
  Her face follows the run: `THINKING` while the live turn thinks/streams, `WORKING` while a tool
  runs (typing indicator and live work card included), `SUCCESS` on the finished latest answer,
  `ERROR` on a failed turn and beside error cards, `IDLE` in history.

## Next steps (not in this change)

1. `SLEEPING` when the server/model is stopped (offline chat header / empty state).
2. Transparent-background artwork per state (current crops keep the concept-sheet backdrop;
   the circular/rounded clip hides the square meanwhile).
3. Nova in onboarding and as the notification / home-screen presence.
