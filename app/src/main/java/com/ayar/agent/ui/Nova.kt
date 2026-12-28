package com.ayar.agent.ui

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.Context
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ImageView
import androidx.annotation.DrawableRes
import com.ayar.agent.R

/**
 * Nova (نوا) — Armanx's owl character: an independent, capable agent that remembers its user.
 * One artwork + one spoken description per state; screens switch state, never artwork directly.
 * Artwork: res/drawable-nodpi/nova_*.webp, 512x512 (concept sheet approved by Arman, 2026-12-28).
 */
enum class NovaState(@DrawableRes val art: Int, val description: Int) {
    IDLE(R.drawable.nova_idle, R.string.nova_state_idle),
    THINKING(R.drawable.nova_thinking, R.string.nova_state_thinking),
    WORKING(R.drawable.nova_working, R.string.nova_state_working),
    SUCCESS(R.drawable.nova_success, R.string.nova_state_success),
    ERROR(R.drawable.nova_error, R.string.nova_state_error),
    SLEEPING(R.drawable.nova_sleeping, R.string.nova_state_sleeping),
}

/**
 * Nova on screen. Gentle bob while awake (idle/thinking/working), still when sleeping or when the
 * system "remove animations" setting is on (see [Motion]). Decorative by default: the text next
 * to Nova says the same thing, so TalkBack is not forced through her on every screen.
 */
class NovaView(context: Context) : ImageView(context) {
    var state: NovaState = NovaState.IDLE
        private set
    private var bob: ObjectAnimator? = null

    init {
        adjustViewBounds = true
        scaleType = ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        setState(NovaState.IDLE)
    }

    fun setState(next: NovaState) {
        state = next
        setImageResource(next.art)
        contentDescription = context.getString(next.description)
        restartBob()
    }


    private fun restartBob() {
        bob?.cancel(); bob = null
        translationY = 0f
        if (!Motion.enabled() || state == NovaState.SLEEPING || state == NovaState.ERROR) return
        val amp = context.dp(4).toFloat()
        bob = ObjectAnimator.ofPropertyValuesHolder(this, PropertyValuesHolder.ofFloat(TRANSLATION_Y, 0f, -amp, 0f)).apply {
            duration = if (state == NovaState.WORKING) 900L else 1800L
            repeatCount = ObjectAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); restartBob() }
    override fun onDetachedFromWindow() { bob?.cancel(); bob = null; super.onDetachedFromWindow() }
}
