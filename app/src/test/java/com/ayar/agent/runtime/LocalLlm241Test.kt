package com.ayar.agent.runtime

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.4.1 offline-model stabilization: request building, templates, history truncation, loop detection. */
class LocalLlm241Test {
    private val qwen3 = LocalLlm.model("qwen3-4b-instruct")!!
    private val coder = LocalLlm.LIGHT_MODEL

    // ---- catalog / routing ----

    @Test fun onlyQwen3RunsToolsAndCodersAreChatOnly() {
        assertFalse(qwen3.chatOnly)
        for (id in listOf("qwen2.5-coder-1.5b", "qwen2.5-coder-3b", "qwen2.5-coder-7b")) assertTrue(id, LocalLlm.model(id)!!.chatOnly)
        assertEquals(LocalLlm.AGENT_ID, LocalLlm.agentFor(qwen3))
        assertEquals(LocalLlm.CHAT_AGENT_ID, LocalLlm.agentFor(coder))
        assertEquals(LocalLlm.CHAT_AGENT_ID, LocalLlm.agentFor(null))
        assertEquals(1, LocalLlm.MODELS.count { it.light })
        assertTrue(coder.light && !coder.recommended)
    }

    @Test fun samplingFollowsModelCards() {
        val s = qwen3.sampling
        assertEquals(0.7, s.temperature, 1e-9); assertEquals(0.8, s.topP, 1e-9); assertEquals(20, s.topK); assertEquals(0.0, s.minP, 1e-9)
        val c = coder.sampling
        assertEquals(0.7, c.temperature, 1e-9); assertEquals(0.8, c.topP, 1e-9); assertEquals(20, c.topK); assertEquals(1.05, c.repeatPenalty, 1e-9)
    }

    @Test fun serverUsesModelTemplateAndSamplingDefaults() {
        val cmd = LocalLlm.serverCommand(qwen3, 8765, 8192, 4).last()
        assertTrue(cmd, cmd.contains("'--jinja'"))
        assertTrue(cmd.contains("'--temp' '0.7'") && cmd.contains("'--top-p' '0.8'") && cmd.contains("'--top-k' '20'"))
        assertTrue(cmd.contains("'--min-p' '0.0'") && cmd.contains("'--repeat-penalty' '1.05'"))
        assertTrue(cmd.contains("'-n' '${LocalLlm.MAX_OUTPUT}'"))
        assertFalse(cmd.contains("--chat-template")) // the GGUF's own template, never a hand-written one
        assertFalse(cmd.contains("--mlock"))
    }

    // ---- request ----

    @Test fun chatRequestUsesChatRolesAndSampling() {
        val b = LocalLlm.chatRequest(qwen3, listOf("user" to "سلام"), 8192)
        assertTrue(b.getBoolean("stream"))
        assertEquals("qwen3-4b-instruct", b.getString("model"))
        assertEquals(LocalLlm.CHAT_MAX_TOKENS, b.getInt("max_tokens"))
        assertEquals(0.7, b.getDouble("temperature"), 1e-9)
        assertEquals(20, b.getInt("top_k"))
        assertEquals(0.8, b.getDouble("top_p"), 1e-9)
        assertEquals(1.05, b.getDouble("repeat_penalty"), 1e-9)
        assertFalse(b.has("prompt")) // never raw completion
        val msgs = b.getJSONArray("messages")
        assertEquals(2, msgs.length())
        assertEquals("system", msgs.getJSONObject(0).getString("role"))
        assertTrue(msgs.getJSONObject(0).getString("content").contains("Persian"))
        assertEquals("user", msgs.getJSONObject(1).getString("role"))
        assertEquals("سلام", msgs.getJSONObject(1).getString("content"))
        val stops = b.getJSONArray("stop").toString()
        assertTrue(stops.contains("<|im_end|>") && stops.contains("<|endoftext|>"))
        // no template tokens leak into message text
        assertFalse(msgs.toString().contains("<|im_start|>"))
    }

    @Test fun systemPromptsAreShortAndAskForUsersLanguage() {
        for (p in listOf(LocalLlm.PLAIN_CHAT_SYSTEM, LocalLlm.CHAT_PROMPT, LocalLlm.SHORT_PROMPT)) {
            assertTrue(p, p.contains("user's language"))
            assertTrue(p.length < 600)
        }
        assertTrue(LocalLlm.CHAT_PROMPT.contains("cannot read or change files"))
    }

    @Test fun configRegistersChatOnlyAgentWithoutTools() {
        val spec = LocalLlm.ProviderSpec(listOf(coder, qwen3), 8765, "k", 8192)
        val o = JSONObject(GuestSetup.opencodeConfig(true, null, spec))
        val models = o.getJSONObject("provider").getJSONObject(LocalLlm.PROVIDER_ID).getJSONObject("models")
        assertFalse(models.getJSONObject(coder.id).getBoolean("tool_call"))
        assertTrue(models.getJSONObject(qwen3.id).getBoolean("tool_call"))
        val agents = o.getJSONObject("agent")
        val chat = agents.getJSONObject(LocalLlm.CHAT_AGENT_ID)
        for (t in listOf("bash", "read", "write", "edit")) assertFalse(t, chat.getJSONObject("tools").getBoolean(t))
        assertEquals(0.7, agents.getJSONObject(LocalLlm.AGENT_ID).getDouble("temperature"), 1e-9)
        val without = JSONObject(GuestSetup.opencodeConfig(false, o.toString(), null))
        // 5.3: armanx-fast always stays; removing the offline model removes only the offline agents
        assertTrue(without.getJSONObject("agent").has(com.ayar.agent.chat.FastMode.AGENT_ID))
        assertFalse(without.getJSONObject("agent").has(LocalLlm.AGENT_ID))
        assertFalse(without.getJSONObject("agent").has(LocalLlm.CHAT_AGENT_ID))
    }

    // ---- history ----

    @Test fun estimateCountsPersianDenser() {
        assertTrue(LocalLlm.estimateTokens("سلام دنیا سلام دنیا") > LocalLlm.estimateTokens("hello world hi you"))
        assertTrue(LocalLlm.estimateTokens("") > 0)
    }

    @Test fun historyKeepsEverythingWhenSmall() {
        val h = listOf("user" to "a", "assistant" to "b", "user" to "c")
        assertEquals(h, LocalLlm.fitHistory(h, 8192, "sys", 1024))
    }

    @Test fun historyDropsOldestTurnsToFitContext() {
        val h = ArrayList<Pair<String, String>>()
        repeat(40) { h.add("user" to "پرسش $it " + "متن ".repeat(200)); h.add("assistant" to "جواب $it " + "پاسخ ".repeat(200)) }
        h.add("user" to "آخرین پرسش")
        val fit = LocalLlm.fitHistory(h, 4096, LocalLlm.PLAIN_CHAT_SYSTEM, 1024)
        assertEquals("آخرین پرسش", fit.last().second)
        assertEquals("user", fit.first().first)
        assertTrue(fit.size < h.size)
        val used = fit.sumOf { LocalLlm.estimateTokens(it.second) }
        assertTrue("used $used", used <= 4096 - 1024)
    }

    @Test fun historyCapsTurnCount() {
        val h = (0 until 60).map { (if (it % 2 == 0) "user" else "assistant") to "x$it" } + listOf("user" to "last")
        val fit = LocalLlm.fitHistory(h, 32768, "s", 1024, maxTurns = 16)
        assertTrue(fit.size <= 16)
        assertEquals("last", fit.last().second)
        assertEquals("user", fit.first().first)
    }

    @Test fun hugeSingleMessageIsCutFromTheFront() {
        val big = "a".repeat(3000) + "THE END"
        val fit = LocalLlm.fitHistory(listOf("user" to big), 2048, "s", 1024)
        assertEquals(1, fit.size)
        assertTrue(fit[0].second.endsWith("THE END"))
        assertTrue(fit[0].second.length < big.length)
    }

    @Test fun emptyHistory() { assertTrue(LocalLlm.fitHistory(emptyList(), 8192, "s", 1024).isEmpty()) }

    // ---- stream parsing ----

    @Test fun streamFinishReason() {
        assertEquals("length", LocalLlm.streamFinish("""data: {"choices":[{"finish_reason":"length","delta":{}}]}"""))
        assertNull(LocalLlm.streamFinish("""data: {"choices":[{"finish_reason":null,"delta":{"content":"x"}}]}"""))
        assertNull(LocalLlm.streamFinish("data: [DONE]"))
        assertNull(LocalLlm.streamFinish(": ping"))
    }

    // ---- loop detection ----

    @Test fun detectsRepeatedSentence() {
        val s = "جواب اول. " + "این یک جملهٔ تکراری است که مدل تکرار می‌کند. ".repeat(3)
        assertTrue(LoopGuard.looping(s))
        val c = LoopGuard.clean(s)
        assertTrue(c, c.startsWith("جواب اول."))
        assertEquals(1, Regex("جملهٔ تکراری").findAll(c).count())
    }

    @Test fun detectsShortChunkLoopOnlyAfterFourCopies() {
        assertFalse(LoopGuard.looping("intro: " + "hello world! ".repeat(3)))
        assertTrue(LoopGuard.looping("intro: " + "hello world! ".repeat(5)))
    }

    @Test fun detectsRepeatedLines() {
        assertTrue(LoopGuard.looping("a\nprint(x)\nprint(x)\nprint(x)\nprint(x)\n"))
        assertEquals("a\nprint(x)", LoopGuard.clean("a\nprint(x)\nprint(x)\nprint(x)\nprint(x)\n"))
    }

    @Test fun normalAnswersAreNotLoops() {
        val code = """
            ```python
            def factorial(n):
                if n == 0:
                    return 1
                return n * factorial(n - 1)
            ```
            این تابع فاکتوریل را به صورت بازگشتی حساب می‌کند.
        """.trimIndent()
        assertFalse(LoopGuard.looping(code))
        assertFalse(LoopGuard.looping("| a | b |\n|---|---|\n| 1 | 2 |\n| 3 | 4 |"))
        assertFalse(LoopGuard.looping("=".repeat(80)))
        assertFalse(LoopGuard.looping("}\n}\n}\n}\n"))
        assertFalse(LoopGuard.looping("سلام! پایتخت ایران، **تهران** است."))
        assertNull(LoopGuard.repeatStart("1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15"))
    }

    @Test fun repeatStartKeepsOneCopy() {
        val s = "start " + "abcdefghijklmnop ".repeat(6)
        val i = LoopGuard.repeatStart(s)
        assertNotNull(i)
        assertEquals("start abcdefghijklmnop", s.substring(0, i!!).trimEnd())
    }
}
