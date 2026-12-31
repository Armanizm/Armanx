package com.ayar.agent.api

import com.ayar.agent.runtime.GuestSetup
import com.ayar.agent.runtime.LocalLlm
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 4.2.1: «Run actions without asking» with OpenCode 2.6.7. Checked against the real server (linux-arm64 2.6.7 with a
 * stub OpenAI-compatible model, 2026-12-27): the v1-style `permission` map is accepted (bash → shell), config edits are
 * picked up without a restart, `ask` raises `permission.asked`, and the reply route answers. The phone's refusals came
 * from the sticky session agent: after an offline turn the session kept `armanx-offline-chat` (tools off) and the
 * online model's shell / web requests were refused. Fixtures in /oc2 were recorded from that server.
 */
class OpenCode2PermissionTest {
    private lateinit var server: MockWebServer
    private val requests = ArrayList<RecordedRequest>()

    @Before fun setUp() { server = MockWebServer() }
    @After fun tearDown() { server.shutdown() }

    private fun res(name: String): String = javaClass.getResource("/oc2/$name")?.readText() ?: error("missing fixture $name")
    private fun json(body: String) = MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body)
    private fun serve() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(requests) { requests.add(request) }
                return when (request.requestUrl!!.encodedPath) {
                    "/api/info" -> json("""{"version":"2.6.7","pid":1,"urls":[],"paths":{"tmp":"/tmp"}}""")
                    else -> MockResponse().setResponseCode(204)
                }
            }
        }
        server.start()
    }
    private fun posts() = synchronized(requests) { requests.filter { it.method == "POST" } }

    // ---- config shape

    @Test fun autoApproveOnAllowsShellEditWebAndOutsideFolders() {
        val p = JSONObject(GuestSetup.opencodeConfig(true)).getJSONObject("permission")
        for (k in listOf("bash", "edit", "webfetch", "external_directory")) assertEquals(k, "allow", p.getString(k))
        assertEquals("deny", p.getString("question")) // only removes the interactive question tool
        assertEquals(true, GuestSetup.isAutoApprove(GuestSetup.opencodeConfig(true)))
    }

    @Test fun autoApproveOffAsksAndTogglingKeepsTheRest() {
        val on = GuestSetup.opencodeConfig(true, local = LocalLlm.ProviderSpec(listOf(LocalLlm.DEFAULT_MODEL), 8765, "k", 8192))
        val off = JSONObject(GuestSetup.opencodeConfig(false, on, LocalLlm.ProviderSpec(listOf(LocalLlm.DEFAULT_MODEL), 8765, "k", 8192)))
        val p = off.getJSONObject("permission")
        for (k in listOf("bash", "edit", "external_directory")) assertEquals(k, "ask", p.getString(k))
        // read-only web tier: search/fetch never ask, so a plain question does not nag twice
        for (k in listOf("websearch", "webfetch")) assertEquals(k, "allow", p.getString(k))
        assertEquals(false, GuestSetup.isAutoApprove(off.toString()))
        assertTrue(off.getJSONObject("provider").has(LocalLlm.PROVIDER_ID))
        // the offline agents stay in the config, but they are only for the on-phone model
        assertTrue(off.getJSONObject("agent").has(LocalLlm.CHAT_AGENT_ID))
        assertFalse(off.has("default_agent")) // OpenCode's default agent stays `build`
    }

    // ---- agent: never left to the session

    @Test fun offlineAgentsAreRecognised() {
        assertTrue(LocalLlm.isOfflineAgent(LocalLlm.AGENT_ID))
        assertTrue(LocalLlm.isOfflineAgent(LocalLlm.CHAT_AGENT_ID))
        assertFalse(LocalLlm.isOfflineAgent("build"))
        assertFalse(LocalLlm.isOfflineAgent(null))
    }

    @Test fun agentBodyDefaultsToBuild() {
        assertEquals("""{"agent":"build"}""", V2Client.agentBody(null).toString())
        assertEquals("""{"agent":"build"}""", V2Client.agentBody(AgentInfo(" ", "", null)).toString())
        assertEquals("""{"agent":"plan"}""", V2Client.agentBody(AgentInfo("plan", "Plan", null)).toString())
    }

    @Test fun promptWithoutAgentResetsTheSessionToBuild() = runBlocking {
        serve()
        val api = Detector.detect(ConnectionConfig(server.hostName, server.port, "pw"))
        api.prompt("ses_1", "اینترنت رو چک کن", ModelInfo("opencode", "deepseek-v4.1-flash-free", "DeepSeek V4.1 Free", "opencode", true), null)
        api.runCommand("ses_1", "init", "", null, null)
        val p = posts()
        assertEquals(listOf("/api/session/ses_1/model", "/api/session/ses_1/agent", "/api/session/ses_1/prompt",
            "/api/session/ses_1/agent", "/api/session/ses_1/command"), p.map { it.requestUrl!!.encodedPath })
        assertEquals("build", JSONObject(p[1].body.readUtf8()).getString("agent"))
        assertEquals("build", JSONObject(p[3].body.readUtf8()).getString("agent"))
    }

    // ---- approval card: events and reply

    @Test fun recordedPermissionFlowMapsToCardThenStoppedNotError() {
        val m = V2EventMapper()
        val events = res("permission-flow.jsonl").lines().filter { it.isNotBlank() }.flatMap { m.map(SseEvent(null, null, it)) }
        val asked = events.filterIsInstance<AgentEvent.PermissionAsked>().single().request
        assertEquals("webfetch", asked.action)
        assertEquals(listOf("https://example.com"), asked.resources)
        assertEquals("ses_d497f4527ffeTpECLZKzEB2APz", asked.sessionId)
        assertTrue(asked.id.startsWith("per_"))
        assertEquals(asked.id, events.filterIsInstance<AgentEvent.PermissionReplied>().single().requestId)
        val tool = events.filterIsInstance<AgentEvent.ToolUpdate>().single()
        assertEquals(ToolStatus.ERROR, tool.status)
        assertEquals("The user declined this tool call", tool.output)
        // "Step interrupted" is not shown as an error; the run ends as interrupted
        assertTrue(events.none { it is AgentEvent.Failed })
        assertEquals(AgentEvent.Idle("ses_d497f4527ffeTpECLZKzEB2APz", interrupted = true), events.last())
    }

    @Test fun shellPermissionAskedParses() {
        val raw = """{"type":"permission.asked","data":{"id":"per_2b67618f80012AqxISmGXKMxps","sessionID":"ses_1","action":"shell",
            "resources":["echo hello-from-bash"],"save":["echo *"],"source":{"type":"tool","messageID":"msg_1","id":"call_1"}}}"""
        val r = (V2EventMapper().map(SseEvent(null, null, raw)).single() as AgentEvent.PermissionAsked).request
        assertEquals(PermissionReq("per_2b67618f80012AqxISmGXKMxps", "ses_1", "shell", listOf("echo hello-from-bash"), null), r)
    }

    @Test fun realErrorsStillShow() {
        val raw = """{"type":"session.step.failed","data":{"sessionID":"ses_1","assistantMessageID":"m","error":{"type":"provider.free-limit","message":"Free limit reached"}}}"""
        val f = V2EventMapper().map(SseEvent(null, null, raw)).single() as AgentEvent.Failed
        assertEquals("Free limit reached", f.error.message)
        val ex = """{"type":"session.execution.failed","data":{"sessionID":"ses_1","error":{"type":"aborted","message":"Step interrupted"}}}"""
        assertEquals(listOf(AgentEvent.Idle("ses_1", interrupted = true)), V2EventMapper().map(SseEvent(null, null, ex)))
    }

    @Test fun replyGoesToTheV2Route() = runBlocking {
        serve()
        val api = Detector.detect(ConnectionConfig(server.hostName, server.port, "pw"))
        val req = PermissionReq("per_1", "ses_1", "shell", listOf("ls"), null)
        api.replyPermission(req, PermissionDecision.ONCE)
        api.replyPermission(req, PermissionDecision.REJECT)
        val p = posts()
        assertEquals("/api/session/ses_1/permission/per_1/reply", p[0].requestUrl!!.encodedPath)
        assertEquals("""{"decision":"once"}""", p[0].body.readUtf8())
        assertEquals("""{"decision":"reject"}""", p[1].body.readUtf8())
    }

    @Test fun historyHidesStepInterrupted() {
        val h = V2Client.parseMessages(res("messages-interrupted.json"))
        val a = h.filterIsInstance<HistoryItem.Assistant>().single()
        assertNull(a.error)
        val t = a.blocks.filterIsInstance<Block.Tool>().single()
        assertEquals(ToolStatus.ERROR, t.status)
        assertEquals("The user declined this tool call", t.output)
    }
}
