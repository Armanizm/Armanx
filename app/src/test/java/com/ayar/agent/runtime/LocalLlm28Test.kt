package com.ayar.agent.runtime

import com.ayar.agent.chat.OfflineAttachment
import com.ayar.agent.chat.OfflineChat
import com.ayar.agent.chat.OfflineChatStore
import com.ayar.agent.chat.OfflineFiles
import com.ayar.agent.chat.OfflineImages
import com.ayar.agent.chat.OfflineMessage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.8: engine pin, Qwen3.5 / Gemma 4 catalog, update-safe selection, pictures in requests, thinking, OpenCode vision. */
class LocalLlm28Test {
    private val hex64 = Regex("^[0-9a-f]{64}$")
    private val q35 = LocalLlm.model("qwen3.5-4b")!!
    private val gemma = LocalLlm.model("gemma-4-e4b")!!
    private val qwen3 = LocalLlm.model("qwen3-4b-instruct")!!

    @Test fun enginePinnedToB13605WithMirror() {
        assertEquals("b13605", LocalLlm.LLAMA_TAG)
        assertEquals("d4417393e0bac2781f15fa774c7492c9d4a980618d6252b92c7b437118b574da", LocalLlm.LLAMA.sha256)
        assertEquals(20_221_305L, LocalLlm.LLAMA.sizeBytes)
        assertEquals("https://ghfast.top/https://github.com/ggml-org/llama.cpp/releases/download/b13605/llama-b13605-bin-ubuntu-arm64.tar.gz",
            LocalLlm.LLAMA.url(ToolchainMirrors(github = "https://ghfast.top/")))
        assertEquals("/opt/armanx-llm/llama-b13435", LocalLlm.LEGACY_INSTALL_DIR)
        // the new engine replaces the old one only after it is unpacked and in place
        val s = LocalLlm.installScript()
        assertTrue(s.indexOf("rm -rf ${LocalLlm.LEGACY_INSTALL_DIR}") > s.indexOf("mv ${LocalLlm.INSTALL_DIR}.unz ${LocalLlm.INSTALL_DIR}"))
    }

    @Test fun newModelsArePinnedWithVisionProjectors() {
        for (m in listOf(q35, gemma)) {
            assertTrue(m.id, Regex("^[0-9a-f]{40}$").matches(m.revision))
            assertTrue(hex64.matches(m.sha256))
            val p = m.mmproj!!
            assertTrue(hex64.matches(p.sha256))
            assertTrue(m.vision && m.needsNewEngine && m.agentTools)
            assertEquals(m.sizeBytes + p.sizeBytes, m.totalBytes)
            assertTrue(m.mmprojGuestPath!!.startsWith(LocalLlm.MODELS_DIR + "/"))
        }
        assertEquals("https://hf-mirror.com/unsloth/Qwen3.5-4B-GGUF/resolve/e87f176479d0855a907a41277aca2f8ee7a09523/mmproj-F16.gguf",
            q35.mmprojUrl("https://hf-mirror.com/"))
        // the generic upstream name is stored under a unique local name
        assertEquals("Qwen3.5-4B-mmproj-F16.gguf", q35.mmproj!!.localName)
        val names = LocalLlm.MODELS.flatMap { listOfNotNull(it.fileName, it.mmproj?.localName) }
        assertEquals(names.size, names.toSet().size)
    }

    @Test fun catalogDefaultsAndLegacy() {
        assertEquals("qwen3.5-4b", LocalLlm.DEFAULT_MODEL.id)
        assertEquals(1, LocalLlm.MODELS.count { it.recommended })
        assertTrue(qwen3.legacy && !qwen3.recommended && qwen3.agentTools)
        assertTrue(gemma.stronger && gemma.slow && !gemma.legacy)
        assertTrue(LocalLlm.MODELS.filter { it.legacy }.none { it.needsNewEngine })
        // every model of 2.7 is still in the catalog with the same file and checksum (existing downloads stay valid)
        assertEquals("3605803b982cb64aead44f6c1b2ae36e3acdb41d8e46c8a94c6533bc4c67e597", qwen3.sha256)
        for (id in listOf("qwen2.5-coder-1.5b", "qwen2.5-coder-3b", "qwen3-4b-instruct", "qwen2.5-coder-7b")) assertNotNull(id, LocalLlm.model(id))
    }

    @Test fun migrationKeepsTheUsersModel() {
        // saved choice wins, even while Qwen3.5 is installed too
        assertEquals("qwen3-4b-instruct", LocalLlm.resolveSelected("qwen3-4b-instruct", setOf("qwen3-4b-instruct", "qwen3.5-4b")).id)
        // nothing saved (2.4.1–2.7 default was never written): the installed old default, not a download
        assertEquals("qwen3-4b-instruct", LocalLlm.resolveSelected(null, setOf("qwen3-4b-instruct")).id)
        assertEquals("qwen2.5-coder-3b", LocalLlm.resolveSelected(null, setOf("qwen2.5-coder-3b")).id)
        // a fresh install gets the new default; an unknown saved id falls back the same way
        assertEquals("qwen3.5-4b", LocalLlm.resolveSelected(null, emptySet()).id)
        assertEquals("qwen3-4b-instruct", LocalLlm.resolveSelected("gone-model", setOf("qwen3-4b-instruct")).id)
    }

    @Test fun upgradeAndCleanupHintsAreOneTimeAndManual() {
        assertTrue(LocalLlm.suggestUpgrade(setOf("qwen3-4b-instruct"), dismissed = false))
        assertFalse(LocalLlm.suggestUpgrade(setOf("qwen3-4b-instruct"), dismissed = true))
        assertFalse(LocalLlm.suggestUpgrade(emptySet(), dismissed = false)) // new users just see the catalog
        assertFalse(LocalLlm.suggestUpgrade(setOf("qwen3-4b-instruct", "qwen3.5-4b"), dismissed = false))
        assertEquals("qwen3-4b-instruct", LocalLlm.suggestDeleteOld(setOf("qwen3-4b-instruct", "qwen3.5-4b"), false)?.id)
        assertNull(LocalLlm.suggestDeleteOld(setOf("qwen3-4b-instruct", "qwen3.5-4b"), true))
        assertNull(LocalLlm.suggestDeleteOld(setOf("qwen3-4b-instruct"), false))
    }

    @Test fun oldEngineRunsOldModelsUntilTheNewOneIsThere() {
        assertEquals(LocalLlm.LEGACY_INSTALL_DIR, LocalLlm.engineDirFor(qwen3, newReady = false, legacyReady = true))
        assertNull(LocalLlm.engineDirFor(q35, newReady = false, legacyReady = true))
        assertEquals(LocalLlm.INSTALL_DIR, LocalLlm.engineDirFor(qwen3, newReady = true, legacyReady = true))
        assertNull(LocalLlm.engineDirFor(qwen3, newReady = false, legacyReady = false))
        val legacyCmd = LocalLlm.serverCommand(qwen3, 8765, 8192, 4, LocalLlm.LEGACY_INSTALL_DIR).last()
        assertTrue(legacyCmd.startsWith("cd ${LocalLlm.LEGACY_INSTALL_DIR} && exec"))
        // nothing the old engine might not know is passed to an old model
        assertFalse(legacyCmd.contains("--reasoning") || legacyCmd.contains("--mmproj") || legacyCmd.contains("--presence-penalty"))
        assertEquals(LocalLlm.LEGACY_INSTALL_DIR, LocalLlm.serverEnv("k", LocalLlm.LEGACY_INSTALL_DIR)["LD_LIBRARY_PATH"])
    }

    @Test fun visionModelServerFlags() {
        val cmd = LocalLlm.serverCommand(q35, 8765, 8192, 4).last()
        assertTrue(cmd, cmd.contains("'--mmproj' '/root/.armanx/models/Qwen3.5-4B-mmproj-F16.gguf'"))
        assertTrue(cmd.contains("'--image-max-tokens' '256'"))
        assertTrue(cmd.contains("'--reasoning' 'off'")) // non-thinking by default (phone speed)
        assertTrue(cmd.contains("'--presence-penalty' '1.5'") && cmd.contains("'--temp' '0.7'") && cmd.contains("'--top-p' '0.8'"))
        assertTrue(LocalLlm.serverCommand(q35, 8765, 8192, 4, imageTokens = 512).last().contains("'--image-max-tokens' '512'"))
        val g = LocalLlm.serverCommand(gemma, 8765, 8192, 4).last()
        assertTrue(g.contains("'--temp' '1.0'") && g.contains("'--top-k' '64'") && g.contains("mmproj-gemma-4-E4B-it-Q8_0.gguf"))
        assertFalse(g.contains("--reasoning"))
    }

    @Test fun requiredSpaceCountsTheProjector() {
        assertTrue(LocalLlm.requiredSpace(q35, false) >= q35.sizeBytes + q35.mmproj!!.sizeBytes)
    }

    @Test fun imageRequestBodyIsOpenAiFormat() {
        val url = OfflineImages.dataUrl(byteArrayOf(1, 2, 3))
        assertEquals("data:image/jpeg;base64,AQID", url)
        val turns = listOf(LocalLlm.Turn("user", "این عکس چیست؟", listOf(url)))
        val b = LocalLlm.chatRequestTurns(q35, turns, 8192)
        val user = b.getJSONArray("messages").getJSONObject(1)
        val parts = user.getJSONArray("content")
        assertEquals("image_url", parts.getJSONObject(0).getString("type"))
        assertEquals(url, parts.getJSONObject(0).getJSONObject("image_url").getString("url"))
        assertEquals("text", parts.getJSONObject(1).getString("type"))
        assertEquals("این عکس چیست؟", parts.getJSONObject(1).getString("text"))
        assertEquals(1.5, b.getDouble("presence_penalty"), 1e-9)
        assertFalse(b.getJSONObject("chat_template_kwargs").getBoolean("enable_thinking"))
        assertEquals(LocalLlm.CHAT_MAX_TOKENS, b.getInt("max_tokens"))
        // a text-only model never gets picture parts (a short note instead)
        val t = LocalLlm.chatRequestTurns(qwen3, turns, 8192).getJSONArray("messages").getJSONObject(1)
        assertTrue(t.get("content") is String)
        assertTrue(t.getString("content").startsWith(LocalLlm.IMAGE_DROPPED_NOTE))
        assertFalse(LocalLlm.chatRequestTurns(qwen3, turns, 8192).has("chat_template_kwargs"))
        // Gemma: no Qwen stop strings
        assertFalse(LocalLlm.chatRequestTurns(gemma, turns, 8192).has("stop"))
    }

    @Test fun onlyTheNewestPicturesGo() {
        val u = { i: Int -> "data:image/jpeg;base64,$i" }
        val turns = listOf(
            LocalLlm.Turn("user", "a", listOf(u(1), u(2), u(3))), LocalLlm.Turn("assistant", "ok"),
            LocalLlm.Turn("user", "b", listOf(u(4), u(5), u(6))),
        )
        val fit = LocalLlm.fitTurns(turns, 16384, "s", 1024, vision = true, imageTokens = 256)
        assertEquals(listOf(u(3)), fit[0].images)
        assertTrue(fit[0].text.startsWith(LocalLlm.IMAGE_DROPPED_NOTE))
        assertEquals(listOf(u(4), u(5), u(6)), fit[2].images)
        assertEquals(LocalLlm.MAX_IMAGES_PER_REQUEST, fit.sumOf { it.images.size })
        // pictures cost context: with a small context the old turn is dropped, the newest stays
        val small = LocalLlm.fitTurns(turns, 2048, "s", 1024, vision = true, imageTokens = 256)
        assertEquals("b", small.last().text)
        assertTrue(small.size < 3)
    }

    @Test fun thinkingSwitch() {
        val b = LocalLlm.chatRequestTurns(q35, listOf(LocalLlm.Turn("user", "17×23?")), 8192, thinking = true)
        assertTrue(b.getJSONObject("chat_template_kwargs").getBoolean("enable_thinking"))
        assertEquals(1.0, b.getDouble("temperature"), 1e-9) // model card: thinking mode
        assertEquals(0.95, b.getDouble("top_p"), 1e-9)
        assertEquals(LocalLlm.CHAT_MAX_TOKENS + LocalLlm.THINKING_EXTRA_TOKENS, b.getInt("max_tokens"))
        assertNull(LocalLlm.streamReasoning("data: {\"choices\":[{\"delta\":{\"content\":\"x\"}}]}"))
        assertEquals("hmm", LocalLlm.streamReasoning("data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"hmm\"}}]}"))
        assertNull(LocalLlm.streamDelta("data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"hmm\"}}]}"))
        assertNull(LocalLlm.streamReasoning("data: [DONE]"))
    }

    @Test fun openCodeGetsVisionModalitiesAndToolkitPrompt() {
        val o = JSONObject()
        LocalLlm.applyToConfig(o, LocalLlm.ProviderSpec(listOf(q35, qwen3), 8765, "k", 8192, listOf("armanx-ocr", "pdftotext")))
        val models = o.getJSONObject("provider").getJSONObject(LocalLlm.PROVIDER_ID).getJSONObject("models")
        val v = models.getJSONObject("qwen3.5-4b")
        assertTrue(v.getBoolean("attachment"))
        assertEquals("image", v.getJSONObject("modalities").getJSONArray("input").getString(1))
        assertFalse(models.getJSONObject("qwen3-4b-instruct").has("modalities"))
        val prompt = o.getJSONObject("agent").getJSONObject(LocalLlm.AGENT_ID).getString("prompt")
        assertTrue(prompt.startsWith(LocalLlm.SHORT_PROMPT))
        assertTrue(prompt.contains("armanx-ocr") && prompt.contains("pdftotext"))
        assertTrue(LocalLlm.estimateTokens(prompt) - LocalLlm.estimateTokens(LocalLlm.SHORT_PROMPT) < 60) // stays small
        val bare = JSONObject(); LocalLlm.applyToConfig(bare, LocalLlm.ProviderSpec(listOf(qwen3), 8765, "k", 8192))
        assertEquals(LocalLlm.SHORT_PROMPT, bare.getJSONObject("agent").getJSONObject(LocalLlm.AGENT_ID).getString("prompt"))
    }

    // ---- offline chat pictures ----

    @Test fun downscaleMath() {
        assertEquals(1024 to 768, OfflineImages.fitWithin(4000, 3000))
        assertEquals(576 to 1024, OfflineImages.fitWithin(1080, 1920))
        assertEquals(800 to 600, OfflineImages.fitWithin(800, 600))
        assertEquals(0 to 0, OfflineImages.fitWithin(0, 10))
        assertEquals(4, OfflineImages.sampleSize(8160, 6120)) // 50 MP → decode at 2040, then scale to 1024
        assertEquals(1, OfflineImages.sampleSize(1500, 1000))
        assertTrue(maxOf(8160, 6120) / OfflineImages.sampleSize(8160, 6120) >= OfflineImages.MAX_SIDE)
        assertEquals(90, OfflineImages.exifDegrees(6)); assertEquals(270, OfflineImages.exifDegrees(8)); assertEquals(0, OfflineImages.exifDegrees(1))
    }

    @Test fun storedPicturePathsAndCap() {
        assertEquals("abc/x1.jpg", OfflineImages.relPath("abc", "x1.jpg"))
        assertNull(OfflineImages.relPath("..", "x.jpg"))
        assertNull(OfflineImages.relPath("abc", "../x.jpg"))
        assertNull(OfflineImages.file(java.io.File("/data"), "a/b/c.jpg"))
        val stored = listOf(OfflineImages.Stored("a/1.jpg", 60, 1), OfflineImages.Stored("a/2.jpg", 60, 3), OfflineImages.Stored("b/3.jpg", 60, 2))
        assertEquals(emptyList<String>(), OfflineImages.pruneOrder(stored, 20, cap = 200))
        assertEquals(listOf("a/1.jpg", "b/3.jpg"), OfflineImages.pruneOrder(stored, 100, cap = 200))
        assertEquals(listOf("b/3.jpg", "a/2.jpg"), OfflineImages.pruneOrder(stored, 100, cap = 200, protect = setOf("a/1.jpg")).take(2))
    }

    @Test fun savedChatKeepsPictureReferences() {
        val c = OfflineChat.new(1000L)
        val pic = OfflineAttachment("photo.jpg", OfflineAttachment.Kind.IMAGE, "", 123_456L, false, c.id + "/abc.jpg")
        c.messages += OfflineMessage("user", "چیست؟", "چیست؟", listOf(pic), 1L)
        val back = OfflineChatStore.parse(OfflineChatStore.toJson(c))!!
        val f = back.messages[0].files[0]
        assertEquals(OfflineAttachment.Kind.IMAGE, f.kind)
        assertEquals(c.id + "/abc.jpg", f.image)
        // a tampered path is dropped on load
        val evil = OfflineChatStore.toJson(c).replace(c.id + "/abc.jpg", "../../shared_prefs/x.xml")
        assertNull(OfflineChatStore.parse(evil)!!.messages[0].files[0].image)
        // pictures go as data URLs; a missing stored copy leaves a note
        val turns = back.turns { rel -> if (rel.endsWith("abc.jpg")) "data:image/jpeg;base64,AA==" else null }
        assertEquals(listOf("data:image/jpeg;base64,AA=="), turns[0].images)
        val gone = back.turns { null }
        assertTrue(gone[0].images.isEmpty() && gone[0].text.startsWith(LocalLlm.IMAGE_DROPPED_NOTE))
        // pictures are not text blocks and not 📎 lines (they show as thumbnails)
        assertEquals("q", OfflineFiles.compose("q", listOf(pic), 1000) { _, _ -> "" }.content)
        assertEquals("q", OfflineFiles.shown("q", listOf(pic)))
        assertEquals("abc", OfflineChatStore.imagesDir(java.io.File("/f"), "abc").name)
    }

    @Test fun wavHeaderAndTranscript() {
        val h = OfflineImages.wavHeader(32000)
        assertEquals(44, h.size)
        assertEquals("RIFF", String(h, 0, 4)); assertEquals("WAVE", String(h, 8, 4)); assertEquals("data", String(h, 36, 4))
        val bb = java.nio.ByteBuffer.wrap(h).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + 32000, bb.getInt(4)); assertEquals(16000, bb.getInt(24)); assertEquals(32000, bb.getInt(28))
        assertEquals(1, bb.getShort(22).toInt()); assertEquals(16, bb.getShort(34).toInt()); assertEquals(32000, bb.getInt(40))
        assertEquals("سلام دنیا!", OfflineImages.cleanTranscript("read_audio_data: x\n\n [BLANK_AUDIO]\n سلام دنیا! \n"))
        assertEquals("", OfflineImages.cleanTranscript("(music)"))
    }

    /** Writes what 2.8 runs, for the sandbox check (AYAR_28_DUMP=<dir>). */
    @Test fun dumpForSandbox() {
        val dir = System.getenv("AYAR_28_DUMP") ?: return
        val d = java.io.File(dir); d.mkdirs()
        java.io.File(d, "install-llama.sh").writeText(LocalLlm.installScript())
        for (m in listOf(q35, gemma, qwen3)) java.io.File(d, "serve-${m.id}.sh").writeText(LocalLlm.serverCommand(m, 8765, 8192, 2).last() + "\n")
        val tk = listOf("armanx-ocr", "armanx-stt", "armanx-tts", "armanx-wiki", "pdftotext", "pandoc", "rg")
        java.io.File(d, "opencode.json").writeText(GuestSetup.opencodeConfig(true, null, LocalLlm.ProviderSpec(listOf(q35), 8765, "testkey", 8192, tk)))
        java.io.File(d, "AGENTS.md").writeText(GuestSetup.agentsMd(false, tk))
        for (item in Toolkit.ITEMS) {
            val p = Toolkit.plan(listOf(item), if (item.id == "wiki") "zim-fa-top-mini" else null) { false }
            java.io.File(d, "tk-${item.id}-apt.sh").writeText(if (p.apt.isEmpty()) "true\n" else Toolkit.aptCommand(p.apt) + "\n")
            java.io.File(d, "tk-${item.id}-setup.sh").writeText(p.script)
            java.io.File(d, "tk-${item.id}-downloads.txt").writeText(p.downloads.joinToString("") { "${it.url(null, null)} ${it.downloadPath} ${it.sha256}\n" })
            java.io.File(d, "tk-${item.id}-remove.sh").writeText(Toolkit.uninstallScript(item, Toolkit.ITEMS))
        }
    }
}
