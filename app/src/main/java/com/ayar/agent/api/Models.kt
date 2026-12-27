package com.ayar.agent.api

/** Which OpenCode HTTP API generation the server speaks. */
enum class ApiVersion { V1, V2 }

data class ServerInfo(val version: String, val api: ApiVersion)

data class SessionInfo(
    val id: String,
    val title: String,
    val directory: String?,
    val updated: Long,
    val parentId: String? = null,
)

/** A phone file attached to a prompt, already encoded as a `data:` URL (both API versions accept those). */
data class FileAttachment(val name: String, val mime: String, val dataUrl: String, val size: Long)

data class ProjectInfo(val id: String, val directory: String, val name: String?)

data class ModelInfo(
    val providerId: String,
    val modelId: String,
    val name: String,
    val providerName: String,
    val free: Boolean,
    /** Context window in tokens (0 when the server does not say). */
    val contextLimit: Long = 0,
) {
    val key: String get() = "$providerId/$modelId"
}

/** Token counts of one assistant message / step (both API versions use the same shape). */
data class TokenUsage(
    val input: Long = 0,
    val output: Long = 0,
    val reasoning: Long = 0,
    val cacheRead: Long = 0,
    val cacheWrite: Long = 0,
) {
    /** Tokens that sit in the model's context after this message (same formula as the OpenCode TUI). */
    val contextTokens: Long get() = input + output + reasoning + cacheRead + cacheWrite
    val isEmpty: Boolean get() = contextTokens == 0L
    operator fun plus(o: TokenUsage) = TokenUsage(input + o.input, output + o.output, reasoning + o.reasoning, cacheRead + o.cacheRead, cacheWrite + o.cacheWrite)
}

/** Usage reported for one assistant message: tokens, cost in USD and which model produced it. */
data class MessageUsage(val tokens: TokenUsage, val cost: Double, val providerId: String?, val modelId: String?)

/** Server-side measurement of the context window (OpenCode 2 experimental context/usage). */
data class ContextUsage(val measured: Long, val limit: Long)

/** One real quota meter from OpenCode's usage limits (Go subscription windows or a Zen budget). */
data class QuotaMeter(val id: String, val usedPercent: Double, val limited: Boolean, val resetsAt: Long)

data class QuotaInfo(val meters: List<QuotaMeter>, val usageUrl: String?)

/** A server-defined slash command (`GET /command`). */
data class CommandInfo(val name: String, val description: String?)

data class AgentInfo(val id: String, val name: String, val description: String?)

data class PermissionReq(
    val id: String,
    val sessionId: String,
    val action: String,
    val resources: List<String>,
    val message: String?,
)

enum class PermissionDecision(val wire: String) { ONCE("once"), ALWAYS("always"), REJECT("reject") }

data class FileDiff(val file: String, val patch: String, val additions: Int, val deletions: Int, val status: String?)

/** A normalized error coming from the server (HTTP body, SSE error event, or a failed assistant message). */
data class ServerError(val type: String, val message: String, val status: Int? = null, val retryAfterMs: Long? = null) {
    val isQuota: Boolean get() = ErrorClassifier.isQuota(this)
}

// ---- history (loaded messages) ----

sealed class HistoryItem {
    /** Creation time (epoch ms) when the server reports it; 0 = unknown (2.1 chat timestamps). */
    var time: Long = 0L
    data class User(val id: String, val text: String) : HistoryItem()
    data class Assistant(val id: String, val blocks: List<Block>, val error: ServerError?, val usage: MessageUsage? = null) : HistoryItem()
}

sealed class Block {
    abstract val key: String
    data class Text(override val key: String, val text: String) : Block()
    data class Reasoning(override val key: String, val text: String) : Block()
    data class Tool(
        override val key: String,
        val name: String,
        val status: ToolStatus,
        val input: String?,
        val output: String?,
        /** 3.5: from the part's state.time (start → end), 0 when unknown; shown in the step timeline. */
        val durationMs: Long = 0L,
    ) : Block()
}

enum class ToolStatus { PENDING, RUNNING, COMPLETED, ERROR }

// ---- live events (normalized from both API versions) ----

sealed class AgentEvent {
    abstract val sessionId: String?

    data class Connected(override val sessionId: String? = null) : AgentEvent()
    data class TextDelta(override val sessionId: String, val messageId: String, val partKey: String, val delta: String) : AgentEvent()
    data class TextSet(override val sessionId: String, val messageId: String, val partKey: String, val text: String) : AgentEvent()
    data class ReasoningDelta(override val sessionId: String, val messageId: String, val partKey: String, val delta: String) : AgentEvent()
    data class ReasoningSet(override val sessionId: String, val messageId: String, val partKey: String, val text: String) : AgentEvent()
    data class ToolUpdate(
        override val sessionId: String,
        val messageId: String,
        val callId: String,
        val name: String?,
        val status: ToolStatus,
        val input: String?,
        val output: String?,
    ) : AgentEvent()
    data class Busy(override val sessionId: String) : AgentEvent()
    data class Idle(override val sessionId: String, val interrupted: Boolean = false) : AgentEvent()
    /** 4.3: [attempt] and [error] from OpenCode 2's `session.retry.scheduled` (the fallback chain stops endless retries). */
    data class Retry(override val sessionId: String, val message: String, val attempt: Int = 0, val error: ServerError? = null) : AgentEvent()
    data class Failed(override val sessionId: String, val error: ServerError) : AgentEvent()
    data class PermissionAsked(val request: PermissionReq) : AgentEvent() {
        override val sessionId: String get() = request.sessionId
    }
    data class PermissionReplied(override val sessionId: String, val requestId: String) : AgentEvent()
    data class SessionsChanged(override val sessionId: String?) : AgentEvent()
    data class Renamed(override val sessionId: String, val title: String) : AgentEvent()
    /** Token/cost totals of an assistant message or step (v2 session.step.ended, v1 message.updated). */
    data class Usage(override val sessionId: String, val messageId: String, val usage: MessageUsage, val accumulate: Boolean) : AgentEvent()
    /** The conversation was compacted / reverted on the server: reload history. */
    data class HistoryChanged(override val sessionId: String) : AgentEvent()
}
