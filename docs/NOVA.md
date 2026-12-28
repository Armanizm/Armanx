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

Code: `ui/Nova.kt` — `NovaState` (artwork asset + spoken description per state) and `NovaView`
(gentle bob while awake, still when sleeping or when system animations are off).
Screens switch state only; they never reference artwork directly.

pushes UTF-8 text. Replace with `drawable-nodpi` WebP files when a normal git push is available.

## Wired so far

- Empty online chat greets with Nova (`IDLE`) instead of the old `ill_chat_empty` illustration.

## Next steps (not in this change)

1. Drive `THINKING`/`WORKING` from the real agent status in chat (online + offline),
   `SUCCESS`/`ERROR` on run end, `SLEEPING` when the server/model is stopped.
2. Transparent-background artwork per state (current crops keep the concept-sheet backdrop).
3. Nova in onboarding and as the notification / home-screen presence.
