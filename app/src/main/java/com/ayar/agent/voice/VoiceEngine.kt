package com.ayar.agent.voice

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.ayar.agent.App
import com.ayar.agent.chat.OfflineImages
import com.ayar.agent.runtime.GuestSetup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import kotlin.coroutines.resume

/**
 * 4.5: the microphone with end-of-speech detection. 16 kHz mono 16-bit WAV (what whisper wants), 30 ms frames through
 * [Vad]; [onLevel] gets 0..1 for the mic circle, [onEnd] the result once (on the recording thread).
 */
class VadRecorder(private val out: File, private val vad: Vad, private val onLevel: (Float) -> Unit, private val onEnd: (Vad.Result, File?) -> Unit) {
    @Volatile private var running = false
    @Volatile private var finishNow = false
    @Volatile private var cancelled = false

    @SuppressLint("MissingPermission") // the screen checks RECORD_AUDIO first
    fun start(): Boolean {
        val rate = OfflineImages.WAV_RATE
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        val r = try { AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 4) }
            catch (_: Exception) { return false }
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return false }
        out.parentFile?.mkdirs()
        val raf = try { RandomAccessFile(out, "rw").apply { setLength(0); write(ByteArray(44)) } } catch (_: Exception) { r.release(); return false }
        try { r.startRecording() } catch (_: Exception) { r.release(); raf.close(); return false }
        running = true
        Thread {
            val frame = ByteArray(rate / 1000 * FRAME_MS * 2)
            var bytes = 0
            var result = Vad.Result.CONTINUE
            try {
                while (running && !finishNow && !cancelled) {
                    var got = 0
                    while (got < frame.size) { val n = r.read(frame, got, frame.size - got); if (n <= 0) break; got += n }
                    if (got <= 0) break
                    raf.write(frame, 0, got); bytes += got
                    val rms = pcmRms(frame, got)
                    onLevel((rms / 4000.0).coerceIn(0.0, 1.0).toFloat())
                    result = vad.feed(rms, FRAME_MS)
                    if (result != Vad.Result.CONTINUE) break
                }
            } catch (e: Exception) {
                com.ayar.agent.crash.CrashReporter.nonFatal("voice capture", e) // stop listening; what was heard so far is still transcribed
            } finally {
                runCatching { r.stop() }; runCatching { r.release() }
                runCatching { raf.seek(0); raf.write(OfflineImages.wavHeader(bytes, rate)) }
                runCatching { raf.close() }
                running = false
            }
            if (cancelled) { out.delete(); return@Thread }
            if (finishNow && result == Vad.Result.CONTINUE) result = if (vad.started || bytes > rate) Vad.Result.END_OF_SPEECH else Vad.Result.NO_SPEECH
            val ok = result == Vad.Result.END_OF_SPEECH || result == Vad.Result.MAX_LENGTH
            onEnd(result, if (ok && bytes > rate / 2) out else { out.delete(); null })
        }.apply { name = "armanx-voice-vad"; start() }
        return true
    }

    /** Tap-to-finish: stop now and hand over what was said. */
    fun finish() { finishNow = true }
    fun cancel() { cancelled = true }

    companion object { const val FRAME_MS = 30 }
}

/** Speech to text: whisper in the built-in Linux (Agent Toolkit), the 2.8 path. Null on failure. */
object WhisperStt {
    suspend fun transcribe(wav: File, lang: String): String? {
        val guest = "/tmp/armanx-voicemode-${System.nanoTime()}.wav"
        val host = App.server.runtime.guest(guest)
        return try {
            withContext(Dispatchers.IO) { host.parentFile?.mkdirs(); wav.copyTo(host, overwrite = true) }
            App.server.toolkit.runTool("armanx-stt ${GuestSetup.q(guest)} $lang")?.let { OfflineImages.cleanTranscript(it) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null } finally {
            withContext(Dispatchers.IO) { host.delete(); wav.delete() } // nothing of the voice is kept (private mode or not)
        }
    }
}

/** Android's SpeechRecognizer (when whisper is not installed). Must be used on the main thread. */
class AndroidStt(private val ctx: Context, private val lang: String, private val onLevel: (Float) -> Unit, private val onEnd: (String?) -> Unit) {
    private var sr: SpeechRecognizer? = null
    private var done = false

    fun start(): Boolean = try {
        val r = SpeechRecognizer.createSpeechRecognizer(ctx)
        sr = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) { onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onError(error: Int) { finish(null) }
            override fun onResults(results: Bundle?) { finish(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()) }
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val tag = if (lang == "en") "en-US" else "fa-IR"
        r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag).putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, tag)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1))
        true
    } catch (_: Exception) { release(); false }

    private fun finish(text: String?) { if (done) return; done = true; release(); onEnd(text) }
    fun stopListening() { runCatching { sr?.stopListening() } }
    fun cancel() { done = true; release() }
    private fun release() { runCatching { sr?.destroy() }; sr = null }

    companion object { fun available(ctx: Context) = runCatching { SpeechRecognizer.isRecognitionAvailable(ctx) }.getOrDefault(false) }
}

/**
 * Text to speech for the voice loop: piper (built-in Persian voice; an English piper voice when one was added to the
 * voices folder) or Android's TextToSpeech. Speaks in sentence chunks, synthesising the next one while the current one
 * plays; [stop] cuts it at once (tap to interrupt).
 */
class VoiceSpeaker(private val ctx: Context) {
    @Volatile private var player: MediaPlayer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady: Boolean? = null

    /** Speaks [text]; returns when done, false on failure (the caller may fall back). Cancel the coroutine to stop. */
    suspend fun speak(text: String, engine: VoiceFallback.Tts, lang: String, speed: Float): Boolean {
        if (engine == VoiceFallback.Tts.ANDROID) return android(text, lang, speed)
        val voice = if (engine == VoiceFallback.Tts.PIPER_EN) englishVoice() ?: return android(text, lang, speed) else FA_VOICE
        return piper(text, voice, speed) || android(text, lang, speed)
    }

    private suspend fun piper(text: String, voice: String, speed: Float): Boolean = coroutineScope {
        val parts = SpeechClean.chunks(text)
        if (parts.isEmpty()) return@coroutineScope true
        var next: Deferred<File?> = async(Dispatchers.IO) { synth(parts[0], voice, speed) }
        for (i in parts.indices) {
            val wav = next.await() ?: return@coroutineScope false
            if (i + 1 < parts.size) { val p = parts[i + 1]; next = async(Dispatchers.IO) { synth(p, voice, speed) } }
            val ok = try { play(wav) } finally { wav.delete() }
            if (!ok) return@coroutineScope false
        }
        true
    }

    private suspend fun synth(text: String, voice: String, speed: Float): File? {
        val guest = "/tmp/armanx-voicemode-${System.nanoTime()}.wav"
        val f = App.server.runtime.guest(guest)
        val scale = String.format(Locale.US, "%.2f", VoiceFallback.lengthScale(speed))
        val cmd = "printf '%s\\n' ${GuestSetup.q(text)} | LD_LIBRARY_PATH=$PIPER $PIPER/piper --model ${GuestSetup.q(voice)} " +
            "--espeak_data $PIPER/espeak-ng-data --length_scale $scale --output_file ${GuestSetup.q(guest)} >/dev/null 2>&1"
        val ok = runCatching { App.server.toolkit.runTool(cmd) != null }.getOrDefault(false)
        return if (ok && f.isFile && f.length() > 44) f else { f.delete(); null }
    }

    private suspend fun play(f: File): Boolean = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val mp = MediaPlayer()
            player = mp
            cont.invokeOnCancellation { runCatching { mp.stop() }; runCatching { mp.release() }; player = null }
            runCatching {
                mp.setDataSource(f.path)
                mp.setOnCompletionListener { it.release(); player = null; if (cont.isActive) cont.resume(true) }
                mp.setOnErrorListener { p, _, _ -> p.release(); player = null; if (cont.isActive) cont.resume(false); true }
                mp.prepare(); mp.start()
            }.onFailure { runCatching { mp.release() }; player = null; if (cont.isActive) cont.resume(false) }
        }
    }

    private suspend fun android(text: String, lang: String, speed: Float): Boolean = withContext(Dispatchers.Main) {
        val t = ensureTts() ?: return@withContext false
        val r = t.setLanguage(if (lang == "en") Locale.US else Locale("fa", "IR"))
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            if (lang == "fa") return@withContext false
        }
        t.setSpeechRate(speed)
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { runCatching { t.stop() } }
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) { if (id == "armanx-last" && cont.isActive) cont.resume(true) }
                @Deprecated("Deprecated in Java") override fun onError(id: String?) { if (cont.isActive) cont.resume(false) }
            })
            val parts = SpeechClean.chunks(text, TextToSpeech.getMaxSpeechInputLength().coerceAtMost(800))
            if (parts.isEmpty()) { cont.resume(true); return@suspendCancellableCoroutine }
            parts.forEachIndexed { i, p ->
                t.speak(p, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, if (i == parts.lastIndex) "armanx-last" else "armanx-$i")
            }
        }
    }

    private suspend fun ensureTts(): TextToSpeech? {
        tts?.let { if (ttsReady == true) return it }
        if (ttsReady == false) return null
        val ok = suspendCancellableCoroutine<Boolean> { cont ->
            var engine: TextToSpeech? = null
            engine = TextToSpeech(ctx) { st -> if (cont.isActive) cont.resume(st == TextToSpeech.SUCCESS) }
            tts = engine
        }
        ttsReady = ok
        return if (ok) tts else null
    }

    fun stopNow() {
        runCatching { player?.stop() }; runCatching { player?.release() }; player = null
        runCatching { tts?.stop() }
    }

    fun release() { stopNow(); runCatching { tts?.shutdown() }; tts = null; ttsReady = null }

    private fun englishVoice(): String? = runCatching {
        App.server.runtime.guest(VOICES).listFiles()?.filter { it.name.startsWith("en_") && it.name.endsWith(".onnx") }
            ?.minByOrNull { it.name }?.let { "$VOICES/${it.name}" }
    }.getOrNull()

    companion object {
        private const val PIPER = "/opt/armanx-toolkit/piper"
        private const val VOICES = "/opt/armanx-toolkit/voices"
        private const val FA_VOICE = "$VOICES/fa_IR-gyro-medium.onnx"

        fun piperReady(): Boolean = runCatching { App.server.toolkit.installed(com.ayar.agent.runtime.Toolkit.TTS) }.getOrDefault(false)
        fun englishVoiceInstalled(): Boolean = runCatching {
            App.server.runtime.guest(VOICES).listFiles()?.any { it.name.startsWith("en_") && it.name.endsWith(".onnx") } == true
        }.getOrDefault(false)
    }
}


/**
 * Inline speech-to-text for dictation. Prefer Android's on-device recognizer when available, otherwise use the
 * configured system recognizer with offline processing requested. No WAV files, Linux copies or model startup.
 * All methods and callbacks run on the main thread, as required by SpeechRecognizer.
 */
class InlineSpeechInput(
    context: Context,
    private val languageTag: String,
    private val onResult: (String?) -> Unit,
    private val onError: (Int) -> Unit,
) {
    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var finished = false
    private var usingOnDevice = false
    private var triedSystemFallback = false

    fun start(): Boolean {
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) return false
        val onDeviceAvailable = android.os.Build.VERSION.SDK_INT >= 31 &&
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext) }.getOrDefault(false)
        if (onDeviceAvailable && startRecognizer(onDevice = true)) return true
        return startRecognizer(onDevice = false)
    }

    private fun startRecognizer(onDevice: Boolean): Boolean {
        return try {
            release()
            val r = if (onDevice && android.os.Build.VERSION.SDK_INT >= 31) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
            } else {
                SpeechRecognizer.createSpeechRecognizer(appContext)
            }
            recognizer = r
            usingOnDevice = onDevice
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onError(error: Int) {
                    // An installed on-device recognizer may still lack this language's model.
                    // Retry once through Android's configured system service, which may use network.
                    if (usingOnDevice && !triedSystemFallback && !finished) {
                        triedSystemFallback = true
                        if (!startRecognizer(onDevice = false)) finishError(error)
                    } else finishError(error)
                }
                override fun onResults(results: Bundle?) {
                    finish(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull())
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            // Do not force offline mode: the system recognizer may need its network-backed language service.
            r.startListening(intent)
            true
        } catch (_: Exception) {
            release()
            false
        }
    }

    /** Ask the recognizer to finalize the current utterance; its result callback inserts the text. */
    fun stop() { runCatching { recognizer?.stopListening() }.onFailure { finishError(SpeechRecognizer.ERROR_CLIENT) } }

    fun cancel() { finished = true; release() }

    private fun finish(text: String?) {
        if (finished) return
        finished = true; release(); onResult(text)
    }

    private fun finishError(code: Int) {
        if (finished) return
        finished = true; release(); onError(code)
    }

    private fun release() { runCatching { recognizer?.destroy() }; recognizer = null }
}
