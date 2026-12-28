package com.ayar.agent.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.util.Base64
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ImageView
import androidx.annotation.DrawableRes
import com.ayar.agent.R

/**
 * Nova (نوا) — Nova's owl character: an independent, capable agent that remembers its user.
 * 5.7: new soft-3D artwork (sheet v2, approved by Arman) with a living animation per state.
 * The artwork ships as base64 text in assets/nova2 (the GitHub connector pushes UTF-8 only);
 * [NovaArt] decodes and caches it once. With a normal git push these can become
 * res/drawable-nodpi WebP files again and [NovaArt] can go away.
 */
enum class NovaState(val asset: String, @DrawableRes val fallback: Int, val description: Int) {
    IDLE("nova_idle", R.drawable.nova_idle, R.string.nova_state_idle),
    THINKING("nova_thinking", R.drawable.nova_thinking, R.string.nova_state_thinking),
    WORKING("nova_working", R.drawable.nova_working, R.string.nova_state_working),
    SUCCESS("nova_success", R.drawable.nova_success, R.string.nova_state_success),
    ERROR("nova_error", R.drawable.nova_error, R.string.nova_state_error),
    SLEEPING("nova_sleeping", R.drawable.nova_sleeping, R.string.nova_state_sleeping),
    LISTENING("nova_listening", R.drawable.nova_idle, R.string.nova_state_listening),
    SPEAKING("nova_speaking", R.drawable.nova_success, R.string.nova_state_speaking),
}

/** How Nova moves in a state; pure so the mapping is unit-tested without a device. */
enum class NovaMotion { BREATHE_BLINK, THINK_SWAY, WORK_BOUNCE, CELEBRATE, SHAKE, SLEEP_DRIFT, LISTEN_PULSE, SPEAK_BOB }

fun novaMotionFor(state: NovaState): NovaMotion = when (state) {
    NovaState.IDLE -> NovaMotion.BREATHE_BLINK
    NovaState.THINKING -> NovaMotion.THINK_SWAY
    NovaState.WORKING -> NovaMotion.WORK_BOUNCE
    NovaState.SUCCESS -> NovaMotion.CELEBRATE
    NovaState.ERROR -> NovaMotion.SHAKE
    NovaState.SLEEPING -> NovaMotion.SLEEP_DRIFT
    NovaState.LISTENING -> NovaMotion.LISTEN_PULSE
    NovaState.SPEAKING -> NovaMotion.SPEAK_BOB
}

/** Voice-screen face from the voice machine's state name (kept string-based to stay decoupled). */
fun novaStateForVoice(voiceState: String): NovaState = when (voiceState) {
    "LISTENING" -> NovaState.LISTENING
    "SPEAKING" -> NovaState.SPEAKING
    "THINKING", "TRANSCRIBING" -> NovaState.THINKING
    "APPROVAL" -> NovaState.ERROR
    else -> NovaState.IDLE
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

/** Decodes the base64 WebP artwork once and keeps it; null means "use the old drawable". */
object NovaArt {
    private val cache = HashMap<String, Bitmap?>()

    @Synchronized
    fun bitmap(context: Context, state: NovaState): Bitmap? {
        if (cache.containsKey(state.asset)) return cache[state.asset]
        val bmp = try {
            val text = context.assets.open("nova2/${state.asset}.webp.b64").bufferedReader().use { it.readText() }
            val bytes = Base64.decode(text, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (e: Exception) {
            null
        }
        cache[state.asset] = bmp
        return bmp
    }
}

/**
 * Nova on screen: top centre of the chat header, the empty-chat greeting and the voice screen.
 * 5.7 she is alive: breathing + blinking while waiting, swaying while thinking, bouncing while
 * working, a small celebration jump on success, a short head-shake on error, slow dim drift
 * while sleeping, a listening pulse and a speaking bob in voice mode. A tap makes her hop.
 * Still when the system "remove animations" setting is on (see [Motion]) and whenever the
 * view is detached or hidden, so she costs no battery off-screen. Decorative by default:
 * the text next to Nova says the same thing, so TalkBack is not forced through her.
 */
class NovaView(context: Context, private val circular: Boolean = false, private val animate: Boolean = true) : ImageView(context) {
    var state: NovaState = NovaState.IDLE
        private set
    private var motion: AnimatorSet? = null
    private var blink: AnimatorSet? = null
    private var reacting = false

    init {
        adjustViewBounds = true
        // The new artwork already sits in its own dark circle; fit it whole with a safe inset
        // so ears and antenna are never cut, on black and light themes alike.
        scaleType = ScaleType.FIT_CENTER
        // 5.7: a complete, clearly visible circle with a uniform dark backdrop and a teal ring,
        // so Nova sits like a round badge on black and light themes alike.
        background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(Color.rgb(8, 15, 24))
            setStroke(context.dp(2).coerceAtLeast(2), Color.rgb(45, 212, 191))
        }
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        if (animate) {
            isClickable = true
            setOnClickListener { react() }
        }
        setState(NovaState.IDLE)
    }

    fun setState(next: NovaState) {
        state = next
        val bmp = NovaArt.bitmap(context, next)
        if (bmp != null) setImageBitmap(bmp) else setImageResource(next.fallback)
        contentDescription = context.getString(next.description)
        restartMotion()
    }

    /** A tap: one happy hop with a wink-squash, then back to the state's own motion. */
    private fun react() {
        if (!Motion.enabled() || reacting) return
        reacting = true
        stopMotion()
        val hop = ObjectAnimator.ofPropertyValuesHolder(
            this,
            PropertyValuesHolder.ofFloat(TRANSLATION_Y, 0f, -context.dp(10).toFloat(), 0f),
            PropertyValuesHolder.ofFloat(SCALE_X, 1f, 1.08f, 1f),
            PropertyValuesHolder.ofFloat(SCALE_Y, 1f, 0.92f, 1.06f, 1f),
        ).apply { duration = 480; interpolator = AccelerateDecelerateInterpolator() }
        motion = AnimatorSet().apply {
            play(hop)
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { reacting = false; restartMotion() }
                override fun onAnimationCancel(animation: Animator) { reacting = false }
            })
            start()
        }
    }

    private fun loop(durationMs: Long, vararg holders: PropertyValuesHolder): AnimatorSet =
        AnimatorSet().apply {
            play(ObjectAnimator.ofPropertyValuesHolder(this@NovaView, *holders).apply {
                duration = durationMs
                repeatCount = ObjectAnimator.INFINITE
                repeatMode = ObjectAnimator.RESTART
                interpolator = AccelerateDecelerateInterpolator()
            })
        }

    private fun restartMotion() {
        stopMotion()
        alpha = if (state == NovaState.SLEEPING) 0.82f else 1f
        if (!animate || !Motion.enabled() || !isAttachedToWindow || visibility != View.VISIBLE) return
        val dp = { v: Int -> context.dp(v).toFloat() }
        motion = when (novaMotionFor(state)) {
            NovaMotion.BREATHE_BLINK -> {
                blink = AnimatorSet().apply {
                    val squash = ObjectAnimator.ofPropertyValuesHolder(
                        this@NovaView, PropertyValuesHolder.ofFloat(SCALE_Y, 1f, 0.94f, 1f),
                    ).apply { duration = 220; startDelay = 3600; repeatCount = ObjectAnimator.INFINITE; repeatMode = ObjectAnimator.RESTART }
                    play(squash); start()
                }
                loop(3200, PropertyValuesHolder.ofFloat(TRANSLATION_Y, 0f, -dp(2), 0f),
                    PropertyValuesHolder.ofFloat(SCALE_X, 1f, 1.015f, 1f))
            }
            NovaMotion.THINK_SWAY -> loop(2000,
                PropertyValuesHolder.ofFloat(ROTATION, -3f, 3f, -3f),
                PropertyValuesHolder.ofFloat(TRANSLATION_Y, 0f, -dp(2), 0f))
            NovaMotion.WORK_BOUNCE -> loop(760,
                PropertyValuesHolder.ofFloat(TRANSLATION_Y, 0f, -dp(5), 0f),
                PropertyValuesHolder.ofFloat(ROTATION, -1.5f, 1.5f, -1.5f))
            NovaMotion.CELEBRATE -> AnimatorSet().apply {
                val jump = ObjectAnimator.ofPropertyValuesHolder(
                    this@NovaView,
                    PropertyValuesHolder.ofFloat(TRANSLATION_Y, 0f, -dp(12), 0f, -dp(6), 0f),
                    PropertyValuesHolder.ofFloat(SCALE_X, 1f, 1.07f, 1f, 1.04f, 1f),
                    PropertyValuesHolder.ofFloat(SCALE_Y, 1f, 1.07f, 1f, 1.04f, 1f),
                ).apply { duration = 900; interpolator = AccelerateDecelerateInterpolator() }
                val settle = loop(3200, PropertyValuesHolder.ofFloat(TRANSLATION_Y, 0f, -dp(2), 0f))
                playSequentially(jump, settle)
            }
            NovaMotion.SHAKE -> AnimatorSet().apply {
                val shake = ObjectAnimator.ofPropertyValuesHolder(
                    this@NovaView, PropertyValuesHolder.ofFloat(ROTATION, 0f, -5f, 5f, -4f, 4f, 0f),
                ).apply { duration = 640; interpolator = AccelerateDecelerateInterpolator() }
                val settle = loop(3600, PropertyValuesHolder.ofFloat(TRANSLATION_Y, 0f, -dp(1), 0f))
                playSequentially(shake, settle)
            }
            NovaMotion.SLEEP_DRIFT -> loop(5200,
                PropertyValuesHolder.ofFloat(TRANSLATION_Y, 0f, dp(2), 0f),
                PropertyValuesHolder.ofFloat(ROTATION, -1.5f, 1.5f, -1.5f))
            NovaMotion.LISTEN_PULSE -> loop(1300,
                PropertyValuesHolder.ofFloat(SCALE_X, 1f, 1.05f, 1f),
                PropertyValuesHolder.ofFloat(SCALE_Y, 1f, 1.05f, 1f))
            NovaMotion.SPEAK_BOB -> loop(620,
                PropertyValuesHolder.ofFloat(TRANSLATION_Y, 0f, -dp(4), 0f),
                PropertyValuesHolder.ofFloat(SCALE_Y, 1f, 1.03f, 1f))
        }
        motion?.start()
    }

    private fun stopMotion() {
        motion?.cancel(); motion = null
        blink?.cancel(); blink = null
        translationY = 0f; rotation = 0f; scaleX = 1f; scaleY = 1f
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            val inset = (minOf(w, h) * 0.06f).toInt()
            if (paddingLeft != inset) setPadding(inset, inset, inset, inset)
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); restartMotion() }
    override fun onDetachedFromWindow() { stopMotion(); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == View.VISIBLE) restartMotion() else stopMotion()
    }
}
