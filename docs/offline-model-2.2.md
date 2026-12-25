# Armanx 2.2 — Offline model (llama.cpp on the phone): design and sandbox verification

Date: 2026-12-18. Host: Linux aarch64 sandbox, **2 vCPU** (dotprod + i8mm + bf16), 7.8 GB RAM, rootfs on a network FS.
Runtime: proot (static proot-me 5.3.0 in the sandbox; the app ships Termux's proot) + the same Ubuntu Base 24.04.5 arm64
rootfs as the 2.1 toolchain test.

## Engine choice

`llama-server` from llama.cpp's **official prebuilt `ubuntu-arm64` CPU build**, release **b13435** (commit 0c93da0d7),
downloaded by the app (not bundled), SHA-256 pinned:

| File | Size | SHA-256 (== GitHub asset digest) |
|---|---|---|
| `llama-b13435-bin-ubuntu-arm64.tar.gz` | 20,100,607 B | `9a892f7a3741e116fcdb0ab6f1de3cf72ece97fb143572b575ca48fe7840c40a` |

URL: `https://github.com/ggml-org/llama.cpp/releases/download/b13435/llama-b13435-bin-ubuntu-arm64.tar.gz`
(mirror: any GitHub prefix proxy, e.g. `https://ghfast.top/` — the checksum still has to match).

Why this one (vs. building in the sandbox or the `android-arm64` build):
- It is a glibc build — exactly what the built-in Ubuntu is — so it runs under the existing proot runtime with no
  compiler on the phone and no extra packaging; the only missing runtime library is `libgomp1` (apt, ~70 KB).
- It ships every arm64 CPU variant as `libggml-cpu-armv8.0/8.2/8.6/9.2_*.so` and loads the best one at start
  (`GGML_BACKEND_DL`). In the sandbox it chose `libggml-cpu-armv8.2_2.so` (dotprod). The Dimensity 8300
  (Cortex-A715/A510, ARMv9) should get an 8.2/8.6 variant (dotprod/i8mm) — *not verified on the phone*.
- The Android build (`…-android-arm64.tar.gz`, 88 MB, bionic) would have to be executed from `nativeLibraryDir`
  (W^X on targetSdk ≥ 29) i.e. bundled in the APK as lib*.so: +88 MB APK and a fixed version. The ubuntu build keeps the
  APK small and is updatable by changing one pin.
- A sandbox build from source would need a pinned toolchain and would produce one CPU variant only; no advantage.

Install layout (guest): `/opt/armanx-llm/llama-b13435/` (unpacked next to it, then renamed), marker `.armanx-ok`,
models in `/root/.armanx/models/`. Server: `llama-server -m <gguf> --host 127.0.0.1 --port 8765 -c 8192 -t 4 -np 1
--jinja --no-ui --alias <id> -n 2048`, API key from `LLAMA_API_KEY` (env, not argv). `/health` is public, `/slots` and
`/v1/*` need the key (verified: 401 without it).

## Model catalog (all Q4_K_M, pinned revision + SHA-256 = HF LFS oid)

| id | Repo @ revision | File | Size | SHA-256 | Downloaded + re-hashed here |
|---|---|---|---|---|---|
| qwen2.5-coder-1.5b (default) | Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF @ f86cb2c1fa58255f8052cc32aeede1b7482d4361 | qwen2.5-coder-1.5b-instruct-q4_k_m.gguf | 1,117,320,768 | cc324af070c2ecbfd324a30884d2f951a7ff756aba85cb811a6ec436933bb046 | yes, match |
| qwen2.5-coder-3b | Qwen/Qwen2.5-Coder-3B-Instruct-GGUF @ f74adce6aa16316c625447af059dbebe4983757c | qwen2.5-coder-3b-instruct-q4_k_m.gguf | 2,104,932,800 | 724fb256bec1ff062b2f65e4569e871ad2e95ab2a3989723d1769c54294730b7 | yes, match |
| qwen3-4b-instruct (tools) | unsloth/Qwen3-4B-Instruct-2507-GGUF @ a06e946bb6b655725eafa393f4a9745d460374c9 | Qwen3-4B-Instruct-2507-Q4_K_M.gguf | 2,497,281,120 | 3605803b982cb64aead44f6c1b2ae36e3acdb41d8e46c8a94c6533bc4c67e597 | yes, match |
| qwen2.5-coder-7b (slow) | Qwen/Qwen2.5-Coder-7B-Instruct-GGUF @ 13fb94bfda8c8cf22497dc57b78f391a9acb426a | qwen2.5-coder-7b-instruct-q4_k_m.gguf | 4,683,073,536 | 509287f78cb4d4cf6b3843734733b914b2c158e43e22a7f4bf5e963800894d3c | no (pinned from HF API only) |

URL form: `https://huggingface.co/<repo>/resolve/<revision>/<file>`; mirror `https://hf-mirror.com/` keeps the path.

## Measured in the sandbox (2 threads; the phone will use 4)

llama-bench (`-p 512 -n 64`), Qwen2.5-Coder-1.5B Q4_K_M, CPU variant armv8.2_2:

| threads | prompt (pp512) | generation (tg64) |
|---|---|---|
| 1 | 29.5 t/s | 11.9 t/s |
| 2 | 55.3 t/s | 22.3 t/s |

Through llama-server (OpenAI API, 2 threads): 39-token prompt → 47.5 t/s prompt, 19.4 t/s generation;
1,149-token prompt → 44.5 t/s prompt, 14.0 t/s generation.

OpenCode 1.19.6 turns against llama-server (`opencode run`, provider `@ai-sdk/openai-compatible`, baseURL 127.0.0.1):

| model | agent | prompt tokens | prompt speed | gen speed | result |
|---|---|---|---|---|---|
| 1.5B | default (build) | 7,221 | 29.7 t/s (243 s) | 7.8 t/s | answered, but printed the tool call as a ```json block — no file written |
| 1.5B | armanx-offline (short) | ~2,750 (measured with /tokenize; the run itself was partly prefix-cached) | — | — | same: JSON in a code block, no tool call |
| 3B | armanx-offline | 2,740 | 25.0 t/s (110 s) | 7.5 t/s | same: JSON in a code block |
| Qwen3-4B-Instruct-2507 | armanx-offline | 2,742 | 16.3 t/s (168 s) | 4.4 t/s | **real tool call: `write hello.txt` → file created** |
| Qwen3-4B-Instruct-2507 | armanx-offline, **proxy removed (offline)** | (prefix cached) | — | — | **file created again; works with no network** |

Findings that shaped the code:
- OpenCode's full prompt + all tool schemas is ≈7,200 tokens: with an 8K context that leaves almost nothing, and at
  ~30–100 t/s prompt speed it is minutes per turn. The app therefore registers a **short-prompt agent**
  (`armanx-offline`: 1 short system prompt, only bash/read/write/edit) → ≈2,750 tokens (2.6× less). It is used
  automatically with the offline model while «دستورالعمل کوتاه برای آفلاین» is on (default on).
- The Qwen2.5-Coder models (1.5B/3B) do not emit OpenAI tool calls with llama.cpp's Qwen template — they print
  the call as JSON text. They are still useful for Q&A/code snippets; **Qwen3-4B-Instruct-2507** was added to the
  catalog as the model that actually edits files through OpenCode. The UI labels each model accordingly.
- `@ai-sdk/openai-compatible` is bundled in OpenCode 1.19.6 (no npm install happened; works with no network).
- OpenCode tries `models.dev` at start and logs a timeout when offline; it does not block the turn.
- Requests to 127.0.0.1 must bypass any HTTP proxy (the app's health checks use `Proxy.NO_PROXY`).
- `libgomp1` is the only extra package needed (apt).

Phone expectations (estimates, **not measured**): Dimensity 8300 with 4 A715 threads should be ~1.5–2.5× the sandbox's
2-thread numbers for prompt processing; generation is memory-bandwidth bound. The app shows the real speed of the last
answer in the offline chat and on the offline-model screen.

## Not verified here
- Anything on the real phone (Poco X6 Pro / HyperOS): CPU variant chosen, speed, heat, HyperOS killing the process,
  memory pressure with 12 GB RAM, 7B start-up time.
- The Android UI (built and unit-tested only), the auto-fallback flow end to end, the idle auto-stop timing.
- Download through hf-mirror.com / ghfast.top from Iran.
- The 7B file's hash (pinned from Hugging Face's API, not downloaded here).
