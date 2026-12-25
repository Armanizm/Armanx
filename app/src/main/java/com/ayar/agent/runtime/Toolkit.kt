package com.ayar.agent.runtime

/**
 * 2.8 «جعبه‌ابزار عامل» (Agent Toolkit): command-line tools for the offline agent, installed with one tap inside the
 * built-in Ubuntu 24.04 (arm64). Pure data and text (apt packages, pinned downloads, wrapper scripts, install plan,
 * the AGENTS.md section), unit-tested; [ToolkitInstaller] runs it.
 *
 * Sources (all verified in the sandbox's Ubuntu Base 24.04.5 arm64, see docs/2.8-notes.md):
 *  - apt (noble main/universe, through the user's apt mirror): poppler-utils, pandoc, imagemagick, ffmpeg, python3 and
 *    python3-{pip,pandas,openpyxl,docx,requests,bs4}; tesseract-ocr (+fas, eng); kiwix-tools 3.5; ripgrep, fd-find,
 *    jq, sqlite3, git, curl, w3m.
 *  - GitHub (official release assets, SHA-256 pinned, GitHub mirror prefix like ghfast.top allowed): whisper.cpp b5907
 *    `whisper-bin-ubuntu-arm64.tar.gz` (= v1.9.6), piper 2023.11.14-2 `piper_linux_aarch64.tar.gz`.
 *  - Hugging Face (pinned revision + SHA-256, hf-mirror.com allowed): whisper `ggml-small-q5_1.bin`, piper voice
 *    `fa_IR-gyro-medium`.
 *  - download.kiwix.org: Persian Wikipedia ZIM (optional, size shown first; SHA-256 from Kiwix's own .sha256 file).
 */
object Toolkit {
    const val DIR = "/opt/armanx-toolkit"
    const val BIN = "/usr/local/bin"
    const val DL_DIR = "/var/cache/armanx-toolkit"
    const val ZIM_DIR = "$DIR/zim"
    const val WHISPER_DIR = "$DIR/whisper"
    const val PIPER_DIR = "$DIR/piper"
    const val MODEL_DIR = "$DIR/models"
    const val VOICE_DIR = "$DIR/voices"
    /** 2.9: embedding models for the shared memory (armanx-mem). */
    const val EMBED_DIR = "$DIR/embed"
    const val LIB_DIR = "/usr/local/lib/armanx"
    const val MEM_PY = "$LIB_DIR/armanx_mem.py"
    const val HF_BASE = "https://huggingface.co/"

    /** A pinned download. [guestPath] is where the file finally lives (archives: where they are unpacked). */
    data class Download(
        val id: String,
        val fileName: String,
        val sha256: String,
        val sizeBytes: Long,
        val source: Source,
        /** GitHub: `owner/repo/releases/download/tag/asset`; HF: `repo/resolve/rev/path`; KIWIX: path under download.kiwix.org. */
        val path: String,
        /** Final file (plain files) or folder (archives, unpacked with --strip-components=1). */
        val guestPath: String,
        val archive: Boolean = false,
        val unpackedBytes: Long = sizeBytes,
    ) {
        enum class Source { GITHUB, HF, KIWIX }

        fun url(githubMirror: String?, hfMirror: String?): String = when (source) {
            Source.GITHUB -> ToolchainFile(id, fileName, sha256, sizeBytes, unpackedBytes, ToolchainFile.Source.GITHUB, path)
                .url(ToolchainMirrors(github = githubMirror))
            Source.HF -> LocalLlm.hfBase(hfMirror) + path
            Source.KIWIX -> KIWIX_BASE + path
        }

        /** Where the download lands first (archives) or directly (plain files, through a `.part` file). */
        val downloadPath: String get() = if (archive) "$DL_DIR/$fileName" else guestPath
    }

    const val KIWIX_BASE = "https://download.kiwix.org/"

    val WHISPER_BIN = Download(
        "whisper-bin", "whisper-bin-ubuntu-arm64.tar.gz",
        "da2e86ac058e1db0281167355428665b82c0d92e4506d186a3894bec55ceefef", 4_623_550L, Download.Source.GITHUB,
        "ggml-org/whisper.cpp/releases/download/b5907/whisper-bin-ubuntu-arm64.tar.gz", WHISPER_DIR,
        archive = true, unpackedBytes = 14_000_000L,
    )
    val WHISPER_MODEL = Download(
        "whisper-small", "ggml-small-q5_1.bin",
        "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb", 190_085_487L, Download.Source.HF,
        "ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/ggml-small-q5_1.bin", "$MODEL_DIR/ggml-small-q5_1.bin",
    )
    val PIPER_BIN = Download(
        "piper", "piper_linux_aarch64.tar.gz",
        "fea0fd2d87c54dbc7078d0f878289f404bd4d6eea6e7444a77835d1537ab88eb", 26_004_717L, Download.Source.GITHUB,
        "rhasspy/piper/releases/download/2023.11.14-2/piper_linux_aarch64.tar.gz", PIPER_DIR,
        archive = true, unpackedBytes = 70_000_000L,
    )
    const val VOICE = "fa_IR-gyro-medium"
    val PIPER_VOICE = Download(
        "voice", "$VOICE.onnx",
        "37dfae43c82ee38ca9e6aac4ffef76a74d6b282ccbc397b27761f35d355c99ba", 63_122_309L, Download.Source.HF,
        "rhasspy/piper-voices/resolve/97f2183611472245675bc257b5849a85ad0e853e/fa/fa_IR/gyro/medium/$VOICE.onnx", "$VOICE_DIR/$VOICE.onnx",
    )
    val PIPER_VOICE_JSON = Download(
        "voice-json", "$VOICE.onnx.json",
        "4cd0ca01824b460f490224e284f9b68ecf07f91f3c654ba3bce59d4eb7646082", 7_210L, Download.Source.HF,
        "rhasspy/piper-voices/resolve/97f2183611472245675bc257b5849a85ad0e853e/fa/fa_IR/gyro/medium/$VOICE.onnx.json", "$VOICE_DIR/$VOICE.onnx.json",
    )

    /**
     * Wikipedia for kiwix (offline knowledge). The user picks files; the size is shown before downloading. 2.9: English
     * files too (sizes and SHA-256 from download.kiwix.org and its .sha256 files, checked 2026-12-22); fa and en can be
     * installed together and `armanx-wiki` searches every installed language (the largest file per language).
     */
    val ZIMS = listOf(
        Download(
            "zim-fa-top-mini", "wikipedia_fa_top_mini_2026-07a.zim",
            "4cb686e57279700224d25ba5e47708d550cca2304aca4ea8dd245f4026d84160", 224_581_921L, Download.Source.KIWIX,
            "zim/wikipedia/wikipedia_fa_top_mini_2026-07a.zim", "$ZIM_DIR/wikipedia_fa_top_mini_2026-07a.zim",
        ),
        Download(
            "zim-fa-all-mini", "wikipedia_fa_all_mini_2026-12.zim",
            "70084c673c36301257d282d795dcc6ec2d7e87b50934174af86c037cd9e989c5", 3_747_679_819L, Download.Source.KIWIX,
            "zim/wikipedia/wikipedia_fa_all_mini_2026-12.zim", "$ZIM_DIR/wikipedia_fa_all_mini_2026-12.zim",
        ),
        Download(
            "zim-en-top-mini", "wikipedia_en_top_mini_2026-09.zim",
            "9e75b5f03b4ff61864772d811bd9715c9cdc27a429229abb779aaa3cc3aa8e05", 296_858_160L, Download.Source.KIWIX,
            "zim/wikipedia/wikipedia_en_top_mini_2026-09.zim", "$ZIM_DIR/wikipedia_en_top_mini_2026-09.zim",
        ),
        Download(
            "zim-en-top1m-mini", "wikipedia_en_top1m_mini_2026-11.zim",
            "5b1e992139023362715de9eedbb366a23d95849c513c53e955a943b7f5efc517", 5_217_311_577L, Download.Source.KIWIX,
            "zim/wikipedia/wikipedia_en_top1m_mini_2026-11.zim", "$ZIM_DIR/wikipedia_en_top1m_mini_2026-11.zim",
        ),
        Download(
            "zim-en-all-mini", "wikipedia_en_all_mini_2026-09.zim",
            "350d8956ee3d7abe2839c464c3a983f93d6934a16c7f04b10715b49439dfd349", 14_386_799_064L, Download.Source.KIWIX,
            "zim/wikipedia/wikipedia_en_all_mini_2026-09.zim", "$ZIM_DIR/wikipedia_en_all_mini_2026-09.zim",
        ),
        Download(
            "zim-en-top-nopic", "wikipedia_en_top_nopic_2026-12.zim",
            "e587d14ebbb7fbe3809e14ffc221ec19d33beb1b2df602117906ffc8f6ec9705", 3_467_743_184L, Download.Source.KIWIX,
            "zim/wikipedia/wikipedia_en_top_nopic_2026-12.zim", "$ZIM_DIR/wikipedia_en_top_nopic_2026-12.zim",
        ),
        Download(
            "zim-en-top1m-nopic", "wikipedia_en_top1m_nopic_2026-11.zim",
            "fdc653d3e5bb33d37b8396976f49e6b86b77f9d86390b6ab0e0923de4872a22a", 23_279_094_948L, Download.Source.KIWIX,
            "zim/wikipedia/wikipedia_en_top1m_nopic_2026-11.zim", "$ZIM_DIR/wikipedia_en_top1m_nopic_2026-11.zim",
        ),
    )
    /** 2.9: the English file the screen recommends (top 1 million articles, intros only: good facts per gigabyte). */
    const val RECOMMENDED_ZIM = "zim-en-top1m-mini"
    /** "fa" / "en" from the kiwix file name. */
    fun zimLang(d: Download): String = Regex("^wikipedia_([a-z]+)_").find(d.fileName)?.groupValues?.get(1) ?: "?"
    fun zim(id: String?): Download? = ZIMS.firstOrNull { it.id == id }

    /**
     * 2.9: embedding models for the shared memory (vector search; without one it is keyword search). Pinned revision +
     * SHA-256 from the Hugging Face API. EmbeddingGemma 300M (100+ languages, Persian included) was checked in the
     * sandbox with llama.cpp b13605 (Persian/English cross-language search works). bge-m3 is optional and was not run.
     * Two multilingual-e5-small GGUFs were tried and rejected: one does not load in b13605, the other's tokenizer maps
     * every English word to one token.
     */
    val EMBEDS = listOf(
        Download(
            "embed-gemma-300m", "embeddinggemma-300M-Q8_0.gguf",
            "b5ce9d77a3fc4b3b39ccb5643c36777911cc4eb46a66962eadfa3f5f60490d63", 333_590_944L, Download.Source.HF,
            "ggml-org/embeddinggemma-300M-GGUF/resolve/0f741b5a6585bd53aeb15cd1372c56f2a0f65e12/embeddinggemma-300M-Q8_0.gguf",
            "$EMBED_DIR/embeddinggemma-300M-Q8_0.gguf",
        ),
        Download(
            "embed-bge-m3", "bge-m3-q8_0.gguf",
            "aa473d51f451a22f0fcf39ba3330c14bed38a385712b1113440f69df4047a173", 634_553_760L, Download.Source.HF,
            "ggml-org/bge-m3-Q8_0-GGUF/resolve/9eba04c5d75ba5a1595e45de734d36bef4e5cb98/bge-m3-q8_0.gguf",
            "$EMBED_DIR/bge-m3-q8_0.gguf",
        ),
    )
    const val DEFAULT_EMBED = "embed-gemma-300m"
    fun embed(id: String?): Download? = EMBEDS.firstOrNull { it.id == id }
    /** A downloadable extra (Wikipedia file or embedding model) by id. */
    fun extra(id: String?): Download? = zim(id) ?: embed(id)

    /** One row of the toolkit screen. [check] is a guest path that exists once the item works. */
    data class Item(
        val id: String,
        val apt: List<String>,
        val downloads: List<Download>,
        /** Wrapper commands this item installs into [BIN] (name to script text). */
        val wrappers: Map<String, String>,
        val check: String,
        /** Commands the agent may use once installed (for AGENTS.md / the offline prompt). */
        val commands: List<String>,
        /** Approximate download and installed size (measured in the sandbox, apt part with --no-install-recommends). */
        val downloadBytes: Long,
        val installedBytes: Long,
        /** Extra shell lines after apt and downloads (symlinks). */
        val post: List<String> = emptyList(),
        /** Paths removed on uninstall (apt packages are purged too, except ones another installed item still needs). */
        val removePaths: List<String> = emptyList(),
    )

    val DOCS = Item(
        "docs",
        listOf("poppler-utils", "pandoc", "imagemagick", "ffmpeg", "python3", "python3-pip", "python3-pandas",
            "python3-openpyxl", "python3-docx", "python3-requests", "python3-bs4"),
        emptyList(), emptyMap(), "/usr/bin/pandoc",
        listOf("pdftotext", "pandoc", "convert", "ffmpeg", "python3"),
        183_000_000L, 735_000_000L,
    )
    val OCR = Item(
        "ocr", listOf("tesseract-ocr", "tesseract-ocr-fas", "tesseract-ocr-eng", "poppler-utils"),
        emptyList(), mapOf("armanx-ocr" to ToolkitScripts.OCR_SCRIPT), "$BIN/armanx-ocr",
        listOf("armanx-ocr"), 30_000_000L, 40_000_000L,
    )
    val STT = Item(
        "stt", listOf("libgomp1"), listOf(WHISPER_BIN, WHISPER_MODEL), mapOf("armanx-stt" to ToolkitScripts.STT_SCRIPT), "$BIN/armanx-stt",
        listOf("armanx-stt"), WHISPER_BIN.sizeBytes + WHISPER_MODEL.sizeBytes, 205_000_000L,
        removePaths = listOf(WHISPER_DIR, WHISPER_MODEL.guestPath),
    )
    val TTS = Item(
        "tts", emptyList(), listOf(PIPER_BIN, PIPER_VOICE, PIPER_VOICE_JSON), mapOf("armanx-tts" to ToolkitScripts.TTS_SCRIPT), "$BIN/armanx-tts",
        listOf("armanx-tts"), PIPER_BIN.sizeBytes + PIPER_VOICE.sizeBytes, 135_000_000L,
        removePaths = listOf(PIPER_DIR, VOICE_DIR),
    )
    val WIKI = Item(
        "wiki", listOf("kiwix-tools", "curl"), emptyList(), mapOf("armanx-wiki" to ToolkitScripts.WIKI_SCRIPT), "$BIN/armanx-wiki",
        listOf("armanx-wiki"), 16_000_000L, 30_000_000L,
        removePaths = listOf(ZIM_DIR),
    )
    val CLI = Item(
        "cli", listOf("ripgrep", "fd-find", "jq", "sqlite3", "git", "curl", "w3m"), emptyList(), emptyMap(), "/usr/bin/jq",
        listOf("rg", "fd", "jq", "sqlite3", "git", "curl", "w3m"), 21_000_000L, 84_000_000L,
        post = listOf("[ -e $BIN/fd ] || ln -s /usr/bin/fdfind $BIN/fd"),
        removePaths = listOf("$BIN/fd"),
    )
    /**
     * 2.9 «حافظهٔ مشترک»: `armanx-mem` (Python 3 standard library + SQLite FTS5) and, optionally, an embedding model.
     * Removing the item keeps the user's memory (~/.armanx/memory) and only removes the command and the models.
     */
    val MEMORY = Item(
        "memory", listOf("python3"), emptyList(), mapOf("armanx-mem" to ToolkitScripts.MEM_SCRIPT), "$BIN/armanx-mem",
        listOf("armanx-mem"), 6_000_000L, 25_000_000L,
        post = listOf("mkdir -p $LIB_DIR", "cat > $MEM_PY <<'ARMANX_PY'\n" + ToolkitScripts.MEM_PY.trimEnd('\n') + "\nARMANX_PY", "chmod 644 $MEM_PY"),
        removePaths = listOf(EMBED_DIR, LIB_DIR),
    )
    val ITEMS = listOf(DOCS, OCR, STT, TTS, WIKI, CLI, MEMORY)
    fun item(id: String): Item? = ITEMS.firstOrNull { it.id == id }

    /** Packages the app's base install already has; never purged by an uninstall here. */
    val KEEP_PACKAGES = RuntimeSources.BASE_PACKAGES.toSet() + setOf("libgomp1", "python3")

    /** Installed items, from guest paths ([exists] answers for a guest path). */
    fun installed(exists: (String) -> Boolean): List<Item> = ITEMS.filter { exists(it.check) }
    fun installedZims(exists: (String) -> Boolean): List<Download> = ZIMS.filter { exists(it.guestPath) }
    fun installedEmbeds(exists: (String) -> Boolean): List<Download> = EMBEDS.filter { exists(it.guestPath) }
    /** Languages with an installed Wikipedia, in search order (fa first). */
    fun wikiLangs(exists: (String) -> Boolean): List<String> = installedZims(exists).map { zimLang(it) }.distinct().sortedBy { if (it == "fa") 0 else 1 }

    // ---------------------------------------------------------------- plan

    /** What one install run does, in order. Empty parts are skipped by the installer. */
    data class Plan(
        val apt: List<String>,
        val downloads: List<Download>,
        val script: String,
        val downloadBytes: Long,
        val installedBytes: Long,
    ) {
        val isEmpty get() = apt.isEmpty() && downloads.isEmpty() && script.isBlank()
    }

    /**
     * The plan for [items] (+ an optional [zimId]): apt packages that are not there yet (one `apt-get install`), the
     * downloads whose final file is missing, then one script that unpacks archives, writes wrappers and post steps.
     * [exists] answers for guest paths (`/usr/share/doc/<pkg>` marks an apt package as installed).
     */
    fun plan(items: List<Item>, zimId: String?, exists: (String) -> Boolean): Plan {
        val apt = items.flatMap { it.apt }.distinct().filter { !exists("/usr/share/doc/$it") }
        val zims = listOfNotNull(extra(zimId))
        val downloads = (items.flatMap { it.downloads } + zims).distinctBy { it.id }.filter { d ->
            if (d.archive) !exists("${d.guestPath}/.armanx-ok") else !exists(d.guestPath)
        }
        val script = buildString {
            appendLine("set -e")
            appendLine("mkdir -p $DIR $MODEL_DIR $VOICE_DIR $ZIM_DIR $EMBED_DIR $BIN")
            for (d in downloads.filter { it.archive }) {
                val dir = d.guestPath
                appendLine("rm -rf $dir.unz; mkdir -p $dir.unz")
                appendLine("tar -xzf ${d.downloadPath} -C $dir.unz --strip-components=1")
                appendLine("rm -rf $dir; mv $dir.unz $dir; echo ${d.sha256.take(12)} > $dir/.armanx-ok")
                appendLine("rm -f ${d.downloadPath}")
            }
            for (it in items) {
                for ((name, text) in it.wrappers) {
                    appendLine("cat > $BIN/$name <<'ARMANX_EOF'")
                    append(text.trimEnd('\n')).append('\n')
                    appendLine("ARMANX_EOF")
                    appendLine("chmod 755 $BIN/$name")
                }
                it.post.forEach { line -> appendLine(line) }
            }
            appendLine("rmdir $DL_DIR 2>/dev/null || true")
            appendLine("echo OK")
        }
        val dl = apt.sumOf { p -> items.filter { p in it.apt }.minOf { it.downloadBytes / it.apt.size.coerceAtLeast(1) } } +
            downloads.sumOf { it.sizeBytes }
        val inst = items.filter { !exists(it.check) }.sumOf { it.installedBytes } + zims.filter { !exists(it.guestPath) }.sumOf { it.sizeBytes }
        return Plan(apt, downloads, script, dl, inst)
    }

    fun aptCommand(packages: List<String>): String =
        "set -e; export DEBIAN_FRONTEND=noninteractive; ${GuestSetup.aptUpdate()}; apt-get install -y --no-install-recommends " +
            packages.joinToString(" ") + "; apt-get clean"

    /**
     * Uninstalls [item]: its wrappers and files; apt packages no other installed item uses (and not the app's base
     * packages) are removed with `apt-get purge` + `autoremove`.
     */
    fun uninstallScript(item: Item, others: List<Item>): String = buildString {
        val stillUsed = others.filter { it.id != item.id }.flatMap { it.apt }.toSet() + KEEP_PACKAGES
        val purge = item.apt.filter { it !in stillUsed }
        appendLine("set -e")
        for (name in item.wrappers.keys) appendLine("rm -f $BIN/$name")
        for (p in item.removePaths) appendLine("rm -rf $p")
        if (purge.isNotEmpty()) {
            appendLine("export DEBIAN_FRONTEND=noninteractive")
            appendLine("apt-get purge -y ${purge.joinToString(" ")} || true")
            appendLine("apt-get autoremove -y || true")
            appendLine("apt-get clean")
        }
        appendLine("echo OK")
    }

    // ---------------------------------------------------------------- the agent's side

    /** Short descriptions per command (English: the model reads them; kept tiny, every token costs time on a phone). */
    private val HELP = linkedMapOf(
        "armanx-ocr" to "`armanx-ocr <image|pdf> [fas+eng]` – text from a picture or scanned PDF (Persian+English OCR)",
        "armanx-stt" to "`armanx-stt <audio> [fa|en|auto]` – speech to text (whisper, offline)",
        "armanx-tts" to "`armanx-tts \"text\" out.wav` – Persian text to speech (piper)",
        "armanx-wiki" to "`armanx-wiki \"query\" [n] [--lang fa|en|all]` – offline Wikipedia (labelled [fa]/[en]); `armanx-wiki --read <path>` – article. Prefer it over your own memory for facts; if Persian finds little, search English, then answer in Persian",
        "pdftotext" to "`pdftotext -layout in.pdf -` – PDF text",
        "pandoc" to "`pandoc in.docx -o out.md` – convert documents (md, docx, html, odt, epub)",
        "convert" to "`convert` (ImageMagick) – resize/convert images",
        "ffmpeg" to "`ffmpeg` – convert audio/video",
        "python3" to "python3 with pandas, openpyxl, python-docx, requests, bs4",
        "rg" to "`rg`, `fd`, `jq`, `sqlite3`, `w3m -dump <url|file>`",
        "armanx-mem" to "`armanx-mem search \"q\"`, `armanx-mem add \"fact\" --kind fact|preference|project|event|note`, `armanx-mem profile show` – the user's long-term memory, shared by every model. Search it when they mention themselves or past work; add lasting facts they state (never secrets)",
    )

    /** Every command the installed items give the agent, in a stable order. */
    fun commands(installed: List<Item>): List<String> {
        val have = installed.flatMap { it.commands }.toSet()
        return HELP.keys.filter { it in have }
    }

    /** The AGENTS.md section (empty when nothing is installed). */
    fun agentsSection(commands: List<String>): String {
        val lines = commands.mapNotNull { HELP[it] }
        if (lines.isEmpty()) return ""
        return "\n## Armanx toolkit (installed offline tools; use them with bash)\n\n" + lines.joinToString("") { "- $it\n" }
    }

    /** One line for the offline agent's system prompt. */
    fun promptLine(commands: List<String>): String =
        "Offline tools you can run with bash: " + commands.filter { it in HELP }.joinToString(", ") +
            " (see AGENTS.md). Prefer them over writing your own code."

    /** 2.9: how to use offline knowledge and the shared memory (offline agent prompt; empty when neither is installed). */
    fun guidance(commands: List<String>): String = listOfNotNull(
        "For real-world facts use armanx-wiki rather than your memory; if Persian finds little, search in English, then answer in Persian."
            .takeIf { "armanx-wiki" in commands },
        "The user's long-term memory: `armanx-mem search \"...\"` when they mention themselves or earlier work; `armanx-mem add` for lasting facts they state."
            .takeIf { "armanx-mem" in commands },
    ).joinToString(" ")
}

/** 2.8: the wrapper scripts the toolkit writes into /usr/local/bin (separate object: initialised before [Toolkit]'s items). */
object ToolkitScripts {
    // ---------------------------------------------------------------- wrappers (POSIX sh; verified in the sandbox)

    const val OCR_SCRIPT = """#!/bin/sh
# armanx-ocr <image|pdf> [lang]: text of a picture or a PDF (tesseract; default Persian + English). Armanx 2.8.
# Page layout: ARMANX_OCR_PSM (default 6 = one block of text; 3 = automatic, for multi-column pages).
f="${'$'}1"; lang="${'$'}{2:-fas+eng}"; psm="${'$'}{ARMANX_OCR_PSM:-6}"
if [ -z "${'$'}f" ] || [ ! -f "${'$'}f" ]; then echo "usage: armanx-ocr <image|pdf> [fas+eng]" >&2; exit 2; fi
case "${'$'}(printf %s "${'$'}f" | tr 'A-Z' 'a-z')" in
*.pdf)
  # a PDF with a real text layer needs no OCR (ARMANX_OCR_FORCE=1 to OCR anyway)
  if [ -z "${'$'}ARMANX_OCR_FORCE" ] && [ "${'$'}(pdftotext -l 3 "${'$'}f" - 2>/dev/null | tr -d ' \n\f' | wc -c)" -gt 40 ]; then
    exec pdftotext -enc UTF-8 "${'$'}f" -
  fi
  t=${'$'}(mktemp -d /tmp/armanx-ocr.XXXXXX); trap 'rm -rf "${'$'}t"' EXIT
  pdftoppm -r 200 -gray -png "${'$'}f" "${'$'}t/p" || exit 1
  for p in "${'$'}t"/p*.png; do tesseract "${'$'}p" - -l "${'$'}lang" --psm "${'$'}psm" 2>/dev/null; done ;;
*) exec tesseract "${'$'}f" - -l "${'$'}lang" --psm "${'$'}psm" 2>/dev/null ;;
esac
"""

    const val STT_SCRIPT = """#!/bin/sh
# armanx-stt <audio> [fa|en|auto]: speech to text with whisper.cpp (small, offline). Armanx 2.8.
W=/opt/armanx-toolkit/whisper; M=/opt/armanx-toolkit/models/ggml-small-q5_1.bin
f="${'$'}1"; lang="${'$'}{2:-fa}"
if [ -z "${'$'}f" ] || [ ! -f "${'$'}f" ]; then echo "usage: armanx-stt <audio.wav|mp3|flac|ogg|m4a> [fa|en|auto]" >&2; exit 2; fi
in="${'$'}f"
case "${'$'}(printf %s "${'$'}f" | tr 'A-Z' 'a-z')" in
*.wav|*.mp3|*.flac) ;;
*) if command -v ffmpeg >/dev/null 2>&1; then
     t=${'$'}(mktemp -d /tmp/armanx-stt.XXXXXX); trap 'rm -rf "${'$'}t"' EXIT
     ffmpeg -nostdin -loglevel error -y -i "${'$'}f" -ar 16000 -ac 1 -c:a pcm_s16le "${'$'}t/a.wav" || exit 1; in="${'$'}t/a.wav"
   else echo "armanx-stt: only wav/mp3/flac without ffmpeg (install the documents & media item)" >&2; exit 2; fi ;;
esac
if [ -n "${'$'}ARMANX_DEBUG" ]; then err=/dev/stderr; else err=/dev/null; fi
LD_LIBRARY_PATH="${'$'}W" "${'$'}W/whisper-cli" -m "${'$'}M" -l "${'$'}lang" -t "${'$'}{ARMANX_THREADS:-4}" -nt -np -f "${'$'}in" 2>"${'$'}err" | sed "s/^ *//"; echo
"""

    const val TTS_SCRIPT = """#!/bin/sh
# armanx-tts "text" [out.wav]: Persian text to speech with piper (fa_IR gyro). "-" reads the text from stdin. Armanx 2.8.
P=/opt/armanx-toolkit/piper; V=/opt/armanx-toolkit/voices/fa_IR-gyro-medium.onnx
text="${'$'}1"; out="${'$'}{2:-armanx-tts.wav}"
if [ -z "${'$'}text" ]; then echo "usage: armanx-tts \"text\" [out.wav]" >&2; exit 2; fi
[ "${'$'}text" = "-" ] && text=${'$'}(cat)
e=${'$'}(mktemp /tmp/armanx-tts.XXXXXX)
if ! printf '%s\n' "${'$'}text" | LD_LIBRARY_PATH="${'$'}P" "${'$'}P/piper" --model "${'$'}V" --espeak_data "${'$'}P/espeak-ng-data" --output_file "${'$'}out" >/dev/null 2>"${'$'}e"; then
  cat "${'$'}e" >&2; rm -f "${'$'}e"; exit 1
fi
rm -f "${'$'}e"
[ -s "${'$'}out" ] && echo "${'$'}out"
"""

    /** 2.9: several Wikipedias (fa + en) at once; generated from scripts/armanx-wiki.sh. */
    const val WIKI_SCRIPT = GeneratedScripts.WIKI
    /** 2.9: shared memory; the Python program is generated from scripts/armanx-mem.py, this wrapper runs it. */
    const val MEM_PY = GeneratedScripts.MEM
    const val MEM_SCRIPT = """#!/bin/sh
# armanx-mem: the user's shared long-term memory (usage: armanx-mem --help). Armanx 2.9.
exec python3 /usr/local/lib/armanx/armanx_mem.py "${'$'}@"
"""

}
