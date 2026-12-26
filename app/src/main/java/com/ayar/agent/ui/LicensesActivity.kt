package com.ayar.agent.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import com.ayar.agent.R
import com.ayar.agent.text.Bidi

/**
 * 3.5.2 «مجوزها و اعلان‌ها / Licenses & notices»: third-party code inside the APK (with source links for the
 * copyleft parts: proot GPL-2.0, talloc LGPL-3.0) and the models / data the app downloads on request.
 */
object Notices {
    enum class Group { CODE, MODELS }

    data class Entry(val name: String, val license: String, val faWhat: String, val enWhat: String, val url: String, val group: Group,
                     /** Where the exact source of the shipped binary is (copyleft parts), "" = same as [url]. */
                     val source: String = "")

    val ENTRIES = listOf(
        Entry("PRoot 5.1.107.105 (Termux build)", "GPL-2.0", "اجرای لینوکس داخلی بدون روت (libproot.so و loader)",
            "Runs the built-in Linux without root (libproot.so and its loader)", "https://github.com/termux/proot", Group.CODE,
            "https://github.com/termux/proot/archive/v5.1.107.105.zip"),
        Entry("talloc 2.5.0", "LGPL-3.0-or-later", "کتابخانهٔ حافظهٔ proot (libtalloc.so)", "proot's memory library (libtalloc.so)",
            "https://talloc.samba.org/", Group.CODE, "https://www.samba.org/ftp/talloc/talloc-2.5.0.tar.gz"),
        // 3.5.3: licence verified against the upstream LICENSE (BSD-3-Clause, © 2013 Sergii Pylypenko, © 2017 Fredrik Fornwall)
        Entry("libandroid-shmem 0.7 (Termux build)", "BSD-3-Clause", "حافظهٔ مشترک System V برای proot (© Sergii Pylypenko، Fredrik Fornwall)",
            "System V shared memory for proot (© Sergii Pylypenko, Fredrik Fornwall)",
            "https://github.com/termux/libandroid-shmem/blob/master/LICENSE", Group.CODE),
        Entry("Termux terminal-emulator / terminal-view 0.118.1", "Apache-2.0", "ترمینال داخل برنامه", "The in-app terminal",
            "https://github.com/termux/termux-app/tree/v0.118.1", Group.CODE),
        Entry("OkHttp 4.12", "Apache-2.0", "اتصال به سرور و دانلودها", "Server connection and downloads", "https://github.com/square/okhttp", Group.CODE),
        Entry("Kotlin, kotlinx.coroutines, AndroidX", "Apache-2.0", "زبان و کتابخانه‌های پایه", "Language and base libraries",
            "https://github.com/Kotlin/kotlinx.coroutines", Group.CODE),
        Entry("Lucide icons", "ISC", "نمادهای خطی", "Line icons", "https://lucide.dev/license", Group.CODE),
        Entry("Vazirmatn", "SIL OFL 1.1", "قلم برنامه", "App font", "https://github.com/rastikerdar/vazirmatn", Group.CODE),
        Entry("SenPai Academy 0.7.1 (Matin SenPai)", "Apache-2.0", "دستورالعمل‌های معلم در قالب «یادگیری» (AGENTS.md، teaching/، skills/)",
            "Tutor instructions in the «Learning» template (AGENTS.md, teaching/, skills/)", "https://github.com/MatinSenPai/senpai-academy", Group.CODE),
        Entry("llama.cpp", "MIT", "موتور مدل آفلاین (دانلود جدا)", "Offline model engine (downloaded separately)", "https://github.com/ggml-org/llama.cpp", Group.CODE),
        // ---- models and data (downloaded only when the user asks)
        Entry("Qwen3.5 (Alibaba Qwen)", "Apache-2.0", "مدل آفلاین پیش‌فرض", "Default offline model", "https://huggingface.co/Qwen", Group.MODELS),
        Entry("Gemma 4 / EmbeddingGemma (Google)", "Gemma Terms of Use", "مدل آفلاین اختیاری و مدل معنایی حافظه؛ استفاده طبق شرایط Gemma و سیاست استفادهٔ ممنوع",
            "Optional offline model and memory embeddings; use under the Gemma Terms and Prohibited Use Policy", "https://ai.google.dev/gemma/terms", Group.MODELS),
        Entry("Wikipedia (via Kiwix ZIM)", "CC BY-SA 4.0", "ویکی‌پدیای آفلاین؛ متن مقاله‌ها از نویسندگان ویکی‌پدیا، با همان مجوز",
            "Offline Wikipedia; article text by Wikipedia contributors, under the same licence", "https://creativecommons.org/licenses/by-sa/4.0/", Group.MODELS,
            "https://download.kiwix.org/zim/wikipedia/"),
        Entry("Piper (engine) + voice fa_IR gyro medium", "MIT (engine) · voice: see its model card", "متن به گفتار؛ مجوز داده‌های صدا در کارت مدل صدا آمده است",
            "Text to speech; the voice's dataset licence is on its model card", "https://huggingface.co/rhasspy/piper-voices/blob/main/fa/fa_IR/gyro/medium/MODEL_CARD", Group.MODELS,
            "https://github.com/rhasspy/piper"),
        Entry("whisper.cpp + Whisper small", "MIT", "گفتار به متن", "Speech to text", "https://github.com/ggml-org/whisper.cpp", Group.MODELS),
        Entry("Tesseract OCR + tessdata (fas, eng)", "Apache-2.0", "متن عکس (از Ubuntu)", "Text in pictures (from Ubuntu)", "https://github.com/tesseract-ocr/tesseract", Group.MODELS),
        Entry("Ubuntu 24.04 Base + packages", "various (see /usr/share/doc/*/copyright)", "لینوکس داخلی؛ مجوز هر بسته در خود لینوکس است",
            "The built-in Linux; each package's licence is inside it", "https://ubuntu.com/legal/intellectual-property-policy", Group.MODELS),
    )
}

class LicensesActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.lic_title)
        val fa = resources.configuration.locales[0].language == "fa"
        val root = vertical(this, 16).apply { tag = "licenses" }
        root.addView(hint(getString(R.string.lic_intro)), matchWrap())
        for (g in Notices.Group.entries) {
            root.addView(sectionTitle(getString(if (g == Notices.Group.CODE) R.string.lic_code else R.string.lic_models)), matchWrap().apply { topMargin = dp(14) })
            val card = groupCard()
            Notices.ENTRIES.filter { it.group == g }.forEachIndexed { i, e ->
                if (i > 0) card.addView(divider())
                card.addView(row(e, fa), matchWrap())
            }
            root.addView(card, matchWrap().apply { topMargin = dp(6) })
        }
        root.addView(hint(getString(R.string.lic_gpl_note)), matchWrap().apply { topMargin = dp(14) })
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun row(e: Notices.Entry, fa: Boolean): View {
        val r = vertical(this).apply {
            tag = "lic-" + e.name
            setPadding(dp(Tok.PAD), dp(12), dp(Tok.PAD), dp(12))
            isClickable = true; isFocusable = true
            setOnClickListener { open(e.url) }
        }
        r.pressable()
        r.addView(textView(Bidi.isolate(e.name), 15f).apply { medium(); textDirection = View.TEXT_DIRECTION_LOCALE }, matchWrap())
        r.addView(textView(Bidi.isolate(e.license), 13f, R.color.accent).apply { textDirection = View.TEXT_DIRECTION_LOCALE }, matchWrap().apply { topMargin = dp(2) })
        r.addView(hint(mixed(if (fa) e.faWhat else e.enWhat)), matchWrap().apply { topMargin = dp(2) })
        if (e.source.isNotBlank()) r.addView(textView(getString(R.string.lic_source) + " " + Bidi.ltr(e.source), 12f, R.color.muted).apply {
            textDirection = View.TEXT_DIRECTION_LOCALE; setTextIsSelectable(false)
            setOnClickListener { open(e.source) }
        }, matchWrap().apply { topMargin = dp(2) })
        return r
    }

    private fun open(url: String) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
}
