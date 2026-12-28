package com.ayar.agent.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.voice.AndroidStt
import com.ayar.agent.voice.SpeechClean
import com.ayar.agent.voice.VEffect
import com.ayar.agent.voice.VEvent
import com.ayar.agent.voice.VState
import com.ayar.agent.voice.Vad
import com.ayar.agent.voice.VadRecorder
import com.ayar.agent.voice.VoiceFallback
import com.ayar.agent.voice.VoiceMachine
import com.ayar.agent.voice.VoiceSpeaker
import com.ayar.agent.voice.WhisperStt
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/** A pending approval of the chat this voice screen talks to. */
data class VoiceApproval(val id: String, val description: String)

/** What the voice screen needs from a chat screen (online or offline). Everything on the main thread. */
interface VoiceHost {
    val voiceOnline: Boolean
    /** Sends [text] as a normal chat turn; false when the chat cannot take a message now. */
    fun voiceSend(text: String): Boolean
    fun voiceBusy(): Boolean
    fun voiceLastAnswer(): String?
    fun voiceApproval(): VoiceApproval?
    fun voiceDecide(id: String, allow: Boolean)
}

/**
 * 4.5 «گفت‌وگوی صوتی»: a full-screen layer over the chat. Mic → end of speech (silence or a tap) → whisper (or Android's
 * recognizer) → the chat's own send → the answer spoken (piper or Android TTS) → listen again. A tap while speaking
 * interrupts; approvals show big Allow / Deny buttons and are never answered by this screen on its own.
 */
class VoiceModeView(private val a: Activity, private val host: VoiceHost, private val live: Boolean = true) : FrameLayout(a) {
    private val s = App.hub.settings
    private val lang = if (s.language == "en") "en" else "fa"
    private val machine = VoiceMachine(s.voiceAutoListen)
    private val scope = MainScope()
    private val speaker = VoiceSpeaker(a)
    private val stt = VoiceFallback.stt(live && App.server.toolkit.sttReady(), live && AndroidStt.available(a))
    private val tts = if (!live) VoiceFallback.Tts.ANDROID
        else VoiceFallback.tts(s.voiceTts, lang, VoiceSpeaker.piperReady(), lang == "en" && VoiceSpeaker.englishVoiceInstalled())

    private val circle = FrameLayout(a)
    private val mic = ImageView(a)
    private val nova = NovaView(a, circular = true).apply { tag = "voice-nova" }
    private val stateLabel = a.textView("", 20f, R.color.text, bold = true).apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER }
    private val hintLabel = a.textView("", 14f, R.color.muted).apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER }
    private val youText = a.textView("", 16f, R.color.text)
    private val answerText = a.textView("", 16f, R.color.text)
    private val youLabel = a.textView(a.getString(R.string.vc_you), 12.5f, R.color.muted, bold = true)
    private val answerLabel = a.textView(a.getString(R.string.vc_armanx), 12.5f, R.color.muted, bold = true)
    private val approvalBox = vertical(a)
    private val approvalText = a.textView("", 15f, R.color.text)
    private val stopBtn: Button

    private var recorder: VadRecorder? = null
    private var android: AndroidStt? = null
    private var pendingWav: File? = null
    private var emptyInARow = 0
    private var speakJob: Job? = null
    private var pollJob: Job? = null
    private var sentAt = 0L
    private var sawBusy = false
    private var idleSince = 0L
    private var beforeAnswer: String? = null
    private var errorText: String? = null
    private val backCb = object : androidx.activity.OnBackPressedCallback(true) { override fun handleOnBackPressed() { dispatch(VEvent.Stop) } }

    init {
        isClickable = true; isFocusable = true
        setBackgroundColor(a.color(R.color.bg))
        tag = "voice-mode"
        setOnClickListener { dispatch(VEvent.Tap) }
        val col = vertical(a).apply { setPadding(a.dp(20), a.dp(36), a.dp(20), a.dp(24)) }
        // drawn over the whole window (action bar included): keep clear of the status and navigation bars
        setOnApplyWindowInsetsListener { _, ins ->
            @Suppress("DEPRECATION") col.setPadding(a.dp(20), ins.systemWindowInsetTop + a.dp(12), a.dp(20), ins.systemWindowInsetBottom + a.dp(16))
            ins
        }
        // top: title + mode + close
        val top = horizontal(a).apply { gravity = Gravity.CENTER_VERTICAL }
        val title = vertical(a)
        title.addView(a.textView(a.getString(R.string.vc_title), 19f, R.color.text, bold = true))
        title.addView(a.textView(a.getString(if (host.voiceOnline) R.string.vc_mode_online else R.string.vc_mode_offline), 13f, R.color.muted))
        top.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(a.iconButton(R.drawable.ic_l_x, a.getString(R.string.vc_close)) { dispatch(VEvent.Stop) }, LinearLayout.LayoutParams(a.dp(44), a.dp(44)))
        col.addView(top, matchWrap())
        // the big circle
        circle.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(BLUE) }
        mic.setImageResource(R.drawable.ic_l_mic); mic.setColorFilter(Color.WHITE)
        circle.addView(nova, LayoutParams(a.dp(178), a.dp(178), Gravity.CENTER))
        circle.addView(mic, LayoutParams(a.dp(40), a.dp(40), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = a.dp(10) })
        circle.contentDescription = a.getString(R.string.vc_circle_desc)
        circle.setOnClickListener { dispatch(VEvent.Tap) }
        val circleWrap = FrameLayout(a)
        circleWrap.addView(circle, LayoutParams(a.dp(190), a.dp(190), Gravity.CENTER))
        col.addView(circleWrap, LinearLayout.LayoutParams(-1, a.dp(250)).apply { topMargin = a.dp(12) })
        col.addView(stateLabel, matchWrap())
        col.addView(hintLabel, matchWrap().apply { topMargin = a.dp(4) })
        // approval: big Allow / Deny
        approvalBox.apply {
            visibility = View.GONE
            background = a.rounded(a.color(R.color.surface), 20, a.color(R.color.border))
            setPadding(a.dp(16), a.dp(14), a.dp(16), a.dp(14))
            isClickable = true // taps here never reach the "tap anywhere" handler
            addView(a.textView(a.getString(R.string.vc_approval_title), 16f, R.color.text, bold = true))
            addView(approvalText, matchWrap().apply { topMargin = a.dp(4) })
            val row = horizontal(a)
            row.addView(bigButton(a.getString(R.string.vc_deny), RED) { decide(false) }, LinearLayout.LayoutParams(0, a.dp(64), 1f).apply { marginEnd = a.dp(8) })
            row.addView(bigButton(a.getString(R.string.vc_allow), BLUE) { decide(true) }, LinearLayout.LayoutParams(0, a.dp(64), 1f).apply { marginStart = a.dp(8) })
            addView(row, matchWrap().apply { topMargin = a.dp(12) })
        }
        col.addView(approvalBox, matchWrap().apply { topMargin = a.dp(14) })
        // transcript
        val tr = vertical(a)
        tr.addView(youLabel); tr.addView(youText, matchWrap().apply { bottomMargin = a.dp(10) })
        tr.addView(answerLabel); tr.addView(answerText)
        val sc = ScrollView(a).apply { addView(tr); isFillViewport = false }
        col.addView(sc, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = a.dp(14) })
        stopBtn = bigButton(a.getString(R.string.vc_stop), RED) { dispatch(VEvent.Stop) }
        col.addView(stopBtn, LinearLayout.LayoutParams(-1, a.dp(58)).apply { topMargin = a.dp(10) })
        addView(col, LayoutParams(-1, -1))
        render()
    }

    private fun bigButton(label: String, fill: Int, onClick: () -> Unit) = Button(a).apply {
        text = label; isAllCaps = false; textSize = 18f; setTextColor(Color.WHITE)
        background = a.rounded(fill, 999)
        setOnClickListener { onClick() }
    }

    // ---------------------------------------------------------------- loop

    fun begin() {
        a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        poll()
        dispatch(VEvent.Start)
    }

    private fun dispatch(ev: VEvent) {
        val fx = machine.on(ev)
        fx.forEach { run(it) }
        render()
    }

    private fun run(e: VEffect) {
        when (e) {
            VEffect.StartListening -> startListening()
            VEffect.FinishListening -> {
                val w = pendingWav
                if (w != null) { pendingWav = null; transcribe(w) }
                else { recorder?.finish(); android?.stopListening() }
            }
            VEffect.CancelListening -> { recorder?.cancel(); recorder = null; android?.cancel(); android = null; pendingWav?.delete(); pendingWav = null }
            is VEffect.Send -> {
                errorText = null
                youText.text = e.text; answerText.text = ""
                beforeAnswer = host.voiceLastAnswer(); sentAt = SystemClock.elapsedRealtime(); sawBusy = false; idleSince = 0L
                if (!host.voiceSend(e.text)) dispatch(VEvent.Error(a.getString(R.string.vc_err_busy)))
            }
            is VEffect.Speak -> {
                answerText.text = e.text.take(6000)
                val clean = SpeechClean.forSpeech(e.text, a.getString(R.string.vc_code_phrase))
                say(clean, then = true)
            }
            VEffect.SpeakNoAnswer -> { answerText.text = a.getString(R.string.vc_no_answer); say(a.getString(R.string.vc_no_answer), then = true) }
            VEffect.StopSpeaking -> { speakJob?.cancel(); speakJob = null; speaker.stopNow() }
            VEffect.SpeakApprovalPrompt -> say(a.getString(R.string.vc_approval_spoken), then = false)
            VEffect.Close -> close()
            is VEffect.ShowError -> { errorText = e.message; speakJob?.cancel(); speaker.stopNow() }
        }
    }

    private fun say(text: String, then: Boolean) {
        speakJob?.cancel(); speaker.stopNow()
        if (!live) return
        speakJob = scope.launch {
            speaker.speak(text, tts, lang, s.voiceSpeed)
            if (then && isActive && machine.state == VState.SPEAKING) dispatch(VEvent.SpeakDone)
        }
    }

    private fun startListening() {
        if (!live) return
        when (stt) {
            VoiceFallback.Stt.WHISPER -> {
                val f = File(a.cacheDir, "voicemode-${System.nanoTime()}.wav")
                val r = VadRecorder(f, Vad(silenceMs = s.voiceSilenceMs), onLevel = { lv -> post { level(lv) } }) { res, wav ->
                    post {
                        if (machine.state == VState.STOPPED) { wav?.delete(); return@post }
                        recorder = null
                        when {
                            wav == null && res == Vad.Result.NO_SPEECH && machine.state == VState.LISTENING -> dispatch(VEvent.NoSpeech)
                            wav == null -> if (machine.state == VState.TRANSCRIBING) dispatch(VEvent.Transcript("")) else if (machine.state == VState.LISTENING) dispatch(VEvent.NoSpeech)
                            machine.state == VState.LISTENING -> { pendingWav = wav; dispatch(VEvent.SpeechEnd) }
                            machine.state == VState.TRANSCRIBING -> transcribe(wav)
                            else -> wav.delete()
                        }
                    }
                }
                if (r.start()) recorder = r else dispatch(VEvent.Error(a.getString(R.string.ochat_mic_failed)))
            }
            VoiceFallback.Stt.ANDROID -> {
                val st = AndroidStt(a, lang, onLevel = { level(it) }) { text ->
                    android = null
                    if (machine.state != VState.LISTENING && machine.state != VState.TRANSCRIBING) return@AndroidStt
                    if (text.isNullOrBlank()) {
                        emptyInARow++
                        if (emptyInARow >= 2) { emptyInARow = 0; if (machine.state == VState.LISTENING) dispatch(VEvent.NoSpeech) else dispatch(VEvent.Error(a.getString(R.string.vc_err_stt))) }
                        else dispatch(VEvent.Transcript(""))
                    } else { emptyInARow = 0; dispatch(VEvent.Transcript(text)) }
                }
                if (st.start()) android = st else dispatch(VEvent.Error(a.getString(R.string.vc_err_stt)))
            }
            VoiceFallback.Stt.NONE -> dispatch(VEvent.Error(a.getString(R.string.vc_no_stt)))
        }
    }

    private fun transcribe(wav: File) {
        scope.launch {
            val text = WhisperStt.transcribe(wav, lang)
            if (machine.state != VState.TRANSCRIBING) return@launch
            if (text == null) dispatch(VEvent.Error(a.getString(R.string.vc_err_stt)))
            else {
                if (text.isBlank()) emptyInARow++ else emptyInARow = 0
                if (emptyInARow >= 3) { emptyInARow = 0; dispatch(VEvent.Error(a.getString(R.string.ochat_stt_empty))) }
                else dispatch(VEvent.Transcript(text))
            }
        }
    }

    /** Watches the chat: approvals, the streaming answer and its end (the same signals the chat screen shows). */
    private fun poll() {
        pollJob = scope.launch {
            while (isActive) {
                delay(POLL_MS)
                val st = machine.state
                if (st == VState.STOPPED) break
                val ap = host.voiceApproval()
                if (ap != null && (st != VState.APPROVAL || machine.approvalId != ap.id)) {
                    approvalText.text = ap.description; dispatch(VEvent.ApprovalAsked(ap.id)); continue
                }
                if (ap == null && st == VState.APPROVAL) { machine.approvalId?.let { dispatch(VEvent.ApprovalAnswered(it)) }; continue }
                if (st != VState.THINKING) continue
                val now = SystemClock.elapsedRealtime()
                val ans = host.voiceLastAnswer()
                if (ans != null && ans != beforeAnswer) answerText.text = ans.take(6000)
                if (host.voiceBusy()) { sawBusy = true; idleSince = 0L; continue }
                if (!sawBusy && now - sentAt < NO_START_MS) continue
                if (idleSince == 0L) { idleSince = now; continue }
                if (now - idleSince >= IDLE_DONE_MS) dispatch(VEvent.AnswerDone(ans?.takeIf { it != beforeAnswer }))
            }
        }
    }

    private fun decide(allow: Boolean) {
        val id = machine.approvalId ?: return
        host.voiceDecide(id, allow)
        dispatch(VEvent.ApprovalAnswered(id))
    }

    private fun level(lv: Float) {
        if (machine.state != VState.LISTENING) return
        val sc = 1f + lv * 0.25f
        circle.scaleX = sc; circle.scaleY = sc
    }

    // ---------------------------------------------------------------- drawing

    private fun render() {
        val st = machine.state
        if (st != VState.LISTENING) { circle.scaleX = 1f; circle.scaleY = 1f }
        val (label, hint, icon, colorRes) = when (st) {
            VState.LISTENING -> Quad(R.string.vc_listening, R.string.vc_hint_listening, R.drawable.ic_l_mic, BLUE)
            VState.TRANSCRIBING -> Quad(R.string.vc_transcribing, R.string.vc_hint_wait, R.drawable.ic_l_mic, GREY)
            VState.THINKING -> Quad(R.string.vc_thinking, R.string.vc_hint_wait, R.drawable.ic_l_mic, GREY)
            VState.SPEAKING -> Quad(R.string.vc_speaking, R.string.vc_hint_speaking, R.drawable.ic_l_volume_2, TEAL)
            VState.APPROVAL -> Quad(R.string.vc_approval_state, R.string.vc_hint_approval, R.drawable.ic_l_shield_alert, RED)
            VState.IDLE, VState.STOPPED -> Quad(R.string.vc_idle, R.string.vc_hint_idle, R.drawable.ic_l_mic, GREY)
        }
        stateLabel.text = a.getString(label)
        hintLabel.text = errorText ?: a.getString(hint)
        hintLabel.setTextColor(a.color(if (errorText != null && st == VState.IDLE) R.color.error_text else R.color.muted))
        mic.setImageResource(icon)
        val novaState = novaStateForVoice(st.name)
        if (nova.state != novaState) nova.setState(novaState)
        (circle.background as? GradientDrawable)?.setColor(colorRes)
        approvalBox.visibility = if (st == VState.APPROVAL) View.VISIBLE else View.GONE
        youLabel.visibility = if (youText.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        answerLabel.visibility = if (answerText.text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    private data class Quad(val a: Int, val b: Int, val c: Int, val d: Int)

    /** For the screenshot tests: draw a state with sample texts, without microphone or speech. */
    fun preview(state: VState, you: String, answer: String, approval: String? = null) {
        val m = machine
        when (state) {
            VState.LISTENING -> m.on(VEvent.Start)
            VState.THINKING -> { m.on(VEvent.Start); m.on(VEvent.SpeechEnd); m.on(VEvent.Transcript(you)) }
            VState.SPEAKING -> { m.on(VEvent.Start); m.on(VEvent.SpeechEnd); m.on(VEvent.Transcript(you)); m.on(VEvent.AnswerDone(answer)) }
            VState.APPROVAL -> { m.on(VEvent.Start); m.on(VEvent.SpeechEnd); m.on(VEvent.Transcript(you)); m.on(VEvent.ApprovalAsked("demo")) }
            else -> Unit
        }
        youText.text = you; answerText.text = answer; approvalText.text = approval.orEmpty()
        render()
    }

    fun close() {
        if (machine.state != VState.STOPPED) machine.on(VEvent.Stop)
        recorder?.cancel(); recorder = null; android?.cancel(); android = null; pendingWav?.delete(); pendingWav = null
        speakJob?.cancel(); pollJob?.cancel(); speaker.release(); scope.cancel(); backCb.remove()
        a.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        (parent as? ViewGroup)?.removeView(this)
        if (current === this) current = null
    }

    companion object {
        const val REQ_MIC = 4545
        // fixed colours: white text/icons stay readable in light and dark
        private val BLUE = Color.parseColor("#0E7490")
        private val TEAL = Color.parseColor("#0F766E")
        private val RED = Color.parseColor("#C62828")
        private val GREY = Color.parseColor("#6B7280")
        private const val POLL_MS = 400L
        private const val NO_START_MS = 6000L
        private const val IDLE_DONE_MS = 1200L
        var current: VoiceModeView? = null; private set
        private var pendingHost: VoiceHost? = null

        /** The 🎙 button: checks the speech engines and the microphone permission, then opens the voice screen. */
        fun open(a: Activity, host: VoiceHost) {
            val s = App.hub.settings
            val stt = VoiceFallback.stt(App.server.toolkit.sttReady(), AndroidStt.available(a))
            if (stt == VoiceFallback.Stt.NONE) {
                AlertDialog.Builder(a).setTitle(R.string.vc_title).setMessage(R.string.vc_no_stt)
                    .setPositiveButton(R.string.vc_open_toolkit) { _, _ -> runCatching { a.startActivity(Intent(a, ToolkitActivity::class.java)) } }
                    .setNegativeButton(R.string.cancel, null).show()
                return
            }
            if (a.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { show(a, host); return }
            pendingHost = host
            if (s.voiceMicExplained) { a.requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQ_MIC); return }
            AlertDialog.Builder(a).setTitle(R.string.vc_mic_title).setMessage(R.string.vc_mic_why)
                .setPositiveButton(R.string.vc_mic_continue) { _, _ -> s.voiceMicExplained = true; a.requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQ_MIC) }
                .setNegativeButton(R.string.cancel) { _, _ -> pendingHost = null }.show()
        }

        /** Forwarded from the activity's onRequestPermissionsResult. True when it was ours. */
        fun onPermission(a: Activity, requestCode: Int, grants: IntArray): Boolean {
            if (requestCode != REQ_MIC) return false
            val h = pendingHost; pendingHost = null
            if (grants.firstOrNull() == PackageManager.PERMISSION_GRANTED && h != null) show(a, h)
            else android.widget.Toast.makeText(a, R.string.vc_mic_denied, android.widget.Toast.LENGTH_LONG).show()
            return true
        }

        fun show(a: Activity, host: VoiceHost, live: Boolean = true): VoiceModeView {
            current?.close()
            val v = VoiceModeView(a, host, live)
            (a.window.decorView as ViewGroup).addView(v, ViewGroup.LayoutParams(-1, -1))
            v.requestApplyInsets()
            current = v
            (a as? androidx.activity.ComponentActivity)?.onBackPressedDispatcher?.addCallback(v.backCb)
            if (live) v.begin()
            return v
        }

        /** The chat screen went away (onStop): end the conversation, nothing keeps listening in the background. */
        fun closeFor(a: Activity) { current?.takeIf { it.a === a }?.close() }

        /** Back button: true when the voice screen was open (and is now closed). */
        fun back(a: Activity): Boolean { val c = current?.takeIf { it.a === a } ?: return false; c.dispatch(VEvent.Stop); return true }
    }
}
