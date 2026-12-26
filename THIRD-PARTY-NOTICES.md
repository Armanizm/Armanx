# Third-party notices / اعلان‌های اجزای دیگران

Armanx's own code is under the license in `LICENSE` (Apache-2.0 for now; the repository is private and the choice can
change before publishing). The components below keep their own licenses. Before any public release, check each entry
against the exact version shipped and include the full license texts.

## Bundled in the APK

| Component | Use in Armanx | License | Source |
|---|---|---|---|
| **proot** (Termux build) | Built-in Linux (`app/src/main/jniLibs/*/libproot*.so`, fetched by `scripts/fetch_runtime.sh`) | **GPL-2.0** | https://github.com/termux/proot (upstream https://github.com/proot-me/proot); binary package from https://packages-cf.termux.dev/apt/termux-main |
| **talloc** 2.5.0 (Termux build) | Library used by proot (`libtalloc.so`) | **LGPL-3.0** | https://www.samba.org/ftp/talloc/ (https://talloc.samba.org) |
| libandroid-shmem 0.7 (Termux build) | Shared-memory shim used by proot (`libandroid-shmem.so`) | BSD-3-Clause (© 2013 Sergii Pylypenko, © 2017 Fredrik Fornwall; verified 2026-12-25 against the upstream LICENSE; full text in `app/src/main/assets/licenses/proot-talloc-NOTICE.txt`) | https://github.com/termux/libandroid-shmem |
| Termux terminal-emulator / terminal-view v0.118.1 | Terminal (`app/libs/*.aar`) | Apache-2.0 | https://github.com/termux/termux-app — details in `docs/licenses/THIRD-PARTY-2.4.md` |
| **Vazirmatn** v33.003 | Persian font | **SIL OFL-1.1** | https://github.com/rastikerdar/vazirmatn — `docs/fonts/OFL-Vazirmatn.txt` |
| **Lucide** icons | Line icons (`res/drawable/ic_l_*.xml`) | **ISC** | https://github.com/lucide-icons/lucide — `docs/licenses/Lucide-ISC.txt` |
| **SenPai Academy** v0.7.1 Markdown starter (Matin SenPai) | «یادگیری» course template (`app/src/main/assets/templates/academy/`, its own LICENSE and NOTICE included) | **Apache-2.0** | https://github.com/MatinSenPai/senpai-academy |
| AndroidX, Kotlin, other Gradle dependencies | Libraries | Mostly Apache-2.0 (verify per dependency) | see `app/build.gradle` |

GPL-2.0 (proot) and LGPL-3.0 (talloc) obligations apply when the APK is distributed: provide or point to the
corresponding source (links above) and the license texts.

## Downloaded at run time (not in the APK or this repository)

| Component | Use | License | Source |
|---|---|---|---|
| **llama.cpp** | Offline model engine (llama-server) in the built-in Linux | **MIT** | https://github.com/ggml-org/llama.cpp |
| **OpenCode** | Coding agent server in the built-in Linux | **MIT** | https://github.com/sst/opencode (https://opencode.ai) |
| Ubuntu Base 24.04 rootfs | Built-in Linux | Various (Ubuntu/Debian package licenses) | https://cdimage.ubuntu.com/ubuntu-base/ |
| **Qwen** models (Qwen3 / Qwen3.5 4B, GGUF) | Default offline model | **Apache-2.0** (check each model card) | https://huggingface.co/Qwen |
| **Gemma** models (Gemma 4 E4B, EmbeddingGemma 300M) | Optional offline model / memory embeddings | **Gemma Terms of Use** (not an OSI license) | https://ai.google.dev/gemma/terms |
| **Wikipedia via Kiwix ZIM** (fa, en) | Offline encyclopedia (`armanx-wiki`) | Text **CC BY-SA** (attribution + share-alike) | https://download.kiwix.org/ |
| **Piper** voices | Text-to-speech in the agent toolkit | **Per-voice licenses** (see each voice's MODEL_CARD) | https://huggingface.co/rhasspy/piper-voices |
| whisper.cpp, Tesseract, pandoc, poppler, Python packages | Agent toolkit (installed on request) | Their own licenses (MIT, Apache-2.0, GPL…) | Ubuntu/pip packages |

Models and data are downloaded by the user on the phone and are never committed (`*.gguf`, `*.zim` are in `.gitignore`).
