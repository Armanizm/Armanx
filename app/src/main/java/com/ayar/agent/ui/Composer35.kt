package com.ayar.agent.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.agent.ApprovalLevel
import kotlinx.coroutines.launch

/**
 * Minimal unified composer: attachment, optional inline dictation, Ask Nova prompt, and the existing send / stop control.
 * Model selection lives in Nova's owl menu; approval settings remain in advanced settings.
 */
object Composer35 {
    /** Keep prompt typography, direction, hint and touch height identical in online and offline chat. */
    fun configureInput(a: Activity, input: EditText) {
        input.background = null
        input.setHintTextColor(a.color(R.color.muted))
        input.setTextColor(a.color(R.color.text))
        input.inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        input.maxLines = 6
        input.minHeight = a.dp(Tok.ICON_BTN)
        input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, App.hub.settings.fontSize.sp(16f))
        input.textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        input.textAlignment = View.TEXT_ALIGNMENT_TEXT_START
        input.hint = a.getString(R.string.cp_hint)
    }

    /**
     * The prompt, attachment, dictation and send/stop controls share one compact card. Both action targets use the same
     * dimensions, while the prompt expands into the remaining width. The card never clips button ripples.
     */
    fun card(a: Activity, input: EditText, attach: View, shield: View, send: View, mic: View? = null): LinearLayout {
        configureInput(a, input)
        input.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4))
        val card = vertical(a).apply {
            tag = "composer"
            background = a.raisedSurface(Tok.R_L)
            raise(Tok.ELEV_RAISED)
            clipChildren = false; clipToPadding = false
            setPadding(a.dp(12), a.dp(4), a.dp(12), a.dp(4))
        }
        val row = horizontal(a).apply {
            gravity = Gravity.CENTER_VERTICAL
            tag = "composer-row"
            clipChildren = false; clipToPadding = false
        }
        fun add(v: View, lp: LinearLayout.LayoutParams) {
            (v.parent as? android.view.ViewGroup)?.removeView(v)
            row.addView(v, lp)
        }
        add(attach, LinearLayout.LayoutParams(a.dp(Tok.ICON_BTN), a.dp(Tok.ICON_BTN)).apply {
            marginStart = -a.dp(6)
        })
        mic?.let { add(it, LinearLayout.LayoutParams(a.dp(Tok.ICON_BTN), a.dp(Tok.ICON_BTN))) }
        add(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = a.dp(4); marginEnd = a.dp(4)
        })
        shield.visibility = View.GONE // Approvals remain in advanced settings.
        add(send, LinearLayout.LayoutParams(a.dp(Tok.ICON_BTN), a.dp(Tok.ICON_BTN)).apply {
            marginEnd = -a.dp(6)
        })
        card.addView(row, matchWrap())
        return card
    }

    /** The round shield button; [refresh] re-reads the mode (after a change). */
    class Shield(private val a: Activity, private val online: Boolean) {
        val view: ImageView = ImageView(a).apply {
            scaleType = ImageView.ScaleType.CENTER
            background = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(a.color(R.color.accent_soft)),
                a.rounded(a.color(R.color.chip_bg), 999), null)
            isClickable = true; isFocusable = true
            tag = "shield"
            setOnClickListener { pick() }
        }

        init { refresh() }

        private fun level(): ApprovalLevel = if (online) (if (App.hub.settings.autoApprove) ApprovalLevel.AUTO else ApprovalLevel.ALWAYS)
            else ApprovalLevel.from(App.hub.settings.agentApproval)

        private fun label(l: ApprovalLevel) = a.getString(when (l) {
            ApprovalLevel.ALWAYS -> R.string.cp_mode_ask; ApprovalLevel.SENSITIVE -> R.string.cp_mode_sensitive; ApprovalLevel.AUTO -> R.string.cp_mode_auto
        })

        fun refresh() {
            val l = level()
            view.setImageResource(when (l) { ApprovalLevel.ALWAYS -> R.drawable.ic_l_shield_check; ApprovalLevel.SENSITIVE -> R.drawable.ic_l_shield; ApprovalLevel.AUTO -> R.drawable.ic_l_shield_alert })
            view.imageTintList = ColorStateList.valueOf(a.color(if (l == ApprovalLevel.AUTO) R.color.tag_amber else R.color.icon))
            view.contentDescription = a.getString(R.string.cp_mode_desc, label(l))
        }

        private fun pick() {
            val now = level()
            val levels = if (online) listOf(ApprovalLevel.ALWAYS, ApprovalLevel.AUTO) else ApprovalLevel.entries.toList()
            val icons = mapOf(ApprovalLevel.ALWAYS to R.drawable.ic_l_shield_check, ApprovalLevel.SENSITIVE to R.drawable.ic_l_shield, ApprovalLevel.AUTO to R.drawable.ic_l_shield_alert)
            BranchMenu.show(a, a.getString(R.string.cp_mode_title), levels.map { l ->
                MenuNode(label(l), icons[l], if (online && l == ApprovalLevel.AUTO) a.getString(R.string.cp_mode_online_hint) else null, checked = l == now) { set(l) }
            })
        }

        private fun set(l: ApprovalLevel) {
            if (l == level()) return
            val s = App.hub.settings
            fun apply() {
                if (online) {
                    s.autoApprove = l == ApprovalLevel.AUTO
                    val server = App.server
                    if (server.runtime.isInstalled) {
                        runCatching { server.installer.writeOpenCodeConfig(s.autoApprove) }
                        if (server.isRunning) App.hub.scope.launch { server.restart() }
                    }
                } else s.agentApproval = l.key
                refresh()
            }
            if (l == ApprovalLevel.AUTO) AlertDialog.Builder(a).setTitle(R.string.cp_mode_auto)
                .setMessage(if (online) R.string.auto_approve_warning else R.string.agent_level_hint)
                .setPositiveButton(R.string.ok) { _, _ -> apply() }.setNegativeButton(R.string.cancel, null).show()
            else apply()
        }
    }
}
