package com.ayar.agent.ui

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.ayar.agent.R
import com.ayar.agent.phone.Ability
import com.ayar.agent.phone.NotifListener
import com.ayar.agent.phone.PhoneAccess
import com.ayar.agent.phone.PhoneBridge
import com.ayar.agent.phone.PhoneGate
import com.ayar.agent.phone.PhonePerm
import com.ayar.agent.phone.PhoneSettings
import com.ayar.agent.phone.PhoneTools
import com.ayar.agent.phone.PhoneUiText
import com.ayar.agent.phone.ScreenControlService
import com.ayar.agent.phone.ScreenGuard

/**
 * 3.3 «توانایی‌های گوشی»: one card per ability (on/off, permission status, «اجازه دادن», what the agent can do), the
 * privacy switches (hide personal data in logs; «اجازه به مدل آنلاین»), pending online-model approvals and the
 * immediate stop of the screen control. Opened from Settings, the agent panel and the offline-chat ⋮ menu.
 */
class PhoneAbilitiesActivity : BaseActivity() {
    private lateinit var body: LinearLayout
    private val ps by lazy { PhoneSettings(this) }
    private val onBridge: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.ph_title)
        val root = vertical(this, 16)
        root.addView(hint(getString(R.string.ph_intro)), matchWrap())
        body = vertical(this)
        root.addView(body, matchWrap())
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() { super.onResume(); render() }
    override fun onStart() { super.onStart(); PhoneBridge.addListener(onBridge) }
    override fun onStop() { super.onStop(); PhoneBridge.removeListener(onBridge) }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        @Suppress("DEPRECATION") super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PhoneAccess.REQ && grantResults.any { it != android.content.pm.PackageManager.PERMISSION_GRANTED })
            Toast.makeText(this, R.string.ph_perm_denied, Toast.LENGTH_LONG).show()
        changed()
    }

    private fun changed() { render(); if (ps.allowOnline) PhoneBridge.sync(this) }

    fun render() {
        if (isFinishing) return
        body.removeAllViews()
        val granted = PhoneAccess.granted(this)
        val choices = ps.choices()
        val ready = Ability.entries.count { PhoneGate.status(it, choices, granted) == PhoneGate.Status.READY }
        body.addView(textView(if (ready == 0) getString(R.string.ph_none_on) else resources.getQuantityString(R.plurals.ph_ready_count, ready, ready), 13.5f, R.color.text).medium(),
            matchWrap().apply { topMargin = dp(10) })

        for (a in PhoneBridge.pending.values.sortedBy { it.id }) body.addView(askCard(a), matchWrap().apply { topMargin = dp(12) })
        if (ScreenControlService.instance != null) body.addView(stopCard(), matchWrap().apply { topMargin = dp(12) })
        body.addView(privacyCard(), matchWrap().apply { topMargin = dp(12) })
        body.addView(sectionTitle(getString(R.string.ph_title)), matchWrap())
        for (a in Ability.entries) body.addView(abilityCard(a, choices, granted), matchWrap().apply { topMargin = dp(10) })
    }

    // ---------------------------------------------------------------- cards

    private fun chip(text: String, bg: Int, fg: Int): TextView = textView(text, 12f, fg).apply {
        background = rounded(color(bg), 999); setPadding(dp(9), dp(3), dp(9), dp(3)); maxLines = 1
    }

    private fun statusChip(s: PhoneGate.Status): TextView = when (s) {
        PhoneGate.Status.READY -> chip("●  " + getString(R.string.ph_st_ready), R.color.goal_done_bg, R.color.goal_done_text)
        PhoneGate.Status.NEEDS_PERMISSION -> chip("●  " + getString(R.string.ph_st_perm), R.color.goal_approval_bg, R.color.goal_approval_text)
        PhoneGate.Status.OFF -> chip("●  " + getString(R.string.ph_st_off), R.color.goal_paused_bg, R.color.goal_paused_text)
    }

    private fun abilityCard(a: Ability, choices: com.ayar.agent.phone.PhoneChoices, granted: Set<PhonePerm>): View {
        val c = card()
        val on = choices.on(a)
        val head = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(glyphBadge(PhoneUiText.icon(a), if (on) brandColors() else intArrayOf(color(R.color.muted), color(R.color.muted), color(R.color.muted)), 40).apply {
            imageTintList = ColorStateList.valueOf(Color.WHITE); if (!on) alpha = 0.55f
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        val texts = vertical(this)
        texts.addView(textView(getString(PhoneUiText.title(a)), 15.5f).medium(), matchWrap())
        val chips = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL; isBaselineAligned = false }
        chips.addView(statusChip(PhoneGate.status(a, choices, granted)), wrapWrap())
        if (a.sensitive) chips.addView(chip(getString(R.string.ph_sensitive), R.color.goal_approval_bg, R.color.goal_approval_text), wrapWrap().apply { marginStart = dp(6) })
        texts.addView(chips, matchWrap().apply { topMargin = dp(4) })
        head.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        val sw = styleSwitch(Switch(this)).apply {
            isChecked = on; contentDescription = getString(PhoneUiText.title(a))
            setOnCheckedChangeListener { b: CompoundButton, v: Boolean -> toggle(a, v, b) }
        }
        head.addView(sw, wrapWrap())
        c.addView(head, matchWrap())
        c.addView(textView(getString(PhoneUiText.desc(a)), 13.5f, R.color.text), matchWrap().apply { topMargin = dp(8) })
        if (PhoneTools.of(a).any { it.alwaysAsk }) c.addView(chip("✋  " + getString(R.string.ph_always_asks), R.color.goal_failed_bg, R.color.goal_failed_text),
            wrapWrap().apply { topMargin = dp(8) })
        c.addView(hint(getString(R.string.ph_tools_line, PhoneTools.of(a).joinToString(" · ") { it.name })).apply { textDirection = View.TEXT_DIRECTION_RTL },
            matchWrap().apply { topMargin = dp(6) })

        // top space as padding, not child margins (a margin inside a wrap-height row clipped the pills' bottoms)
        val row = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10), 0, 0); isBaselineAligned = false }
        fun add(v: View) = row.addView(v, wrapWrap().apply { marginEnd = dp(8) })
        val missing = PhoneGate.missing(a, granted)
        if (on && missing.isNotEmpty()) add(GoalUi.pill(this, R.drawable.ic_l_circle_check, getString(R.string.ph_grant), primary = true) { PhoneAccess.request(this, a) })
        when (a) {
            Ability.NOTIF_READ -> if (on) {
                add(GoalUi.pill(this, R.drawable.ic_l_inbox, getString(R.string.ph_notif_apps)) { pickNotifApps() })
                c.addView(hint(if (choices.notifApps.isEmpty()) getString(R.string.ph_notif_apps_none) else resources.getQuantityString(R.plurals.ph_notif_apps_n, choices.notifApps.size, choices.notifApps.size)),
                    matchWrap().apply { topMargin = dp(6) })
            }
            Ability.DEVICE -> if (on) {
                if (PhonePerm.WRITE_SETTINGS !in granted) add(GoalUi.pill(this, R.drawable.ic_l_settings, getString(R.string.ph_grant) + " · " + getString(R.string.ph_d_brightness)) {
                    PhoneAccess.openSpecial(this, PhonePerm.WRITE_SETTINGS) })
                else c.addView(hint("✓ " + getString(R.string.ph_brightness_on)), matchWrap().apply { topMargin = dp(6) })
            }
            Ability.SCREEN -> {
                add(GoalUi.pill(this, R.drawable.ic_l_shield_alert, getString(R.string.ph_excluded)) { editExcluded() })
                if (ScreenControlService.instance != null) add(GoalUi.pill(this, R.drawable.ic_l_circle_stop, getString(R.string.ph_screen_stop), primary = true) { stopScreen() })
            }
            else -> Unit
        }
        if (row.childCount > 0) c.addView(row, matchWrap())
        return c
    }

    private fun privacyCard(): View {
        val c = card()
        val head = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(glyphBadge(R.drawable.ic_l_shield_alert, brandColors(), 36).apply { imageTintList = ColorStateList.valueOf(Color.WHITE) },
            LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(10) })
        head.addView(textView(getString(R.string.ph_privacy), 15.5f).medium(), LinearLayout.LayoutParams(0, -2, 1f))
        c.addView(head, matchWrap())
        c.addView(textView(getString(R.string.ph_privacy_text), 13.5f), matchWrap().apply { topMargin = dp(8) })
        c.addView(switchRow(getString(R.string.ph_redact), getString(R.string.ph_redact_hint), ps.redactLogs) { ps.redactLogs = it }, matchWrap().apply { topMargin = dp(6) })
        c.addView(switchRow(getString(R.string.ph_online), getString(R.string.ph_online_hint), ps.allowOnline) { v ->
            if (!v) { ps.allowOnline = false; PhoneBridge.sync(this) }
            else AlertDialog.Builder(this).setTitle(R.string.ph_online_warn_title).setMessage(R.string.ph_online_warn)
                .setPositiveButton(R.string.ph_online_allow) { _, _ -> ps.allowOnline = true; PhoneBridge.sync(this); render() }
                .setNegativeButton(R.string.cancel) { _, _ -> render() }.setOnCancelListener { render() }.show()
        }, matchWrap())
        return c
    }

    private fun stopCard(): View {
        val c = vertical(this).apply {
            background = rounded(color(R.color.goal_failed_bg), 22, color(R.color.border)); setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        c.addView(textView("●  " + getString(R.string.ph_screen_active), 14.5f, R.color.goal_failed_text, bold = true).medium(), matchWrap())
        c.addView(GoalUi.pill(this, R.drawable.ic_l_circle_stop, getString(R.string.ph_screen_stop_now), primary = true) { stopScreen() }, wrapWrap().apply { topMargin = dp(8) })
        return c
    }

    private fun askCard(a: PhoneBridge.Ask): View {
        val c = vertical(this).apply {
            background = rounded(color(R.color.goal_approval_bg), 22, color(R.color.border)); setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        c.addView(textView("✋  " + getString(R.string.ph_ask_title), 14.5f, R.color.goal_approval_text, bold = true).medium(), matchWrap())
        c.addView(textView(PhoneUiText.describe(this, a.call), 13.5f), matchWrap().apply { topMargin = dp(4) })
        c.addView(ltrText(a.call.name + "\n" + com.ayar.agent.agent.AgentLoop.argsText(a.call).take(800), 12f).apply {
            background = rounded(color(R.color.code_bg), 14); setPadding(dp(10), dp(8), dp(10), dp(8)); setTextIsSelectable(true)
        }, matchWrap().apply { topMargin = dp(6) })
        val row = horizontal(this).apply { setPadding(0, dp(10), 0, 0) }
        row.addView(GoalUi.pill(this, R.drawable.ic_l_circle_check, getString(R.string.agent_allow), primary = true) { PhoneBridge.answer(a.id, true) }, wrapWrap().apply { marginEnd = dp(8) })
        row.addView(GoalUi.pill(this, R.drawable.ic_l_x, getString(R.string.agent_deny)) { PhoneBridge.answer(a.id, false) }, wrapWrap())
        c.addView(row, matchWrap())
        return c
    }

    // ---------------------------------------------------------------- actions

    private fun toggle(a: Ability, on: Boolean, sw: CompoundButton) {
        if (!on) {
            ps.set(a, false)
            if (a == Ability.SCREEN) ScreenControlService.stopNow(this)
            if (a == Ability.NOTIF_READ) NotifListener.clear()
            changed(); return
        }
        if (a == Ability.SCREEN) { screenWarning(sw); return }
        ps.set(a, true)
        if (a == Ability.NOTIF_READ && ps.notifApps.isEmpty()) pickNotifApps()
        else if (PhoneGate.missing(a, PhoneAccess.granted(this)).isNotEmpty()) PhoneAccess.request(this, a)
        changed()
    }

    private fun screenWarning(sw: CompoundButton) {
        val box = vertical(this, 20)
        box.addView(textView(getString(R.string.ph_screen_warn), 14f, R.color.text), matchWrap())
        val ack = CheckBox(this).apply { text = getString(R.string.ph_screen_ack); setTextColor(color(R.color.error_text)) }
        box.addView(ack, matchWrap().apply { topMargin = dp(10) })
        val d = AlertDialog.Builder(this).setTitle(R.string.ph_screen_warn_title).setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton(R.string.ph_screen_go) { _, _ ->
                ps.set(Ability.SCREEN, true); changed()
                PhoneAccess.openSpecial(this, PhonePerm.ACCESSIBILITY)
            }
            .setNegativeButton(R.string.cancel) { _, _ -> sw.isChecked = false }
            .setOnCancelListener { sw.isChecked = false }
            .show()
        val ok = d.getButton(AlertDialog.BUTTON_POSITIVE)
        ok.isEnabled = false
        ack.setOnCheckedChangeListener { _, v -> ok.isEnabled = v }
    }

    private fun stopScreen() { ScreenControlService.stopNow(this); render() }

    private fun pickNotifApps() {
        // banking / payment / password apps are not offered (their notifications carry one-time codes)
        val apps = PhoneAccess.launcherApps(this).filter { ScreenGuard.blocked(it.first, it.second) == null }
        if (apps.isEmpty()) { Toast.makeText(this, R.string.ph_notif_apps_none, Toast.LENGTH_LONG).show(); return }
        val chosen = ps.notifApps.toMutableSet()
        val checked = apps.map { it.first in chosen }.toBooleanArray()
        AlertDialog.Builder(this).setTitle(R.string.ph_notif_apps)
            .setMultiChoiceItems(apps.map { it.second }.toTypedArray(), checked) { _, i, v -> if (v) chosen += apps[i].first else chosen -= apps[i].first }
            .setPositiveButton(R.string.ok) { _, _ ->
                ps.notifApps = chosen
                if (!PhoneAccess.listenerEnabled(this)) PhoneAccess.openSpecial(this, PhonePerm.NOTIFICATION_LISTENER)
                changed()
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun editExcluded() {
        val apps = PhoneAccess.launcherApps(this)
        val auto = apps.filter { ScreenGuard.blocked(it.first, it.second) != null }.map { it.first }.toSet()
        val chosen = ps.screenExcluded.toMutableSet()
        val labels = apps.map { if (it.first in auto) "🔒 " + it.second else it.second }.toTypedArray()
        val checked = apps.map { it.first in auto || it.first in chosen }.toBooleanArray()
        val d = AlertDialog.Builder(this).setTitle(R.string.ph_excluded).setMessage(null)
            .setMultiChoiceItems(labels, checked) { dlg, i, v ->
                val p = apps[i].first
                if (p in auto) { (dlg as AlertDialog).listView.setItemChecked(i, true); return@setMultiChoiceItems }
                if (v) chosen += p else chosen -= p
            }
            .setPositiveButton(R.string.ok) { _, _ -> ps.screenExcluded = chosen; changed() }
            .setNegativeButton(R.string.cancel, null).create()
        d.setCustomTitle(vertical(this, 20).apply {
            addView(textView(getString(R.string.ph_excluded), 17f).medium(), matchWrap())
            addView(hint(getString(R.string.ph_excluded_hint)), matchWrap().apply { topMargin = dp(4) })
        })
        d.show()
    }
}
