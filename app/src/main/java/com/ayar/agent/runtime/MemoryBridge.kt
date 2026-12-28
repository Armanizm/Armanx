package com.ayar.agent.runtime

import android.content.Context
import com.ayar.agent.App
import com.ayar.agent.chat.ThreadMemory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * 4.0 «یک حافظه برای هر دو حالت»: the app side of the shared memory that both the online (OpenCode) and the offline
 * (llama.cpp) chat use, so whichever model answers sees the same profile, memories, rolling summary and project notes.
 * The rules are in [ThreadMemory] (pure); this object runs them: `armanx-mem` through [ToolkitInstaller.runTool], the
 * rolling summary of the main thread in filesDir/thread/rolling.txt, per-thread counters in the "armanx-thread" prefs
 * and `.armanx/notes.md` inside the built-in Linux. Every call is best effort: a failure never stops a chat.
 */
object MemoryBridge {
    private val app: Context get() = App.instance
    private val prefs get() = app.getSharedPreferences("armanx-thread", Context.MODE_PRIVATE)

    fun ready(): Boolean = runCatching { App.server.toolkit.memoryReady() }.getOrDefault(false)

    // ---------------------------------------------------------------- rolling summary of the main thread (both modes)

    private fun rollingFile() = File(app.filesDir, "thread/rolling.txt")

    fun rolling(): String = runCatching { rollingFile().takeIf { it.isFile }?.readText().orEmpty() }.getOrDefault("")

    @Synchronized fun addRolling(piece: String) {
        runCatching {
            val f = rollingFile(); f.parentFile?.mkdirs()
            f.writeText(ThreadMemory.appendRolling(rolling(), piece))
        }
    }

    /** «موضوع تازه»: the new thread starts without the old one's summary (the memory itself keeps it). */
    @Synchronized fun clearRolling() { runCatching { rollingFile().delete() } }

    // ---------------------------------------------------------------- per-thread counters

    fun summarized(thread: String): Int = prefs.getInt("sum:$thread", 0)
    fun setSummarized(thread: String, n: Int) = prefs.edit().putInt("sum:$thread", n).apply()
    fun compactedAt(thread: String): Int = prefs.getInt("compact:$thread", 0)
    fun setCompactedAt(thread: String, n: Int) = prefs.edit().putInt("compact:$thread", n).apply()

    // ---------------------------------------------------------------- recall / pin

    /** 5.12: memories that went into the last prompt block, for the «از حافظه استفاده شد» badge under the answer. */
    @Volatile var lastUsed: List<Memory.Item> = emptyList()
        private set
    @Volatile var lastTasteUsed: Boolean = false
        private set

    /** Profile + relevant memories as one prompt block ([Memory.promptBlock]), or null (not installed, nothing, error). */
    suspend fun recallBlock(query: String, budget: Int): String? = withContext(Dispatchers.IO) {
        if (query.isBlank() || !ready()) return@withContext null
        try {
            val res = App.server.toolkit.runTool(Memory.recallCommand(query))?.let { Memory.parseRecall(it) }
                ?.let { Memory.promptResult(it, budget) }
            lastUsed = res?.used.orEmpty()
            lastTasteUsed = res?.tasteUsed == true
            res?.block
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }

    /** «یادت باشه»: saves [fact] at once as a pinned memory; true when the CLI took it (new or already known). */
    suspend fun pin(fact: String, source: String): Boolean = withContext(Dispatchers.IO) {
        if (!ready() || Memory.looksSecret(fact)) return@withContext false
        try {
            val o = Memory.jsonOf(App.server.toolkit.runTool(Memory.addCommand(fact, "fact", pinned = true, source = source)))
            o != null && o.has("id") && !o.has("error")
        } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
    }

    // ---------------------------------------------------------------- summaries

    /** Where a summary came from (shown in logs and tests). */
    enum class Via { ONLINE, LOCAL, PLAIN }

    /**
     * Summarises [turns] (the turns since the last summary) and stores it: the rolling summary when [main], the shared
     * memory when [toMemory] (never for a private chat or with auto-remember off: the caller decides). Tries [online]
     * (the online model, when the caller can call it cheaply), then the on-phone model when it is already running, then
     * a plain «user asked X → answer Y» note, so nothing is lost. [segment] keeps every piece of one long thread
     * (`armanx-mem` keeps one summary per chat id).
     */
    suspend fun summarize(
        thread: String, segment: Int, title: String, source: String, turns: List<Pair<String, String>>,
        main: Boolean, toMemory: Boolean, online: (suspend (String) -> String?)? = null,
    ): Via? = withContext(Dispatchers.IO) {
        if (turns.isEmpty() || (!main && !toMemory)) return@withContext null
        val transcript = Memory.transcript(turns, 1800)
        var via = Via.PLAIN
        var sum: Memory.Summary? = null
        if (online != null) sum = try { online(transcript)?.let { Memory.parseSummary(it) } } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        if (sum != null) via = Via.ONLINE
        if (sum == null) { sum = localSummary(transcript); if (sum != null) via = Via.LOCAL }
        val clean = sum?.let { Memory.Summary(it.summary.ifBlank { ThreadMemory.plainNote(turns) }, Memory.dedupe(it.memories, emptyList()), it.taste) }
            ?: Memory.Summary(ThreadMemory.plainNote(turns), emptyList())
        if (clean.summary.isBlank() && clean.memories.isEmpty()) return@withContext null
        if (main) addRolling(clean.summary)
        if (toMemory && ready()) runCatching {
            val tk = App.server.toolkit
            val rel = "/tmp/armanx-mem-" + thread.filter { it.isLetterOrDigit() }.take(40) + "-$segment.json"
            tk.guestFile(rel).apply { parentFile?.mkdirs(); writeText(Memory.summaryJson(clean)) }
            tk.runTool(Memory.summarizeCommand(rel, "$thread#$segment", title.ifBlank { thread }, source))
            tk.guestFile(rel).delete()
        }
        via
    }

    /** The on-phone model writes the summary JSON, only when it is already running (never started just for this). */
    suspend fun localSummary(transcript: String): Memory.Summary? = withContext(Dispatchers.IO) {
        val llm = runCatching { App.server.llm }.getOrNull() ?: return@withContext null
        if (!llm.isRunning) return@withContext null
        val m = llm.runningModel ?: return@withContext null
        val s = App.hub.settings
        try {
            val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", Memory.SUMMARY_SYSTEM))
                .put(JSONObject().put("role", "user").put("content", transcript))
            val body = JSONObject().put("model", m.id).put("messages", msgs).put("stream", false)
                .put("max_tokens", 500).put("temperature", 0.3).put("cache_prompt", false)
            if (m.thinking) body.put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
            val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).connectTimeout(10, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS).build()
            val req = Request.Builder().url(LocalLlm.baseUrl(s.offlinePort) + "/chat/completions")
                .header("Authorization", "Bearer " + s.ensureOfflineApiKey())
                .post(body.toString().toRequestBody("application/json".toMediaType())).build()
            val answer = http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@withContext null
                JSONObject(r.body?.string().orEmpty()).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
            }
            llm.touch()
            Memory.parseSummary(answer)
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }

    // ---------------------------------------------------------------- per-project notes (.armanx/notes.md)

    /** The notes file of a project folder of the built-in Linux, or null (not a project / no Linux). */
    private fun notesFile(projectDir: String?): File? {
        if (!ThreadMemory.isProjectDir(projectDir, GuestSetup.PROJECTS)) return null
        val rt = runCatching { App.server.runtime }.getOrNull() ?: return null
        if (!rt.isInstalled) return null
        return rt.guest(projectDir!!.trimEnd('/') + "/" + ThreadMemory.NOTES_FILE)
    }

    /** The newest part of a project's notes (what the agent reads at chat start). */
    fun readNotes(projectDir: String?): String? = runCatching {
        notesFile(projectDir)?.takeIf { it.isFile }?.readText()?.let { ThreadMemory.notesTail(it) }
    }.getOrNull()

    /** Appends one dated line after a run (creates the file with a short header). */
    @Synchronized fun appendNote(projectDir: String?, mode: String, text: String) {
        if (text.isBlank()) return
        runCatching {
            val f = notesFile(projectDir) ?: return
            if (!f.parentFile!!.isDirectory && !f.parentFile!!.parentFile!!.isDirectory) return // the project folder is gone
            f.parentFile?.mkdirs()
            if (!f.isFile) f.writeText(ThreadMemory.NOTES_HEADER)
            f.appendText(ThreadMemory.notesLine(System.currentTimeMillis(), mode, text) + "\n")
        }
    }
}
