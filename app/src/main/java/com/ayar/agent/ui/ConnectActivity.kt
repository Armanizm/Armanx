package com.ayar.agent.ui

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.ayar.agent.R
import com.ayar.agent.api.ApiException
import com.ayar.agent.api.ApiVersion
import com.ayar.agent.api.ConnectionConfig
import com.ayar.agent.api.Detector
import com.ayar.agent.text.Bidi
import com.ayar.agent.text.ShellCommand
import android.text.Editable
import android.text.TextWatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Host / port / password (or pairing link), test, save. Includes the Omalauncher help card. */
class ConnectActivity : BaseActivity() {
    private lateinit var host: EditText
    private lateinit var port: EditText
    private lateinit var password: EditText
    private lateinit var pair: EditText
    private lateinit var status: TextView
    private lateinit var testBtn: Button
    private lateinit var saveBtn: Button
    private lateinit var showPwBtn: Button
    private var pwVisible = false
    private var startCmdView: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.connect_title)
        val s = hub.settings
        val root = vertical(this, 16)

        val lang = smallButton(getString(R.string.language_toggle)) {
            s.language = if (s.language == "fa") "en" else "fa"
            com.ayar.agent.data.LangSync.push(this, s.language)
            recreate()
        }
        root.addView(lang, wrapWrap())

        host = field(root, R.string.host, s.host, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, ltr = true)
        port = field(root, R.string.port, s.port.toString(), InputType.TYPE_CLASS_NUMBER, ltr = true)
        password = field(root, R.string.password, s.password, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, ltr = true)
        password.hint = getString(R.string.password_hint)
        val pwTools = horizontal(this)
        pwTools.addView(smallButton(getString(R.string.random_password)) {
            password.setText(randomPassword()); showPassword(true)
        })
        showPwBtn = smallButton(getString(R.string.show_password)) { showPassword(!pwVisible) }
        pwTools.addView(showPwBtn)
        root.addView(pwTools, wrapWrap())

        pair = field(root, R.string.pair_link, "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, ltr = true)
        pair.hint = getString(R.string.pair_hint)
        root.addView(smallButton(getString(R.string.use_pair)) { usePairLink() }, wrapWrap())

        val buttons = horizontal(this)
        testBtn = Button(this).apply { text = getString(R.string.test_connection); isAllCaps = false; setOnClickListener { test(save = false) } }
        saveBtn = Button(this).apply { text = getString(R.string.save_continue); isAllCaps = false; setOnClickListener { test(save = true) } }
        buttons.addView(testBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        buttons.addView(saveBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(buttons, matchWrap().apply { topMargin = dp(12) })

        status = textView("", 14f, R.color.muted).apply { setTextIsSelectable(true) }
        root.addView(status, matchWrap().apply { topMargin = dp(8) })

        // 2.2: the how-to-run-a-server guide is reference material: under «پیشرفته»
        val adv = advancedSection(root)
        adv.addView(startCard(), matchWrap().apply { topMargin = dp(4) })
        adv.addView(helpCard(), matchWrap().apply { topMargin = dp(12) })

        setContentView(ScrollView(this).apply { addView(root); isFillViewport = true })
    }

    private fun field(parent: LinearLayout, label: Int, value: String, type: Int, ltr: Boolean): EditText {
        parent.addView(textView(getString(label), 13f, R.color.muted), matchWrap().apply { topMargin = dp(10) })
        val e = EditText(this).apply {
            setText(value)
            inputType = type
            setSingleLine()
            if (ltr) { textDirection = View.TEXT_DIRECTION_LTR; textAlignment = View.TEXT_ALIGNMENT_VIEW_START; layoutDirection = View.LAYOUT_DIRECTION_LTR }
        }
        parent.addView(e, matchWrap())
        return e
    }

    private fun config(): ConnectionConfig? {
        val p = Bidi.toAsciiDigits(port.text.toString().trim()).toIntOrNull()
        val h = host.text.toString().trim()
        if (p == null || p !in 1..65535 || h.isEmpty()) {
            status.text = getString(R.string.err_not_opencode); return null
        }
        val cfg = ConnectionConfig(h, p, password.text.toString(), hub.settings.username, hub.settings.directory.ifBlank { null })
        if (cfg.cleartextRemote) android.widget.Toast.makeText(this, R.string.conn_cleartext_warn, android.widget.Toast.LENGTH_LONG).show()
        return cfg
    }

    private fun usePairLink() {
        val link = Detector.parsePairLink(pair.text.toString())
        if (link == null) { status.text = getString(R.string.pair_bad); return }
        status.text = getString(R.string.testing)
        hub.scope.launch {
            try {
                val token = Detector.redeemPair(link)
                host.setText(link.host); port.setText(link.port.toString()); password.setText(token)
                pair.setText("")
                status.text = getString(R.string.pair_ok)
                test(save = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status.text = describe(e)
            }
        }
    }

    private fun test(save: Boolean) {
        val cfg = config() ?: return
        status.text = getString(R.string.testing)
        testBtn.isEnabled = false; saveBtn.isEnabled = false
        hub.scope.launch {
            try {
                val api = if (save) hub.connect(cfg) else Detector.detect(cfg)
                val info = api.info()
                status.text = getString(R.string.connected_ok, info.version, if (info.api == ApiVersion.V2) "2" else "1")
                if (save) {
                    val s = hub.settings
                    s.host = cfg.host; s.port = cfg.port; s.password = cfg.password
                    s.markConfigured()
                    s.mode = com.ayar.agent.data.ServerMode.EXTERNAL
                    s.onboardingDone = true
                    MainTabs.openMain(this@ConnectActivity) // 4.0: straight to the chat
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                status.text = describe(e)
            } catch (e: Exception) {
                status.text = describe(e)
            } finally {
                testBtn.isEnabled = true; saveBtn.isEnabled = true
            }
        }
    }

    private fun showPassword(visible: Boolean) {
        pwVisible = visible
        val sel = password.selectionEnd
        password.inputType = InputType.TYPE_CLASS_TEXT or
            if (visible) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
        password.setSelection(sel.coerceIn(0, password.text.length))
        showPwBtn.text = getString(if (visible) R.string.hide_password else R.string.show_password)
    }

    private fun randomPassword(): String {
        val abc = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val rnd = java.security.SecureRandom()
        return (1..14).map { abc[rnd.nextInt(abc.length)] }.joinToString("")
    }

    private fun currentPort(): Int = Bidi.toAsciiDigits(port.text.toString().trim()).toIntOrNull()?.takeIf { it in 1..65535 } ?: 4096

    /** One-tap copy of the background start command, with the password typed above filled in. */
    private fun startCard(): View {
        val card = vertical(this, 14)
        card.background = rounded(color(R.color.bubble_agent), 22, color(R.color.accent))
        card.addView(textView("🚀 " + getString(R.string.start_cmd_title), 16f, bold = true))
        card.addView(textView(getString(R.string.start_cmd_body), 14f), matchWrap().apply { topMargin = dp(6) })
        val cmd = ltrText("", 12.5f).apply {
            background = rounded(color(R.color.code_bg), 10)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        startCmdView = cmd
        card.addView(cmd, matchWrap().apply { topMargin = dp(8) })
        val copy = Button(this).apply {
            text = getString(R.string.copy_command); isAllCaps = false
            setOnClickListener {
                val pw = password.text.toString()
                if (pw.isEmpty()) status.text = getString(R.string.start_cmd_need_pw)
                else copyToClipboard(ShellCommand.startInBackground(pw, currentPort()))
            }
        }
        card.addView(copy, matchWrap().apply { topMargin = dp(6) })
        card.addView(textView(getString(R.string.stop_cmd_label), 13f, R.color.muted), matchWrap().apply { topMargin = dp(8) })
        card.addView(command(getString(R.string.help_cmd_stop)))
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) = updateStartCommand()
        }
        password.addTextChangedListener(watcher)
        port.addTextChangedListener(watcher)
        updateStartCommand()
        return card
    }

    private fun updateStartCommand() {
        startCmdView?.setLabel(ShellCommand.masked(password.text.toString(), currentPort()))
    }

    private fun helpCard(): View {
        val card = vertical(this, 14)
        card.background = rounded(color(R.color.bubble_agent), 22, color(R.color.bubble_agent_border))
        card.addView(textView(getString(R.string.help_title), 16f, bold = true))
        card.addView(textView(getString(R.string.help_body), 14f), matchWrap().apply { topMargin = dp(6) })
        card.addView(command(getString(R.string.help_cmd_serve)))
        card.addView(textView(getString(R.string.help_after_serve), 14f), matchWrap().apply { topMargin = dp(6) })
        card.addView(command(getString(R.string.help_cmd_password)))
        card.addView(textView(getString(R.string.help_pair), 14f), matchWrap().apply { topMargin = dp(6) })
        card.addView(command(getString(R.string.help_cmd_pair)))
        card.addView(textView(getString(R.string.help_v1), 13f, R.color.muted), matchWrap().apply { topMargin = dp(8) })
        return card
    }

    private fun command(cmd: String): View {
        val row = horizontal(this)
        row.layoutDirection = View.LAYOUT_DIRECTION_LTR
        row.background = rounded(color(R.color.code_bg), 10)
        row.setPadding(dp(10), dp(6), dp(4), dp(6))
        val t = ltrText(cmd).apply { setTextIsSelectable(true) }
        row.addView(t, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(smallButton(getString(R.string.copy)) { copyToClipboard(cmd) })
        return row.also { it.layoutParams = matchWrap().apply { topMargin = dp(6) } }
    }
}
