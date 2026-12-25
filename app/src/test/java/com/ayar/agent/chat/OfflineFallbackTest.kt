package com.ayar.agent.chat

import com.ayar.agent.api.ModelInfo
import com.ayar.agent.api.ServerError
import com.ayar.agent.runtime.LocalLlm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 2.2: when the chat resends a failed message to the offline model. */
class OfflineFallbackTest {
    private val quota = ServerError("APIError", "You exceeded your current quota", 429)
    private val net = ServerError("UnknownError", "fetch failed: getaddrinfo ENOTFOUND api.example.com")

    @Test fun reasons() {
        assertEquals(OfflineFallback.Reason.QUOTA, OfflineFallback.reason(quota))
        assertEquals(OfflineFallback.Reason.QUOTA, OfflineFallback.reason(ServerError("x", "Rate limit reached for model")))
        assertEquals(OfflineFallback.Reason.NETWORK, OfflineFallback.reason(net))
        assertEquals(OfflineFallback.Reason.NETWORK, OfflineFallback.reason(ServerError("APIConnectionError", "Connection error.")))
        assertEquals(OfflineFallback.Reason.NETWORK, OfflineFallback.reason(ServerError("x", "upstream", 503)))
        assertEquals(OfflineFallback.Reason.NETWORK, OfflineFallback.reason(ServerError("x", "Request timed out")))
        assertNull(OfflineFallback.reason(ServerError("ContextOverflowError", "prompt is too long")))
        assertNull(OfflineFallback.reason(ServerError("APIError", "Invalid request: unknown field", 400)))
    }

    @Test fun decideNeedsEverything() {
        fun d(enabled: Boolean = true, ready: Boolean = true, provider: String? = "opencode", tried: Boolean = false, text: String? = "hi", e: ServerError = quota) =
            OfflineFallback.decide(enabled, ready, provider, e, tried, text)
        assertEquals(OfflineFallback.Reason.QUOTA, d())
        assertEquals(OfflineFallback.Reason.NETWORK, d(e = net, provider = null))
        assertNull(d(enabled = false))
        assertNull(d(ready = false))
        assertNull(d(provider = LocalLlm.PROVIDER_ID)) // the offline model itself failed: no loop
        assertNull(d(tried = true))
        assertNull(d(text = " "))
        assertNull(d(e = ServerError("x", "bad request", 400)))
    }

    @Test fun localModelsSortRightAfterOpenCode() {
        val ms = listOf(
            ModelInfo("anthropic", "claude", "Claude", "Anthropic", false),
            ModelInfo(LocalLlm.PROVIDER_ID, "qwen2.5-coder-1.5b", "Qwen", LocalLlm.PROVIDER_NAME, true),
            ModelInfo("opencode", "big-pickle", "Big Pickle", "OpenCode Zen", true),
        )
        val headers = ModelCatalog.arrange(ms, "", ModelCatalog.Filter.ALL, emptySet(), emptyList(), null)
            .filterIsInstance<ModelCatalog.Row.Header>().map { it.title }
        assertEquals(listOf("OpenCode Zen", LocalLlm.PROVIDER_NAME, "Anthropic"), headers)
    }

    @Test fun lastUserText() {
        val s = ChatState("s1")
        assertNull(s.lastUserText())
        s.addLocalUser("first"); s.addNotice("n"); s.addLocalUser("second")
        assertEquals("second", s.lastUserText())
    }
}
