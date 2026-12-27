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
 * 3.5 composer: one rounded card with the text on top and a row under it: ＋ (attach), the approval «shield» chip
 * (quick switch of the approval mode), the model chip ▾, then mic and the round send / stop button. The activities
 * keep their own views and logic (send, stop, voice, attachments); this only arranges them.
 */
object Composer35 {
    /**
     * 3.5.1: every child fits inside the card at any width (360dp phones, long model names, large fonts): the model chip
     * sits in a weighted slot and shrinks (its name ends in one «…»), the fixed buttons never move or get cut, and the
     * card keeps the same 16dp inner padding on every side ([Tok.PAD]; the round buttons' own touch padding included).
     * Nothing in the card clips: the send button's soft shadow may draw over the card edge.
     */
    fun card(a: Activity, input: EditText, attach: View, shield: View, model: View, mic: View, send: View): LinearLayout {
        input.hint = a.getString(R.string.cp_hint)
        input.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4))
        val pad = a.dp(Tok.PAD)
        val card = vertical(a).apply {
            tag = "composer"
            background = a.raisedSurface(Tok.R_L)
            raise(Tok.ELEV_RAISED)
            clipChildren = false; clipToPadding = false
            // 16dp at the sides (＋ pulls its 10dp transparent touch ring into the padding), 12dp top and bottom
            setPadding(pad, a.dp(12), pad, a.dp(12))
        }
        card.addView(input, matchWrap().apply { marginEnd = a.dp(4) })
        val row = horizontal(a).apply { gravity = Gravity.CENTER_VERTICAL; tag = "composer-row"; clipChildren = false; clipToPadding = false }
        fun add(v: View, lp: LinearLayout.LayoutParams) { (v.parent as? android.view.ViewGroup)?.removeView(v); row.addView(v, lp) }
        add(attach, LinearLayout.LayoutParams(a.dp(Tok.ICON_BTN), a.dp(Tok.ICON_BTN)).apply { marginStart = -a.dp(10) })
        add(shield, LinearLayout.LayoutParams(a.dp(Tok.SHIELD), a.dp(Tok.SHIELD)).apply { marginStart = a.dp(2) })
        shield.visibility = View.GONE // 4.1: minimal composer (＋, model, mic, send); approvals live in Settings → پیشرفته → عامل
        // weighted slot: the chip keeps its natural width when there is room and shrinks (never pushes) when not
        val slot = android.widget.FrameLayout(a).apply { tag = "model-slot"; clipChildren = false }
        (model.parent as? android.view.ViewGroup)?.removeView(model)
        slot.addView(model, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.START))
        row.addView(slot, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = a.dp(Tok.GAP); marginEnd = a.dp(4) })
        add(mic, LinearLayout.LayoutParams(a.dp(Tok.ICON_BTN), a.dp(Tok.ICON_BTN)))
        add(send, LinearLayout.LayoutParams(a.dp(Tok.SEND), a.dp(Tok.SEND)).apply { marginStart = a.dp(4) })
        card.addView(row, matchWrap().apply { topMargin = a.dp(4) })
        return card
    }

    /** 4.5: the voice-conversation button, right before the mic in the composer row. */
    fun addVoice(a: Activity, card: LinearLayout, mic: View, voice: View) {
        val row = card.findViewWithTag<LinearLayout>("composer-row") ?: return
        (voice.parent as? android.view.ViewGroup)?.removeView(voice)
        val at = row.indexOfChild(mic).let { if (it < 0) row.childCount else it }
        row.addView(voice, at, LinearLayout.LayoutParams(a.dp(Tok.ICON_BTN), a.dp(Tok.ICON_BTN)))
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
