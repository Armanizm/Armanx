package com.ayar.agent.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.ServerMode
import com.ayar.agent.runtime.ServerStatus
import com.ayar.agent.runtime.StartFailure
import kotlinx.coroutines.launch

/**
 * «سرور داخلی»: start / stop / restart, status and health, the last 500 log lines with copy, update OpenCode,
 * reset the environment, battery exemption.
 */
class RuntimeActivity : BaseActivity() {
    private val server get() = App.server
    private lateinit var statusText: TextView
    private lateinit var infoText: TextView
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var updateText: TextView
    private lateinit var batteryRow: View
    private lateinit var actionBox: LinearLayout
    private var shownOn: Boolean? = null
    private val ui = Handler(Looper.getMainLooper())
    private var shownLog = -1L

    private val onStatus: (ServerStatus) -> Unit = { render() }
    private val onInstall: () -> Unit = { render() }
    private val tick = object : Runnable {
        override fun run() { renderLog(); render(); ui.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.srv_title)
        val root = vertical(this, 16)

        if (hub.settings.mode != ServerMode.BUILTIN) {
            val c = card()
            c.addView(textView(getString(R.string.srv_mode_external), 14f))
            c.addView(smallButton(getString(R.string.srv_use_builtin)) {
                hub.settings.mode = ServerMode.BUILTIN
                hub.disconnect()
                if (!server.runtime.isInstalled) {
                    startActivity(Intent(this, OnboardingActivity::class.java).putExtra(OnboardingActivity.EXTRA_INSTALL, true))
                    server.beginInstall()
                } else { hub.settings.onboardingDone = true; server.startAsync() }
                recreate()
            })
            root.addView(c, matchWrap())
        }

        statusText = textView("", 18f, bold = true)
        root.addView(statusText, matchWrap())
        infoText = hint("")
        root.addView(infoText, matchWrap())
        // 2.2: one primary action that follows the state (turn on ↔ turn off)
        actionBox = vertical(this)
        root.addView(actionBox, matchWrap().apply { topMargin = dp(14) })

        batteryRow = card().apply {
            addView(textView(getString(R.string.battery_title), 14.5f, bold = true))
            addView(hint(getString(R.string.battery_short)))
            addView(smallButton(getString(R.string.battery_allow)) { askBatteryExemption(force = true) })
        }
        root.addView(batteryRow, matchWrap().apply { topMargin = dp(14) })

        // ---- advanced: restart, log, update, start over ----
        val adv = advancedSection(root)
        adv.addView(smallButton(getString(R.string.srv_restart)) { hub.scope.launch { server.restart() } }, wrapWrap())
        updateText = hint("")
        adv.addView(updateText, matchWrap())
        adv.addView(smallButton(getString(R.string.srv_update)) { server.beginInstall(update = true) }, wrapWrap())
        adv.addView(sectionTitle(getString(R.string.srv_log)))
        val logRow = horizontal(this)
        logRow.addView(smallButton(getString(R.string.copy)) { copyToClipboard(server.log.text()) })
        logRow.addView(smallButton(getString(R.string.srv_log_clear)) { server.log.clear() })
        adv.addView(logRow, matchWrap())
        logText = ltrText("", 11f).apply { setTextIsSelectable(true); setPadding(dp(8), dp(6), dp(8), dp(6)) }
        logScroll = ScrollView(this).apply {
            background = rounded(color(R.color.code_bg), 10)
            addView(HorizontalScrollView(this@RuntimeActivity).apply { addView(logText) })
        }
        adv.addView(logScroll, LinearLayout.LayoutParams(-1, dp(320)))
        adv.addView(smallButton(getString(R.string.srv_reset)) { confirmReset() }.apply { setTextColor(color(R.color.error_text)) }, wrapWrap())
        adv.addView(hint(getString(R.string.srv_phantom_hint)), matchWrap().apply { topMargin = dp(10) })

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onStart() {
        super.onStart()
        server.addListener(onStatus); server.addInstallListener(onInstall)
        ui.post(tick)
    }

    override fun onStop() {
        super.onStop()
        server.removeListener(onStatus); server.removeInstallListener(onInstall)
        ui.removeCallbacks(tick)
    }

    private fun render() {
        val st = server.status
        statusText.text = getString(when (st) {
            ServerStatus.STOPPED -> R.string.srv_st_stopped
            ServerStatus.STARTING -> R.string.srv_st_starting
            ServerStatus.RUNNING -> R.string.srv_st_running
            ServerStatus.STOPPING -> R.string.srv_st_stopping
            ServerStatus.CRASHED -> R.string.srv_st_crashed
            ServerStatus.FAILED -> R.string.srv_st_failed
        })
        val s = hub.settings
        val lines = ArrayList<String>()
        lines += getString(R.string.srv_info_addr, "127.0.0.1:${s.builtinPort}")
        server.runtime.installedOpenCodeVersion()?.let { lines += getString(R.string.srv_info_version, it) }
        if (st == ServerStatus.RUNNING && server.startedAt > 0) {
            lines += getString(R.string.srv_info_uptime, ((System.currentTimeMillis() - server.startedAt) / 60_000).toInt())
        }
        if (st == ServerStatus.FAILED) server.lastFailure?.let {
            lines += getString(when (it) {
                StartFailure.Kind.PORT_IN_USE -> R.string.srv_fail_port
                StartFailure.Kind.NOT_INSTALLED -> R.string.srv_fail_not_installed
                StartFailure.Kind.EXEC_DENIED -> R.string.srv_fail_exec
                StartFailure.Kind.CRASHED -> R.string.srv_fail_crash
                StartFailure.Kind.TIMEOUT -> R.string.srv_fail_timeout
            })
        }
        infoText.text = lines.joinToString("\n")
        batteryRow.gone(isBatteryExempt())
        val on = st == ServerStatus.RUNNING || st == ServerStatus.STARTING || st == ServerStatus.CRASHED
        if (on != shownOn && hub.settings.mode == ServerMode.BUILTIN) { // rebuilt only when it flips (render runs every second)
            shownOn = on
            actionBox.removeAllViews()
            actionBox.addView(if (on) mainAction(getString(R.string.srv_stop)) { server.stop() }
            else mainAction(getString(R.string.srv_start)) { hub.scope.launch { server.start() } }, matchWrap())
        }
        updateText.text = when {
            server.installing -> server.installProgress?.let { p ->
                stepLabel(p.step) + (p.fraction?.let { " " + percentText((it * 100).toInt()) } ?: "")
            } ?: getString(R.string.srv_updating)
            server.installError != null -> describeInstall(server.installError!!)
            server.lastRollback != null -> getString(R.string.oc_rolled_back_line, server.runtime.installedOpenCodeVersion().orEmpty().ifBlank { "?" }, server.lastRollback)
            server.lastUpdateResult == "" -> getString(R.string.srv_up_to_date)
            server.lastUpdateResult != null -> getString(R.string.srv_updated, server.lastUpdateResult)
            else -> ""
        }
    }

    private fun renderLog() {
        val v = server.log.changeCount
        if (v == shownLog) return
        shownLog = v
        val atBottom = !logScroll.canScrollVertically(1)
        logText.text = server.log.text().ifEmpty { getString(R.string.srv_log_empty) }
        if (atBottom) logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun confirmReset() {
        val keep = CheckBox(this).apply { text = getString(R.string.srv_reset_keep); isChecked = true }
        AlertDialog.Builder(this)
            .setTitle(R.string.srv_reset)
            .setMessage(R.string.srv_reset_body)
            .setView(vertical(this, 16).apply { addView(keep) })
            .setPositiveButton(R.string.srv_reset_confirm) { _, _ ->
                val k = keep.isChecked
                server.stop()
                hub.disconnect()
                hub.settings.onboardingDone = false
                hub.scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    server.installer.reset(k)
                    ui.post {
                        startActivity(Intent(this@RuntimeActivity, OnboardingActivity::class.java))
                        finish()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
