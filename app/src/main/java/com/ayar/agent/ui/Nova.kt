package com.ayar.agent.ui

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ImageView
import androidx.annotation.DrawableRes
import com.ayar.agent.R

/**
 * Nova (نوا) — Nova's owl character: an independent, capable agent that remembers its user.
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
 * Which face Nova wears for an assistant message, from the run's real status: a running tool is
 * WORKING, the live (latest) turn while busy is THINKING, a finished latest answer is SUCCESS,
 * a turn whose tools failed is ERROR, everything else (history) is IDLE.
 */
fun novaStateFor(busy: Boolean, latest: Boolean, runningTool: Boolean, toolError: Boolean, hasAnswer: Boolean): NovaState = when {
    runningTool -> NovaState.WORKING
    busy && latest -> NovaState.THINKING
    toolError -> NovaState.ERROR
    latest && hasAnswer -> NovaState.SUCCESS
    else -> NovaState.IDLE
}

/**
 * Nova on screen: 5.1 she lives at the top centre of the chat header (between the tabs in the
 * main chat), not beside messages. Gentle bob only in the live states (thinking/working), still
 * otherwise and when the system "remove animations" setting is on (see [Motion]). Decorative by
 * default: the text next to Nova says the same thing, so TalkBack is not forced through her.
 *
 * The artwork crops keep the concept sheet's light backdrop, so the view clips itself: a circle
 * for the header avatar ([circular]), rounded corners for the large greeting. That keeps the
 * light square from glaring on the dark theme.
 */
class NovaView(context: Context, private val circular: Boolean = false, private val animate: Boolean = true) : ImageView(context) {
    var state: NovaState = NovaState.IDLE
        private set
    private var bob: ObjectAnimator? = null

    init {
        adjustViewBounds = true
        // 5.6: in the circular header frame the whole artwork is fitted with a safe inset, so Nova's
        // ears and antenna (near the top corners of every state) are never cut by the circle; the
        // frame behind her keeps the artwork's light backdrop colour. The large greeting keeps crop.
        scaleType = if (circular) ScaleType.FIT_CENTER else ScaleType.CENTER_CROP
        if (circular) background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(Color.rgb(238, 247, 249))
            setStroke(context.dp(1).coerceAtLeast(1), Color.rgb(45, 212, 191))
        }
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (circular) outline.setOval(0, 0, view.width, view.height)
                else outline.setRoundRect(0, 0, view.width, view.height, minOf(view.width, view.height) * 0.22f)
            }
        }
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
        if (!animate || !Motion.enabled() || (state != NovaState.THINKING && state != NovaState.WORKING)) return
        val amp = context.dp(4).toFloat()
        bob = ObjectAnimator.ofPropertyValuesHolder(this, PropertyValuesHolder.ofFloat(TRANSLATION_Y, 0f, -amp, 0f)).apply {
            duration = if (state == NovaState.WORKING) 900L else 1800L
            repeatCount = ObjectAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (circular && w > 0 && h > 0) {
            val inset = (minOf(w, h) * 0.10f).toInt() // worst state (working/error ears) stays inside the circle
            if (paddingLeft != inset) setPadding(inset, inset, inset, inset)
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); restartBob() }
    override fun onDetachedFromWindow() { bob?.cancel(); bob = null; super.onDetachedFromWindow() }
}
