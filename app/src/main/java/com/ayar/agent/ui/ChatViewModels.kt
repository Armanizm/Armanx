package com.ayar.agent.ui

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import com.ayar.agent.api.FileAttachment
import com.ayar.agent.chat.ChatState
import com.ayar.agent.chat.OfflineAttachment
import com.ayar.agent.chat.OfflineChat
import kotlinx.coroutines.Job
import org.json.JSONObject
import java.io.File
import java.util.Collections

/**
 * 3.6: the chat screens' UI state lives in a ViewModel (gradual adoption, not a rewrite). The ViewModel survives
 * configuration changes; the few keys below go into [SavedStateHandle] so the screen comes back the same after Android
 * killed the process: the session, the composer draft, the attachments (as paths of small JSON files in
 * filesDir/chat-drafts, because a picked file's extracted text or data URL is too big for the saved-state bundle),
 * the scroll position and the id of a run that was streaming. Process-wide services (server connections, the
 * llama-server process, AgentRunner) stay in App.hub / App.server.
 */
object ChatKeys {
    const val SESSION = "session"
    const val DRAFT = "draft"
    const val ATTACHMENTS = "attachments"
    const val SCROLL = "scroll"
    const val RUN = "run"
    const val PARTIAL = "partial"
    const val PROMPT = "runPrompt"
    /** The saved partial answer is capped so the saved-state bundle stays small (TransactionTooLargeException). */
    const val PARTIAL_MAX = 48_000
}

/** A run that was streaming when the process died: its partial answer and the question it answered. */
data class InterruptedRun(val runId: String, val sessionId: String, val partial: String, val prompt: String)

/**
 * Ids of the runs streaming in this process. After process death the set is empty again, so a run id found in the
 * saved state but not here was cut off by the process dying (not by a configuration change or a destroyed activity).
 */
object LiveRuns {
    private val ids = Collections.synchronizedSet(HashSet<String>())
    fun add(id: String) { ids += id }
    fun remove(id: String) { ids -= id }
    operator fun contains(id: String) = id in ids
    /** Tests: what a new process sees. */
    fun clear() = ids.clear()
}

abstract class ChatViewModelBase(app: Application, protected val saved: SavedStateHandle) : AndroidViewModel(app) {
    var sessionId: String?
        get() = saved[ChatKeys.SESSION]
        set(v) { saved[ChatKeys.SESSION] = v }
    var draft: String
        get() = saved[ChatKeys.DRAFT] ?: ""
        set(v) { if (v != draft) saved[ChatKeys.DRAFT] = v }
    /** Scroll anchor: the ScrollView's y (offline) or the first visible row (online). -1 = follow the end. */
    var scrollAnchor: Int
        get() = saved[ChatKeys.SCROLL] ?: -1
        set(v) { saved[ChatKeys.SCROLL] = v }
    val attachmentPaths: List<String> get() = saved.get<ArrayList<String>>(ChatKeys.ATTACHMENTS).orEmpty()
    /** The id of the run streaming now (null when idle). */
    val runId: String? get() = saved[ChatKeys.RUN]
    /** True for the first screen after a restore from saved state (the anchor/draft are applied once). */
    var restored: Boolean = saved.contains(ChatKeys.SESSION) || saved.contains(ChatKeys.DRAFT)

    /** A run the process lost (see [LiveRuns]); the screen shows «ادامه» / «تلاش دوباره» until the user picks one. */
    var interrupted: InterruptedRun? = null
        private set

    init {
        val r: String? = saved[ChatKeys.RUN]
        if (r != null && r !in LiveRuns) {
            interrupted = InterruptedRun(r, r.substringBefore('|'), saved[ChatKeys.PARTIAL] ?: "", saved[ChatKeys.PROMPT] ?: "")
        }
    }

    protected val draftDir: File get() = File(getApplication<Application>().filesDir, "chat-drafts")

    fun beginRun(session: String, prompt: String): String {
        resolveInterrupted()
        val id = session + "|" + System.nanoTime()
        LiveRuns.add(id)
        saved[ChatKeys.RUN] = id
        saved[ChatKeys.PARTIAL] = ""
        saved[ChatKeys.PROMPT] = prompt.take(ChatKeys.PARTIAL_MAX)
        return id
    }

    /** The answer so far (main thread; called at most a few times a second while streaming). */
    fun progress(partial: String) {
        if (saved.get<String>(ChatKeys.RUN) != null) saved[ChatKeys.PARTIAL] = partial.takeLast(ChatKeys.PARTIAL_MAX)
    }

    fun endRun(id: String? = runId) {
        if (id == null || id != runId) return
        LiveRuns.remove(id)
        saved.remove<String>(ChatKeys.RUN); saved.remove<String>(ChatKeys.PARTIAL); saved.remove<String>(ChatKeys.PROMPT)
    }

    fun resolveInterrupted() {
        val i = interrupted ?: return
        interrupted = null
        if (runId == i.runId) { saved.remove<String>(ChatKeys.RUN); saved.remove<String>(ChatKeys.PARTIAL); saved.remove<String>(ChatKeys.PROMPT) }
    }

    /** Writes each item as one small JSON file and keeps only their paths in the saved state. */
    protected fun <T> writeDrafts(prefix: String, items: List<T>, json: (T) -> JSONObject) {
        val old = attachmentPaths
        val paths = ArrayList<String>()
        if (items.isNotEmpty()) {
            runCatching { draftDir.mkdirs() }
            items.forEachIndexed { i, it ->
                val f = File(draftDir, "$prefix-${sessionId ?: "new"}-$i.json")
                if (runCatching { f.writeText(json(it).toString()) }.isSuccess) paths += f.absolutePath
            }
        }
        old.filter { it !in paths }.forEach { runCatching { File(it).delete() } }
        saved[ChatKeys.ATTACHMENTS] = paths
    }

    protected fun <T> readDrafts(parse: (JSONObject) -> T?): List<T> =
        attachmentPaths.mapNotNull { p -> runCatching { parse(JSONObject(File(p).readText())) }.getOrNull() }
}

/** What a streaming answer draws on: the activity showing the chat now (null while none is). */
interface StreamUi {
    fun streamShow(index: Int, text: String, status: CharSequence?, error: Boolean)
    fun streamLoading()
    fun streamScroll()
    fun streamState()
}

/** 3.6: the offline chat's state (was fields of OfflineChatActivity). */
class OfflineChatViewModel(app: Application, saved: SavedStateHandle) : ChatViewModelBase(app, saved) {
    var chat: OfflineChat = OfflineChat.new()
        set(v) { field = v; sessionId = v.id }
    /** Files waiting in the composer; call [savePending] after a change. */
    val pending = ArrayList<OfflineAttachment>()
    /** True once a screen loaded the chat into this ViewModel (a recreated activity then keeps it as it is). */
    var loaded = false

    // the streaming answer (2.4–2.8 fields of the activity): kept here so a recreated activity can stop it or show it
    @Volatile var job: Job? = null
    @Volatile var call: okhttp3.Call? = null
    @Volatile var stopReason: String? = null
    @Volatile var firstAt = 0L
    @Volatile var lastAt = 0L
    @Volatile var pendingRender = false
    @Volatile var thoughtChars = 0
    @Volatile var streamIndex = -1
    var ui: StreamUi? = null
    /** The last frame drawn for the streaming answer (a recreated screen draws it at once). */
    var lastShown: Triple<String, CharSequence?, Boolean>? = null
    val main = Handler(Looper.getMainLooper())

    val streaming: Boolean get() = job?.isActive == true

    fun show(index: Int, text: String, status: CharSequence? = null, error: Boolean = false) {
        lastShown = Triple(text, status, error)
        ui?.streamShow(index, text, status, error)
    }

    /** Pending agent approval (offline agent mode), by its tool call id; process-wide state stays in AgentRunner. */
    val pendingApprovalIds: List<String>
        get() = com.ayar.agent.agent.AgentRunner.current?.takeIf { it.chat.id == chat.id }?.pending?.let { listOf(it.step.toString()) }.orEmpty()

    fun savePending() = writeDrafts("offline", pending) { f ->
        JSONObject().put("name", f.name).put("kind", f.kind.name).put("text", f.text).put("size", f.size).put("cut", f.cut)
            .put("image", f.image ?: "").put("zip", f.zip ?: "").put("zipFiles", f.zipFiles)
    }

    /** The attachments saved before the process died (empty when there were none). */
    fun restorePending(): List<OfflineAttachment> = readDrafts { o ->
        val kind = runCatching { OfflineAttachment.Kind.valueOf(o.optString("kind")) }.getOrDefault(OfflineAttachment.Kind.TEXT)
        OfflineAttachment(o.optString("name", "file"), kind, o.optString("text"), o.optLong("size"), o.optBoolean("cut"),
            o.optString("image").takeIf { it.isNotBlank() }, o.optString("zip").takeIf { it.isNotBlank() }, o.optInt("zipFiles", 0))
    }

    override fun onCleared() { ui = null }
}

/** 3.6: the online (OpenCode) chat's state (was fields of ChatActivity). */
class ChatViewModel(app: Application, saved: SavedStateHandle) : ChatViewModelBase(app, saved) {
    class Pending(val file: FileAttachment, val thumb: android.graphics.Bitmap?)
    /** The messages of [sessionId]; kept across configuration changes so a rotation does not reload them. */
    var state: ChatState? = null
    val attachments = ArrayList<Pending>()

    fun stateFor(id: String): ChatState = state?.takeIf { it.sessionId == id } ?: ChatState(id).also { state = it }

    fun pendingApprovalIds(hub: com.ayar.agent.AgentHub): List<String> =
        hub.pendingPermissions.values.filter { it.sessionId == sessionId }.map { it.id }

    fun saveAttachments() = writeDrafts("online", attachments) { p ->
        JSONObject().put("name", p.file.name).put("mime", p.file.mime).put("dataUrl", p.file.dataUrl).put("size", p.file.size)
    }

    fun restoreAttachments(): List<Pending> = readDrafts { o ->
        Pending(FileAttachment(o.optString("name", "file"), o.optString("mime"), o.optString("dataUrl"), o.optLong("size")), null)
    }
}
