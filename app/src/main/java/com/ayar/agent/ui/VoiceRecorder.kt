package com.ayar.agent.ui

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.ayar.agent.chat.OfflineImages
import java.io.File
import java.io.RandomAccessFile

/**
 * 2.8: a voice note for whisper: 16 kHz mono 16-bit PCM straight from the microphone into a WAV file (whisper reads it
 * without ffmpeg). At most [MAX_SECONDS]; the header is written at the end when the length is known.
 */
class VoiceRecorder(private val out: File) {
    @Volatile var recording = false
        private set
    private var rec: AudioRecord? = null
    private var thread: Thread? = null
    private var bytes = 0

    @SuppressLint("MissingPermission") // the caller checks RECORD_AUDIO first
    fun start(): Boolean {
        val rate = OfflineImages.WAV_RATE
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        val r = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 4)
        } catch (_: Exception) { return false }
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return false }
        out.parentFile?.mkdirs()
        // 3.0.1: an IOException here (full storage) was uncaught on the main thread and leaked the microphone
        val raf = try { RandomAccessFile(out, "rw").apply { setLength(0); write(ByteArray(44)) } } catch (_: Exception) { r.release(); return false }
        try { r.startRecording() } catch (_: Exception) { r.release(); raf.close(); return false }
        rec = r; recording = true; bytes = 0
        val limit = MAX_SECONDS * rate * 2
        thread = Thread {
            val buf = ByteArray(min)
            try {
                while (recording && bytes < limit) {
                    val n = r.read(buf, 0, buf.size)
                    if (n > 0) { raf.write(buf, 0, n); bytes += n }
                }
            } catch (e: Exception) {
                com.ayar.agent.crash.CrashReporter.nonFatal("voice recorder", e) // the part recorded so far is kept and finished below
            } finally {
                runCatching { raf.seek(0); raf.write(OfflineImages.wavHeader(bytes, rate)) }
                runCatching { raf.close() }
            }
        }.apply { name = "armanx-voice"; start() }
        return true
    }

    /** Stops and returns the WAV, or null when nothing (or under half a second) was recorded. */
    fun stop(): File? {
        recording = false
        runCatching { rec?.stop() }
        runCatching { thread?.join(2000) }
        runCatching { rec?.release() }
        rec = null
        return if (bytes >= OfflineImages.WAV_RATE) out else { out.delete(); null }
    }

    companion object {
        const val MAX_SECONDS = 120
    }
}
