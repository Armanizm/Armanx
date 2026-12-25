package com.ayar.agent.chat

import java.io.File
import java.util.Base64
import java.util.UUID

/**
 * 2.8: pictures in the offline chat. The pure parts (sizes, data URLs, the storage cap, WAV header for voice notes)
 * are here and unit-tested; decoding/encoding bitmaps happens in the activity with Android's BitmapFactory.
 *
 * Every picked picture is downscaled once (longest side [MAX_SIDE] px, JPEG [JPEG_QUALITY]) and copied into the app's
 * private storage (`files/offline_chat_images/<chat id>/<name>.jpg`), so a saved chat keeps its pictures even when
 * the original is deleted or was a temporary content:// grant. The whole folder is capped at [STORE_CAP_BYTES]: the
 * oldest pictures go first (their messages then show «عکس پاک شده» and send a short note instead).
 */
object OfflineImages {
    const val MAX_SIDE = 1024
    const val JPEG_QUALITY = 85
    const val THUMB_SIDE = 160
    const val DIR = "offline_chat_images"
    const val STORE_CAP_BYTES = 200L * 1024 * 1024
    /** Largest picture file read at all (a 200 MP photo would not fit in memory anyway). */
    const val MAX_SOURCE_BYTES = 40L * 1024 * 1024

    /** Target size keeping the aspect ratio: longest side at most [max]; small pictures are left alone. */
    fun fitWithin(w: Int, h: Int, max: Int = MAX_SIDE): Pair<Int, Int> {
        if (w <= 0 || h <= 0) return 0 to 0
        val longest = maxOf(w, h)
        if (longest <= max) return w to h
        val scale = max.toDouble() / longest
        return maxOf(1, Math.round(w * scale).toInt()) to maxOf(1, Math.round(h * scale).toInt())
    }

    /**
     * BitmapFactory's `inSampleSize` (a power of two) so the decoded picture is still at least [max] on its longest
     * side (then scaled down exactly): saves memory with 50 MP camera photos.
     */
    fun sampleSize(w: Int, h: Int, max: Int = MAX_SIDE): Int {
        var s = 1
        val longest = maxOf(w, h)
        while (longest / (s * 2) >= max) s *= 2
        return s
    }

    /** EXIF orientation (1, 3, 6, 8; mirrored ones treated as their rotation) to clockwise degrees. */
    fun exifDegrees(orientation: Int): Int = when (orientation) {
        3, 4 -> 180
        6, 5 -> 90
        8, 7 -> 270
        else -> 0
    }

    fun dataUrl(jpeg: ByteArray, mime: String = "image/jpeg"): String =
        "data:$mime;base64," + Base64.getEncoder().encodeToString(jpeg)

    /** A fresh file name for a stored picture. */
    fun newName(): String = UUID.randomUUID().toString().replace("-", "").take(20) + ".jpg"

    /** `<chat id>/<name>.jpg`, refusing anything that could leave the folder. */
    fun relPath(chatId: String, name: String): String? {
        val ok = { s: String -> s.isNotEmpty() && s.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' } && !s.startsWith(".") }
        return if (ok(chatId) && ok(name)) "$chatId/$name" else null
    }

    fun file(root: File, rel: String): File? {
        val parts = rel.split('/')
        if (parts.size != 2) return null
        return relPath(parts[0], parts[1])?.let { File(File(root, DIR), it) }
    }

    /** A stored picture: path relative to the images folder, size and last change. */
    data class Stored(val rel: String, val size: Long, val modified: Long)

    /**
     * Which stored pictures to delete so the folder fits in [cap] after adding [incoming] bytes: oldest first, never
     * one of [protect] (the pictures of the message being sent).
     */
    fun pruneOrder(stored: List<Stored>, incoming: Long, cap: Long = STORE_CAP_BYTES, protect: Set<String> = emptySet()): List<String> {
        var total = stored.sumOf { it.size } + incoming
        if (total <= cap) return emptyList()
        val out = ArrayList<String>()
        for (s in stored.sortedBy { it.modified }) {
            if (total <= cap) break
            if (s.rel in protect) continue
            out += s.rel; total -= s.size
        }
        return out
    }

    // ---- 2.8 voice notes (whisper wants 16 kHz mono 16-bit PCM WAV) ----

    const val WAV_RATE = 16_000

    /** The 44-byte RIFF/WAVE header for [dataBytes] of 16-bit mono PCM at [rate] Hz. */
    fun wavHeader(dataBytes: Int, rate: Int = WAV_RATE): ByteArray {
        val b = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray(Charsets.US_ASCII)); b.putInt(36 + dataBytes); b.put("WAVE".toByteArray(Charsets.US_ASCII))
        b.put("fmt ".toByteArray(Charsets.US_ASCII)); b.putInt(16); b.putShort(1); b.putShort(1)
        b.putInt(rate); b.putInt(rate * 2); b.putShort(2); b.putShort(16)
        b.put("data".toByteArray(Charsets.US_ASCII)); b.putInt(dataBytes)
        return b.array()
    }

    /** Whisper's text with its noise removed: «[BLANK_AUDIO]», «(music)», timestamps, extra spaces. */
    fun cleanTranscript(raw: String): String = raw.lineSequence()
        .map { it.replace(Regex("""\[[^\]]*]|\([^)]*\)"""), " ").trim() }
        .filter { it.isNotEmpty() && !it.startsWith("whisper_") && !it.startsWith("read_audio_data") && !it.startsWith("main:") }
        .joinToString(" ").replace(Regex("\\s+"), " ").trim()
}
