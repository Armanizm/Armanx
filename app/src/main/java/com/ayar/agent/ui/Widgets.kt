package com.ayar.agent.ui

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.ayar.agent.AgentHub
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.text.ShellCommand

/**
 * In-layout snackbar (the app uses plain platform views, no Material library): one line of text and an optional
 * action, hidden again after a few seconds.
 */
class Snack(private val ctx: Context) {
    private val ui = Handler(Looper.getMainLooper())
    private val label: TextView = ctx.textView("", 14f).apply { setTextColor(ctx.color(R.color.snack_text)) }
    private val action: TextView = ctx.textView("", 14f, bold = true).apply {
        setTextColor(ctx.color(R.color.snack_action))
        setPadding(ctx.dp(12), ctx.dp(8), ctx.dp(4), ctx.dp(8))
        isClickable = true; isFocusable = true
    }
    val view: LinearLayout = horizontal(ctx).apply {
        background = ctx.rounded(ctx.color(R.color.snack_bg), 10)
        setPadding(ctx.dp(14), ctx.dp(6), ctx.dp(10), ctx.dp(6))
        visibility = View.GONE
        addView(label, LinearLayout.LayoutParams(0, -2, 1f))
        addView(action, wrapWrap())
    }
    private val hideRunnable = Runnable { hide() }

    fun show(text: CharSequence, actionLabel: CharSequence? = null, durationMs: Long = 8000L, onAction: (() -> Unit)? = null) {
        label.text = text
        if (actionLabel != null && onAction != null) {
            action.visibility = View.VISIBLE
            action.text = actionLabel
            action.setOnClickListener { hide(); onAction() }
        } else action.visibility = View.GONE
        view.visibility = View.VISIBLE
        ui.removeCallbacks(hideRunnable)
        ui.postDelayed(hideRunnable, durationMs)
    }

    fun hide() {
        ui.removeCallbacks(hideRunnable)
        view.visibility = View.GONE
    }
}

/**
 * Card shown when the server has been unreachable for over 10 s: asks whether the Omalauncher terminal is
 * still open, offers the 1.2 background start command (with the saved password) and a "try again" button.
 */
class UnreachableCard(private val ctx: Context, private val hub: AgentHub) {
    private val ui = Handler(Looper.getMainLooper())
    private val cmdView: TextView = ctx.ltrText("", 12f).apply {
        background = ctx.rounded(ctx.color(R.color.code_bg), 8)
        setPadding(ctx.dp(8), ctx.dp(6), ctx.dp(8), ctx.dp(6))
    }
    val view: LinearLayout = vertical(ctx, 12).apply {
        background = ctx.rounded(ctx.color(R.color.warn_bg), 14)
        visibility = View.GONE
    }
    private var running = false

    private val titleView = ctx.textView(ctx.getString(R.string.unreachable_title), 15f, bold = true)
    private val bodyView = ctx.textView(ctx.getString(R.string.unreachable_body), 13.5f)
    private lateinit var copyBtn: View
    private lateinit var startBtn: View
    private lateinit var offlineBtn: View
    private val builtin get() = hub.settings.mode == com.ayar.agent.data.ServerMode.BUILTIN

    init {
        view.addView(titleView)
        view.addView(bodyView, matchWrap().apply { topMargin = ctx.dp(4) })
        view.addView(cmdView, matchWrap().apply { topMargin = ctx.dp(6) })
        val row = horizontal(ctx)
        // 2.0 built-in mode: no terminal command; start the app's own server instead
        startBtn = ctx.smallButton(ctx.getString(R.string.srv_start)) { App.server.startAsync() }
        row.addView(startBtn)
        row.addView(ctx.smallButton(ctx.getString(R.string.srv_title)) {
            if (builtin) ctx.startActivity(Intent(ctx, RuntimeActivity::class.java))
            else ctx.startActivity(Intent(ctx, ConnectActivity::class.java))
        }.also { it.tag = "mgr" })
        copyBtn = ctx.smallButton(ctx.getString(R.string.copy_start_command)) { copyCommand() }
        row.addView(copyBtn)
        row.addView(ctx.smallButton(ctx.getString(R.string.try_again)) {
            hub.retryNow()
            view.visibility = View.GONE
            ui.postDelayed(tick, 1000)
        })
        view.addView(android.widget.HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(row) }, matchWrap().apply { topMargin = ctx.dp(2) })
        // 2.2: the on-phone model still answers when the server is out of reach
        offlineBtn = ctx.smallButton(ctx.getString(R.string.llm_chat_open)) { ctx.startActivity(Intent(ctx, OfflineChatActivity::class.java)) }
        view.addView(offlineBtn, wrapWrap())
    }

    private fun copyCommand() {
        val s = hub.settings
        ctx.copyToClipboard(ShellCommand.startInBackground(s.password, s.port))
    }

    private val tick: Runnable = object : Runnable {
        override fun run() {
            if (!running) return
            update()
            if (hub.link != AgentHub.Link.CONNECTED) ui.postDelayed(this, 1000)
        }
    }

    /** Re-evaluates visibility; keeps polling once a second while the link is down. */
    fun update() {
        val show = hub.serverUnreachableLong()
        val b = builtin
        titleView.text = ctx.getString(if (b) R.string.unreachable_builtin_title else R.string.unreachable_title)
        bodyView.text = ctx.getString(if (b) R.string.unreachable_builtin_body else R.string.unreachable_body)
        cmdView.gone(b); copyBtn.gone(b); startBtn.gone(!b || App.server.isRunning)
        if (show) offlineBtn.gone(!App.server.llm.anyReady())
        if (show && !b) cmdView.text = ShellCommand.masked(hub.settings.password, hub.settings.port)
        view.visibility = if (show) View.VISIBLE else View.GONE
    }

    fun onLink(l: AgentHub.Link) {
        ui.removeCallbacks(tick)
        update()
        if (running && l != AgentHub.Link.CONNECTED) ui.postDelayed(tick, 1000)
    }

    fun start() {
        running = true
        onLink(hub.link)
    }

    fun stop() {
        running = false
        ui.removeCallbacks(tick)
    }

    companion object {
        /** Whether a screen should start connecting by itself (the "auto-connect" setting). */
        fun autoConnectAllowed(): Boolean = App.hub.settings.autoConnect
    }
}
