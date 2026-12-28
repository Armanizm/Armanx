package com.ayar.agent.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.view.View
import android.widget.Button
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import com.ayar.agent.R
import com.ayar.agent.runtime.InstallErrorKind
import com.ayar.agent.runtime.InstallException
import com.ayar.agent.runtime.InstallStep
import com.ayar.agent.runtime.Sizes

/** 2.0 UI helpers shared by the built-in Linux screens. */
fun Context.sectionTitle(label: CharSequence): TextView = textView(label, 13.5f, R.color.muted, bold = true).apply {
    setPadding(0, dp(20), 0, dp(6))
}

fun Context.hint(text: CharSequence): TextView = textView(text, 12.5f, R.color.muted)

/** 2.2: surface card with roomier padding (fewer lines on screen = calmer). 3.1: frosted white, 24dp, hairline edge. */
fun Context.card(): LinearLayout = vertical(this, 16).apply {
    background = rounded(color(R.color.bubble_agent), Tok.R_L, outline()) // 3.5.1: same surface layer as every card
    elevation = 0f // 3.1: flat like Hark; the hairline separates it from the canvas
}

/** 2.3: same look as [mainAction] (one primary style across the app). */
fun Context.primaryButton(label: CharSequence, onClick: () -> Unit): Button = mainAction(label, onClick)

fun Context.switchRow(label: CharSequence, hintText: CharSequence?, on: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
    val row = horizontal(this).apply { tag = "setting-switch"; setPadding(0, dp(6), 0, dp(6)) }
    val texts = vertical(this)
    texts.addView(textView(label, 15f))
    if (hintText != null) texts.addView(hint(hintText))
    row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
    val sw = styleSwitch(Switch(this)).apply {
        isChecked = on
        contentDescription = label
        setOnCheckedChangeListener { _: CompoundButton, v: Boolean -> onChange(v) }
    }
    row.addView(sw, wrapWrap())
    row.setOnClickListener { sw.toggle() }
    return row
}

fun Context.size(bytes: Long): String = Sizes.format(bytes, resources.configuration.locales[0].language == "fa")

fun Context.stepLabel(s: InstallStep): String = getString(when (s) {
    InstallStep.CHECK -> R.string.step_check
    InstallStep.DOWNLOAD_ROOTFS -> R.string.step_dl_rootfs
    InstallStep.EXTRACT_ROOTFS -> R.string.step_extract
    InstallStep.CONFIGURE -> R.string.step_configure
    InstallStep.APT_BASICS -> R.string.step_apt
    InstallStep.DOWNLOAD_OPENCODE -> R.string.step_dl_opencode
    InstallStep.INSTALL_OPENCODE -> R.string.step_install_opencode
    InstallStep.VERIFY -> R.string.step_verify
})

/** Clear Persian explanation of an install failure, with what to do about it. */
fun Context.describeInstall(e: InstallException): String {
    val base = when (e.kind) {
        InstallErrorKind.UNSUPPORTED_ABI -> getString(R.string.inst_err_abi, e.detail ?: "")
        InstallErrorKind.NO_SPACE -> getString(R.string.inst_err_space)
        InstallErrorKind.NETWORK -> getString(R.string.inst_err_network)
        InstallErrorKind.HTTP -> getString(R.string.inst_err_http, e.detail ?: "")
        InstallErrorKind.CHECKSUM -> getString(R.string.inst_err_checksum)
        InstallErrorKind.COMMAND -> getString(R.string.inst_err_command)
        InstallErrorKind.STORAGE -> getString(R.string.inst_err_storage, e.detail ?: "")
        InstallErrorKind.CANCELLED -> getString(R.string.inst_err_cancelled)
    }
    val tail = e.logTail.takeLast(6).joinToString("\n")
    return if (tail.isBlank()) base else base + "\n\n" + tail
}

/** Opens the system dialog that exempts the app from battery optimisation (explained in Persian first). */
fun BaseActivity.askBatteryExemption(force: Boolean = false) {
    val pm = getSystemService(PowerManager::class.java) ?: return
    if (pm.isIgnoringBatteryOptimizations(packageName) && !force) return
    android.app.AlertDialog.Builder(this)
        .setTitle(R.string.battery_title)
        .setMessage(R.string.battery_body)
        .setPositiveButton(R.string.battery_allow) { _, _ ->
            try {
                @Suppress("BatteryLife")
                startActivity(Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                runCatching { startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
        }
        .setNegativeButton(R.string.later, null)
        .show()
}

fun Context.isBatteryExempt(): Boolean =
    getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) == true

/** "All files" access for the shared /sdcard/Ayar folder (Android 11+). */
fun BaseActivity.requestAllFiles() {
    if (Build.VERSION.SDK_INT < 30) return
    try {
        startActivity(Intent(AndroidSettings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
    } catch (_: Exception) {
        runCatching { startActivity(Intent(AndroidSettings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
    }
}

fun View.gone(g: Boolean) { visibility = if (g) View.GONE else View.VISIBLE }

// ---------------------------------------------------------------- 2.2: calmer, simpler building blocks

/**
 * One collapsed «پیشرفته» section per screen: a quiet row that opens/closes [content]. Everything that most people
 * never need (mirrors, proxy, threads, timeouts, emulation switches, logs) goes in here.
 */
fun Context.advancedSection(parent: LinearLayout, startOpen: Boolean = false): LinearLayout {
    val content = vertical(this).apply { tag = "advanced-content"; visibility = if (startOpen) View.VISIBLE else View.GONE; setPadding(0, dp(4), 0, 0) }
    val head = textView("", 14.5f, R.color.muted).apply {
        tag = "advanced-head"
        setPadding(0, dp(14), 0, dp(10))
        isClickable = true; isFocusable = true
        fun label() { setLabel(getString(R.string.advanced) + if (content.visibility == View.VISIBLE) "  ▴" else "  ▾") }
        label()
        setOnClickListener { content.gone(content.visibility == View.VISIBLE); label() }
    }
    parent.addView(head, matchWrap().apply { topMargin = dp(12) })
    parent.addView(content, matchWrap())
    return content
}

/** Big, full-width primary action (one per screen). */
fun Context.mainAction(label: CharSequence, onClick: () -> Unit): Button = Button(this).apply {
    text = label; isAllCaps = false
    setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
    setTextColor(android.graphics.Color.WHITE)
    Brand.font(this@mainAction)?.let { typeface = android.graphics.Typeface.create(it, android.graphics.Typeface.BOLD) }
    // 2.3: gradient pill with a soft violet glow; 3.1: full pill + press scale
    background = gradientRipple(26)
    stateListAnimator = null
    glow(R.color.grad_mid, 3)
    pressable()
    minHeight = dp(52)
    setPadding(dp(16), dp(12), dp(16), dp(12))
    setOnClickListener { onClick() }
}

/** A quiet note (calm yellow, no border) for warnings that matter but should not shout. */
fun Context.note(text: CharSequence): TextView = textView(text, 13.5f).apply {
    background = rounded(color(R.color.warn_bg), 16)
    setPadding(dp(14), dp(12), dp(14), dp(12))
}

/** A tappable list row: title + one muted line + an optional trailing mark; used for menus and the model catalog. */
fun Context.listRow(title: CharSequence, sub: CharSequence?, trailing: CharSequence? = null, onClick: () -> Unit): LinearLayout {
    val row = horizontal(this).apply {
        setPadding(dp(4), dp(12), dp(4), dp(12))
        isClickable = true; isFocusable = true
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)), null,
            rounded(android.graphics.Color.WHITE, 12))
        setOnClickListener { onClick() }
    }
    val texts = vertical(this)
    texts.addView(textView(title, 16f).apply { tag = "title" })
    if (sub != null) texts.addView(hint(sub).apply { tag = "sub"; setPadding(0, dp(2), 0, 0) })
    row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
    if (trailing != null) row.addView(textView(trailing, 14f, R.color.muted).apply { tag = "trail"; setPadding(dp(8), 0, dp(4), 0) }, wrapWrap())
    return row
}

/** A labelled row of chips where exactly one is selected (small numeric choices: threads, context, idle time). */
fun <T> Context.choiceRow(label: CharSequence, options: List<Pair<String, T>>, selected: T, onPick: (T) -> Unit): LinearLayout {
    val box = vertical(this).apply { setPadding(0, dp(8), 0, dp(4)) }
    box.addView(textView(label, 14.5f))
    val chips = horizontal(this).apply { setPadding(0, dp(6), 0, 0) }
    val views = ArrayList<Pair<TextView, T>>()
    for ((text, value) in options) {
        val c = chip(text) {}
        views += c to value
        chips.addView(c, wrapWrap().apply { marginEnd = dp(6) })
    }
    fun paint(sel: T) { views.forEach { (v, x) -> styleChip(v, x == sel) } }
    views.forEach { (v, x) -> v.setOnClickListener { paint(x); onPick(x) } }
    paint(selected)
    box.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) }, matchWrap())
    return box
}

/** A labelled single-line URL/host field saved when it loses focus. */
fun Context.urlField(parent: LinearLayout, label: CharSequence, hintText: String, value: String, onSave: (String) -> Unit): android.widget.EditText {
    parent.addView(textView(label, 14f), matchWrap().apply { topMargin = dp(10) })
    val e = android.widget.EditText(this).apply {
        setSingleLine(); hint = hintText; setText(value); textSize = 13.5f
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        textDirection = View.TEXT_DIRECTION_LTR; layoutDirection = View.LAYOUT_DIRECTION_LTR
        setOnFocusChangeListener { _, has -> if (!has) onSave(text.toString()) }
    }
    parent.addView(e, matchWrap())
    return e
}

/** Why the offline model did not start, in plain Persian. */
fun Context.describeLlmStart(reason: String?): String = getString(when (reason) {
    "memory" -> R.string.llm_fail_memory
    "port" -> R.string.llm_fail_port
    "exec" -> R.string.llm_fail_exec
    "timeout" -> R.string.llm_fail_timeout
    "not-installed" -> R.string.llm_fail_missing
    else -> R.string.llm_fail_crash
})

// ---------------------------------------------------------------- 2.3: illustrations

/** A centred vector illustration (decorative: hidden from TalkBack; the text next to it says the same). */
fun Context.illustration(res: Int, heightDp: Int = 150): android.widget.ImageView = android.widget.ImageView(this).apply {
    setImageResource(res)
    adjustViewBounds = true
    scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    tag = heightDp
}

fun illustrationParams(ctx: Context, heightDp: Int = 150): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(-1, ctx.dp(heightDp)).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL }

/** Friendly empty state: illustration, one bold line, one muted line (optional). */
fun Context.emptyState(res: Int, title: CharSequence, sub: CharSequence? = null, heightDp: Int = 150): LinearLayout =
    vertical(this).apply {
        gravity = android.view.Gravity.CENTER_HORIZONTAL
        setPadding(dp(16), dp(20), dp(16), dp(12))
        addView(illustration(res, heightDp), illustrationParams(this@emptyState, heightDp))
        addView(textView(title, 16f, bold = sub != null).apply { textAlignment = View.TEXT_ALIGNMENT_CENTER }, matchWrap().apply { topMargin = dp(12) })
        if (sub != null) addView(textView(sub, 14f, R.color.muted).apply { textAlignment = View.TEXT_ALIGNMENT_CENTER }, matchWrap().apply { topMargin = dp(4) })
    }

/** 4.2: the shared grey badge (tools, projects, sections); see below. */
/**
 * 4.2: every tool / project / file / section badge is one neutral grey style (Arman: no rainbow tiles). [colors] is
 * kept for the callers' sake and ignored; new badges inherit the same look in light and dark theme.
 */
@Suppress("UNUSED_PARAMETER")
fun Context.glyphBadge(glyph: Int, colors: IntArray, sizeDp: Int = 46): android.widget.ImageView = android.widget.ImageView(this).apply {
    setImageResource(glyph)
    background = monoBadgeBg()
    imageTintList = monoTint()
    val p = dp(sizeDp) / 4
    setPadding(p, p, p, p)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

/** 4.2: the shared grey badge background: a chip-grey circle with a hairline outline. */
fun Context.monoBadgeBg(): android.graphics.drawable.GradientDrawable = android.graphics.drawable.GradientDrawable().apply {
    shape = android.graphics.drawable.GradientDrawable.OVAL
    setColor(color(R.color.chip_bg))
    setStroke(dp(1), color(R.color.divider))
}

/** 4.2: the shared grey icon tint (R.color.icon follows the theme). */
fun View.monoTint(): android.content.res.ColorStateList = android.content.res.ColorStateList.valueOf(context.color(R.color.icon))
fun Context.monoTint(): android.content.res.ColorStateList = android.content.res.ColorStateList.valueOf(color(R.color.icon))

/** 2.3: a small friendly "unplugged" picture above an error text box (decorative). */
fun TextView.withErrorArt(): TextView = apply {
    val d = context.getDrawable(R.drawable.ill_error) ?: return@apply
    d.setBounds(0, 0, context.dp(112), context.dp(84))
    setCompoundDrawablesRelative(null, d, null, null)
    compoundDrawablePadding = context.dp(6)
}

/** 3.5.2: a string with commands / paths / URLs inside Persian text, each isolated left-to-right ([Bidi.ltrInline]). */
fun Context.mixed(res: Int): String = mixed(getString(res))
fun Context.mixed(s: String): String = com.ayar.agent.text.Bidi.ltrInline(s, resources.configuration.locales[0].language == "fa")
