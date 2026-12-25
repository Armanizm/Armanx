package com.ayar.agent.api

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Version detection, auth, request shapes and SSE streaming against a local fake server. */
class DetectorTest {
    private lateinit var server: MockWebServer
    private val requests = ArrayList<RecordedRequest>()

    @Before fun setUp() { server = MockWebServer() }
    @After fun tearDown() { server.shutdown() }

    /** JSON equality regardless of key order. */
    private fun assertJson(expected: String, actual: String) =
        assertTrue("expected $expected but was $actual", jsonSimilar(org.json.JSONObject(expected), org.json.JSONObject(actual)))

    private fun cfg(pw: String = "s3cret") = ConnectionConfig(server.hostName, server.port, pw)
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

    @Test fun detects_v2_with_basic_auth() = runBlocking {
        serve { r ->
            if (r.getHeader("Authorization") != okhttp3.Credentials.basic("opencode", "s3cret")) json("""{"_tag":"UnauthorizedError","message":"Unauthorized"}""", 401)
            else when (r.requestUrl!!.encodedPath) {
                "/api/info" -> json("""{"version":"2.0.3","pid":1,"urls":[],"paths":{"tmp":"/tmp"}}""")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val api = Detector.detect(cfg())
        assertEquals(ApiVersion.V2, api.version)
        assertEquals("2.0.3", api.info().version)
    }

    @Test fun wrong_password_is_unauthorized() = runBlocking {
        serve { json("""{"_tag":"UnauthorizedError","message":"Unauthorized"}""", 401) }
        try {
            Detector.detect(cfg("bad")); fail("expected")
        } catch (e: ApiException) {
            assertEquals(FailureKind.UNAUTHORIZED, e.kind)
        }
    }

    @Test fun detects_v1_when_api_prefix_serves_html() = runBlocking {
        // OpenCode 1 proxies unknown routes to its web UI (HTML 200), so /api/info must not count as v2
        serve { r ->
            when (r.requestUrl!!.encodedPath) {
                "/global/health" -> json("""{"healthy":true,"version":"1.4.0"}""")
                else -> MockResponse().setHeader("Content-Type", "text/html").setBody("<html>opencode</html>")
            }
        }
        val api = Detector.detect(cfg(""))
        assertEquals(ApiVersion.V1, api.version)
        assertEquals("1.4.0", api.info().version)
    }

    @Test fun unknown_server_is_not_opencode() = runBlocking {
        serve { MockResponse().setResponseCode(404).setBody("nope") }
        try {
            Detector.detect(cfg()); fail("expected")
        } catch (e: ApiException) {
            assertEquals(FailureKind.NOT_OPENCODE, e.kind)
        }
    }

    @Test fun opencode_with_other_layout_is_version_mismatch() = runBlocking {
        serve { MockResponse().setResponseCode(404).setHeader("Content-Type", "application/json").setBody("""{"error":"opencode: route not found"}""") }
        try {
            Detector.detect(cfg()); fail("expected")
        } catch (e: ApiException) {
            assertEquals(FailureKind.VERSION_MISMATCH, e.kind)
        }
    }

    @Test fun unreachable_server() = runBlocking {
        server.start(); val port = server.port; server.shutdown()
        try {
            Detector.detect(ConnectionConfig("127.0.0.1", port, "")); fail("expected")
        } catch (e: ApiException) {
            assertEquals(FailureKind.UNREACHABLE, e.kind)
        }
    }

    @Test fun v2_prompt_sets_model_then_prompts() = runBlocking {
        serve { r ->
            when (r.requestUrl!!.encodedPath) {
                "/api/info" -> json("""{"version":"2.0.0","pid":1,"urls":[],"paths":{"tmp":"/tmp"}}""")
                "/api/session/ses_1/prompt" -> json("""{"data":{"id":"msg_1","sessionID":"ses_1","time":{"created":1},"type":"user","payload":{"text":"hi"},"delivery":"queue"}}""")
                else -> MockResponse().setResponseCode(204)
            }
        }
        val api = Detector.detect(cfg())
        api.prompt("ses_1", "سلام", ModelInfo("opencode", "big-pickle", "Big Pickle", "opencode", true), AgentInfo("build", "Build", null))
        val posts = synchronized(requests) { requests.filter { it.method == "POST" } }
        assertEquals(listOf("/api/session/ses_1/model", "/api/session/ses_1/agent", "/api/session/ses_1/prompt"), posts.map { it.requestUrl!!.encodedPath })
        assertJson("""{"model":{"id":"big-pickle","providerID":"opencode"}}""", posts[0].body.readUtf8())
        assertJson("""{"agent":"build"}""", posts[1].body.readUtf8())
        assertJson("""{"text":"سلام"}""", posts[2].body.readUtf8())
    }

    @Test fun v2_permission_reply_and_rename() = runBlocking {
        serve { r ->
            when (r.requestUrl!!.encodedPath) {
                "/api/info" -> json("""{"version":"2.0.0","pid":1,"urls":[],"paths":{"tmp":"/tmp"}}""")
                else -> MockResponse().setResponseCode(204)
            }
        }
        val api = Detector.detect(cfg())
        api.replyPermission(PermissionReq("per_1", "ses_1", "bash", emptyList(), null), PermissionDecision.ALWAYS)
        api.renameSession("ses_1", "new")
        val r = synchronized(requests) { requests.filter { it.method != "GET" } }
        assertEquals("/api/session/ses_1/permission/per_1/reply", r[0].requestUrl!!.encodedPath)
        assertJson("""{"decision":"always"}""", r[0].body.readUtf8())
        assertEquals("PATCH", r[1].method); assertJson("""{"title":"new"}""", r[1].body.readUtf8())
    }

    @Test fun v1_prompt_and_permission_fallback() = runBlocking {
        serve { r ->
            when (r.requestUrl!!.encodedPath) {
                "/global/health" -> json("""{"healthy":true,"version":"1.0.0"}""")
                "/permission/per_1/reply" -> MockResponse().setResponseCode(404).setBody("""{"name":"NotFound","data":{"message":"no route"}}""")
                "/api/info" -> MockResponse().setResponseCode(404)
                else -> json("true")
            }
        }
        val api = Detector.detect(ConnectionConfig(server.hostName, server.port, "", directory = "/root/proj"))
        assertEquals(ApiVersion.V1, api.version)
        api.prompt("ses_1", "hi", ModelInfo("opencode", "big-pickle", "Big Pickle", "OpenCode", true), null)
        api.replyPermission(PermissionReq("per_1", "ses_1", "edit", emptyList(), null), PermissionDecision.ONCE)
        val posts = synchronized(requests) { requests.filter { it.method == "POST" } }
        assertEquals("/session/ses_1/prompt_async", posts[0].requestUrl!!.encodedPath)
        assertEquals("/root/proj", posts[0].requestUrl!!.queryParameter("directory"))
        assertJson("""{"parts":[{"type":"text","text":"hi"}],"model":{"providerID":"opencode","modelID":"big-pickle"}}""", posts[0].body.readUtf8())
        assertEquals("/session/ses_1/permissions/per_1", posts[2].requestUrl!!.encodedPath)
        assertJson("""{"response":"once"}""", posts[2].body.readUtf8())
    }

    @Test fun v2_event_stream_end_to_end() = runBlocking {
        val sse = "event: session.execution.started\ndata: {\"id\":\"e1\",\"created\":1,\"type\":\"session.execution.started\",\"data\":{\"sessionID\":\"ses_1\"}}\n\n" +
            ": keepalive\n\n" +
            "data: {\"id\":\"e2\",\"created\":2,\"type\":\"session.text.delta\",\"data\":{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"msg_2\",\"ordinal\":0,\"delta\":\"سلام\"}}\n\n" +
            "data: {\"id\":\"e3\",\"created\":3,\"type\":\"session.execution.succeeded\",\"data\":{\"sessionID\":\"ses_1\"}}\n\n"
        serve { r ->
            when (r.requestUrl!!.encodedPath) {
                "/api/info" -> json("""{"version":"2.0.0","pid":1,"urls":[],"paths":{"tmp":"/tmp"}}""")
                "/api/event" -> MockResponse().setHeader("Content-Type", "text/event-stream").setBody(sse)
                else -> MockResponse().setResponseCode(404)
            }
        }
        val api = Detector.detect(cfg())
        val got = ArrayList<AgentEvent>()
        api.streamEvents { got.add(it) }
        assertEquals(listOf(AgentEvent.Busy("ses_1"), AgentEvent.TextDelta("ses_1", "msg_2", "t0", "سلام"), AgentEvent.Idle("ses_1")), got)
        val ev = synchronized(requests) { requests.first { it.requestUrl!!.encodedPath == "/api/event" } }
        assertEquals("text/event-stream", ev.getHeader("Accept"))
    }

    @Test fun pair_link_redeems_token() = runBlocking {
        serve { r ->
            if (r.requestUrl!!.encodedPath == "/auth/connect/CODE1" && r.getHeader("Accept") == "application/json") json("""{"token":"tok_abc"}""")
            else MockResponse().setResponseCode(401)
        }
        val link = Detector.parsePairLink("http://${server.hostName}:${server.port}/auth/connect/CODE1")!!
        assertEquals("tok_abc", Detector.redeemPair(link))
    }

    @Test fun pair_link_cookie_fallback() = runBlocking {
        serve { MockResponse().setResponseCode(302).setHeader("Location", "/").addHeader("Set-Cookie", "opencode_session=cookieval; Path=/") }
        val link = Detector.parsePairLink("http://${server.hostName}:${server.port}/auth/connect/X")!!
        assertEquals("cookieval", Detector.redeemPair(link))
    }

    @Test fun quota_http_error_on_prompt() = runBlocking {
        serve { r ->
            when (r.requestUrl!!.encodedPath) {
                "/api/info" -> json("""{"version":"2.0.0","pid":1,"urls":[],"paths":{"tmp":"/tmp"}}""")
                else -> json("""{"_tag":"RateLimitError","message":"Free usage limit reached. Try again in 1h."}""", 429)
            }
        }
        val api = Detector.detect(cfg())
        try {
            api.prompt("ses_1", "x", null, null); fail("expected")
        } catch (e: ApiException) {
            assertEquals(FailureKind.QUOTA, e.kind)
            assertTrue(e.serverMessage!!.contains("Free usage limit"))
        }
    }
}
