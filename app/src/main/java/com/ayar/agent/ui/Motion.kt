package com.ayar.agent.ui

import android.animation.ValueAnimator
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View

/** 2.1: small animation + haptics helpers that honour the system "remove animations" setting. */
object Motion {
    /** False when the user turned animations off (animator duration scale 0, or battery saver on some phones). */
    fun enabled(): Boolean = ValueAnimator.areAnimatorsEnabled()

    fun fadeIn(v: View, ms: Long = 160) {
        v.animate().cancel()
        if (!enabled()) { v.alpha = 1f; v.visibility = View.VISIBLE; return }
        if (v.visibility != View.VISIBLE) { v.alpha = 0f; v.scaleX = 0.8f; v.scaleY = 0.8f; v.visibility = View.VISIBLE }
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(ms).start()
    }

    fun fadeOut(v: View, ms: Long = 140) {
        v.animate().cancel()
        if (!enabled()) { v.visibility = View.GONE; return }
        v.animate().alpha(0f).scaleX(0.8f).scaleY(0.8f).setDuration(ms).withEndAction { v.visibility = View.GONE }.start()
    }

    /** 3.1: a newly added message fades in with a short upward glide (offline chat; the online list does it in ChatAdapter). */
    fun enter(v: View) {
        if (!enabled()) return
        v.alpha = 0f; v.translationY = v.resources.displayMetrics.density * 12
        v.animate().alpha(1f).translationY(0f).setDuration(260).setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).start()
    }

    /** Light tick on send, a "confirm" on done (follows the phone's own haptics setting). */
    fun haptic(v: View, done: Boolean) {
        val c = if (done) {
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CONTEXT_CLICK
        } else HapticFeedbackConstants.KEYBOARD_TAP
        v.performHapticFeedback(c)
    }
}
