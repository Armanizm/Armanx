package com.ayar.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.8 «جعبه‌ابزار ایجنت»: pins, install plan, uninstall, wrappers, AGENTS.md section. */
class ToolkitTest {
    private val hex64 = Regex("^[0-9a-f]{64}$")

    @Test fun downloadsArePinned() {
        val all = Toolkit.ITEMS.flatMap { it.downloads } + Toolkit.ZIMS
        for (d in all) {
            assertTrue(d.id, hex64.matches(d.sha256))
            assertTrue(d.id, d.sizeBytes > 1000)
            assertTrue(d.id, d.guestPath.startsWith(Toolkit.DIR))
        }
        assertEquals(all.size, all.map { it.id }.toSet().size)
        assertTrue(Toolkit.WHISPER_MODEL.path.contains("/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/"))
        assertTrue(Toolkit.PIPER_VOICE.path.contains("/resolve/97f2183611472245675bc257b5849a85ad0e853e/"))
    }

    @Test fun mirrorsApplyPerSource() {
        assertEquals("https://ghfast.top/https://github.com/ggml-org/whisper.cpp/releases/download/b5907/whisper-bin-ubuntu-arm64.tar.gz",
            Toolkit.WHISPER_BIN.url("https://ghfast.top/", "https://hf-mirror.com/"))
        assertEquals("https://hf-mirror.com/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/ggml-small-q5_1.bin",
            Toolkit.WHISPER_MODEL.url("https://ghfast.top/", "https://hf-mirror.com/"))
        assertEquals("https://huggingface.co/" + Toolkit.PIPER_VOICE.path, Toolkit.PIPER_VOICE.url(null, null))
        assertEquals("https://download.kiwix.org/zim/wikipedia/wikipedia_fa_top_mini_2026-07a.zim", Toolkit.ZIMS[0].url("https://ghfast.top/", null))
    }

    @Test fun planSkipsWhatIsThere() {
        val fresh = Toolkit.plan(listOf(Toolkit.STT), null) { false }
        assertEquals(listOf("libgomp1"), fresh.apt)
        assertEquals(listOf("whisper-bin", "whisper-small"), fresh.downloads.map { it.id })
        assertTrue(fresh.script.contains("tar -xzf ${Toolkit.DL_DIR}/whisper-bin-ubuntu-arm64.tar.gz -C ${Toolkit.WHISPER_DIR}.unz --strip-components=1"))
        assertTrue(fresh.script.indexOf("mv ${Toolkit.WHISPER_DIR}.unz ${Toolkit.WHISPER_DIR}") > fresh.script.indexOf("tar -xzf"))
        assertTrue(fresh.script.contains("cat > /usr/local/bin/armanx-stt <<'ARMANX_EOF'"))
        assertTrue(fresh.script.contains("chmod 755 /usr/local/bin/armanx-stt"))
        assertTrue(fresh.downloadBytes >= Toolkit.WHISPER_MODEL.sizeBytes)
        // everything present: only the (idempotent) wrapper step remains
        val done = Toolkit.plan(listOf(Toolkit.STT), null) { true }
        assertTrue(done.apt.isEmpty() && done.downloads.isEmpty())
        assertTrue(done.script.contains("armanx-stt"))
        assertEquals(0L, done.installedBytes)
        // apt packages are de-duplicated across items (poppler-utils is in docs and ocr)
        val both = Toolkit.plan(listOf(Toolkit.DOCS, Toolkit.OCR), null) { false }
        assertEquals(1, both.apt.count { it == "poppler-utils" })
        // the Wikipedia file only when asked for
        assertTrue(Toolkit.plan(listOf(Toolkit.WIKI), null) { false }.downloads.isEmpty())
        assertEquals(listOf("zim-fa-top-mini"), Toolkit.plan(listOf(Toolkit.WIKI), "zim-fa-top-mini") { false }.downloads.map { it.id })
        assertTrue(Toolkit.aptCommand(both.apt).contains("--no-install-recommends"))
    }

    @Test fun uninstallKeepsSharedAndBasePackages() {
        val s = Toolkit.uninstallScript(Toolkit.OCR, listOf(Toolkit.OCR, Toolkit.DOCS))
        assertTrue(s.contains("rm -f /usr/local/bin/armanx-ocr"))
        assertTrue(s.contains("apt-get purge -y tesseract-ocr tesseract-ocr-fas tesseract-ocr-eng"))
        assertFalse(s.contains("poppler-utils")) // docs still needs it
        val cli = Toolkit.uninstallScript(Toolkit.CLI, listOf(Toolkit.CLI))
        assertFalse(Regex("purge -y[^\\n]*\\bgit\\b").containsMatchIn(cli)) // the app's own base packages stay
        assertFalse(Regex("purge -y[^\\n]*\\bcurl\\b").containsMatchIn(cli))
        assertTrue(cli.contains("jq"))
        val stt = Toolkit.uninstallScript(Toolkit.STT, listOf(Toolkit.STT))
        assertTrue(stt.contains("rm -rf ${Toolkit.WHISPER_DIR}"))
        assertFalse(stt.contains("purge")) // libgomp1 is the offline model's too
    }

    @Test fun wrappersAreShellScripts() {
        for (i in Toolkit.ITEMS) for ((name, text) in i.wrappers) {
            assertTrue(name, text.startsWith("#!/bin/sh\n"))
            assertFalse(name, text.contains("ARMANX_EOF"))
            assertFalse(name, text.contains("\${'$'}")) // Kotlin escapes rendered
            assertTrue(name, text.contains("usage: $name"))
        }
        assertTrue(ToolkitScripts.OCR_SCRIPT.contains("-l \"\$lang\""))
        assertTrue(ToolkitScripts.STT_SCRIPT.contains("ggml-small-q5_1.bin"))
        assertTrue(ToolkitScripts.TTS_SCRIPT.contains("fa_IR-gyro-medium.onnx"))
        assertTrue(ToolkitScripts.WIKI_SCRIPT.contains("kiwix-serve --address=127.0.0.1"))
    }

    @Test fun agentsSectionListsOnlyInstalledCommands() {
        assertEquals("", Toolkit.agentsSection(emptyList()))
        val installed = listOf(Toolkit.OCR, Toolkit.WIKI)
        val cmds = Toolkit.commands(installed)
        assertEquals(listOf("armanx-ocr", "armanx-wiki"), cmds)
        val sec = Toolkit.agentsSection(cmds)
        assertTrue(sec.contains("armanx-ocr") && sec.contains("armanx-wiki"))
        assertFalse(sec.contains("armanx-stt") || sec.contains("pandoc"))
        val md = GuestSetup.agentsMd(false, cmds)
        assertTrue(md.startsWith(GuestSetup.AGENTS_MD) && md.endsWith(sec))
        assertEquals(GuestSetup.AGENTS_MD + GuestSetup.SKILLS_SECTION, GuestSetup.agentsMd(false)) // 3.4: + skills section
        // everything installed: still short (every token costs time on the phone)
        val all = Toolkit.commands(Toolkit.ITEMS)
        assertTrue(all.containsAll(listOf("armanx-ocr", "armanx-stt", "armanx-tts", "armanx-wiki", "pdftotext", "pandoc")))
        assertTrue(LocalLlm.estimateTokens(Toolkit.agentsSection(all)) < 450)
        assertTrue(Toolkit.promptLine(all).length < 260)
    }

    @Test fun installedFromChecks() {
        val present = setOf(Toolkit.OCR.check, Toolkit.ZIMS[0].guestPath)
        assertEquals(listOf("ocr"), Toolkit.installed { it in present }.map { it.id })
        assertEquals(listOf("zim-fa-top-mini"), Toolkit.installedZims { it in present }.map { it.id })
    }
}
