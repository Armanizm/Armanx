# Armanx 2.4.1 — offline model stabilization

User report (Poco X6 Pro, HyperOS / Android 14, 2.4): the offline model "gets stuck" and is confused even on simple answers.

## Root causes found
1. **Default model was Qwen2.5-Coder 1.5B, which cannot answer Persian.** Reproduced in the sandbox with the exact 2.4
   request: «سلام، پایتخت ایران کجاست؟» → «سلام، پایتخت ایران کجاست. آن به سمت شمالی بود.»; "why is the sky blue" in Persian →
   word salad. English/code answers were fine. Same request to Qwen3-4B-Instruct-2507 → «پایتخت ایران **تهران** است.» This is
   model capability, not a template bug: `--jinja` was already on and both paths already used `/v1/chat/completions` with roles.
2. **Stop (■) did not stop.** The HTTP call was cancelled in `job.invokeOnCompletion`, which only fires after the job
   *completes*, and the job could not complete while blocked in the read → the button did nothing until the model finished
   (up to 2 048 tokens ≈ minutes on a phone). Also the read timeout was 10 minutes with no message.
3. **Sampling:** only `temperature 0.3` was sent; everything else was llama.cpp's generic default (top_k 40, top_p 0.95,
   min_p 0.05, repeat penalty off). OpenCode requests got no model-specific sampling at all. Low temperature with no repeat
   penalty is the classic recipe for small models looping.
4. **Coder models were registered in OpenCode with `tool_call: true`**: they receive the tool list, print the tool JSON as
   text (seen in the 2.2 sandbox run) and then re-try → looks "stuck/confused".
5. **History was the last 12 turns regardless of length**; long code answers could overflow 8K context.
6. **Idle auto-stop could fire mid agent-run**: `/slots` times out while llama-server reads a long prompt; a timeout was read
   as "unknown" (not busy). Now a timeout counts as busy.
7. Wrong model could be used: `ensureRunning()` kept whatever model was already running even if another was picked.
8. Streaming re-rendered Markdown of the whole answer on every token (UI lag on long answers).

## Changes
- `LocalLlm`: `Sampling` per model (Qwen2.5-Coder: 0.7/0.8/20/min_p 0/rep 1.05; Qwen3-4B-2507: 0.7/0.8/20/min_p 0, rep 1.05),
  passed both in the chat request and as llama-server defaults (`--temp --top-p --top-k --min-p --repeat-penalty
  --repeat-last-n 128`), so OpenCode gets them too. `--jinja` kept (model's own template); no mlock, mmap default.
- `chatRequest()` builds the exact body: system + fitted history, `max_tokens 1024`, sampling, `cache_prompt`, safety stops
  `<|im_end|> <|endoftext|> <|im_start|>`. `fitHistory()` keeps the newest turns that fit ctx − answer − system (Persian
  counted denser), max 16 turns, never starts with an assistant turn, cuts a single huge message from the front.
- `LoopGuard`: stops the stream when the tail repeats (3× for chunks ≥ 40 chars, 4× for 12–39, or the same line 4×) and
  trims back to one copy, with a Persian note.
- Offline chat: real Stop (cancels the HTTP call directly), live "reading question… N s" counter, timeouts with Persian
  messages (no first word in 3 min / stalled 1 min / 6 min total), "server stopped (RAM?)" message, failed turns removed
  from history, render throttled to ~8/s, starts the model picked on the model screen.
- Catalog: **Qwen3-4B-Instruct-2507 is the recommended default**; Coder 1.5B is the "fast/light" pick (UI says its Persian is
  weak). Coder 1.5B/3B/7B are chat-only: `tool_call: false` and a new no-tools OpenCode agent `armanx-offline-chat` with a short
  prompt; a one-time notice in chat says so and points to Qwen3 4B. The offline fallback prefers an installed tool-capable model.
- Prompts include "answer in the user's language (Persian if they write Persian), briefly". Honest weaker-than-online note on
  the offline-model screen; model sheet shows "chat only" for Coder models.
- Threads unchanged: 4 (A715 performance cores of the Dimensity 8300), capped to the core count.

## Sandbox verification (llama.cpp b13435 ubuntu-arm64, 2 vCPU, model files on a network FS)
Bodies dumped by `LocalLlmTest.dumpForSandbox` from `LocalLlm.chatRequest`, server command from `serverCommand` (threads 2).
See the 2.4.1 report for answers and timings. Not measured on the phone.

| Model | Prompt | Answer (2.4.1 request) | first token / total | gen t/s |
|---|---|---|---|---|
| Qwen3-4B | سلام، پایتخت ایران کجاست؟ | «سلام! پایتخت ایران **تهران** است.» | 1.0 s / 3.3 s (warm) | 8.8 |
| Qwen3-4B | 17*23 | «17 × 23 = 391» | 1.1 s / 5.7 s | 2.4 (cold mmap) |
| Qwen3-4B | factorial in Python (fa) | correct loop-based function + Persian explanation | 2.1 s / 37.5 s | 5.6 |
| Qwen3-4B | why is the sky blue (fa) | coherent Persian (Rayleigh-style, minor factual slip) | 4.6 s / 48 s | 4.4 |
| Qwen3-4B | 3-turn Persian chat about Tehran | «جمعیت تهران حدود ۸٫۵ میلیون نفر است» | 4.9 s / 10.8 s | 6.2 |
| Qwen3-4B | tool request «hello.txt بساز…» with write/bash tools | real `tool_calls`: write {filePath: hello.txt, content: سلام} | 19.5 s | — |
| Coder 1.5B | 17*23 / factorial | correct, fluent English | 0.3–0.6 s | 19–21 |
| Coder 1.5B | Persian questions | no loop, but Persian answers are nonsense (model limit) | 0.5–1.6 s | 20–21 |

No loops and every answer ended with `finish_reason: stop`. Sandbox speeds are pessimistic for the 4B (2 vCPU, weights
mmapped from a network filesystem; a warm run earlier with the file in RAM gave ~9 t/s generation, ~19 t/s prompt).
