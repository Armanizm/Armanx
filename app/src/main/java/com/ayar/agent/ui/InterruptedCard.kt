package com.ayar.agent.ui

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import com.ayar.agent.R

/** 3.6: the card under an answer that the process dying cut off: «ادامه» and «تلاش دوباره» (online and offline). */
object InterruptedCard {
    const val TAG = "interrupted_card"

    fun view(ctx: Context, online: Boolean = false, onContinue: () -> Unit, onRetry: () -> Unit): LinearLayout = vertical(ctx).apply {
        tag = TAG
        background = ctx.rounded(ctx.color(R.color.bubble_agent), 18, ctx.color(R.color.bubble_agent_border))
        setPadding(ctx.dp(14), ctx.dp(10), ctx.dp(14), ctx.dp(6))
        addView(ctx.textView(ctx.getString(R.string.vm_interrupted_title), 15f, R.color.text).apply {
            textDirection = View.TEXT_DIRECTION_LOCALE; typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, matchWrap())
        addView(ctx.textView(ctx.getString(if (online) R.string.vm_interrupted_online else R.string.vm_interrupted_body), 13.5f, R.color.muted).apply {
            textDirection = View.TEXT_DIRECTION_LOCALE; setPadding(0, ctx.dp(4), 0, ctx.dp(2))
        }, matchWrap())
        val row = horizontal(ctx)
        row.addView(ctx.primaryButton(ctx.getString(R.string.vm_continue)) { onContinue() }.apply { id = R.id.vm_continue_btn }, wrapWrap())
        row.addView(ctx.smallButton(ctx.getString(R.string.vm_retry)) { onRetry() }.apply { id = R.id.vm_retry_btn }, wrapWrap().apply { marginStart = ctx.dp(8) })
        addView(row, matchWrap())
    }
}
