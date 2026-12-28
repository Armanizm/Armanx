package com.ayar.agent.chat

import com.ayar.agent.api.AgentEvent
import com.ayar.agent.api.ConnectionConfig
import com.ayar.agent.api.Detector
import com.ayar.agent.api.ModelInfo
import com.ayar.agent.api.ServerError
import com.ayar.agent.api.SseEvent
import com.ayar.agent.api.V2EventMapper
import com.ayar.agent.runtime.LocalLlm
import com.ayar.agent.runtime.Tars
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.3 model fallback chain. The error shapes are the ones OpenCode 2.6.7 sent for a stub provider answering 429 / 404 /
 * 401 / 500 (fixture oc2/fallback-errors.jsonl, recorded 2026-12-27): 404 and 401 end the run with
 * `session.execution.failed`; 429 and 500 are retried by OpenCode without end (`session.retry.scheduled`, attempt 1…10+).
 */
class ModelFallbackTest {
    private fun m(p: String, id: String, name: String = id, free: Boolean = true) = ModelInfo(p, id, name, p, free)

    private val bigPickle = m("opencode", "big-pickle", "Big Pickle")
    private val deepseek = m("opencode", "deepseek-v4.1-flash-free", "DeepSeek V4.1 Free")
    private val mimo = m("opencode", "mimo-v2.6-flash-free", "MiMo V2.6 Flash Free")
    private val zenNew = m("opencode", "brand-new-free", "Brand New Free")
    private val zenPaid = m("opencode", "claude-x", "Claude X", free = false)
    private val orFree = m("openrouter", "openrouter/free", "OpenRouter Free")
    private val tars = m(Tars.PROVIDER_ID, "tars-pro", "Tars Pro", free = false)
    private val offline = m(LocalLlm.PROVIDER_ID, "qwen3.5-4b", "Qwen3.5 4B")
    private val all = listOf(zenPaid, zenNew, mimo, deepseek, bigPickle, orFree, tars)

    private fun res(name: String) = javaClass.getResource("/oc2/$name")!!.readText()

    // ---- triggers

    @Test fun triggersFromRecordedServerEvents() {
        val events = res("fallback-errors.jsonl").lines().filter { it.isNotBlank() }.flatMap { V2EventMapper().map(SseEvent(null, null, it)) }
        val failed = events.filterIsInstance<AgentEvent.Failed>().map { ModelFallback.trigger(it.error) }.distinct()
        assertEquals(listOf(ModelFallback.Trigger.GONE, ModelFallback.Trigger.AUTH), failed)
        val retries = events.filterIsInstance<AgentEvent.Retry>()
        assertTrue(retries.size >= 5)
        assertEquals(listOf(2, 3, 4), retries.take(3).map { it.attempt })
        assertEquals("provider.internal", retries.first().error!!.type)
        assertEquals(500, retries.first().error!!.status)
        assertNull("2nd provider retry: OpenCode may still make it", ModelFallback.retryTrigger(retries[0].error, retries[0].attempt))
        assertEquals(ModelFallback.Trigger.PROVIDER, ModelFallback.retryTrigger(retries[1].error, retries[1].attempt))
    }

    @Test fun quotaAndOtherTriggers() {
        val rate = ServerError("provider.rate-limit", "Rate limit exceeded: free usage quota", 429)
        assertEquals(ModelFallback.Trigger.QUOTA, ModelFallback.trigger(rate))
        assertNull(ModelFallback.retryTrigger(rate, 1))
        assertEquals(ModelFallback.Trigger.QUOTA, ModelFallback.retryTrigger(rate, 2))
        assertEquals(ModelFallback.Trigger.QUOTA, ModelFallback.trigger(ServerError("provider.free-limit", "Free limit reached")))
        assertEquals(ModelFallback.Trigger.GONE, ModelFallback.trigger(ServerError("ProviderModelNotFoundError", "model x not found")))
        assertEquals(ModelFallback.Trigger.GONE, ModelFallback.trigger(ServerError("x", "This model has been deprecated", 400)))
        assertEquals(ModelFallback.Trigger.AUTH, ModelFallback.trigger(ServerError("x", "nope", 403)))
        assertEquals(ModelFallback.Trigger.PROVIDER, ModelFallback.trigger(ServerError("x", "Overloaded", 529)))
        assertEquals(ModelFallback.Trigger.PROVIDER, ModelFallback.trigger(ServerError("x", "upstream", 503)))
        assertEquals(ModelFallback.Trigger.TIMEOUT, ModelFallback.trigger(ServerError("x", "gateway", 524)))
        assertEquals(ModelFallback.Trigger.NETWORK, ModelFallback.trigger(ServerError("UnknownError", "fetch failed: getaddrinfo ENOTFOUND api")))
    }

    @Test fun neverOnStopDeclinedPermissionOrChatErrors() {
        assertNull(ModelFallback.trigger(ServerError("aborted", "Step interrupted")))
        assertNull(ModelFallback.trigger(ServerError("MessageAbortedError", "Aborted")))
        assertNull(ModelFallback.trigger(ServerError("permission.rejected", "Permission denied: shell")))
        assertNull(ModelFallback.trigger(ServerError("x", "The user rejected permission to use this tool", 403)))
        assertNull(ModelFallback.trigger(ServerError("ContextOverflowError", "prompt is too long")))
        assertNull(ModelFallback.trigger(ServerError("x", "This model's maximum context length is 8192", 400)))
        assertNull(ModelFallback.trigger(ServerError("APIError", "Invalid request: unknown field", 400)))
        assertNull(ModelFallback.retryTrigger(null, 9))
        // Stop and a declined tool call end as interrupted in the event stream, never as Failed
        val stop = """{"type":"session.execution.failed","data":{"sessionID":"s","error":{"type":"aborted","message":"Step interrupted"}}}"""
        assertEquals(listOf(AgentEvent.Idle("s", interrupted = true)), V2EventMapper().map(SseEvent(null, null, stop)))
    }

    @Test fun timeoutOnlyWithoutOutputAndWithoutAnOpenApprovalCard() {
        val t0 = 1_000_000L
        assertFalse(ModelFallback.timedOut(t0, 0, t0 + ModelFallback.TIMEOUT_MS - 1, false))
        assertTrue(ModelFallback.timedOut(t0, 0, t0 + ModelFallback.TIMEOUT_MS, false))
        assertFalse("output arrived", ModelFallback.timedOut(t0, t0 + 5, t0 + ModelFallback.TIMEOUT_MS * 2, false))
        assertFalse("the user is looking at an approval card", ModelFallback.timedOut(t0, 0, t0 + ModelFallback.TIMEOUT_MS * 2, true))
        assertFalse(ModelFallback.timedOut(0, 0, t0, false))
    }

    // ---- order and chain

    @Test fun orderParsesMovesAndKeepsEveryGroup() {
        assertEquals(ModelFallback.DEFAULT_ORDER, ModelFallback.parseOrder(""))
        assertEquals(ModelFallback.DEFAULT_ORDER, ModelFallback.parseOrder("bogus,zen"))
        val o = ModelFallback.parseOrder("offline,zen")
        // 5.8: groups missing from a stored order slot into their default place, the user's order kept
        assertEquals(ModelFallback.Group.OFFLINE, o.first())
        assertEquals(ModelFallback.Group.ZEN, o[1])
        assertEquals(ModelFallback.DEFAULT_ORDER.toSet(), o.toSet())
        assertEquals(ModelFallback.DEFAULT_ORDER, ModelFallback.parseOrder("zen,openrouter,tars,offline"))
        assertEquals(o, ModelFallback.move(o, ModelFallback.Group.OFFLINE, -1)) // already first
        assertEquals(o, ModelFallback.move(o, ModelFallback.Group.TARS, -1).let { ModelFallback.move(it, ModelFallback.Group.TARS, +1) })
        assertEquals(o, ModelFallback.move(o, ModelFallback.Group.TARS, +1)) // already last
    }

    @Test fun storedOrderWithRemovedGroupParsesAndKeepsEveryCurrentGroup() {
        // 5.11: an order saved before a provider was dropped still parses; the unknown id is
        // silently skipped and every current group stays, in the user's own ordering.
        val o = ModelFallback.parseOrder("llm7,zen")
        assertEquals(ModelFallback.Group.ZEN, o.first())
        assertEquals(ModelFallback.DEFAULT_ORDER.toSet(), o.toSet())
        assertEquals(ModelFallback.DEFAULT_ORDER.size, o.size)
        val o2 = ModelFallback.parseOrder("offline,llm7-free,zen")
        assertEquals(ModelFallback.Group.OFFLINE, o2.first())
        assertEquals(ModelFallback.Group.ZEN, o2[1])
        assertEquals(ModelFallback.DEFAULT_ORDER.toSet(), o2.toSet())
    }

    @Test fun defaultChainZenFromTheServerListThenOpenRouterTarsOffline() {
        val c = ModelFallback.chain(all, deepseek, ModelFallback.DEFAULT_ORDER, openRouterKey = true, tarsKey = true, offline = offline)
        // the current model is not in it; preferred free models first, then any other free Zen model the server lists now
        assertEquals(listOf(bigPickle, mimo, zenNew, orFree, tars, offline), c)
        assertFalse("paid Zen models never", zenPaid in c)
    }

    @Test fun chainSkipsGroupsWithoutKeyOrModel() {
        assertEquals(listOf(bigPickle, mimo, zenNew), ModelFallback.chain(all, deepseek, ModelFallback.DEFAULT_ORDER, false, false, null))
        val reordered = ModelFallback.parseOrder("offline,openrouter,zen,tars")
        assertEquals(listOf(offline, orFree, bigPickle, deepseek, mimo, zenNew), ModelFallback.chain(all, null, reordered, true, false, offline))
        // a removed model is simply not in the server's list any more
        assertEquals(listOf(bigPickle, zenNew), ModelFallback.chain(all - mimo, deepseek, ModelFallback.DEFAULT_ORDER, false, false, null))
    }

    @Test fun chainIncludesActiveFreeProvidersInCatalogueOrderOnly() {
        val gemLite = m("gemini-free", "gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite (Free)")
        val gemFlash = m("gemini-free", "gemini-3.8-flash", "Gemini 3.8 Flash (Free)")
        val glm = m("zai-free", "glm-4.7-flash", "GLM-4.7-Flash (Free)")
        val models = all + listOf(gemFlash, glm, gemLite)
        // no keys: free providers contribute nothing
        assertEquals(listOf(bigPickle, mimo, zenNew),
            ModelFallback.chain(models, deepseek, ModelFallback.DEFAULT_ORDER, false, false, null))
        // active keys: after Zen, Gemini (catalogue order) then Z.ai, before OpenRouter
        assertEquals(listOf(bigPickle, mimo, zenNew, gemLite, gemFlash, glm, orFree),
            ModelFallback.chain(models, deepseek, ModelFallback.DEFAULT_ORDER, true, false, null,
                activeFreeProviders = setOf("gemini-free", "zai-free")))
    }

    @Test fun nextSkipsTriedAndCoolingButNeverTheOfflineModel() {
        val c = ModelFallback.chain(all, deepseek, ModelFallback.DEFAULT_ORDER, true, false, offline)
        val now = 5_000L
        assertEquals(bigPickle, ModelFallback.next(c, setOf(deepseek.key), emptyMap(), now))
        assertEquals(mimo, ModelFallback.next(c, setOf(deepseek.key, bigPickle.key), emptyMap(), now))
        val cooling = mapOf(bigPickle.key to now + 1, mimo.key to now - 1, offline.key to now + 99)
        assertEquals(mimo, ModelFallback.next(c, setOf(deepseek.key), cooling, now)) // big-pickle cools, mimo's ended
        assertEquals(offline, ModelFallback.next(c, (c - offline).map { it.key }.toSet(), cooling, now))
        assertNull(ModelFallback.next(c, c.map { it.key }.toSet(), emptyMap(), now))
        assertTrue(ModelFallback.cools(ModelFallback.Trigger.QUOTA))
        assertFalse(ModelFallback.cools(ModelFallback.Trigger.PROVIDER))
    }

    // ---- agent: online fallbacks stay on `build`; the 4.2.1 sticky offline agent must not come back

    @Test fun onlineAgentIsNeverAnOfflineAgent() {
        assertEquals("build", ModelFallback.onlineAgentId(null))
        assertEquals("build", ModelFallback.onlineAgentId(LocalLlm.AGENT_ID))
        assertEquals("build", ModelFallback.onlineAgentId(LocalLlm.CHAT_AGENT_ID))
        assertEquals("plan", ModelFallback.onlineAgentId("plan"))
    }

    @Test fun chainEndingOfflineThenNextOnlineTurnIsBuildAgain() = runBlocking {
        val server = MockWebServer()
        val reqs = ArrayList<RecordedRequest>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(reqs) { reqs.add(request) }
                return if (request.requestUrl!!.encodedPath == "/api/info")
                    MockResponse().setHeader("Content-Type", "application/json").setBody("""{"version":"2.6.7","pid":1,"urls":[],"paths":{"tmp":"/tmp"}}""")
                else MockResponse().setResponseCode(204)
            }
        }
        server.start()
        try {
            val api = Detector.detect(ConnectionConfig(server.hostName, server.port, "pw"))
            // turn 1: DeepSeek failed → online fallback (no agent picked = build) → then the chain's end, the phone model
            val c = ModelFallback.chain(all, deepseek, ModelFallback.DEFAULT_ORDER, false, false, offline)
            api.prompt("ses_1", "سلام", c.first(), null)
            api.prompt("ses_1", "سلام", offline, com.ayar.agent.api.AgentInfo(LocalLlm.AGENT_ID, "offline", null))
            // turn 2: the user's next message with an online model: the session must leave the offline agent
            api.prompt("ses_1", "اینترنت رو چک کن", bigPickle, null)
            val agents = synchronized(reqs) { reqs.filter { it.requestUrl!!.encodedPath == "/api/session/ses_1/agent" }.map { JSONObject(it.body.readUtf8()).getString("agent") } }
            assertEquals(listOf("build", LocalLlm.AGENT_ID, "build"), agents)
        } finally {
            server.shutdown()
        }
    }
}
