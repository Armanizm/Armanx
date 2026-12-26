package com.ayar.agent.chat

import com.ayar.agent.api.AgentEvent
import com.ayar.agent.api.Block
import com.ayar.agent.api.HistoryItem
import com.ayar.agent.api.MessageUsage
import com.ayar.agent.api.PermissionDecision
import com.ayar.agent.api.PermissionReq
import com.ayar.agent.api.ServerError
import com.ayar.agent.api.TokenUsage
import com.ayar.agent.api.ToolStatus

/** One row in the chat list. Mutable on purpose: streaming appends to the last assistant row in place. */
sealed class ChatItem {
    abstract val stableId: String
    /** When the message was written (epoch ms); 0 = unknown. Not part of equality. */
    var time: Long = 0L

    data class User(override val stableId: String, val text: String) : ChatItem()

    class Assistant(override val stableId: String, val messageId: String) : ChatItem() {
        val blocks = ArrayList<LiveBlock>()
        var thinkingExpanded = false
        val answerText: String get() = blocks.filter { it.kind == LiveBlock.Kind.TEXT }.joinToString("\n\n") { it.text.toString() }.trim()
        val steps: List<LiveBlock> get() = blocks.filter { it.kind != LiveBlock.Kind.TEXT }
        /** 3.5: the answer as shown: text after the last tool (earlier text is timeline narration). */
        val shownAnswer: String get() = StepTimeline.answer(blocks)
        val hasTools: Boolean get() = blocks.any { it.kind == LiveBlock.Kind.TOOL }
    }

    data class Permission(override val stableId: String, val request: PermissionReq, var answered: PermissionDecision? = null) : ChatItem()
    data class Error(override val stableId: String, val error: ServerError) : ChatItem()
    data class Notice(override val stableId: String, val text: String) : ChatItem()
}

class LiveBlock(val key: String, val kind: Kind) {
    enum class Kind { TEXT, REASONING, TOOL }
    val text = StringBuilder()
    var toolName: String? = null
    var toolStatus: ToolStatus = ToolStatus.PENDING
    var toolInput: String? = null
    var toolOutput: String? = null
    /** 3.5: when the tool was first seen running (live) and how long it took (live or from history); 0 = unknown. */
    var startedAt: Long = 0L
    var durationMs: Long = 0L
}

/**
 * Pure state machine for one session's chat, fed by history and live [AgentEvent]s.
 * Returns the indices that changed so the adapter can update cheaply. No Android dependencies (unit tested).
 */
class ChatState(val sessionId: String, private val clock: () -> Long = System::currentTimeMillis) {
    val items = ArrayList<ChatItem>()
    var busy = false
        private set
    var retryMessage: String? = null
        private set
    private var seq = 0

    // ---- usage (1.2) ----
    private val usageByMessage = LinkedHashMap<String, MessageUsage>()
    /** Context tokens of the latest model call (what fills the context window now). */
    var lastContextTokens = 0L
        private set
    var lastProviderId: String? = null
        private set
    var lastModelId: String? = null
        private set
    /** Set by a quota / rate-limit error, cleared by the next prompt. */
    var quotaError: ServerError? = null
        private set
    var contextOverflow = false
        private set

    fun totals(): TokenUsage = usageByMessage.values.fold(TokenUsage()) { acc, u -> acc + u.tokens }
    fun totalCost(): Double = usageByMessage.values.sumOf { it.cost }

    private fun recordUsage(messageId: String, u: MessageUsage, accumulate: Boolean) {
        val old = usageByMessage[messageId]
        usageByMessage[messageId] = if (accumulate && old != null)
            MessageUsage(old.tokens + u.tokens, old.cost + u.cost, u.providerId ?: old.providerId, u.modelId ?: old.modelId)
        else u
        if (!u.tokens.isEmpty) lastContextTokens = u.tokens.contextTokens
        u.providerId?.let { lastProviderId = it }
        u.modelId?.let { lastModelId = it }
    }

    private fun noteError(e: ServerError) {
        if (e.isQuota) quotaError = e
        if (e.type.contains("ContextOverflow", true) || e.message.contains("context length", true) ||
            e.message.contains("context window", true)) contextOverflow = true
    }

    fun clearQuotaError() {
        quotaError = null
    }

    /** Text of the newest user message (2.2: resent to the offline model by the fallback). */
    fun lastUserText(): String? = items.lastOrNull { it is ChatItem.User }?.let { (it as ChatItem.User).text }

    /** 4.0: the conversation as (role, text) for the shared memory: user lines and the answers as shown (no tool steps). */
    fun turns(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        for (it in items) when (it) {
            is ChatItem.User -> out += "user" to it.text
            is ChatItem.Assistant -> it.shownAnswer.ifBlank { it.answerText }.takeIf { t -> t.isNotBlank() }?.let { t ->
                // several assistant messages for one question (tool steps): the last one is the answer
                if (out.lastOrNull()?.first == "assistant") out[out.size - 1] = "assistant" to t else out += "assistant" to t
            }
            else -> Unit
        }
        return out
    }

    /** 4.0: user messages in this session. */
    val userTurns: Int get() = items.count { it is ChatItem.User }

    /** Text of the newest assistant answer (for copy / share). */
    fun lastAnswer(): String? = items.asReversed().firstNotNullOfOrNull { (it as? ChatItem.Assistant)?.answerText?.takeIf { t -> t.isNotEmpty() } }

    sealed class Change {
        data class Inserted(val index: Int) : Change()
        data class Updated(val index: Int) : Change()
        object Reset : Change()
        object None : Change()
    }

    fun loadHistory(history: List<HistoryItem>) {
        items.clear()
        usageByMessage.clear(); lastContextTokens = 0; quotaError = null; contextOverflow = false
        for (h in history) when (h) {
            is HistoryItem.User -> if (h.text.isNotBlank()) items.add(ChatItem.User("u-" + h.id, h.text).also { it.time = h.time })
            is HistoryItem.Assistant -> {
                val a = ChatItem.Assistant("a-" + h.id, h.id).also { it.time = h.time }
                for (b in h.blocks) a.blocks.add(fromBlock(b))
                if (a.blocks.isNotEmpty()) items.add(a)
                h.usage?.let { recordUsage(h.id, it, accumulate = false) }
                h.error?.let { items.add(ChatItem.Error("e-" + h.id, it)) }
            }
        }
        // only an error that ends the conversation still blocks; older ones are history
        (items.lastOrNull() as? ChatItem.Error)?.error?.let { noteError(it) }
    }

    private fun fromBlock(b: Block): LiveBlock = when (b) {
        is Block.Text -> LiveBlock(b.key, LiveBlock.Kind.TEXT).also { it.text.append(b.text) }
        is Block.Reasoning -> LiveBlock(b.key, LiveBlock.Kind.REASONING).also { it.text.append(b.text) }
        is Block.Tool -> LiveBlock(b.key, LiveBlock.Kind.TOOL).also {
            it.toolName = b.name; it.toolStatus = b.status; it.toolInput = b.input; it.toolOutput = b.output; it.durationMs = b.durationMs
        }
    }

    fun addLocalUser(text: String): Change {
        items.add(ChatItem.User("local-" + (seq++), text).also { it.time = clock() })
        busy = true
        quotaError = null; contextOverflow = false
        return Change.Inserted(items.size - 1)
    }

    fun addNotice(text: String): Change {
        items.add(ChatItem.Notice("n-" + (seq++), text))
        return Change.Inserted(items.size - 1)
    }

    fun addError(e: ServerError): Change {
        items.add(ChatItem.Error("err-" + (seq++), e))
        return Change.Inserted(items.size - 1)
    }

    fun setBusy(b: Boolean) {
        busy = b
    }

    fun answerPermission(requestId: String, decision: PermissionDecision): Change {
        val i = items.indexOfFirst { it is ChatItem.Permission && it.request.id == requestId }
        if (i < 0) return Change.None
        (items[i] as ChatItem.Permission).answered = decision
        return Change.Updated(i)
    }

    fun apply(ev: AgentEvent): Change {
        if (ev.sessionId != null && ev.sessionId != sessionId) return Change.None
        return when (ev) {
            is AgentEvent.TextDelta -> block(ev.messageId, ev.partKey, LiveBlock.Kind.TEXT) { it.text.append(ev.delta) }
            is AgentEvent.TextSet -> block(ev.messageId, ev.partKey, LiveBlock.Kind.TEXT) { it.text.setLength(0); it.text.append(ev.text) }
            is AgentEvent.ReasoningDelta -> block(ev.messageId, ev.partKey, LiveBlock.Kind.REASONING) { it.text.append(ev.delta) }
            is AgentEvent.ReasoningSet -> block(ev.messageId, ev.partKey, LiveBlock.Kind.REASONING) { it.text.setLength(0); it.text.append(ev.text) }
            is AgentEvent.ToolUpdate -> block(ev.messageId, "tool:" + ev.callId, LiveBlock.Kind.TOOL) {
                ev.name?.let { n -> it.toolName = n }
                it.toolStatus = ev.status
                // 3.5: timing for the step timeline
                if (it.startedAt == 0L) it.startedAt = clock()
                if ((ev.status == ToolStatus.COMPLETED || ev.status == ToolStatus.ERROR) && it.durationMs == 0L) it.durationMs = (clock() - it.startedAt).coerceAtLeast(0L)
                ev.input?.let { s -> it.toolInput = s }
                ev.output?.let { s -> it.toolOutput = s }
            }
            is AgentEvent.Busy -> { busy = true; Change.None }
            is AgentEvent.Idle -> {
                busy = false; retryMessage = null
                if (ev.interrupted) addNotice(INTERRUPTED) else Change.None
            }
            is AgentEvent.Retry -> { retryMessage = ev.message; Change.None }
            is AgentEvent.Usage -> { recordUsage(ev.messageId, ev.usage, ev.accumulate); Change.None }
            is AgentEvent.Failed -> {
                noteError(ev.error)
                // the same error often arrives twice (step + execution); show it once
                val last = items.lastOrNull()
                if (last is ChatItem.Error && last.error.message == ev.error.message) Change.None else addError(ev.error)
            }
            is AgentEvent.PermissionAsked -> {
                if (items.any { it is ChatItem.Permission && it.request.id == ev.request.id }) Change.None
                else {
                    items.add(ChatItem.Permission("p-" + ev.request.id, ev.request)); Change.Inserted(items.size - 1)
                }
            }
            is AgentEvent.PermissionReplied -> {
                val i = items.indexOfFirst { it is ChatItem.Permission && it.request.id == ev.requestId }
                if (i >= 0 && (items[i] as ChatItem.Permission).answered == null) {
                    (items[i] as ChatItem.Permission).answered = PermissionDecision.ONCE; Change.Updated(i)
                } else Change.None
            }
            else -> Change.None
        }
    }

    private fun block(messageId: String, key: String, kind: LiveBlock.Kind, f: (LiveBlock) -> Unit): Change {
        var idx = items.indexOfLast { it is ChatItem.Assistant && it.messageId == messageId }
        var inserted = false
        if (idx < 0) {
            items.add(ChatItem.Assistant("a-" + messageId.ifEmpty { "x" + (seq++) }, messageId).also { it.time = clock() })
            idx = items.size - 1; inserted = true
        }
        val a = items[idx] as ChatItem.Assistant
        val b = a.blocks.firstOrNull { it.key == key && it.kind == kind } ?: LiveBlock(key, kind).also { a.blocks.add(it) }
        f(b)
        return if (inserted) Change.Inserted(idx) else Change.Updated(idx)
    }

    companion object {
        /** Marker the UI translates (kept as a token so this class stays free of Android resources). */
        const val INTERRUPTED = "@interrupted"

        /** Server id of the newest user message (the point an undo reverts to). */
        fun lastUserMessageId(history: List<HistoryItem>): String? =
            history.lastOrNull { it is HistoryItem.User }?.let { (it as HistoryItem.User).id }
    }
}
