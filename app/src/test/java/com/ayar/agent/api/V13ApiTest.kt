package com.ayar.agent.api

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 1.3 request shapes: attachments, redo after undo, fork, share, staged-revert history. */
class V13ApiTest {
    private lateinit var server: MockWebServer
    private val requests = ArrayList<RecordedRequest>()
    private val img = FileAttachment("shot.png", "image/png", "data:image/png;base64,iVBO", 4)

    @Before fun setUp() { server = MockWebServer() }
    @After fun tearDown() { server.shutdown() }

    private fun assertJson(expected: String, actual: String) =
        assertTrue("expected $expected but was $actual", jsonSimilar(JSONObject(expected), JSONObject(actual)))

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private fun serve(routes: (RecordedRequest) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(requests) { requests.add(request) }
                return routes(request)
            }
        }
        server.start()
    }

    private fun nonGet() = synchronized(requests) { requests.filter { it.method != "GET" } }

    @Test fun prompt_bodies_with_files() {
        assertJson("""{"text":"ببین","files":[{"uri":"data:image/png;base64,iVBO","name":"shot.png"}]}""", V2Client.promptBody("ببین", listOf(img)).toString())
        assertJson("""{"text":"x"}""", V2Client.promptBody("x", emptyList()).toString())
        val parts = V1Client.promptParts("", listOf(img))
        assertEquals(1, parts.length())
        assertJson("""{"type":"file","mime":"image/png","filename":"shot.png","url":"data:image/png;base64,iVBO"}""", parts.getJSONObject(0).toString())
        assertEquals("text", V1Client.promptParts("hi", listOf(img)).getJSONObject(0).getString("type"))
        assertEquals(1, V1Client.promptParts("", emptyList()).length()) // an empty text part, never an empty list
    }

    @Test fun v2_undo_is_staged_redo_clears_and_next_prompt_commits() = runBlocking {
        serve { r ->
            when (r.requestUrl!!.encodedPath) {
                "/api/info" -> json("""{"version":"2.0.0","pid":1,"urls":[],"paths":{"tmp":"/tmp"}}""")
                else -> MockResponse().setResponseCode(204)
            }
        }
        val api = Detector.detect(ConnectionConfig(server.hostName, server.port, "pw"))
        api.revert("ses_1", "msg_5")
        api.unrevert("ses_1")
        api.prompt("ses_1", "again", null, null, listOf(img))   // nothing staged any more: no commit
        api.revert("ses_1", "msg_6")
        api.prompt("ses_1", "new", null, null)                  // staged undo becomes permanent first
        val calls = nonGet().map { it.method + " " + it.requestUrl!!.encodedPath }
        assertEquals(listOf(
            "POST /api/session/ses_1/revert/stage", "DELETE /api/session/ses_1/revert", "POST /api/session/ses_1/agent", "POST /api/session/ses_1/prompt",
            "POST /api/session/ses_1/revert/stage", "POST /api/session/ses_1/revert/commit", "POST /api/session/ses_1/agent", "POST /api/session/ses_1/prompt",
        ), calls)
        assertJson("""{"messageID":"msg_5","files":true}""", nonGet()[0].body.readUtf8())
        assertTrue(nonGet()[3].body.readUtf8().contains("\"files\""))
    }

    @Test fun v2_history_hides_staged_revert_and_fork() = runBlocking {
        serve { r ->
            when (r.requestUrl!!.encodedPath) {
                "/api/info" -> json("""{"version":"2.0.0","pid":1,"urls":[],"paths":{"tmp":"/tmp"}}""")
                "/api/session/ses_1" -> json("""{"data":{"id":"ses_1","revert":{"messageID":"msg_2"}}}""")
                "/api/session/ses_1/message" -> json("""{"data":[
                    {"id":"msg_3","type":"assistant","time":{"created":3},"content":[{"type":"text","text":"b"}]},
                    {"id":"msg_2","type":"user","time":{"created":2},"text":"undo me"},
                    {"id":"msg_1","type":"user","time":{"created":1},"text":"keep"}]}""")
                "/api/session/ses_1/fork" -> json("""{"data":{"id":"ses_9","title":"copy","time":{"created":1,"updated":5},"location":{"directory":"/p"}}}""")
                else -> MockResponse().setResponseCode(204)
            }
        }
        val api = Detector.detect(ConnectionConfig(server.hostName, server.port, "pw"))
        val h = api.messages("ses_1")
        assertEquals(listOf("msg_1"), h.map { (it as HistoryItem.User).id })
        val f = api.forkSession("ses_1")
        assertEquals("ses_9", f.id); assertEquals("/p", f.directory)
        assertFalse(api.canShare)
        // the server reported a staged revert, so the next prompt commits it
        api.prompt("ses_1", "x", null, null)
        assertTrue(nonGet().any { it.requestUrl!!.encodedPath == "/api/session/ses_1/revert/commit" })
    }

    @Test fun v1_unrevert_fork_share() = runBlocking {
        serve { r ->
            when (r.requestUrl!!.encodedPath) {
                "/global/health" -> json("""{"healthy":true,"version":"1.4.0"}""")
                "/api/info" -> MockResponse().setResponseCode(404)
                "/session/ses_1/fork" -> json("""{"id":"ses_2","title":"fork","directory":"/root/p","time":{"created":1,"updated":2}}""")
                "/session/ses_1/share" -> json("""{"id":"ses_1","title":"t","share":{"url":"https://opncd.ai/s/abc"},"time":{"created":1,"updated":2}}""")
                "/session/ses_1/prompt_async" -> MockResponse().setResponseCode(204)
                else -> json("""{"id":"ses_1","title":"t","time":{"created":1,"updated":2}}""")
            }
        }
        val api = Detector.detect(ConnectionConfig(server.hostName, server.port, "", directory = "/root/p"))
        api.unrevert("ses_1")
        assertEquals("ses_2", api.forkSession("ses_1").id)
        assertTrue(api.canShare)
        assertEquals("https://opncd.ai/s/abc", api.shareSession("ses_1"))
        api.prompt("ses_1", "look", null, null, listOf(img))
        val posts = nonGet()
        assertEquals(listOf("/session/ses_1/unrevert", "/session/ses_1/fork", "/session/ses_1/share", "/session/ses_1/prompt_async"),
            posts.map { it.requestUrl!!.encodedPath })
        assertEquals("/root/p", posts[0].requestUrl!!.queryParameter("directory"))
        assertJson("""{"parts":[{"type":"text","text":"look"},{"type":"file","mime":"image/png","filename":"shot.png","url":"data:image/png;base64,iVBO"}]}""",
            posts[3].body.readUtf8())
    }
}
