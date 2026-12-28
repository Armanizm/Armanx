package com.ayar.agent.ui

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ImageView
import com.ayar.agent.R

/**
 * Nova (نوا) — Armanx's owl character: an independent, capable agent that remembers its user.
 * One artwork + one spoken description per state; screens switch state, never artwork directly.
 * Artwork: assets/nova/nova_*.webp.b64 (concept sheet approved by Arman, 2026-12-28).
 * The WebP art is stored base64-encoded because the GitHub connector used to land this change
 * only pushes UTF-8 text; decode once and cache. Replace with drawable-nodpi WebP files when
 * a normal git push is available.
 */
enum class NovaState(val asset: String, val description: Int) {
    IDLE("nova/nova_idle.webp.b64", R.string.nova_state_idle),
    THINKING("nova/nova_thinking.webp.b64", R.string.nova_state_thinking),
    WORKING("nova/nova_working.webp.b64", R.string.nova_state_working),
    SUCCESS("nova/nova_success.webp.b64", R.string.nova_state_success),
    ERROR("nova/nova_error.webp.b64", R.string.nova_state_error),
    SLEEPING("nova/nova_sleeping.webp.b64", R.string.nova_state_sleeping),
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
        setImageBitmap(bitmapFor(next))
        contentDescription = context.getString(next.description)
        restartBob()
    }

    private fun bitmapFor(state: NovaState): Bitmap? = cache.getOrPut(state) {
        runCatching {
            val encoded = context.assets.open(state.asset).bufferedReader().use { it.readText() }
            val bytes = Base64.decode(encoded, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }

    private companion object {
        val cache = mutableMapOf<NovaState, Bitmap?>()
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
