package com.ayar.agent.ui

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.ayar.agent.R
import com.ayar.agent.chat.HomeModel
import com.ayar.agent.text.Bidi

/** 3.5: one Home row (also drawn by the self-test and the screenshots). */
object HomeRows {
    fun iconFor(k: HomeModel.Kind) = when (k) {
        HomeModel.Kind.ONLINE -> R.drawable.ic_l_cloud
        HomeModel.Kind.OFFLINE -> R.drawable.ic_l_smartphone
        HomeModel.Kind.GOAL -> R.drawable.ic_l_target
        HomeModel.Kind.PROJECT -> R.drawable.ic_l_folder_git_2
    }

    fun row(ctx: android.content.Context, c: HomeModel.Conv, fa: Boolean, onOpen: () -> Unit, onLong: () -> Unit, onAnswer: (HomeModel.Ask, Boolean) -> Unit): View = with(ctx) {
        val row = horizontal(this).apply {
            gravity = Gravity.TOP
            setPadding(dp(14), dp(14), dp(16), dp(14))
            isClickable = true; isFocusable = true
            background = rowRipple()
            setOnClickListener { onOpen() }
            setOnLongClickListener { onLong(); true }
            tag = "conv-" + c.kind.name.lowercase()
        }
        val ic = lucide(iconFor(c.kind), 26, color(if (c.live == HomeModel.Live.WORKING) R.color.accent else R.color.icon))
        row.addView(ic, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(14); topMargin = dp(2) })
        val mid = vertical(this)
        // titles and lines keep their own direction (English stays LTR) but all sit on the screen's start side
        mid.addView(textView(c.title, 16.5f).apply { medium(); maxLines = 1; ellipsize = TextUtils.TruncateAt.END; textDirection = View.TEXT_DIRECTION_FIRST_STRONG; textAlignment = View.TEXT_ALIGNMENT_VIEW_START })
        val sub = horizontal(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, 0) }
        // 4.2: the project as a small badge (its colour dot + name), then the last line
        if (c.project != null) sub.addView(horizontal(this).apply {
            tag = "proj-badge"; gravity = Gravity.CENTER_VERTICAL
            background = rounded(color(R.color.chip_bg), 999)
            setPadding(dp(7), dp(2), dp(9), dp(2))
            addView(dot(projectColor(c.project), 7), LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(5) })
            addView(textView(Bidi.ltr(c.project), 12f, R.color.muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = dp(120) })
        }, wrapWrap().apply { marginEnd = dp(7) })
        val subText = c.lastLine.takeIf { it.isNotBlank() }?.let { Bidi.isolate(it).toString() }
            ?: if (c.project != null) "" else getString(when (c.kind) {
            HomeModel.Kind.ONLINE -> R.string.h_kind_online; HomeModel.Kind.OFFLINE -> R.string.h_kind_offline
            HomeModel.Kind.GOAL -> R.string.h_kind_goal; HomeModel.Kind.PROJECT -> R.string.h_kind_project
        })
        sub.addView(textView(subText, 13.5f, R.color.muted).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END; textDirection = View.TEXT_DIRECTION_LOCALE; textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }, LinearLayout.LayoutParams(0, -2, 1f))
        mid.addView(sub, matchWrap())
        c.ask?.let { ask ->
            mid.addView(textView(getString(R.string.h_asks, Bidi.ltr(ask.text)), 13.5f, R.color.muted).apply {
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(3), 0, 0)
            }, matchWrap())
            val btns = horizontal(this).apply { setPadding(0, dp(10), 0, dp(2)) }
            btns.addView(pillButton(getString(R.string.h_allow_once), primary = true) { onAnswer(ask, true) }.apply { tag = "allow" }, wrapWrap().apply { marginEnd = dp(10) })
            btns.addView(pillButton(getString(R.string.h_deny), primary = false) { onAnswer(ask, false) }.apply { tag = "deny" }, wrapWrap())
            mid.addView(btns, matchWrap())
        }
        row.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
        val end = vertical(this).apply { gravity = Gravity.END }
        end.addView(textView(HomeModel.ago(c.updated, System.currentTimeMillis(), fa), 13.5f, R.color.muted).apply { maxLines = 1; gravity = Gravity.END },
            LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
        c.live?.let { end.addView(statusTag(it), LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END; topMargin = dp(6) }) }
        row.addView(end, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
        row.contentDescription = listOfNotNull(c.title, c.project, subText.ifEmpty { null }, c.live?.let { getString(if (it == HomeModel.Live.NEEDS_YOU) R.string.h_needs_you else R.string.h_working) },
            HomeModel.ago(c.updated, System.currentTimeMillis(), fa)).joinToString(", ")
        row
    }

    fun android.content.Context.pillButton(label: String, primary: Boolean, onClick: () -> Unit): TextView = textView(label, 15f, if (primary) R.color.pill_on_text else R.color.text).apply {
        medium()
        gravity = Gravity.CENTER
        setPadding(dp(22), dp(11), dp(22), dp(11))
        minHeight = dp(46)
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(color(R.color.accent_soft)),
            rounded(color(if (primary) R.color.accent else R.color.chip_bg), 16), null)
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
    }


    /** A card of rows with hairline dividers. */
    fun card(ctx: android.content.Context, list: List<HomeModel.Conv>, row: (HomeModel.Conv) -> View): LinearLayout = with(ctx) {
        val card = groupCard()
        list.forEachIndexed { i, c ->
            if (i > 0) card.addView(divider(62))
            card.addView(row(c), matchWrap())
        }
        card
    }
}
