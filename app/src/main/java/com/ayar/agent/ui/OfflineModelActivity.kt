package com.ayar.agent.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.ServerMode
import com.ayar.agent.runtime.InstallErrorKind
import com.ayar.agent.runtime.LlmStep
import com.ayar.agent.runtime.LocalLlm
import com.ayar.agent.runtime.LocalModel
import com.ayar.agent.runtime.ServerStatus

/**
 * 2.2 «مدل آفلاین»: pick a small model, one tap to download it (resumable, checksum-verified), one tap to turn it on or
 * off. Warnings about heat, battery and quality are always visible; mirrors, threads, context, idle stop, the short
 * prompt and the log live under «پیشرفته».
 */
class OfflineModelActivity : BaseActivity() {
    private val llm get() = App.server.llm
    private lateinit var modelsBox: LinearLayout
    /** 2.8: the one-time Qwen3.5 suggestion / «delete the old model» hint. */
    private lateinit var hintBox: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var bar: ProgressRing
    private var wasInstalling = false
    private lateinit var detailText: TextView
    private lateinit var errorText: TextView
    private lateinit var actionBox: LinearLayout
    private lateinit var secondary: LinearLayout
    private lateinit var logText: TextView
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var engineLine: TextView
    private val onChange: () -> Unit = { render() }
    private val tick = object : Runnable { override fun run() { renderLog(); ui.postDelayed(this, 1500) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.llm_title)
        val s = hub.settings
        val root = vertical(this, 20)
        root.addView(illustration(R.drawable.ill_offline_model, 130), illustrationParams(this, 130))
        root.addView(textView(getString(R.string.llm_intro), 15f), matchWrap().apply { topMargin = dp(8) })
        root.addView(note(getString(R.string.llm_warning)), matchWrap().apply { topMargin = dp(12) })

        hintBox = vertical(this)
        root.addView(hintBox, matchWrap().apply { topMargin = dp(10) })
        root.addView(sectionTitle(getString(R.string.llm_pick)))
        modelsBox = vertical(this)
        root.addView(modelsBox, matchWrap())

        statusText = textView("", 15f, bold = true).apply { setPadding(0, dp(14), 0, dp(2)) }
        root.addView(statusText, matchWrap())
        bar = ProgressRing(this, 96).apply { max = 1000; visibility = View.GONE }
        root.addView(bar, matchWrap().apply { topMargin = dp(6); bottomMargin = dp(4) })
        detailText = hint("")
        root.addView(detailText, matchWrap())
        errorText = textView("", 13.5f, R.color.error_text).apply {
            background = rounded(color(R.color.error_bg), 18); setPadding(dp(14), dp(12), dp(14), dp(12)); setTextIsSelectable(true)
        }.withErrorArt()
        root.addView(errorText, matchWrap().apply { topMargin = dp(8) })
        actionBox = vertical(this)
        root.addView(actionBox, matchWrap().apply { topMargin = dp(12) })
        secondary = horizontal(this)
        root.addView(secondary, matchWrap())

        root.addView(switchRow(getString(R.string.llm_fallback), getString(R.string.llm_fallback_hint), s.offlineFallback) {
            s.offlineFallback = it
        }, matchWrap().apply { topMargin = dp(12) })

        // ---- advanced ----
        val adv = advancedSection(root)
        adv.addView(switchRow(getString(R.string.llm_short_prompt), getString(R.string.llm_short_prompt_hint), s.offlineShortPrompt) {
            s.offlineShortPrompt = it
        })
        adv.addView(choiceRow(getString(R.string.llm_threads), listOf("2" to 2, "3" to 3, "4" to 4, "6" to 6, "8" to 8), s.offlineThreads) {
            s.offlineThreads = it; restartHint()
        })
        adv.addView(hint(getString(R.string.llm_threads_hint)))
        adv.addView(choiceRow(getString(R.string.llm_context), listOf("4K" to 4096, "8K" to 8192, "16K" to 16384), s.offlineContext) {
            s.offlineContext = it; llm.registerInOpenCode(); restartHint()
        })
        adv.addView(hint(getString(R.string.llm_context_hint)))
        // 2.8: picture detail for models with vision (image tokens per picture; fewer = much faster on a phone)
        adv.addView(choiceRow(getString(R.string.llm_img_detail), listOf(
            getString(R.string.llm_img_auto) to 0, getString(R.string.llm_img_low) to 256,
            getString(R.string.llm_img_mid) to 512, getString(R.string.llm_img_high) to 1024,
        ), s.offlineImageTokens) { s.offlineImageTokens = it; restartHint() })
        adv.addView(hint(getString(R.string.llm_img_detail_hint)))
        adv.addView(choiceRow(getString(R.string.llm_idle), listOf(
            getString(R.string.minutes_n, 5) to 5, getString(R.string.minutes_n, 10) to 10,
            getString(R.string.minutes_n, 30) to 30, getString(R.string.never) to 0,
        ), s.offlineIdleMinutes) { s.offlineIdleMinutes = it })
        val hf = urlField(adv, getString(R.string.llm_mirror), LocalLlm.HF_BASE, s.hfMirror) { s.hfMirror = it }
        adv.addView(smallButton("hf-mirror.com") { hf.setText(LocalLlm.HF_MIRROR_PRESET); s.hfMirror = LocalLlm.HF_MIRROR_PRESET }, wrapWrap())
        val gh = urlField(adv, getString(R.string.llm_engine_mirror), "https://ghfast.top/", s.githubMirror) { s.githubMirror = it }
        adv.addView(smallButton("ghfast.top") { gh.setText(com.ayar.agent.runtime.Toolchain.GITHUB_MIRROR_PRESET); s.githubMirror = com.ayar.agent.runtime.Toolchain.GITHUB_MIRROR_PRESET }, wrapWrap())
        adv.addView(hint(getString(R.string.llm_mirror_hint)))
        adv.addView(hint(getString(R.string.llm_sources, LocalLlm.LLAMA_TAG)).apply { setPadding(0, dp(8), 0, 0) })
        engineLine = hint("")
        adv.addView(engineLine, matchWrap())
        adv.addView(sectionTitle(getString(R.string.srv_log)))
        val logRow = horizontal(this)
        logRow.addView(smallButton(getString(R.string.copy)) { copyToClipboard(llm.log.text()) })
        logRow.addView(smallButton(getString(R.string.srv_log_clear)) { llm.log.clear(); renderLog() })
        adv.addView(logRow)
        logText = ltrText("", 10.5f).apply { setTextIsSelectable(true); setPadding(dp(8), dp(6), dp(8), dp(6)); maxLines = 40 }
        adv.addView(logText.also { it.background = rounded(color(R.color.code_bg), 10) }, matchWrap())
        adv.addView(smallButton(getString(R.string.llm_delete_all)) { confirmDeleteAll() }.apply { setTextColor(color(R.color.error_text)) }, wrapWrap())

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onStart() {
        super.onStart(); llm.addListener(onChange); render(); ui.post(tick)
        // 2.8: opened from the offline chat for a picture: offer the vision model right away
        intent.getStringExtra(EXTRA_SUGGEST)?.let { id ->
            intent.removeExtra(EXTRA_SUGGEST)
            LocalLlm.model(id)?.let { m ->
                if (llm.modelInstalled(m)) { hub.settings.offlineModel = m.id; render() } else if (!llm.installing) confirmDownload(m)
            }
        }
    }
    override fun onStop() { super.onStop(); llm.removeListener(onChange); ui.removeCallbacks(tick) }

    private fun restartHint() {
        if (llm.isRunning) android.widget.Toast.makeText(this, R.string.llm_applies_next_start, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun modelLine(m: LocalModel): String {
        val parts = ArrayList<String>()
        parts += size(m.totalBytes)
        parts += getString(R.string.llm_ram, size(m.ramMb * 1024L * 1024L))
        parts += getString(R.string.llm_speed_est, m.speedLow, m.speedHigh)
        return parts.joinToString(" · ")
    }

    private fun badges(m: LocalModel): String {
        val b = ArrayList<String>()
        if (m.recommended) b += getString(R.string.llm_badge_default)
        if (m.vision) b += getString(R.string.llm_badge_vision)
        if (m.stronger) b += getString(R.string.llm_badge_stronger)
        if (m.legacy) b += getString(R.string.llm_badge_legacy)
        if (m.light) b += getString(R.string.llm_badge_light)
        if (m.agentTools) b += getString(R.string.llm_badge_tools) else b += getString(R.string.llm_badge_chat)
        if (m.slow) b += getString(R.string.llm_badge_slow)
        when (LocalLlm.ramFit(m, llm.totalRamMb())) {
            LocalLlm.RamFit.TOO_BIG -> b += getString(R.string.llm_badge_ram_big)
            LocalLlm.RamFit.TIGHT -> b += getString(R.string.llm_badge_ram_tight)
            LocalLlm.RamFit.OK -> Unit
        }
        return b.joinToString(" · ")
    }

    private var modelsKey: String? = null
    private var actionKey: String? = null

    private fun renderModels() {
        val sel = llm.selected()
        val key = sel.id + "|" + llm.runningModel?.id + llm.isRunning + "|" + llm.installing + "|" +
            LocalLlm.MODELS.joinToString(",") { m -> "" + llm.modelInstalled(m) + (llm.partialBytes(m) * 100 / m.totalBytes) }
        if (key == modelsKey) return
        modelsKey = key
        modelsBox.removeAllViews()
        for (m in LocalLlm.MODELS) {
            val have = llm.modelInstalled(m)
            val part = llm.partialBytes(m)
            val mark = when {
                llm.runningModel?.id == m.id && llm.isRunning -> getString(R.string.llm_mark_on)
                have -> "✓"
                part > 0 -> percentText((part * 100 / m.totalBytes).toInt())
                else -> ""
            }
            val row = listRow((if (m.id == sel.id) "◉  " else "○  ") + m.title, modelLine(m) + "\n" + badges(m), mark) {
                if (llm.installing) return@listRow
                hub.settings.offlineModel = m.id
                render()
            }
            if (m.id == sel.id) row.background = rounded(color(R.color.user_bubble), 12)
            row.setOnLongClickListener { if (have || part > 0) confirmDelete(m); true }
            modelsBox.addView(row, matchWrap().apply { topMargin = dp(2) })
        }
    }

    private fun stepLabel(s: LlmStep): String = getString(when (s) {
        LlmStep.CHECK -> R.string.llm_step_check
        LlmStep.APT -> R.string.llm_step_apt
        LlmStep.ENGINE_DOWNLOAD -> R.string.llm_step_engine
        LlmStep.ENGINE_INSTALL -> R.string.llm_step_engine_install
        LlmStep.MODEL_DOWNLOAD -> R.string.llm_step_model
        LlmStep.CONFIGURE -> R.string.llm_step_configure
    })

    private fun render() {
        // 2.3: download finished cleanly (seen while this screen was open) → small celebration
        val inst = llm.installing
        if (com.ayar.agent.data.Look.celebrateEdge(wasInstalling, inst, llm.error == null && llm.ready()))
            Celebrate.burst(this, getString(R.string.celebrate_model))
        wasInstalling = inst
        renderModels()
        renderHints()
        val m = llm.selected()
        val linuxOk = hub.settings.mode == ServerMode.BUILTIN && llm.linuxReady
        val err = llm.error
        // the buttons are rebuilt only when the state they depend on changes (progress arrives several times a second)
        val aKey = listOf(m.id, llm.installing, llm.status, llm.ready(), llm.anyReady(), llm.partialBytes(m) > 0, linuxOk).joinToString()
        val rebuild = aKey != actionKey
        if (rebuild) { actionKey = aKey; actionBox.removeAllViews(); secondary.removeAllViews() }
        bar.gone(!llm.installing && llm.status != ServerStatus.STARTING)
        errorText.gone(true)
        detailText.text = ""

        when {
            !llm.supported -> { statusText.text = getString(R.string.tc_need_arm64); return }
            !linuxOk -> {
                statusText.text = getString(R.string.llm_need_linux)
                if (rebuild) actionBox.addView(mainAction(getString(R.string.srv_title)) { startActivity(Intent(this, RuntimeActivity::class.java)) }, matchWrap())
                return
            }
            llm.installing -> {
                val p = llm.progress
                statusText.text = p?.let { stepLabel(it.step) } ?: getString(R.string.llm_step_check)
                bar.isIndeterminate = p?.fraction == null
                p?.fraction?.let { bar.progress = (it * 1000).toInt() }
                detailText.text = when {
                    p?.total != null && p.total > 0 -> getString(R.string.inst_bytes, size(p.bytes), size(p.total))
                    else -> p?.line.orEmpty()
                }
                if (rebuild) actionBox.addView(smallButton(getString(R.string.cancel)) { llm.cancelDownload() }.apply { setTextColor(color(R.color.error_text)) }, wrapWrap())
                return
            }
        }

        if (err != null && err.kind != InstallErrorKind.CANCELLED) {
            errorText.text = describeInstall(err) + if (err.kind == InstallErrorKind.NETWORK || err.kind == InstallErrorKind.HTTP) "\n\n" + getString(R.string.llm_try_mirror) else ""
            errorText.gone(false)
        }

        val ready = llm.ready()
        val st = llm.status
        statusText.text = when {
            st == ServerStatus.STARTING -> getString(R.string.llm_starting, (llm.runningModel ?: m).title)
            st == ServerStatus.RUNNING -> getString(R.string.llm_on, llm.runningModel?.title ?: m.title)
            st == ServerStatus.STOPPING -> getString(R.string.srv_st_stopping)
            st == ServerStatus.FAILED && llm.startError != null -> getString(R.string.llm_off)
            ready -> getString(R.string.llm_off)
            llm.partialBytes(m) > 0 -> getString(R.string.llm_partial)
            else -> getString(R.string.llm_not_downloaded)
        }
        if (st == ServerStatus.STARTING) bar.isIndeterminate = true
        if (st == ServerStatus.FAILED && llm.startError != null) { errorText.text = describeLlmStart(llm.startError); errorText.gone(false) }
        if (st == ServerStatus.RUNNING) detailText.text = getString(R.string.llm_on_detail, llm.threads(), llm.ctx() / 1024) +
            (llm.lastSpeed?.let { "\n" + getString(R.string.llm_speed, it.genPerSec.toInt(), it.promptPerSec.toInt()) } ?: "")
        else if (!ready) {
            val free = llm.freeBytes()
            detailText.text = getString(R.string.llm_space, size(llm.requiredSpace(m)), size(free.coerceAtLeast(0)))
        }

        if (!rebuild) return
        when {
            st == ServerStatus.RUNNING || st == ServerStatus.STARTING ->
                actionBox.addView(mainAction(getString(R.string.llm_stop)) { llm.stop() }, matchWrap())
            ready -> actionBox.addView(mainAction(getString(R.string.llm_start)) { llm.startAsync(m) }, matchWrap())
            else -> actionBox.addView(mainAction(getString(
                if (llm.partialBytes(m) > 0) R.string.llm_resume else R.string.llm_download, size(m.totalBytes))) { confirmDownload(m) }, matchWrap())
        }
        if (llm.anyReady()) {
            secondary.addView(smallButton(getString(R.string.llm_chat_open)) { startActivity(Intent(this, OfflineChatActivity::class.java)) })
            if (ready) secondary.addView(smallButton(getString(R.string.llm_delete)) { confirmDelete(m) }.apply { setTextColor(color(R.color.muted)) })
        }
    }

    private var hintsKey: String? = null

    /**
     * 2.8, for existing installs: a gentle one-time card suggesting Qwen3.5 4B (pictures, better tools) while an older
     * model is installed; after Qwen3.5 is in, a one-time card offering to delete Qwen3 4B to free ≈2.5 GB. Nothing is
     * switched or deleted by itself.
     */
    private fun renderHints() {
        val s = hub.settings
        val ids = llm.installedModels().map { it.id }.toSet()
        val up = !llm.installing && LocalLlm.suggestUpgrade(ids, s.llmUpgradeHintDone)
        val old = if (llm.installing) null else LocalLlm.suggestDeleteOld(ids, s.llmDeleteOldHintDone)
        val engineOld = !llm.engineInstalled() && llm.legacyEngineInstalled()
        if (::engineLine.isInitialized) engineLine.text = if (engineOld) getString(R.string.llm_engine_old, LocalLlm.LEGACY_TAG, LocalLlm.LLAMA_TAG) else ""
        val key = "$up|${old?.id}|$engineOld"
        if (key == hintsKey) return
        hintsKey = key
        hintBox.removeAllViews()
        val n = LocalLlm.DEFAULT_MODEL
        if (up) hintBox.addView(hintCard(getString(R.string.llm_up_title, n.title), getString(R.string.llm_up_body, n.title, size(n.totalBytes)),
            getString(R.string.llm_download_short) to { confirmDownload(n) },
            getString(R.string.llm_later) to { s.llmUpgradeHintDone = true; hintsKey = null; renderHints() }), matchWrap())
        if (old != null) hintBox.addView(hintCard(getString(R.string.llm_old_title), getString(R.string.llm_old_body, n.title, old.title, size(old.totalBytes)),
            getString(R.string.llm_old_delete, old.title) to { confirmDelete(old) },
            getString(R.string.llm_keep) to { s.llmDeleteOldHintDone = true; hintsKey = null; renderHints() }), matchWrap())
        if (engineOld && !up) hintBox.addView(hintCard(getString(R.string.llm_engine_title), getString(R.string.llm_engine_body, size(LocalLlm.LLAMA.sizeBytes)),
            getString(R.string.llm_engine_update) to { llm.updateEngine() }, null), matchWrap())
    }

    private fun hintCard(title: String, body: String, primary: Pair<String, () -> Unit>, secondary: Pair<String, () -> Unit>?): View {
        val c = vertical(this).apply {
            background = rounded(color(R.color.user_bubble), 18)
            setPadding(dp(16), dp(14), dp(16), dp(10))
        }
        c.addView(textView(title, 15f, bold = true), matchWrap())
        c.addView(textView(body, 14f, R.color.text), matchWrap().apply { topMargin = dp(4) })
        val row = horizontal(this)
        row.addView(smallButton(primary.first) { primary.second() })
        secondary?.let { sec -> row.addView(smallButton(sec.first) { sec.second() }.apply { setTextColor(color(R.color.muted)) }) }
        c.addView(row, matchWrap().apply { topMargin = dp(6) })
        return c
    }

    private fun renderLog() {
        if (!::logText.isInitialized) return
        logText.text = llm.log.snapshot().takeLast(40).joinToString("\n").ifEmpty { getString(R.string.srv_log_empty) }
    }

    private fun confirmDownload(m: LocalModel) {
        val fit = LocalLlm.ramFit(m, llm.totalRamMb())
        val msg = StringBuilder(getString(R.string.llm_download_body, m.title, size(m.totalBytes)))
        if (m.vision) msg.append("\n\n").append(getString(R.string.llm_download_vision, size(m.mmproj!!.sizeBytes)))
        if (m.slow) msg.append("\n\n").append(getString(R.string.llm_slow_warning))
        if (fit != LocalLlm.RamFit.OK) msg.append("\n\n").append(getString(R.string.llm_ram_warning, size(m.ramMb * 1024L * 1024L)))
        AlertDialog.Builder(this).setTitle(m.title).setMessage(msg)
            .setPositiveButton(R.string.llm_download_short) { _, _ ->
                if (m.id == LocalLlm.DEFAULT_MODEL.id) hub.settings.llmUpgradeHintDone = true
                llm.download(m)
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun confirmDelete(m: LocalModel) {
        AlertDialog.Builder(this).setMessage(getString(R.string.llm_delete_confirm, m.title, size(m.totalBytes)))
            .setPositiveButton(R.string.delete) { _, _ -> llm.delete(m) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun confirmDeleteAll() {
        AlertDialog.Builder(this).setMessage(R.string.llm_delete_all_confirm)
            .setPositiveButton(R.string.delete) { _, _ -> llm.deleteAll() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    companion object {
        /** 2.8: a model id to offer right away (the offline chat sends Qwen3.5 when a picture needs vision). */
        const val EXTRA_SUGGEST = "suggest_model"
    }
}
