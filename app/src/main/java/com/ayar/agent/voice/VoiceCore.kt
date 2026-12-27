package com.ayar.agent.voice

import kotlin.math.max
import kotlin.math.sqrt

/**
 * 4.5 hands-free voice conversation: the pure parts (no Android), unit tested in VoiceCoreTest.
 *  - [Vad]: energy-based end-of-speech detection (silence after speech ≈ 1.2 s).
 *  - [SpeechClean]: an answer made speakable (markdown stripped, code blocks replaced by a short phrase, tool lines skipped).
 *  - [VoiceMachine]: listening → thinking → speaking → listening, with tap-to-finish, tap-to-interrupt, stop and approval pause.
 *  - [VoiceFallback]: which speech-to-text / text-to-speech engine to use.
 */

/** Root-mean-square level of 16-bit little-endian PCM [buf] (first [n] bytes). */
fun pcmRms(buf: ByteArray, n: Int): Double {
    var sum = 0.0; var count = 0
    var i = 0
    while (i + 1 < n) {
        val s = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xff)).toShort().toDouble()
        sum += s * s; count++; i += 2
    }
    return if (count == 0) 0.0 else sqrt(sum / count)
}

/**
 * Energy-based voice activity detection. Feed one frame at a time (its RMS and length). The first [calibrateMs] learn the
 * room's noise; speech is a frame louder than max([floor], noise × [factor]); after at least [minSpeechMs] of speech,
 * [silenceMs] of quiet ends the utterance. Nothing said for [noSpeechMs] → [Result.NO_SPEECH]; [maxMs] caps a turn.
 */
class Vad(
    val silenceMs: Int = DEFAULT_SILENCE_MS,
    val minSpeechMs: Int = 250,
    val noSpeechMs: Int = 10_000,
    val maxMs: Int = 60_000,
    val floor: Double = 350.0,
    val factor: Double = 3.0,
    val calibrateMs: Int = 300,
) {
    enum class Result { CONTINUE, END_OF_SPEECH, NO_SPEECH, MAX_LENGTH }

    var noise = 0.0; private set
    var speechMs = 0; private set
    var elapsedMs = 0; private set
    private var quietMs = 0
    private var calibSum = 0.0; private var calibFrames = 0
    val started: Boolean get() = speechMs >= minSpeechMs

    fun threshold(): Double = max(floor, noise * factor)

    fun feed(rms: Double, frameMs: Int): Result {
        elapsedMs += frameMs
        if (elapsedMs <= calibrateMs) {
            calibSum += rms; calibFrames++; noise = calibSum / calibFrames
            return Result.CONTINUE
        }
        val loud = rms >= threshold()
        if (loud) { speechMs += frameMs; quietMs = 0 }
        else {
            if (!started) noise = noise * 0.95 + rms * 0.05 // the room gets quieter/louder before the user speaks
            quietMs += frameMs
        }
        return when {
            started && quietMs >= silenceMs -> Result.END_OF_SPEECH
            elapsedMs >= maxMs -> if (started) Result.MAX_LENGTH else Result.NO_SPEECH
            !started && elapsedMs >= noSpeechMs -> Result.NO_SPEECH
            else -> Result.CONTINUE
        }
    }

    companion object {
        const val DEFAULT_SILENCE_MS = 1200
        val SILENCE_CHOICES = listOf(800, 1200, 2000)
    }
}

object SpeechClean {
    const val MAX_CHARS = 1800

    /**
     * The answer as it should be heard: fenced code → [codePhrase], inline code → its text, links → their text, bare
     * URLs, images, html tags, table pipes, headings/bullets/emphasis marks removed, tool/status lines («🔧 …», «⚙ …»)
     * skipped. Longer than [max] → cut at a sentence end.
     */
    fun forSpeech(text: String, codePhrase: String, max: Int = MAX_CHARS): String {
        var t = text.replace("\r", "")
        t = Regex("```[\\s\\S]*?(```|$)").replace(t) { "\n$codePhrase\n" }
        t = Regex("<think>[\\s\\S]*?(</think>|$)").replace(t, " ")
        t = Regex("!\\[[^\\]]*]\\([^)]*\\)").replace(t, " ")
        t = Regex("\\[([^\\]]+)]\\([^)]*\\)").replace(t) { it.groupValues[1] }
        t = Regex("`([^`]*)`").replace(t) { it.groupValues[1] }
        t = Regex("https?://\\S+").replace(t, " ")
        t = Regex("<[^>\\n]{1,40}>").replace(t, " ")
        val lines = t.lines().mapNotNull { raw ->
            var l = raw.trim()
            if (l.isEmpty()) return@mapNotNull null
            if (Regex("^[|:\\-\\s]+$").matches(l)) return@mapNotNull null // table rule
            if (TOOL_LINE.containsMatchIn(l)) return@mapNotNull null
            l = l.replace(Regex("^#{1,6}\\s*"), "").replace(Regex("^>\\s*"), "")
                .replace(Regex("^([-*+•]|\\d+[.)])\\s+"), "")
            if (l.startsWith("|")) l = l.split("|").map { it.trim() }.filter { it.isNotEmpty() }.joinToString("، ")
            l = l.replace("|", "، ").replace(Regex("(\\*\\*|__|~~|\\*|(?<![\\p{L}\\d])_|_(?![\\p{L}\\d]))"), "")
            l = l.trim(' ', '،', ',').trim()
            l.ifEmpty { null }
        }
        val joined = lines.joinToString("\n").replace(Regex("[ \\t]+"), " ").trim()
        // collapse repeated code phrases (several blocks in a row)
        val dedup = joined.replace(Regex(Regex.escape(codePhrase) + "(\\s*" + Regex.escape(codePhrase) + ")+"), codePhrase).trim()
        return cut(dedup, max)
    }

    private val TOOL_LINE = Regex("^(🔧|⚙|🛠|✅ ?tool|▶ ?tool|\\[tool|tool:|→ ?tool)", RegexOption.IGNORE_CASE)
    private val SENTENCE_END = Regex("[.!?؟;؛\\n]")

    fun cut(t: String, max: Int): String {
        if (t.length <= max) return t
        val head = t.substring(0, max)
        val end = SENTENCE_END.findAll(head).lastOrNull()?.range?.last
        return (if (end != null && end > max / 2) head.substring(0, end + 1) else head.substringBeforeLast(' ')).trim()
    }

    /** Pieces of about [size] characters at sentence ends, so speech starts quickly and can be streamed. */
    fun chunks(t: String, size: Int = 220): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (part in t.split(Regex("(?<=[.!?؟;؛\\n])"))) {
            val p = part.trim()
            if (p.isEmpty()) continue
            if (sb.isNotEmpty() && sb.length + p.length + 1 > size) { out += sb.toString(); sb.clear() }
            if (p.length > size) {
                var rest = p
                while (rest.length > size) {
                    val cutAt = rest.lastIndexOf(' ', size).takeIf { it > size / 3 } ?: size
                    out += rest.substring(0, cutAt).trim(); rest = rest.substring(cutAt).trim()
                }
                if (rest.isNotEmpty()) { if (sb.isNotEmpty()) sb.append(' '); sb.append(rest) }
            } else { if (sb.isNotEmpty()) sb.append(' '); sb.append(p) }
        }
        if (sb.isNotEmpty()) out += sb.toString()
        return out
    }
}

enum class VState { IDLE, LISTENING, TRANSCRIBING, THINKING, SPEAKING, APPROVAL, STOPPED }

sealed class VEvent {
    object Start : VEvent()
    /** The VAD heard the end of an utterance (or Android's recognizer finished listening). */
    object SpeechEnd : VEvent()
    object NoSpeech : VEvent()
    data class Transcript(val text: String) : VEvent()
    data class AnswerDone(val text: String?) : VEvent()
    object SpeakDone : VEvent()
    /** A tap on the screen (the mic circle or anywhere). */
    object Tap : VEvent()
    data class ApprovalAsked(val id: String) : VEvent()
    data class ApprovalAnswered(val id: String) : VEvent()
    object Stop : VEvent()
    data class Error(val message: String) : VEvent()
}

sealed class VEffect {
    object StartListening : VEffect()
    object FinishListening : VEffect()
    object CancelListening : VEffect()
    data class Send(val text: String) : VEffect()
    data class Speak(val text: String) : VEffect()
    object StopSpeaking : VEffect()
    object SpeakApprovalPrompt : VEffect()
    object SpeakNoAnswer : VEffect()
    object Close : VEffect()
    data class ShowError(val message: String) : VEffect()
}

/**
 * The voice loop. [on] takes an event and returns the effects the screen must carry out. Approvals pause the loop
 * (never answered by voice mode itself); after the user's Allow/Deny the loop goes back to waiting for the answer.
 */
class VoiceMachine(var autoListen: Boolean = true) {
    var state = VState.IDLE; private set
    var lastTranscript = ""; private set
    private var beforeApproval = VState.THINKING
    var approvalId: String? = null; private set

    fun on(ev: VEvent): List<VEffect> {
        if (state == VState.STOPPED && ev !is VEvent.Start) return emptyList()
        if (ev is VEvent.Stop) {
            val fx = buildList {
                if (state == VState.LISTENING) add(VEffect.CancelListening)
                if (state == VState.SPEAKING || state == VState.APPROVAL) add(VEffect.StopSpeaking)
                add(VEffect.Close)
            }
            state = VState.STOPPED; approvalId = null
            return fx
        }
        if (ev is VEvent.ApprovalAsked) {
            if (state == VState.APPROVAL && approvalId == ev.id) return emptyList()
            val fx = buildList {
                if (state == VState.LISTENING) add(VEffect.CancelListening)
                if (state == VState.SPEAKING) add(VEffect.StopSpeaking)
                add(VEffect.SpeakApprovalPrompt)
            }
            if (state != VState.APPROVAL) beforeApproval = if (state == VState.SPEAKING || state == VState.LISTENING) VState.THINKING else state
            state = VState.APPROVAL; approvalId = ev.id
            return fx
        }
        if (ev is VEvent.Error) { state = VState.IDLE; return listOf(VEffect.ShowError(ev.message)) }
        return when (state) {
            VState.IDLE, VState.STOPPED -> when (ev) {
                VEvent.Start, VEvent.Tap -> listen()
                else -> emptyList()
            }
            VState.LISTENING -> when (ev) {
                VEvent.SpeechEnd, VEvent.Tap -> { state = VState.TRANSCRIBING; listOf(VEffect.FinishListening) }
                VEvent.NoSpeech -> { state = VState.IDLE; listOf(VEffect.CancelListening) }
                is VEvent.Transcript -> transcript(ev.text) // Android's recognizer gives the text directly
                else -> emptyList()
            }
            VState.TRANSCRIBING -> when (ev) {
                is VEvent.Transcript -> transcript(ev.text)
                else -> emptyList()
            }
            VState.THINKING -> when (ev) {
                is VEvent.AnswerDone -> {
                    val t = ev.text?.trim().orEmpty()
                    if (t.isEmpty()) { state = VState.SPEAKING; listOf(VEffect.SpeakNoAnswer) }
                    else { state = VState.SPEAKING; listOf(VEffect.Speak(t)) }
                }
                else -> emptyList()
            }
            VState.SPEAKING -> when (ev) {
                VEvent.SpeakDone -> if (autoListen) listen() else { state = VState.IDLE; emptyList() }
                VEvent.Tap -> listOf(VEffect.StopSpeaking) + listen() // barge-in by tap
                else -> emptyList()
            }
            VState.APPROVAL -> when (ev) {
                is VEvent.ApprovalAnswered -> {
                    if (ev.id != approvalId) emptyList()
                    else { approvalId = null; state = beforeApproval; if (state == VState.THINKING) listOf(VEffect.StopSpeaking) else emptyList() }
                }
                else -> emptyList() // a tap never answers an approval
            }
        }
    }

    private fun listen(): List<VEffect> { state = VState.LISTENING; return listOf(VEffect.StartListening) }

    private fun transcript(text: String): List<VEffect> {
        val t = text.trim()
        if (t.isEmpty()) return listen() // heard nothing useful: listen again
        lastTranscript = t
        state = VState.THINKING
        return listOf(VEffect.Send(t))
    }
}

object VoiceFallback {
    enum class Stt { WHISPER, ANDROID, NONE }
    enum class Tts { PIPER, PIPER_EN, ANDROID }

    fun stt(whisperReady: Boolean, androidRecognizer: Boolean): Stt = when {
        whisperReady -> Stt.WHISPER
        androidRecognizer -> Stt.ANDROID
        else -> Stt.NONE
    }

    /** [pref]: "auto" (piper when it has a voice for [lang]) or "phone" (always Android's TextToSpeech). */
    fun tts(pref: String, lang: String, piperReady: Boolean, englishVoice: Boolean): Tts = when {
        pref == PREF_PHONE || !piperReady -> Tts.ANDROID
        lang == "fa" -> Tts.PIPER
        englishVoice -> Tts.PIPER_EN
        else -> Tts.ANDROID
    }

    const val PREF_AUTO = "auto"
    const val PREF_PHONE = "phone"
    val SPEEDS = listOf(0.85f, 1.0f, 1.2f)

    /** piper's --length_scale for a speed (1.2× faster = shorter phonemes). */
    fun lengthScale(speed: Float): Float = (1f / speed.coerceIn(0.5f, 2f))
}
