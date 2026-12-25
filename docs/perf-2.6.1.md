# Armanx 2.6.1 — "online model got much slower" (investigation) + «پروژه‌های من»

## Findings (measured in the sandbox with the real OpenCode 1.19.6 linux-arm64 binary = npm `latest`, which the app installs)
Setup: the guest HOME the 2.6 app writes (opencode.json from `GuestSetup.opencodeConfig` + `LocalLlm.applyToConfig`, global
AGENTS.md with the Android section, `/root/projects/AGENTS.md` copy), `opencode serve`, and a fake OpenAI-compatible server
that logs every LLM request (scripts and logs: `/workspace/work/ayar-perf/`).

1. **Root cause (proven): «پیش‌فرض» (no model picked) runs on the phone's offline model once one is installed.**
   Since 2.2 the config has a `provider` block that only names `armanx-local`. OpenCode's `Provider.defaultModel()`
   (provider.ts, v1.4.0 and v1.19.6 alike) without `model`/recent picks the first provider *that is listed in
   `cfg.provider`* → the offline model. Sandbox: same prompt with no model →
   - with the 2.6 config (offline model installed): reply `armanx-local/qwen3-4b-instruct`; the title request **and** the
     chat request (17 168 chars system, 11 tools, 40 KB body) went to the local llama port;
   - without the block (2.1 config): reply `opencode/big-pickle` (online).
   On a phone that means a 4B model on CPU instead of an online model (minutes instead of seconds), or an error / start
   delay when llama is not running. Also hit scheduled tasks with no model. Chats with an explicitly picked online model
   were not affected by this.
   **Fix:** `OpenCodeApi.onlineDefault()` (V1: from the same `GET /config/providers` the model list already loads: the first
   non-`armanx-local` provider in the server's order and its `default` model = exactly what OpenCode chose before 2.2).
   ChatActivity (send, attachments, server commands) and AutomationRunner send it when no model is picked. Returns null
   (server decides, unchanged) when no offline provider exists. A picked model, the offline model and the fallback are unchanged.
2. **Duplicated instructions (proven, moderate):** `/root/projects/AGENTS.md` (copy of the Android section, written since
   2.1, re-written on every server start since 2.3.1) is read *in addition to* the global AGENTS.md whenever the chat folder
   is /root/projects or a project without git (OpenCode `findUp` up to worktree "/"). Measured system prompt (o200k tokens):
   4 107 with the copy vs 3 222 without (−885 tokens, −22 %; request body 39.9 KB → 36.7 KB). Git projects: 3 254, unaffected.
   **Fix:** the copy is no longer written; the old one is deleted on server start / toolchain install only if it is ours
   (starts with `# Android builds in this Linux`).
3. Not causes (checked): global AGENTS.md grew only +128 tokens since 2.1 (1 067 → 1 195 with toolchain); the offline
   agents (`armanx-offline*`) do not become the default agent (built-ins come first); `small_model`/title generation follow
   the session's provider (went local only through cause 1); llama autostart only when a local model is picked; chat
   render batching is 80 ms (not on the first-token path); HttpCore/AgentHub/V1 prompt path unchanged since 2.1 (one
   `prompt_async` POST, no reconnect per send); ReviewStore auto snapshot runs once per non-git project.
4. Not provable here: provider/network latency and OpenCode's own changes — the app installs npm `latest` (now 1.19.6);
   an OpenCode update on the phone changes prompt and behaviour independently of the app version.

## «پروژه‌های من» (ProjectsActivity)
Folders under /root/projects (skip shared, apk-out, dot folders) + server projects (skip "/" and the root), template icon from
`.armanx-template`, last change, the active one marked. Tap: set folder + reconnect, open its chats (new chat when none).
Long-press: open chats, «اجرای سریع» (templates with a quick run), open in Files, terminal there, copy path. «پروژهٔ جدید» on top.
Reachable from Sessions («📂 پروژه‌های من» chip under the folder line) and «ابزارها» (tile before «پروژهٔ جدید»).
Sessions `onStart` now refreshes the folder line and reconnects when the connection was made for another folder (quick run
sets the folder without reconnecting). Pure logic: `runtime/ProjectList.kt` (ProjectListTest).
