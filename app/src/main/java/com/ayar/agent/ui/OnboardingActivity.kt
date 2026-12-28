package com.ayar.agent.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.ServerMode
import com.ayar.agent.runtime.RuntimeSources
import com.ayar.agent.runtime.ServerStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * First-run wizard (2.0): choose built-in Linux (recommended) or an external server, then download/install with
 * progress and clear errors, start the server and go straight into a new chat.
 */
class OnboardingActivity : BaseActivity() {
    private val server get() = App.server
    private lateinit var choosePage: LinearLayout
    private lateinit var installPage: LinearLayout
    private lateinit var stepText: TextView
    private lateinit var detailText: TextView
    private lateinit var lineText: TextView
    private lateinit var bar: ProgressRing
    private lateinit var stepArt: android.widget.ImageView
    private lateinit var errorCard: LinearLayout
    private lateinit var errorText: TextView
    private lateinit var cancelBtn: View
    private lateinit var goBtn: View
    private lateinit var stepLabelView: TextView
    private lateinit var titleView: TextView
    private var builtin = true
    private var finishing = false

    private val onInstall: () -> Unit = { render() }
    private val onServer: (ServerStatus) -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.onb_title)
        val root = vertical(this, 16)
        // 2.3: each step sits on a frosted card over a slowly breathing aurora
        choosePage = vertical(this, 20).apply { background = glass(28) }
        installPage = vertical(this, 20).apply { background = glass(28); visibility = View.GONE }
        root.addView(choosePage, matchWrap()); root.addView(installPage, matchWrap())
        buildChoose(); buildInstall()
        val frame = android.widget.FrameLayout(this)
        frame.addView(AuroraView(this), android.widget.FrameLayout.LayoutParams(-1, -1))
        frame.addView(ScrollView(this).apply { addView(root); isFillViewport = true }, android.widget.FrameLayout.LayoutParams(-1, -1))
        setContentView(frame)
        if (server.installing || builtin && intent.getBooleanExtra(EXTRA_INSTALL, false)) showInstall()
    }

    override fun onStart() {
        super.onStart()
        server.addInstallListener(onInstall); server.addListener(onServer)
        render()
    }

    override fun onStop() {
        super.onStop()
        server.removeInstallListener(onInstall); server.removeListener(onServer)
    }

    /** Step 1 of 3: one sentence, one button. The external server and download sources are there but out of the way. */
    private fun buildChoose() {
        val rt = server.runtime
        val abi = rt.abi
        val dl = abi?.let { RuntimeSources.totalDownload(it) } ?: 0
        choosePage.addView(hint(getString(R.string.onb_step, 1)), matchWrap())
        choosePage.addView(illustration(R.drawable.ill_onb_welcome, 150), illustrationParams(this, 150).apply { topMargin = dp(4) })
        choosePage.addView(textView(getString(R.string.onb_welcome), 23f, bold = true), matchWrap().apply { topMargin = dp(10) })
        choosePage.addView(textView(getString(R.string.onb_simple_intro, size(dl)), 15.5f), matchWrap().apply { topMargin = dp(10) })
        val free = rt.freeBytes()
        choosePage.addView(hint(getString(R.string.onb_free_now, if (free >= 0) size(free) else "?")), matchWrap().apply { topMargin = dp(6) })
        if (!rt.isSupported) {
            builtin = false
            val only32 = !com.ayar.agent.runtime.Abi.has64Bit(android.os.Build.SUPPORTED_ABIS.toList())
            choosePage.addView(textView(if (only32) getString(R.string.onb_32bit, android.os.Build.SUPPORTED_ABIS.joinToString())
                else getString(R.string.inst_err_abi, android.os.Build.SUPPORTED_ABIS.joinToString()), 13.5f, R.color.error_text),
                matchWrap().apply { topMargin = dp(8) })
        }
        val saveMirrors: () -> Unit
        if (builtin) {
            choosePage.addView(mainAction(getString(R.string.onb_start)) { startBuiltin() }, matchWrap().apply { topMargin = dp(24) })
        }
        choosePage.addView(smallButton(getString(R.string.onb_have_server)) { useExternal() }, wrapWrap().apply { topMargin = dp(10) })
        // advanced: download sources and proxy (Iran: GitHub/CDNs may be slow or blocked)
        val adv = advancedSection(choosePage)
        saveMirrors = MirrorFields.addTo(this, adv, hub.settings)
        this.saveMirrors = saveMirrors
    }

    private var saveMirrors: () -> Unit = {}

    private fun startBuiltin() {
        saveMirrors()
        hub.settings.mode = ServerMode.BUILTIN
        showInstall()
        if (!server.runtime.isInstalled) server.beginInstall() else afterInstall()
    }

    private fun useExternal() {
        saveMirrors()
        hub.settings.mode = ServerMode.EXTERNAL
        startActivity(Intent(this, ConnectActivity::class.java)); finish()
    }

    private fun buildInstall() {
        stepLabelView = hint(getString(R.string.onb_step, 2))
        installPage.addView(stepLabelView, matchWrap())
        stepArt = illustration(R.drawable.ill_onb_install, 130)
        installPage.addView(stepArt, illustrationParams(this, 130).apply { topMargin = dp(4) })
        installPage.addView(textView(getString(R.string.inst_title), 21f, bold = true).also { titleView = it }, matchWrap().apply { topMargin = dp(8) })
        installPage.addView(hint(getString(R.string.inst_keep_open)), matchWrap().apply { topMargin = dp(4) })
        stepText = textView("", 16f, bold = true).apply { setPadding(0, dp(18), 0, dp(4)) }
        installPage.addView(stepText, matchWrap())
        bar = ProgressRing(this).apply { max = 1000 }
        installPage.addView(bar, matchWrap().apply { topMargin = dp(6); bottomMargin = dp(6) })
        detailText = hint("")
        installPage.addView(detailText, matchWrap())
        lineText = ltrText("", 11.5f).apply { maxLines = 3; setPadding(0, dp(6), 0, 0) }
        installPage.addView(lineText, matchWrap())

        errorCard = vertical(this, 14).apply {
            background = rounded(color(R.color.error_bg), 20)
            visibility = View.GONE
        }
        errorCard.addView(illustration(R.drawable.ill_error, 90), illustrationParams(this, 90))
        errorText = textView("", 14f, R.color.error_text)
        errorCard.addView(errorText, matchWrap())
        val row = horizontal(this)
        row.addView(smallButton(getString(R.string.try_again)) { if (builtin) server.beginInstall() })
        row.addView(smallButton(getString(R.string.onb_mirrors)) { MirrorFields.dialog(this, hub.settings) })
        row.addView(smallButton(getString(R.string.copy)) { copyToClipboard(errorText.text) })
        errorCard.addView(row, matchWrap())
        installPage.addView(errorCard, matchWrap().apply { topMargin = dp(12) })

        goBtn = mainAction(getString(R.string.onb_go_chat)) { openFirstChat() }.apply { visibility = View.GONE }
        installPage.addView(goBtn, matchWrap().apply { topMargin = dp(20) })
        cancelBtn = smallButton(getString(R.string.cancel)) { server.cancelInstall() }
        installPage.addView(cancelBtn, wrapWrap().apply { topMargin = dp(12) })
        installPage.addView(smallButton(getString(R.string.onb_use_external)) {
            server.cancelInstall()
            hub.settings.mode = ServerMode.EXTERNAL
            startActivity(Intent(this, ConnectActivity::class.java)); finish()
        }, wrapWrap())
    }

    private fun showInstall() {
        choosePage.visibility = View.GONE
        installPage.visibility = View.VISIBLE
    }

    private fun render() {
        if (installPage.visibility != View.VISIBLE || goBtn.visibility == View.VISIBLE) return
        val p = server.installProgress
        val err = server.installError
        if (p != null) {
            stepText.text = getString(R.string.inst_step_of, p.index + 1, p.count, stepLabel(p.step))
            val f = p.fraction
            bar.isIndeterminate = f == null || f <= 0f && p.bytes == 0L
            if (f != null) bar.progress = (f * 1000).toInt()
            detailText.text = when {
                p.total != null && p.total > 0 -> getString(R.string.inst_bytes, size(p.bytes), size(p.total))
                p.bytes > 0 && p.step == com.ayar.agent.runtime.InstallStep.EXTRACT_ROOTFS -> resources.getQuantityString(R.plurals.inst_files, p.bytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), p.bytes)
                p.bytes > 0 -> size(p.bytes)
                else -> ""
            }
            lineText.text = p.line ?: ""
        }
        cancelBtn.gone(!server.installing)
        errorCard.gone(err == null || server.installing)
        if (err != null && !server.installing) {
            errorText.text = describeInstall(err)
            bar.isIndeterminate = false
        }
        if (!server.installing && err == null && server.runtime.isInstalled) afterInstall()
    }

    /** Installed: start the server, then open a new chat in /root/projects. */
    private fun afterInstall() {
        if (finishing) return
        finishing = true
        stepLabelView.text = getString(R.string.onb_step, 3)
        stepText.text = getString(R.string.inst_starting_server)
        bar.isIndeterminate = true
        hub.scope.launch {
            val ok = server.start()
            if (!ok) {
                finishing = false
                errorCard.gone(false)
                errorText.text = getString(R.string.srv_start_failed) + "\n\n" + server.log.snapshot().takeLast(8).joinToString("\n")
                return@launch
            }
            hub.settings.onboardingDone = true
            // step 3: ready. One sentence on what to do next, one button.
            titleView.text = getString(R.string.onb_ready_title)
            stepArt.setImageResource(R.drawable.ill_onb_ready)
            Celebrate.burst(this@OnboardingActivity, getString(R.string.onb_ready_title))
            stepText.text = ""
            detailText.text = getString(R.string.onb_ready_body)
            lineText.text = ""
            bar.visibility = View.GONE
            cancelBtn.visibility = View.GONE
            goBtn.visibility = View.VISIBLE
        }
    }

    private fun openFirstChat() {
        hub.scope.launch {
            try {
                hub.disconnect()
                val api = hub.connect()
                val s = api.createSession(hub.settings.builtinDirectory, null)
                // 4.0: the first chat becomes the main thread and the app opens on it (tabs, no list in between)
                hub.settings.mainSessionId = s.id
                hub.settings.mainSessionDir = hub.settings.builtinDirectory.takeUnless { com.ayar.agent.chat.ThreadMemory.isProjectDir(it) }.orEmpty()
                hub.settings.chatMode = com.ayar.agent.chat.ChatMode.ONLINE
                MainTabs.openMain(this@OnboardingActivity)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MainTabs.openMain(this@OnboardingActivity) // 4.0
            }
        }
    }

    companion object {
        const val EXTRA_INSTALL = "install"
    }
}
