package com.ayar.agent.runtime

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64

/** Expected checksum of a download: `sha256:<hex>` or an npm/SRI string `sha512-<base64>`. */
sealed class Checksum {
    abstract val algorithm: String
    abstract fun matches(digest: ByteArray): Boolean

    data class Hex(override val algorithm: String, val hex: String) : Checksum() {
        override fun matches(digest: ByteArray) = digest.toHex().equals(hex.trim(), ignoreCase = true)
    }

    data class Sri(override val algorithm: String, val base64: String) : Checksum() {
        override fun matches(digest: ByteArray) = Base64.getEncoder().encodeToString(digest) == base64.trim()
    }

    companion object {
        /** Parses `sha256:abc…`, a bare 64-char hex (SHA-256) or SRI `sha512-…` / `sha256-…`. Null if unknown. */
        fun parse(s: String?): Checksum? {
            val t = s?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            // SRI may list several hashes separated by spaces; take the strongest we know
            val sri = t.split(' ').mapNotNull { p ->
                val i = p.indexOf('-')
                if (i <= 0) null else {
                    val alg = javaAlg(p.substring(0, i)) ?: return@mapNotNull null
                    Sri(alg, p.substring(i + 1))
                }
            }
            sri.maxByOrNull { it.algorithm.filter(Char::isDigit).toIntOrNull() ?: 0 }?.let { return it }
            val colon = t.indexOf(':')
            if (colon > 0) {
                val alg = javaAlg(t.substring(0, colon)) ?: return null
                return Hex(alg, t.substring(colon + 1))
            }
            if (t.length == 64 && t.all { it.isLetterOrDigit() }) return Hex("SHA-256", t)
            return null
        }

        private fun javaAlg(name: String): String? = when (name.lowercase()) {
            "sha256" -> "SHA-256"
            "sha384" -> "SHA-384"
            "sha512" -> "SHA-512"
            "sha1" -> "SHA-1"
            else -> null
        }

        fun digest(file: File, algorithm: String): ByteArray = file.inputStream().use { digest(it, algorithm) }

        fun digest(input: InputStream, algorithm: String): ByteArray {
            val md = MessageDigest.getInstance(algorithm)
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
            return md.digest()
        }
    }
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

/**
 * Pure decisions for a resumable HTTP download into `<target>.part`. The Android/OkHttp side
 * ([HttpDownloader]) asks these functions what to do; the tests drive them directly.
 */
object ResumePolicy {
    /** Range header for a resumed request (null = fresh download). */
    fun rangeHeader(partialBytes: Long): String? = if (partialBytes > 0) "bytes=$partialBytes-" else null

    enum class Action { APPEND, RESTART, ALREADY_COMPLETE, FAIL }

    /**
     * What to do with the response to a (possibly ranged) GET.
     *  - 206 whose Content-Range starts where our partial file ends → append.
     *  - 200 → the server ignored the range: start over (truncate).
     *  - 416 with a partial as big as the expected size → we already have it all (verify).
     *  - 416 otherwise → partial file is bad: restart.
     */
    fun onResponse(code: Int, contentRange: String?, partialBytes: Long, expectedSize: Long?): Action = when {
        code == 206 -> {
            val start = parseRangeStart(contentRange)
            if (partialBytes > 0 && start == partialBytes) Action.APPEND else Action.RESTART
        }
        code == 200 -> Action.RESTART
        code == 416 -> if (expectedSize != null && expectedSize > 0 && partialBytes >= expectedSize) Action.ALREADY_COMPLETE else Action.RESTART
        else -> Action.FAIL
    }

    /** Total size from `Content-Range: bytes 100-999/1000` or from Content-Length (+ resumed bytes). */
    fun totalSize(code: Int, contentRange: String?, contentLength: Long, partialBytes: Long): Long? {
        if (code == 206) {
            val slash = contentRange?.substringAfterLast('/', "")?.trim()
            slash?.toLongOrNull()?.let { return it }
            return if (contentLength >= 0) partialBytes + contentLength else null
        }
        return contentLength.takeIf { it >= 0 }
    }

    fun parseRangeStart(contentRange: String?): Long? {
        val r = contentRange?.trim() ?: return null
        val m = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""").find(r) ?: return null
        return m.groupValues[1].toLongOrNull()
    }

    /** Waits between automatic retries of a dropped download: 2 s, 4 s, 8 s … capped at 30 s. */
    fun retryDelayMs(attempt: Int): Long = (2000L shl (attempt.coerceIn(0, 4))).coerceAtMost(30_000L)

    const val MAX_RETRIES = 6
}

/** Progress / outcome of one download, for the UI. */
sealed class DownloadState {
    object Idle : DownloadState()
    data class Connecting(val attempt: Int) : DownloadState()
    data class Running(val bytes: Long, val total: Long?) : DownloadState() {
        val percent: Int? get() = total?.takeIf { it > 0 }?.let { ((bytes * 100) / it).toInt().coerceIn(0, 100) }
    }
    object Verifying : DownloadState()
    data class Done(val file: File) : DownloadState()
    data class Failed(val reason: DownloadError, val detail: String?) : DownloadState()
}

enum class DownloadError { NETWORK, HTTP, CHECKSUM, SIZE, STORAGE, CANCELLED }

class DownloadException(val reason: DownloadError, detail: String?) : Exception(detail ?: reason.name)

/** Verifies a finished file; returns null when fine, or the error. */
fun verifyDownload(file: File, expectedSize: Long?, checksum: Checksum?): DownloadError? {
    if (!file.isFile) return DownloadError.STORAGE
    if (expectedSize != null && expectedSize > 0 && file.length() != expectedSize) return DownloadError.SIZE
    if (checksum != null && !checksum.matches(Checksum.digest(file, checksum.algorithm))) return DownloadError.CHECKSUM
    return null
}
