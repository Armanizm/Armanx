package com.ayar.agent.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.ServerMode
import com.ayar.agent.runtime.InstallErrorKind
import com.ayar.agent.runtime.Toolkit
import com.ayar.agent.runtime.ToolkitProgress
import com.ayar.agent.text.Bidi

/**
 * 2.8 «جعبه‌ابزار عامل»: one card per toolkit item (what it gives, download / installed size, status) with one tap to
 * install or remove inside the built-in Linux, a progress line while it runs, the apt mirror in use, and for
 * «دانش آفلاین» the choice of a Persian Wikipedia file with its size shown before downloading.
 */
class ToolkitActivity : BaseActivity() {
    private val tk get() = App.server.toolkit
    private lateinit var box: LinearLayout
    private lateinit var mirrorLine: TextView
    private val onChange: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.tk_title)
        val root = vertical(this, 20)
        root.addView(textView(mixed(R.string.tk_intro), 15f), matchWrap())
        mirrorLine = hint("")
        root.addView(mirrorLine, matchWrap().apply { topMargin = dp(8) })
        root.addView(smallButton(getString(R.string.tk_mirror_change)) { startActivity(Intent(this, RuntimeActivity::class.java)) }, wrapWrap())
        box = vertical(this)
        root.addView(box, matchWrap().apply { topMargin = dp(8) })
        root.addView(hint(mixed(R.string.tk_agents_note)), matchWrap().apply { topMargin = dp(12) })
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onStart() { super.onStart(); tk.addListener(onChange); render() }
    override fun onStop() { super.onStop(); tk.removeListener(onChange) }

    private fun itemTitle(i: Toolkit.Item) = getString(when (i.id) {
        "docs" -> R.string.tk_docs; "ocr" -> R.string.tk_ocr; "stt" -> R.string.tk_stt
        "tts" -> R.string.tk_tts; "wiki" -> R.string.tk_wiki; "memory" -> R.string.tk_mem; else -> R.string.tk_cli
    })

    private fun itemSub(i: Toolkit.Item) = mixed(when (i.id) {
        "docs" -> R.string.tk_docs_sub; "ocr" -> R.string.tk_ocr_sub; "stt" -> R.string.tk_stt_sub
        "tts" -> R.string.tk_tts_sub; "wiki" -> R.string.tk_wiki_sub; "memory" -> R.string.tk_mem_sub; else -> R.string.tk_cli_sub
    })

    private fun stepText(p: ToolkitProgress): String = getString(when (p.step) {
        ToolkitProgress.Step.APT -> R.string.tk_step_apt
        ToolkitProgress.Step.DOWNLOAD -> R.string.tk_step_download
        ToolkitProgress.Step.SETUP -> R.string.tk_step_setup
        ToolkitProgress.Step.UNINSTALL -> R.string.tk_step_remove
    })

    private fun render() {
        box.removeAllViews()
        mirrorLine.text = mixed(getString(R.string.tk_mirror, Bidi.ltr(tk.aptMirror()))) // 3.5.2: the URL's slash stays at its end
        if (hub.settings.mode != ServerMode.BUILTIN || !tk.linuxReady) {
            box.addView(note(getString(R.string.tk_need_linux)), matchWrap())
            box.addView(mainAction(getString(R.string.srv_title)) { startActivity(Intent(this, RuntimeActivity::class.java)) }, matchWrap())
            return
        }
        if (!tk.supported) { box.addView(note(getString(R.string.tc_need_arm64)), matchWrap()); return }
        val running = tk.running
        for (item in Toolkit.ITEMS) {
            val c = card()
            val installed = tk.installed(item)
            val head = horizontal(this)
            head.addView(textView(itemTitle(item), 16f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(textView(if (installed) "✓ " + getString(R.string.tk_installed) else "", 13f, R.color.accent, bold = true), wrapWrap())
            c.addView(head, matchWrap())
            c.addView(textView(itemSub(item), 13.5f, R.color.text), matchWrap().apply { topMargin = dp(4) })
            c.addView(hint(getString(R.string.tk_sizes, size(item.downloadBytes), size(item.installedBytes)) +
                "\n" + item.commands.joinToString("  ")), matchWrap().apply { topMargin = dp(4) })
            val p = tk.progress
            if (running == item.id && p != null) {
                val line = stepText(p) + (if (p.total != null && p.total > 0) "  " + getString(R.string.inst_bytes, size(p.bytes), size(p.total)) else "") +
                    (p.line?.takeIf { it.isNotBlank() }?.let { "\n" + it.take(120) } ?: "")
                c.addView(textView(line, 13f, R.color.muted), matchWrap().apply { topMargin = dp(6) })
                c.addView(android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    isIndeterminate = p.fraction == null; max = 1000; p.fraction?.let { progress = (it * 1000).toInt() }
                }, matchWrap())
                c.addView(smallButton(getString(R.string.cancel)) { tk.cancel() }.apply { setTextColor(color(R.color.error_text)) }, wrapWrap())
            } else {
                tk.error?.takeIf { it.first == item.id && it.second.kind != InstallErrorKind.CANCELLED }?.let { (_, e) ->
                    c.addView(textView(mixed(describeInstall(e) + if (e.kind == InstallErrorKind.NETWORK || e.kind == InstallErrorKind.HTTP) "\n" + getString(R.string.tk_try_mirror) else ""),
                        13f, R.color.error_text).apply { setTextIsSelectable(true) }, matchWrap().apply { topMargin = dp(6) })
                }
                val row = horizontal(this)
                if (!installed) row.addView(smallButton(getString(R.string.tk_install)) { confirmInstall(item) }.apply { isEnabled = running == null })
                else {
                    row.addView(smallButton(getString(R.string.tk_repair)) { tk.install(item) }.apply { isEnabled = running == null })
                    row.addView(smallButton(getString(R.string.tk_remove)) { confirmRemove(item) }.apply { isEnabled = running == null; setTextColor(color(R.color.muted)) })
                }
                c.addView(row, matchWrap())
                if (item.id == "wiki" && installed) addZims(c, running == null)
                if (item.id == "memory" && installed) addMemory(c, running == null)
            }
            box.addView(c, matchWrap().apply { topMargin = dp(10) })
        }
    }

    private fun zimLabel(z: Toolkit.Download): String = getString(when (z.id) {
        "zim-fa-top-mini" -> R.string.tk_zim_top
        "zim-fa-all-mini" -> R.string.tk_zim_all
        "zim-en-top-mini" -> R.string.tk_zim_en_top_mini
        "zim-en-top1m-mini" -> R.string.tk_zim_en_top1m_mini
        "zim-en-all-mini" -> R.string.tk_zim_en_all_mini
        "zim-en-top-nopic" -> R.string.tk_zim_en_top_nopic
        else -> R.string.tk_zim_en_top1m_nopic
    })

    /**
     * «دانش آفلاین»: the Wikipedia files (2.9: Persian and English; both can be installed), each with its size; one tap
     * downloads (resumable, SHA-256 checked) or deletes it. A file larger than the free space gets a warning first.
     */
    private fun addZims(c: LinearLayout, idle: Boolean) {
        val have = tk.installedZims().map { it.id }.toSet()
        c.addView(sectionTitle(getString(R.string.tk_zim_title)))
        for (lang in listOf("fa", "en")) {
            c.addView(hint(getString(if (lang == "fa") R.string.tk_zim_lang_fa else R.string.tk_zim_lang_en)), matchWrap().apply { topMargin = dp(6) })
            for (z in Toolkit.ZIMS.filter { Toolkit.zimLang(it) == lang }) {
                val label = zimLabel(z) + if (z.id == Toolkit.RECOMMENDED_ZIM) " · " + getString(R.string.tk_recommended) else ""
                c.addView(listRow(label, size(z.sizeBytes) + " · " + z.fileName, if (z.id in have) "✓" else null) {
                    if (!idle) return@listRow
                    if (z.id in have) confirmDelete(label, z) else confirmDownload(label, z)
                }, matchWrap())
            }
        }
        c.addView(hint(mixed(R.string.tk_zim_both)), matchWrap().apply { topMargin = dp(4) })
    }

    private fun confirmDelete(label: String, z: Toolkit.Download) {
        AlertDialog.Builder(this).setMessage(getString(R.string.tk_zim_delete, label, size(z.sizeBytes)))
            .setPositiveButton(R.string.delete) { _, _ -> tk.deleteZim(z) }.setNegativeButton(R.string.cancel, null).show()
    }

    /** Size before downloading; a clear warning when the phone does not have room (download + 300 MB to spare). */
    private fun confirmDownload(label: String, z: Toolkit.Download, item: Toolkit.Item = Toolkit.WIKI) {
        val free = tk.freeBytes()
        val part = java.io.File(tk.guestFile(z.guestPath).path + ".part").let { if (it.isFile) it.length() else 0L }
        val short = free >= 0 && free < z.sizeBytes - part + 300_000_000L
        val msg = getString(if (item == Toolkit.WIKI) R.string.tk_zim_download else R.string.tk_embed_download, size(z.sizeBytes), size(free.coerceAtLeast(0))) +
            (if (part > 0) "\n" + getString(R.string.tk_resume, size(part)) else "") +
            (if (short) "\n\n⚠️ " + getString(R.string.tk_no_space_warn, size(z.sizeBytes - part + 300_000_000L)) else "")
        AlertDialog.Builder(this).setTitle(label).setMessage(msg)
            .setPositiveButton(if (short) R.string.tk_download_anyway else R.string.llm_download_short) { _, _ -> tk.install(item, z.id) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    /** 2.9 «حافظهٔ مشترک»: the optional embedding model (vector search) and the way to the memory screen. */
    private fun addMemory(c: LinearLayout, idle: Boolean) {
        val have = tk.installedEmbeds().map { it.id }.toSet()
        c.addView(mainAction(getString(R.string.mem_open)) { startActivity(Intent(this, MemoryActivity::class.java)) }, matchWrap().apply { topMargin = dp(6) })
        c.addView(sectionTitle(getString(R.string.tk_embed_title)))
        for (z in Toolkit.EMBEDS) {
            val label = getString(if (z.id == Toolkit.DEFAULT_EMBED) R.string.tk_embed_gemma else R.string.tk_embed_bge)
            c.addView(listRow(label, size(z.sizeBytes) + " · " + z.fileName, if (z.id in have) "✓" else null) {
                if (!idle) return@listRow
                if (z.id in have) confirmDelete(label, z) else confirmDownload(label, z, Toolkit.MEMORY)
            }, matchWrap())
        }
        c.addView(hint(getString(if (have.isEmpty()) R.string.tk_embed_none else R.string.tk_embed_note)), matchWrap().apply { topMargin = dp(4) })
    }

    private fun confirmInstall(item: Toolkit.Item) {
        val plan = tk.plan(item)
        val msg = getString(R.string.tk_install_body, itemTitle(item), size(plan.downloadBytes.coerceAtLeast(item.downloadBytes / 10)),
            size(item.installedBytes), size(tk.freeBytes().coerceAtLeast(0)))
        AlertDialog.Builder(this).setTitle(itemTitle(item)).setMessage(msg)
            .setPositiveButton(R.string.tk_install) { _, _ -> tk.install(item) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun confirmRemove(item: Toolkit.Item) {
        AlertDialog.Builder(this).setMessage(getString(R.string.tk_remove_body, itemTitle(item)))
            .setPositiveButton(R.string.tk_remove) { _, _ -> tk.uninstall(item) }
            .setNegativeButton(R.string.cancel, null).show()
    }

}
