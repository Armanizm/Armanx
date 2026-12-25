package com.ayar.agent.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Response parsing for both API versions (sample bodies follow the schemas in docs/). */
class ClientParsingTest {
    @Test fun v2_info() {
        val i = V2Client.parseInfo("""{"version":"2.1.0","pid":42,"hostname":null,"urls":["http://127.0.0.1:4096"],"paths":{"tmp":"/tmp"}}""")
        assertEquals("2.1.0", i.version); assertEquals(ApiVersion.V2, i.api)
    }

    @Test fun v2_sessions() {
        val body = """{"data":[
          {"id":"ses_a","projectID":"p","cost":0,"tokens":{"input":0,"output":0,"reasoning":0,"cache":{"read":0,"write":0}},"time":{"created":1,"updated":5},"title":"اپ موزیک","location":{"directory":"/root/app"}},
          {"id":"ses_b","parentID":"ses_a","projectID":"p","cost":0,"tokens":{"input":0,"output":0,"reasoning":0,"cache":{"read":0,"write":0}},"time":{"created":2,"updated":3},"location":{"directory":"/root/app"}}
        ],"cursor":{"next":null,"previous":null}}"""
        val s = V2Client.parseSessions(body)
        assertEquals(1, s.size)
        assertEquals(SessionInfo("ses_a", "اپ موزیک", "/root/app", 5, null), s[0])
    }

    @Test fun v2_messages() {
        val body = """{"data":[
          {"id":"msg_3","type":"assistant","time":{"created":3},"agent":"build","model":{"id":"m","providerID":"opencode"},
           "content":[{"type":"reasoning","text":"plan"},{"type":"tool","id":"call_1","name":"bash","state":{"status":"completed","input":{"command":"ls"},"content":[{"type":"text","text":"a"}]},"time":{"created":3}},{"type":"text","text":"Done ✓"}],
           "error":{"type":"RateLimitError","message":"quota exceeded","status":429}},
          {"id":"msg_1","type":"user","time":{"created":1},"text":"یک تابع بنویس"},
          {"id":"msg_2","type":"model-switched","time":{"created":2},"model":{"id":"m","providerID":"p"}}
        ]}"""
        val h = V2Client.parseMessages(body)
        assertEquals(2, h.size)
        assertEquals(HistoryItem.User("msg_1", "یک تابع بنویس"), h[0])
        val a = h[1] as HistoryItem.Assistant
        assertEquals(3, a.blocks.size)
        assertEquals(Block.Reasoning("r0", "plan"), a.blocks[0])
        assertEquals(Block.Tool("call_1", "bash", ToolStatus.COMPLETED, "command: ls", "a"), a.blocks[1])
        assertEquals(Block.Text("t0", "Done ✓"), a.blocks[2])
        assertTrue(a.error!!.isQuota)
    }

    @Test fun v2_models_free_first() {
        val body = """{"location":{"directory":"/"},"data":[
          {"id":"claude-x","providerID":"anthropic","name":"Claude X","type":"chat","cost":[{"input":3,"output":15}]},
          {"id":"big-pickle","providerID":"opencode","name":"Big Pickle","type":"chat","cost":[{"input":0,"output":0}]},
          {"id":"emb","providerID":"openai","name":"Embed","type":"embedding","cost":[]},
          {"id":"off","providerID":"openai","name":"Off","type":"chat","enabled":false},
          {"id":"grok-code-free","providerID":"opencode","name":"Grok Code","type":"chat"}
        ]}"""
        val m = V2Client.parseModels(body)
        assertEquals(listOf("big-pickle", "grok-code-free", "claude-x"), m.map { it.modelId })
        assertTrue(m[0].free); assertTrue(m[1].free); assertFalse(m[2].free)
        assertEquals("opencode/big-pickle", m[0].key)
    }

    @Test fun v2_agents_and_diff() {
        val a = V2Client.parseAgents("""{"data":[{"id":"build","name":"Build","mode":"primary"},{"id":"general","name":"General","mode":"subagent"},{"id":"plan","name":"Plan","mode":"all","description":"read only"},{"id":"x","name":"X","mode":"primary","hidden":true}]}""")
        assertEquals(listOf("build", "plan"), a.map { it.id })
        val d = V2Client.parseDiffs("""{"data":[{"file":"src/A.kt","patch":"@@ -1 +1 @@\n-a\n+b","additions":1,"deletions":1,"status":"modified"}]}""")
        assertEquals(FileDiff("src/A.kt", "@@ -1 +1 @@\n-a\n+b", 1, 1, "modified"), d.single())
    }

    @Test fun v1_health_sessions_messages() {
        assertEquals(ServerInfo("1.4.0", ApiVersion.V1), V1Client.parseHealth("""{"healthy":true,"version":"1.4.0"}"""))
        val s = V1Client.parseSessions("""[{"id":"ses_1","projectID":"p","directory":"/root/x","title":"t1","version":"1","time":{"created":1,"updated":9}},{"id":"ses_2","projectID":"p","directory":"/root/x","parentID":"ses_1","title":"child","version":"1","time":{"created":1,"updated":10}},{"id":"ses_3","projectID":"p","directory":"/root/x","title":"t3","version":"1","time":{"created":1,"updated":20}}]""")
        assertEquals(listOf("ses_3", "ses_1"), s.map { it.id })
        val h = V1Client.parseMessages("""[
          {"info":{"id":"msg_1","sessionID":"ses_1","role":"user","time":{"created":1}},"parts":[{"id":"prt_1","sessionID":"ses_1","messageID":"msg_1","type":"text","text":"hello"}]},
          {"info":{"id":"msg_2","sessionID":"ses_1","role":"assistant","time":{"created":2},"modelID":"m","providerID":"p","mode":"build","agent":"build"},"parts":[
            {"id":"prt_2","sessionID":"ses_1","messageID":"msg_2","type":"step-start"},
            {"id":"prt_3","sessionID":"ses_1","messageID":"msg_2","type":"tool","callID":"c1","tool":"bash","state":{"status":"error","input":{"command":"x"},"error":"boom","time":{"start":1,"end":2}}},
            {"id":"prt_4","sessionID":"ses_1","messageID":"msg_2","type":"text","text":"answer"}]}
        ]""")
        assertEquals(HistoryItem.User("msg_1", "hello"), h[0])
        val a = h[1] as HistoryItem.Assistant
        assertEquals(Block.Tool("c1", "bash", ToolStatus.ERROR, "command: x", "boom", durationMs = 1), a.blocks[0]) // 3.5: state.time end − start
        assertEquals(Block.Text("prt_4", "answer"), a.blocks[1])
        assertNull(a.error)
    }

    @Test fun v1_providers() {
        val m = V1Client.parseProviders("""{"providers":[
          {"id":"opencode","name":"OpenCode Zen","source":"api","env":[],"options":{},"models":{
             "big-pickle":{"id":"big-pickle","providerID":"opencode","name":"Big Pickle","cost":{"input":0,"output":0,"cache":{"read":0,"write":0}}},
             "gpt-x":{"id":"gpt-x","providerID":"opencode","name":"GPT X","cost":{"input":1.25,"output":10,"cache":{"read":0,"write":0}}},
             "old":{"id":"old","providerID":"opencode","name":"Old","status":"deprecated"}}}
        ],"default":{"opencode":"big-pickle"}}""")
        assertEquals(listOf("big-pickle", "gpt-x"), m.map { it.modelId })
        assertTrue(m[0].free); assertEquals("OpenCode Zen", m[0].providerName)
    }

    @Test fun error_bodies_both_versions() {
        assertEquals("Invalid credentials", Json.errorMessage("""{"_tag":"UnauthorizedError","message":"Invalid credentials"}"""))
        assertEquals("Session not found", Json.errorMessage("""{"name":"NotFoundError","data":{"message":"Session not found"}}"""))
        val q = ErrorClassifier.fromHttp(400, """{"name":"APIError","data":{"message":"Rate limit reached for requests"}}""")
        assertEquals(FailureKind.QUOTA, q.kind)
        assertEquals(FailureKind.UNAUTHORIZED, ErrorClassifier.fromHttp(401, "").kind)
        assertEquals(FailureKind.QUOTA, ErrorClassifier.fromHttp(429, "slow down").kind)
        assertEquals(FailureKind.SERVER, ErrorClassifier.fromHttp(500, """{"message":"boom"}""").kind)
    }

    @Test fun quota_classifier() {
        assertTrue(ServerError("APIError", "FreeUsageLimitError: free usage exceeded").isQuota)
        assertTrue(ServerError("x", "Insufficient credits", null).isQuota)
        assertTrue(ServerError("x", "anything", 402).isQuota)
        assertFalse(ServerError("ToolError", "file not found", 404).isQuota)
        assertFalse(ServerError("x", "credentialID missing").isQuota)
    }

    @Test fun pair_link_parsing() {
        val p = Detector.parsePairLink("http://127.0.0.1:4096/auth/connect/AbC123")!!
        assertEquals("127.0.0.1", p.host); assertEquals(4096, p.port); assertEquals("AbC123", p.code)
        assertEquals(49374, Detector.parsePairLink("localhost:49374/auth/connect/zz")!!.port)
        assertNull(Detector.parsePairLink("http://127.0.0.1:4096/api/info"))
        assertNull(Detector.parsePairLink("not a link"))
    }

    @Test fun config_base_url() {
        assertEquals("http://127.0.0.1:4096/", ConnectionConfig("127.0.0.1", 4096, "").baseUrl().toString())
        assertEquals("http://192.168.1.5:8080/", ConnectionConfig("http://192.168.1.5/", 8080, "").baseUrl().toString())
        assertNull(ConnectionConfig("", 4096, "").baseUrl())
        assertNull(ConnectionConfig("h", 70000, "").baseUrl())
    }
}
