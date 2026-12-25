package com.ayar.agent.runtime

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64

class DownloadTest {
    private lateinit var server: MockWebServer
    private lateinit var dir: File
    private val data = ByteArray(300_000) { (it * 31 % 251).toByte() }
    private val sha256 = MessageDigest.getInstance("SHA-256").digest(data).toHex()
    private val sri = "sha512-" + Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-512").digest(data))

    @Before fun setUp() { server = MockWebServer(); dir = Files.createTempDirectory("dl").toFile() }
    @After fun tearDown() { server.shutdown(); dir.deleteRecursively() }

    // ---- checksum parsing ----

    @Test fun parsesChecksums() {
        assertTrue(Checksum.parse("sha256:$sha256") is Checksum.Hex)
        assertEquals("SHA-256", Checksum.parse(sha256)!!.algorithm)
        assertEquals("SHA-512", Checksum.parse(sri)!!.algorithm)
        assertEquals("SHA-512", Checksum.parse("sha1-abc $sri")!!.algorithm) // strongest of several
        assertNull(Checksum.parse(""))
        assertNull(Checksum.parse("md5:abc"))
    }

    @Test fun checksumMatches() {
        val f = File(dir, "x").apply { writeBytes(data) }
        assertNull(verifyDownload(f, data.size.toLong(), Checksum.parse(sha256)))
        assertNull(verifyDownload(f, null, Checksum.parse(sri)))
        assertEquals(DownloadError.CHECKSUM, verifyDownload(f, null, Checksum.parse("0".repeat(64))))
        assertEquals(DownloadError.SIZE, verifyDownload(f, 5, null))
        assertEquals(DownloadError.STORAGE, verifyDownload(File(dir, "missing"), null, null))
    }

    // ---- resume state machine ----

    @Test fun resumeDecisions() {
        assertNull(ResumePolicy.rangeHeader(0))
        assertEquals("bytes=100-", ResumePolicy.rangeHeader(100))
        assertEquals(ResumePolicy.Action.APPEND, ResumePolicy.onResponse(206, "bytes 100-999/1000", 100, 1000))
        assertEquals(ResumePolicy.Action.RESTART, ResumePolicy.onResponse(206, "bytes 0-999/1000", 100, 1000))
        assertEquals(ResumePolicy.Action.RESTART, ResumePolicy.onResponse(200, null, 100, 1000))
        assertEquals(ResumePolicy.Action.ALREADY_COMPLETE, ResumePolicy.onResponse(416, null, 1000, 1000))
        assertEquals(ResumePolicy.Action.RESTART, ResumePolicy.onResponse(416, null, 10, 1000))
        assertEquals(ResumePolicy.Action.FAIL, ResumePolicy.onResponse(404, null, 0, null))
        assertEquals(ResumePolicy.Action.FAIL, ResumePolicy.onResponse(500, null, 10, null))
    }

    @Test fun totalSizeAndRetry() {
        assertEquals(1000L, ResumePolicy.totalSize(206, "bytes 100-999/1000", 900, 100))
        assertEquals(1000L, ResumePolicy.totalSize(206, "bytes 100-999/*", 900, 100))
        assertEquals(500L, ResumePolicy.totalSize(200, null, 500, 0))
        assertNull(ResumePolicy.totalSize(200, null, -1, 0))
        assertEquals(2000L, ResumePolicy.retryDelayMs(0))
        assertEquals(4000L, ResumePolicy.retryDelayMs(1))
        assertEquals(30_000L, ResumePolicy.retryDelayMs(10))
        assertEquals(100L, ResumePolicy.parseRangeStart("bytes 100-200/300"))
        assertNull(ResumePolicy.parseRangeStart("garbage"))
    }

    @Test fun downloadStatePercent() {
        assertEquals(50, DownloadState.Running(50, 100).percent)
        assertNull(DownloadState.Running(50, null).percent)
    }

    // ---- real HTTP (MockWebServer) ----

    private fun serveRanges(ignoreRange: Boolean = false) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                if (range != null && !ignoreRange) {
                    val start = range.removePrefix("bytes=").removeSuffix("-").toInt()
                    return MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes $start-${data.size - 1}/${data.size}")
                        .setBody(Buffer().write(data, start, data.size - start))
                }
                return MockResponse().setResponseCode(200).setBody(Buffer().write(data))
            }
        }
    }

    @Test fun freshDownloadVerifiesAndRenames() = runBlocking {
        serveRanges()
        val target = File(dir, "f.bin")
        val states = ArrayList<DownloadState>()
        HttpDownloader().download(server.url("/f").toString(), target, data.size.toLong(), Checksum.parse(sha256)) { states += it }
        assertArrayEquals(data, target.readBytes())
        assertFalse(File(target.path + ".part").exists())
        assertTrue(states.last() is DownloadState.Done)
        assertTrue(states.any { it is DownloadState.Verifying })
    }

    @Test fun resumesFromPartialFile() = runBlocking {
        serveRanges()
        val target = File(dir, "f.bin")
        File(target.path + ".part").writeBytes(data.copyOf(123_456))
        HttpDownloader().download(server.url("/f").toString(), target, null, Checksum.parse(sri)) { }
        assertArrayEquals(data, target.readBytes())
        assertEquals("bytes=123456-", server.takeRequest().getHeader("Range"))
    }

    @Test fun restartsWhenServerIgnoresRange() = runBlocking {
        serveRanges(ignoreRange = true)
        val target = File(dir, "f.bin")
        File(target.path + ".part").writeBytes(ByteArray(1000) { 7 })
        HttpDownloader().download(server.url("/f").toString(), target, data.size.toLong(), Checksum.parse(sha256)) { }
        assertArrayEquals(data, target.readBytes())
    }

    @Test fun badChecksumDeletesPartAndThrows() = runBlocking {
        serveRanges()
        val target = File(dir, "f.bin")
        try {
            HttpDownloader().download(server.url("/f").toString(), target, null, Checksum.parse("1".repeat(64))) { }
            fail("expected checksum failure")
        } catch (e: DownloadException) {
            assertEquals(DownloadError.CHECKSUM, e.reason)
        }
        assertFalse(target.exists())
        assertFalse(File(target.path + ".part").exists())
    }

    @Test fun http404IsNotRetried() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        try {
            HttpDownloader().download(server.url("/missing").toString(), File(dir, "m"), null, null) { }
            fail()
        } catch (e: DownloadException) {
            assertEquals(DownloadError.HTTP, e.reason)
        }
        assertEquals(1, server.requestCount)
    }

    @Test fun existingGoodFileIsNotDownloadedAgain() = runBlocking {
        val target = File(dir, "f.bin").apply { writeBytes(data) }
        HttpDownloader().download(server.url("/f").toString(), target, data.size.toLong(), Checksum.parse(sha256)) { }
        assertEquals(0, server.requestCount)
    }
}
