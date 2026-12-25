package com.ayar.agent.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.ServerMode
import com.ayar.agent.runtime.InstallErrorKind
import com.ayar.agent.runtime.Toolchain
import com.ayar.agent.runtime.ToolchainInstaller
import com.ayar.agent.runtime.ToolchainStep

/**
 * 2.1 «نصب ابزار ساخت APK»: sizes and free space, one-tap install with per-step progress (resumable), Persian errors
 * with the log tail, repair, uninstall (optionally JDK and Gradle caches), mirrors & proxy, and the built APKs.
 */
class ToolchainActivity : BaseActivity() {
    private val tc: ToolchainInstaller get() = App.server.toolchain
    private lateinit var stateText: TextView
    private lateinit var sizeText: TextView
    private lateinit var stepsBox: LinearLayout
    private lateinit var bar: ProgressRing
    private var wasRunning = false
    private lateinit var lineText: TextView
    private lateinit var errorText: TextView
    private lateinit var buttons: LinearLayout
    private lateinit var advButtons: LinearLayout
    private val onChange: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.tc_title)
        val root = vertical(this, 20)
        root.addView(illustration(R.drawable.ill_apk_tools, 130), illustrationParams(this, 130))
        root.addView(textView(getString(R.string.tc_intro_simple), 15f), matchWrap().apply { topMargin = dp(8) })
        stateText = textView("", 16f, bold = true).apply { setPadding(0, dp(14), 0, dp(4)) }
        root.addView(stateText, matchWrap())
        sizeText = hint("")
        root.addView(sizeText, matchWrap())

        stepsBox = vertical(this).apply { setPadding(0, dp(10), 0, dp(4)) }
        root.addView(stepsBox, matchWrap())
        bar = ProgressRing(this, 96).apply { max = 1000 }
        root.addView(bar, matchWrap().apply { topMargin = dp(4); bottomMargin = dp(4) })
        lineText = ltrText("", 11.5f, R.color.muted).apply { maxLines = 2 }
        root.addView(lineText, matchWrap())
        errorText = textView("", 13.5f, R.color.error_text).apply {
            background = rounded(color(R.color.error_bg), 18); setPadding(dp(14), dp(12), dp(14), dp(12)); setTextIsSelectable(true)
        }.withErrorArt()
        root.addView(errorText, matchWrap().apply { topMargin = dp(8) })

        buttons = vertical(this).apply { setPadding(0, dp(12), 0, 0) }
        root.addView(buttons, matchWrap())

        // ---- advanced: what is installed, repair / remove, download sources ----
        val adv = advancedSection(root)
        adv.addView(hint(getString(R.string.tc_intro)), matchWrap())
        adv.addView(hint(getString(R.string.tc_first_build)), matchWrap().apply { topMargin = dp(6) })
        advButtons = vertical(this)
        adv.addView(advButtons, matchWrap())
        adv.addView(smallButton(getString(R.string.onb_mirrors)) {
            MirrorFields.dialog(this, hub.settings) {
                val s = App.server
                s.runtime.abi?.let { abi -> if (s.runtime.rootfs.isDirectory) runCatching { s.installer.configure(abi) } }
                if (ToolchainInstaller.present(s.runtime)) runCatching { tc.writeConfig() }
            }
        }, wrapWrap())
        adv.addView(hint(getString(R.string.mirror_build_hint)), matchWrap())
        adv.addView(hint(getString(R.string.tc_sources)), matchWrap().apply { topMargin = dp(6) })
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onStart() { super.onStart(); tc.addListener(onChange); render() }
    override fun onStop() { super.onStop(); tc.removeListener(onChange) }

    private fun stepLabel(s: ToolchainStep): String = getString(when (s) {
        ToolchainStep.CHECK -> R.string.tc_step_check
        ToolchainStep.APT_JDK -> R.string.tc_step_apt
        ToolchainStep.DOWNLOAD -> R.string.tc_step_download
        ToolchainStep.INSTALL_SDK -> R.string.tc_step_install
        ToolchainStep.CONFIGURE -> R.string.tc_step_configure
        ToolchainStep.VERIFY -> R.string.tc_step_verify
    })

    private fun render() {
        // 2.3: install finished cleanly while watching → small celebration
        if (com.ayar.agent.data.Look.celebrateEdge(wasRunning, tc.running, tc.error == null && tc.installed && tc.lastResult == ToolchainInstaller.Result.INSTALLED))
            Celebrate.burst(this, getString(R.string.tc_done))
        wasRunning = tc.running
        val linuxOk = hub.settings.mode == ServerMode.BUILTIN && tc.linuxReady
        val installed = !tc.running && tc.installed
        stateText.text = when {
            !tc.supported -> getString(R.string.tc_need_arm64)
            !linuxOk -> getString(R.string.tc_need_linux)
            tc.running -> getString(R.string.tc_state_running)
            installed -> getString(R.string.tc_state_installed)
            tc.partial -> getString(R.string.tc_state_partial)
            else -> getString(R.string.tc_state_none)
        }
        val free = tc.freeBytes().coerceAtLeast(0)
        sizeText.text = getString(R.string.tc_sizes, size(if (installed) 0 else tc.downloadSize()),
            size(if (installed) Toolchain.FIRST_BUILD_APPROX else tc.requiredSpace() + Toolchain.FIRST_BUILD_APPROX), size(free))

        // per-step checklist: only while installing or after a failure (otherwise it is noise)
        stepsBox.removeAllViews()
        stepsBox.gone(!tc.running && tc.error == null)
        val remaining = tc.remainingSteps().toSet()
        val p = tc.progress
        val err = tc.error
        for (s in ToolchainStep.entries) {
            val current = tc.running && p?.step == s
            val failed = !tc.running && err != null && err.kind != InstallErrorKind.CANCELLED && p?.step == s
            val doneStep = installed || (s !in remaining && s != ToolchainStep.CHECK && s != ToolchainStep.VERIFY) ||
                (tc.running && p != null && s.ordinal < p.step.ordinal && s in remaining)
            val mark = when { failed -> "✗"; current -> "◐"; doneStep -> "✓"; else -> "○" }
            val pct = if (current) p?.fraction?.let { " " + percentText((it * 100).toInt()) } ?: "" else ""
            stepsBox.addView(textView("$mark  ${stepLabel(s)}$pct", 14f, when {
                failed -> R.color.error_text; current -> R.color.accent; doneStep -> R.color.text; else -> R.color.muted
            }, bold = current).apply { setPadding(0, dp(3), 0, dp(3)) }, matchWrap())
        }
        bar.gone(!tc.running)
        if (tc.running && p != null) {
            val f = p.fraction
            bar.isIndeterminate = f == null
            if (f != null) bar.progress = (f * 1000).toInt()
        }
        lineText.text = when {
            tc.running && p?.step == ToolchainStep.DOWNLOAD && p.line != null ->
                getString(R.string.tc_downloading, p.line, size(p.bytes), size(p.total ?: 0))
            tc.running -> p?.line.orEmpty()
            else -> ""
        }
        lineText.gone(lineText.text.isNullOrEmpty())
        errorText.text = if (!tc.running && err != null) describeInstall(err) else ""
        errorText.gone(errorText.text.isNullOrEmpty())

        buttons.removeAllViews(); advButtons.removeAllViews()
        if (!tc.supported || !linuxOk) {
            buttons.addView(mainAction(getString(R.string.srv_title)) { startActivity(Intent(this, RuntimeActivity::class.java)) }, matchWrap())
            return
        }
        when {
            tc.running -> buttons.addView(smallButton(getString(R.string.tc_cancel)) { tc.cancel() }.apply {
                setTextColor(color(R.color.error_text))
            }, wrapWrap())
            installed -> {
                tc.lastResult?.takeIf { it == ToolchainInstaller.Result.INSTALLED }?.let {
                    buttons.addView(textView(getString(R.string.tc_done), 14f, R.color.accent), matchWrap())
                }
                buttons.addView(smallButton(getString(R.string.apk_title)) { startActivity(Intent(this, ApkActivity::class.java)) }, wrapWrap())
            }
            else -> {
                if (tc.lastResult == ToolchainInstaller.Result.UNINSTALLED) buttons.addView(hint(getString(R.string.tc_uninstalled)), matchWrap())
                buttons.addView(mainAction(getString(if (tc.partial) R.string.tc_resume else R.string.tc_install)) { tc.begin() }, matchWrap())
            }
        }
        if (!tc.running && (installed || tc.partial || ToolchainInstaller.present(App.server.runtime))) {
            advButtons.addView(smallButton(getString(R.string.tc_repair)) { tc.begin(repair = true) }, wrapWrap())
            advButtons.addView(smallButton(getString(R.string.tc_uninstall)) { confirmUninstall() }.apply {
                setTextColor(color(R.color.error_text))
            }, wrapWrap())
        }
    }

    private fun confirmUninstall() {
        val jdk = CheckBox(this).apply { text = getString(R.string.tc_uninstall_jdk) }
        val caches = CheckBox(this).apply { text = getString(R.string.tc_uninstall_caches); isChecked = true }
        AlertDialog.Builder(this).setTitle(R.string.tc_uninstall).setMessage(R.string.tc_uninstall_body)
            .setView(vertical(this, 16).apply { addView(jdk); addView(caches) })
            .setPositiveButton(R.string.tc_uninstall) { _, _ -> tc.beginUninstall(jdk.isChecked, caches.isChecked) }
            .setNegativeButton(R.string.cancel, null).show()
    }
}
