package com.ayar.agent.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * Resumable download: bytes go to `<target>.part`; a dropped connection is retried with a Range request
 * (also across app restarts, since the .part file stays). The finished file is size/checksum-verified, then renamed.
 */
class HttpDownloader(private val client: OkHttpClient = defaultClient) {

    suspend fun download(
        url: String,
        target: File,
        expectedSize: Long?,
        checksum: Checksum?,
        onState: (DownloadState) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        if (target.isFile && verifyDownload(target, expectedSize, checksum) == null) {
            onState(DownloadState.Done(target)); return@withContext target
        }
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        var attempt = 0
        var total: Long? = expectedSize
        while (true) {
            coroutineContext.ensureActive()
            onState(DownloadState.Connecting(attempt))
            try {
                val have = if (part.isFile) part.length() else 0L
                val b = Request.Builder().url(url).header("Accept-Encoding", "identity")
                ResumePolicy.rangeHeader(have)?.let { b.header("Range", it) }
                client.newCall(b.build()).execute().use { r ->
                    when (ResumePolicy.onResponse(r.code, r.header("Content-Range"), have, expectedSize)) {
                        ResumePolicy.Action.FAIL -> throw DownloadException(DownloadError.HTTP, "HTTP ${r.code}")
                        ResumePolicy.Action.ALREADY_COMPLETE -> Unit
                        ResumePolicy.Action.RESTART, ResumePolicy.Action.APPEND -> {
                            val append = r.code == 206 && have > 0
                            val start = if (append) have else 0L
                            total = ResumePolicy.totalSize(r.code, r.header("Content-Range"), r.body?.contentLength() ?: -1, start) ?: total
                            val body = r.body ?: throw DownloadException(DownloadError.NETWORK, "empty body")
                            FileOutputStream(part, append).use { out ->
                                val src = body.byteStream()
                                val buf = ByteArray(128 * 1024)
                                var done = start
                                var lastReport = 0L
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val n = src.read(buf)
                                    if (n < 0) break
                                    try {
                                        out.write(buf, 0, n)
                                    } catch (e: IOException) {
                                        throw DownloadException(DownloadError.STORAGE, e.message)
                                    }
                                    done += n
                                    val now = System.currentTimeMillis()
                                    if (now - lastReport > 250) { lastReport = now; onState(DownloadState.Running(done, total)) }
                                }
                                onState(DownloadState.Running(done, total))
                            }
                        }
                    }
                }
                onState(DownloadState.Verifying)
                val err = verifyDownload(part, expectedSize ?: total, checksum)
                if (err != null) {
                    part.delete() // a corrupt file never resumes into a good one
                    throw DownloadException(err, null)
                }
                target.delete()
                if (!part.renameTo(target)) throw DownloadException(DownloadError.STORAGE, "rename")
                onState(DownloadState.Done(target))
                return@withContext target
            } catch (e: CancellationException) {
                throw e
            } catch (e: DownloadException) {
                if (e.reason != DownloadError.NETWORK) throw e
                if (++attempt > ResumePolicy.MAX_RETRIES) throw e
            } catch (e: IOException) {
                if (++attempt > ResumePolicy.MAX_RETRIES) throw DownloadException(DownloadError.NETWORK, e.message)
            }
            delay(ResumePolicy.retryDelayMs(attempt - 1))
        }
        @Suppress("UNREACHABLE_CODE") target
    }

    /** Small GET (metadata JSON). */
    suspend fun fetchText(url: String): String = withContext(Dispatchers.IO) {
        try {
            client.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { r ->
                if (!r.isSuccessful) throw DownloadException(DownloadError.HTTP, "HTTP ${r.code}")
                r.body?.string() ?: ""
            }
        } catch (e: IOException) {
            throw DownloadException(DownloadError.NETWORK, e.message)
        }
    }

    companion object {
        val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .followRedirects(true).followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .build()
        }

        fun withProxy(proxy: java.net.Proxy?): HttpDownloader =
            if (proxy == null) HttpDownloader() else HttpDownloader(defaultClient.newBuilder().proxy(proxy).build())
    }
}
