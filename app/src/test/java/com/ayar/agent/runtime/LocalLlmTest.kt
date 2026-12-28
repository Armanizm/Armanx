package com.ayar.agent.runtime

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2 offline model: pinned sources, commands, OpenCode registration, stream parsing, idle stop. */
class LocalLlmTest {
    private val hex64 = Regex("^[0-9a-f]{64}$")

    @Test fun catalogIsPinned() {
        assertTrue(LocalLlm.MODELS.size >= 3)
        for (m in LocalLlm.MODELS) {
            assertTrue(m.id, hex64.matches(m.sha256))
            assertTrue(m.id, Regex("^[0-9a-f]{40}$").matches(m.revision))
            assertTrue(m.id, m.fileName.endsWith(".gguf"))
            assertTrue(m.id, m.sizeBytes > 500_000_000L)
            assertTrue(m.id, m.ramMb > m.sizeBytes / (1024 * 1024))
        }
        assertEquals(LocalLlm.MODELS.map { it.id }.toSet().size, LocalLlm.MODELS.size)
        assertTrue(hex64.matches(LocalLlm.LLAMA.sha256))
    }

    @Test fun defaultIsQwen35AgentAndSevenBIsFlaggedSlow() {
        assertEquals("qwen3.5-4b", LocalLlm.DEFAULT_MODEL.id) // 2.8 (2.4.1–2.7: qwen3-4b-instruct)
        assertTrue(LocalLlm.DEFAULT_MODEL.agentTools)
        assertEquals("qwen2.5-coder-1.5b", LocalLlm.LIGHT_MODEL.id)
        assertTrue(LocalLlm.MODELS.first { it.id == "qwen2.5-coder-7b" }.slow)
        assertFalse(LocalLlm.DEFAULT_MODEL.slow)
        assertTrue(LocalLlm.MODELS.any { it.agentTools })
        assertEquals(1, LocalLlm.MODELS.count { it.recommended })
    }

    @Test fun modelUrlUsesPinnedRevisionAndMirror() {
        val m = LocalLlm.LIGHT_MODEL
        assertEquals("https://huggingface.co/Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF/resolve/f86cb2c1fa58255f8052cc32aeede1b7482d4361/qwen2.5-coder-1.5b-instruct-q4_k_m.gguf", m.url(null))
        assertEquals("https://hf-mirror.com/Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF/resolve/f86cb2c1fa58255f8052cc32aeede1b7482d4361/qwen2.5-coder-1.5b-instruct-q4_k_m.gguf", m.url("https://hf-mirror.com"))
        assertEquals(m.url(null), m.url("  "))
        assertEquals(m.url(null), m.url("not a url"))
    }

    @Test fun engineUrlOfficialAndMirrors() {
        val f = LocalLlm.LLAMA
        assertEquals("https://github.com/ggml-org/llama.cpp/releases/download/b13605/llama-b13605-bin-ubuntu-arm64.tar.gz", f.url(ToolchainMirrors()))
        assertEquals("https://ghfast.top/https://github.com/ggml-org/llama.cpp/releases/download/b13605/llama-b13605-bin-ubuntu-arm64.tar.gz",
            f.url(ToolchainMirrors(github = "https://ghfast.top/")))
    }

    @Test fun serverCommandBindsLocalhostAndHidesKey() {
        val cmd = LocalLlm.serverCommand(LocalLlm.LIGHT_MODEL, 8765, 8192, 4).last()
        assertTrue(cmd, cmd.contains("'--host' '127.0.0.1'"))
        assertTrue(cmd.contains("'-c' '8192'") && cmd.contains("'-t' '4'") && cmd.contains("'--jinja'") && cmd.contains("'-np' '1'"))
        assertTrue(cmd.contains(LocalLlm.MODELS_DIR + "/qwen2.5-coder-1.5b-instruct-q4_k_m.gguf"))
        assertTrue(cmd.startsWith("cd ${LocalLlm.INSTALL_DIR} && exec './llama-server'"))
        assertFalse(cmd.contains("api-key"))
        val env = LocalLlm.serverEnv("k123")
        assertEquals("k123", env["LLAMA_API_KEY"])
        assertEquals(LocalLlm.INSTALL_DIR, env["LD_LIBRARY_PATH"])
    }

    @Test fun installScriptIsAtomicAndCleansUp() {
        val s = LocalLlm.installScript()
        assertTrue(s.startsWith("set -e"))
        assertTrue(s.contains("--strip-components=1"))
        assertTrue(s.indexOf("mv ${LocalLlm.INSTALL_DIR}.unz ${LocalLlm.INSTALL_DIR}") > s.indexOf("tar -xzf"))
        assertTrue(s.contains("rm -f ${LocalLlm.guestArchive()}"))
        assertTrue(s.contains(LocalLlm.READY_MARKER))
        assertTrue(LocalLlm.aptCommand().contains("libgomp1"))
    }

    @Test fun threadsAndContextAreSane() {
        assertEquals(4, LocalLlm.threads(4, 8))
        assertEquals(4, LocalLlm.threads(0, 8))
        assertEquals(2, LocalLlm.threads(4, 2))
        assertEquals(6, LocalLlm.threads(6, 8))
        assertEquals(4, LocalLlm.threads(99, 8))
        assertEquals(8192, LocalLlm.context(0))
        assertEquals(16384, LocalLlm.context(16384))
        assertEquals(8192, LocalLlm.context(100))
    }

    @Test fun ramFitFor12GbPhone() {
        val ram = 11_500L // MB reported by a 12 GB phone
        assertEquals(LocalLlm.RamFit.OK, LocalLlm.ramFit(LocalLlm.DEFAULT_MODEL, ram))
        assertEquals(LocalLlm.RamFit.TIGHT, LocalLlm.ramFit(LocalLlm.model("qwen2.5-coder-7b")!!, ram))
        assertEquals(LocalLlm.RamFit.TOO_BIG, LocalLlm.ramFit(LocalLlm.model("qwen2.5-coder-7b")!!, 6_000L))
        assertEquals(LocalLlm.RamFit.OK, LocalLlm.ramFit(LocalLlm.model("qwen2.5-coder-7b")!!, -1L))
    }

    @Test fun requiredSpaceCountsEngineOnlyWhenMissing() {
        val m = LocalLlm.DEFAULT_MODEL
        assertTrue(LocalLlm.requiredSpace(m, true) > LocalLlm.requiredSpace(m, false))
        assertEquals(m.totalBytes + LocalLlm.MARGIN, LocalLlm.requiredSpace(m, false)) // 2.8: weights + vision projector
        assertEquals(LocalLlm.MARGIN, LocalLlm.requiredSpace(null, false))
    }

    @Test fun configAddsProviderAndAgentAndKeepsTheRest() {
        val spec = LocalLlm.ProviderSpec(listOf(LocalLlm.LIGHT_MODEL), 8765, "key1", 8192)
        val o = JSONObject(GuestSetup.opencodeConfig(true, """{"model":"opencode/big-pickle","provider":{"other":{"name":"x"}}}""", spec))
        assertEquals("opencode/big-pickle", o.getString("model"))
        assertTrue(o.getJSONObject("provider").has("other"))
        val p = o.getJSONObject("provider").getJSONObject(LocalLlm.PROVIDER_ID)
        assertEquals("@ai-sdk/openai-compatible", p.getString("npm"))
        assertEquals("آفلاین (روی گوشی)", p.getString("name"))
        assertEquals("http://127.0.0.1:8765/v1", p.getJSONObject("options").getString("baseURL"))
        assertEquals("key1", p.getJSONObject("options").getString("apiKey"))
        val model = p.getJSONObject("models").getJSONObject("qwen2.5-coder-1.5b")
        assertFalse(model.getBoolean("tool_call")) // 2.4.1: Coder 1.5B is chat-only
        assertEquals(8192, model.getJSONObject("limit").getInt("context"))
        val agent = o.getJSONObject("agent").getJSONObject(LocalLlm.AGENT_ID)
        assertEquals("primary", agent.getString("mode"))
        assertTrue(agent.getString("prompt").length < 600)
        assertFalse(agent.getJSONObject("tools").getBoolean("webfetch"))
        assertFalse(agent.getJSONObject("tools").has("bash"))
        assertEquals("allow", o.getJSONObject("permission").getString("bash"))
    }

    @Test fun configRemovesProviderWhenNoModel() {
        val spec = LocalLlm.ProviderSpec(listOf(LocalLlm.DEFAULT_MODEL), 8765, "k", 8192)
        val with = GuestSetup.opencodeConfig(false, null, spec)
        val without = JSONObject(GuestSetup.opencodeConfig(false, with, null))
        assertFalse(without.has("provider"))
        // 5.3: the agent section stays for armanx-fast; only the offline agents are removed with the model
        assertTrue(without.getJSONObject("agent").has(com.ayar.agent.chat.FastMode.AGENT_ID))
        assertFalse(without.getJSONObject("agent").has(LocalLlm.AGENT_ID))
        assertFalse(without.getJSONObject("agent").has(LocalLlm.CHAT_AGENT_ID))
        val keepOther = JSONObject(GuestSetup.opencodeConfig(false, """{"agent":{"mine":{"prompt":"p"}}}""", null))
        assertTrue(keepOther.getJSONObject("agent").has("mine"))
        assertTrue(keepOther.getJSONObject("agent").has(com.ayar.agent.chat.FastMode.AGENT_ID))
        assertFalse(JSONObject(GuestSetup.opencodeConfig(false, null, LocalLlm.ProviderSpec(emptyList(), 1, "k", 8192))).has("provider"))
    }

    @Test fun streamParsing() {
        assertEquals("Hel", LocalLlm.streamDelta("""data: {"choices":[{"index":0,"delta":{"content":"Hel"}}]}"""))
        assertNull(LocalLlm.streamDelta("""data: {"choices":[{"index":0,"delta":{"role":"assistant","content":null}}]}"""))
        assertNull(LocalLlm.streamDelta("data: [DONE]"))
        assertNull(LocalLlm.streamDelta(": keep-alive"))
        assertNull(LocalLlm.streamDelta("data: {broken"))
        assertTrue(LocalLlm.isDone("data: [DONE]"))
        val sp = LocalLlm.streamTimings("""data: {"choices":[{"delta":{}}],"timings":{"prompt_n":39,"prompt_per_second":47.5,"predicted_n":128,"predicted_per_second":19.4}}""")
        assertNotNull(sp)
        assertEquals(128, sp!!.genTokens)
        assertEquals(19.4, sp.genPerSec, 0.01)
        assertNull(LocalLlm.streamTimings("""data: {"choices":[]}"""))
    }

    @Test fun slotsParsing() {
        assertEquals(false, LocalLlm.slotsBusy("""[{"id":0,"n_ctx":8192,"is_processing":false}]"""))
        assertEquals(true, LocalLlm.slotsBusy("""[{"id":0,"is_processing":false},{"id":1,"is_processing":true}]"""))
        assertNull(LocalLlm.slotsBusy("""{"error":{"message":"Invalid API Key"}}"""))
        assertNull(LocalLlm.slotsBusy(null))
    }

    @Test fun idleWatchStopsOnlyWhenIdleLongEnough() {
        var now = 0L
        val w = IdleWatch { now }
        now = 9 * 60_000L
        assertFalse(w.shouldStop(10, false))
        now = 10 * 60_000L
        assertTrue(w.shouldStop(10, false))
        assertFalse(w.shouldStop(0, false)) // never
        assertFalse(w.shouldStop(10, true)) // busy resets the timer
        now += 5 * 60_000L
        assertFalse(w.shouldStop(10, null))
        w.touch(); now += 11 * 60_000L
        assertTrue(w.shouldStop(10, null))
    }

    /** Writes what the app would run, for the sandbox end-to-end check (AYAR_LLM_DUMP=<dir>). */
    @Test fun dumpForSandbox() {
        val dir = System.getenv("AYAR_LLM_DUMP") ?: return
        java.io.File(dir).mkdirs()
        val m = LocalLlm.model(System.getenv("AYAR_LLM_MODEL")) ?: LocalLlm.DEFAULT_MODEL
        java.io.File(dir, "install.sh").writeText(LocalLlm.installScript())
        java.io.File(dir, "apt.sh").writeText(LocalLlm.aptCommand() + "\n")
        java.io.File(dir, "serve.sh").writeText(LocalLlm.serverCommand(m, 8765, 8192, 2).last() + "\n")
        java.io.File(dir, "opencode.json").writeText(GuestSetup.opencodeConfig(true, null,
            LocalLlm.ProviderSpec(LocalLlm.MODELS.filter { it.id == m.id }, 8765, "sandboxkey", 8192)))
        for ((i, q) in listOf("سلام، پایتخت ایران کجاست؟", "یک تابع پایتون بنویس که فاکتوریل حساب کند.",
                "What is 17*23? Answer briefly.", "چرا آسمان آبی است؟ کوتاه توضیح بده.").withIndex())
            java.io.File(dir, "chat$i.json").writeText(LocalLlm.chatRequest(m, listOf("user" to q), 8192).toString())
        java.io.File(dir, "chat_multi.json").writeText(LocalLlm.chatRequest(m, listOf("user" to "سلام", "assistant" to "سلام! چطور می‌توانم کمک کنم؟",
            "user" to "یک جمله دربارهٔ تهران بگو.", "assistant" to "تهران پایتخت ایران و بزرگ‌ترین شهر آن است.", "user" to "و جمعیتش چقدر است؟"), 8192).toString())
        java.io.File(dir, "url.txt").writeText(m.url(null) + "\n" + LocalLlm.LLAMA.url(ToolchainMirrors()) + "\n")
    }
}
