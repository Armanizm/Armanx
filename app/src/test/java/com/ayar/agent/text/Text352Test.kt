package com.ayar.agent.text

import com.ayar.agent.chat.Attachments
import com.ayar.agent.runtime.GuestSetup
import com.ayar.agent.runtime.Sizes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** 3.5.2: LTR isolates for commands / paths / URLs in Persian text, sizes without «٫۰», and the apt https → http fallback. */
class Text352Test {
    private val L = Bidi.LRI; private val P = Bidi.PDI

    // ---------------------------------------------------------------- 4. bidi

    @Test fun apt_mirror_url_is_isolated_so_its_slash_stays_at_the_end() {
        val s = "آینهٔ apt: " + "https://ports.ubuntu.com/ubuntu-ports/"
        val out = Bidi.ltrInline(s)
        assertTrue(out, out.contains("${L}https://ports.ubuntu.com/ubuntu-ports/$P"))
        assertEquals(s, Bidi.stripControls(out))
        // already isolated (Bidi.ltr in the screen) → not wrapped twice
        val pre = "آینهٔ apt: " + Bidi.ltr("https://ports.ubuntu.com/ubuntu-ports/")
        assertEquals(1, Regex(Regex.escape("${L}https://ports.ubuntu.com/ubuntu-ports/$P")).findAll(Bidi.ltrInline(pre)).count())
        assertFalse(Bidi.ltrInline(pre).contains("$L$L"))
    }

    @Test fun commands_keep_their_arguments_even_persian_quoted_ones() {
        val tts = "piper با صدای فارسی (gyro)؛ دستور armanx-tts \"متن\" out.wav"
        val out = Bidi.ltrInline(tts)
        assertTrue(out, out.contains("\n\u200E${L}armanx-tts\u00A0\"متن\"\u00A0out.wav$P")) // no line break inside a command; 3.5.3: a Persian argument puts the command on its own LTR line
        assertTrue("a Persian paragraph that starts with a Latin word still lays out RTL", out.startsWith("\u200F"))
        val ocr = Bidi.ltrInline("tesseract با فارسی و انگلیسی؛ دستور armanx-ocr برای عکس و PDF اسکن‌شده.")
        assertTrue(ocr, ocr.contains("${L}armanx-ocr$P برای"))
        val names = Bidi.ltrInline("whisper.cpp با مدل small؛ پایتون با pandas، python-docx و bs4.")
        assertTrue(names, names.contains("${L}whisper.cpp$P") && !names.contains("${L}python$P") && !names.contains("${L}whisper$P"))
        val path = Bidi.ltrInline("فایل‌ها در /sdcard/Download/Armanx ذخیره می‌شوند.")
        assertTrue(path, path.contains("$L/sdcard/Download/Armanx$P"))
        // in the Persian app a list of names reads right-to-left: each name is its own isolate
        val list = Bidi.ltrInline("ripgrep، fd، jq، git، curl و w3m.", rtlUi = true)
        assertTrue(list, list.startsWith("\u200F${L}ripgrep$P،") && list.contains("${L}w3m$P"))
        assertEquals("ripgrep، fd و w3m.", Bidi.ltrInline("ripgrep، fd و w3m."))
        val dom = Bidi.ltrInline("آینهٔ GitHub (ghfast.top) و Hugging Face (hf-mirror.com) را بگذارید.")
        assertTrue(dom, dom.contains("${L}ghfast.top$P") && dom.contains("${L}hf-mirror.com$P"))
    }

    @Test fun english_text_is_left_alone() {
        val en = "Apt mirror: https://ports.ubuntu.com/ubuntu-ports/ and armanx-tts \"text\" out.wav"
        assertEquals(en, Bidi.ltrInline(en))
        assertEquals("", Bidi.ltrInline(""))
    }

    // ---------------------------------------------------------------- 5. numbers

    @Test fun sizes_drop_a_zero_decimal_and_keep_a_real_one() {
        assertEquals("30 MB", Sizes.format(30_000_000, false))
        assertEquals("۳۰ مگابایت", Sizes.format(30_000_000, true))
        assertEquals("29.9 MB", Sizes.format(29_936_675, false))
        assertEquals("۲۹٫۹ مگابایت", Sizes.format(29_936_675, true))
        assertEquals("2 GB", Sizes.format(2_000_000_000, false))
        assertEquals("1.5 GB", Sizes.format(1_500_000_000, false))
        assertEquals("1 KB", Sizes.format(1_000, false))
        assertEquals("750 MB", Sizes.format(750_000_000, false))
        assertEquals("10", Sizes.decimal(9.96))
        assertEquals("3", Attachments.formatSize(3L * 1024 * 1024).removeSuffix(" MB"))
        assertEquals("1.5 MB", Attachments.formatSize(1572864))
        for (b in listOf(1_000L, 12_000L, 300_000L, 4_000_000L, 30_000_000L, 1_000_000_000L)) {
            assertFalse(Sizes.format(b, false), Sizes.format(b, false).contains(".0 "))
            assertFalse(Sizes.format(b, true), Sizes.format(b, true).contains("٫۰"))
        }
    }

    // ---------------------------------------------------------------- 8. apt https with an http fallback

    private fun sh(script: String, dir: File): Pair<Int, String> {
        val p = ProcessBuilder("/bin/sh", "-c", script).directory(dir).redirectErrorStream(true)
        p.environment()["PATH"] = dir.absolutePath + ":" + (System.getenv("PATH") ?: "/usr/bin:/bin")
        val pr = p.start(); val out = pr.inputStream.bufferedReader().readText(); return pr.waitFor() to out
    }

    /** A fake apt-get: https sources fail with a TLS error (no ca-certificates), http works. */
    private fun fakeApt(dir: File, sources: File, httpsWorks: Boolean) {
        File(dir, "apt-get").apply {
            writeText("#!/bin/sh\necho \"apt-get \$*\" >> ${dir.absolutePath}/log\n" +
                "if grep -q 'https://' ${sources.absolutePath} && [ ${if (httpsWorks) 1 else 0} = 0 ]; then echo 'Certificate verification failed'; exit 100; fi\nexit 0\n")
            setExecutable(true)
        }
    }

    @Test fun apt_falls_back_to_http_when_tls_fails_and_goes_back_after_ca_certificates() {
        assumeTrue(File("/bin/sh").canExecute())
        val dir = kotlin.io.path.createTempDirectory("apt352").toFile()
        val src = File(dir, "ubuntu.sources").apply { writeText(GuestSetup.aptSources("https://ports.ubuntu.com/ubuntu-ports/", "https://ports.ubuntu.com/ubuntu-ports/")) }
        val mark = File(dir, "mark"); val ca = File(dir, "ca.crt")
        fakeApt(dir, src, httpsWorks = false)
        val (rc, out) = sh(GuestSetup.aptUpdateCmd(src.absolutePath, mark.absolutePath), dir)
        assertEquals(out, 0, rc)
        assertTrue(out.contains("still verified by apt GPG signatures"))
        assertTrue(src.readText().contains("URIs: http://ports.ubuntu.com/ubuntu-ports/"))
        assertFalse(src.readText().contains("https://"))
        assertTrue(src.readText().contains("Signed-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg"))
        assertTrue(mark.exists())
        // ca-certificates installed and https works now → back to https, marker gone
        ca.writeText("CERT"); fakeApt(dir, src, httpsWorks = true)
        assertEquals(0, sh(GuestSetup.httpsRestoreCmd(src.absolutePath, mark.absolutePath, ca.absolutePath), dir).first)
        assertTrue(src.readText().contains("URIs: https://ports.ubuntu.com/ubuntu-ports/"))
        assertFalse(mark.exists())
        // https works from the start → no fallback, no marker
        val (rc2, _) = sh(GuestSetup.aptUpdateCmd(src.absolutePath, mark.absolutePath), dir)
        assertEquals(0, rc2); assertFalse(mark.exists()); assertTrue(src.readText().contains("https://"))
        dir.deleteRecursively()
    }

    @Test fun default_mirrors_are_https_and_ca_certificates_come_first() {
        assertTrue(com.ayar.agent.runtime.RuntimeSources.defaultAptMirror(com.ayar.agent.runtime.Abi.ARM64).startsWith("https://"))
        val cmd = GuestSetup.aptInstallCommand()
        val ca = cmd.indexOf("install -y --no-install-recommends ca-certificates;")
        assertTrue(ca > 0)
        assertTrue(ca < cmd.indexOf("install -y --no-install-recommends ca-certificates git"))
        assertTrue(cmd.contains("--error-on=any"))
    }
}
