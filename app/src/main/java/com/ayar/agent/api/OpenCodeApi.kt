package com.ayar.agent.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import kotlin.coroutines.coroutineContext

/**
 * Version-independent OpenCode client. [V2Client] talks to `/api/...` (OpenCode 2.x), [V1Client] to the
 * unprefixed 1.x routes. Use [Detector] to pick one; callers never branch on the version themselves.
 */
interface OpenCodeApi {
    val version: ApiVersion
    val core: HttpCore

    suspend fun info(): ServerInfo
    suspend fun listSessions(directory: String?): List<SessionInfo>
    suspend fun createSession(directory: String?, title: String? = null): SessionInfo
    suspend fun renameSession(id: String, title: String)
    suspend fun deleteSession(id: String)
    suspend fun messages(sessionId: String): List<HistoryItem>
    /**
     * Sends a prompt; [files] go as file parts (v1) / file attachments (v2), images as `data:` URLs.
     * 4.0: [system] is extra context for this one turn (shared memory, rolling summary, project notes): v1 sends it as
     * the message's `system` field (OpenCode adds it to the system prompt of that request only and never shows it);
     * v2 has no such field, so it is prepended to the text inside [HiddenContext] markers that the history hides again.
     */
    suspend fun prompt(sessionId: String, text: String, model: ModelInfo?, agent: AgentInfo?, files: List<FileAttachment> = emptyList(), system: String? = null)

    /**
     * 4.0: one short answer from the online model without touching the user's chat (the memory summary): a hidden child
     * session of [parentId] (child sessions never show in the lists), one synchronous message with all tools off, then
     * the child is deleted. [quiet] gets the child's id before the prompt so the hub keeps its busy/idle events silent.
     * null = not supported (v2) or no text came back.
     */
    suspend fun quickAnswer(parentId: String, system: String, text: String, model: ModelInfo?, agent: String?, quiet: (String) -> Unit = {}): String? = null
    suspend fun abort(sessionId: String)
    suspend fun diff(sessionId: String): List<FileDiff>
    suspend fun models(): List<ModelInfo>

    /**
     * 2.6.1: the model to send when the user picked none («پیش‌فرض»), but only when OpenCode's own default would be the
     * on-phone model. Since 2.2 the config has a `provider` block holding only `armanx-local`, and OpenCode then takes
     * its default from the providers named in that block, i.e. the offline model, so "default" chats ran on the phone's
     * CPU. This returns what OpenCode picked before (first other provider, its default model). null = leave it to the server.
     */
    suspend fun onlineDefault(): ModelInfo? = null
    suspend fun agents(): List<AgentInfo>
    suspend fun projects(): List<ProjectInfo>

    /**
     * 4.2: forget a project on the server. OpenCode 2.x has no project delete route yet (only GET and PATCH
     * /api/project; a removed folder is archived by the server itself), so this is best effort: true only when the
     * server accepted it. Never throws for a missing route.
     */
    suspend fun removeProject(id: String): Boolean = false
    suspend fun pendingPermissions(): List<PermissionReq>
    suspend fun replyPermission(req: PermissionReq, decision: PermissionDecision)

    // ---- 1.2: usage, quick actions, commands ----

    /** Real provider quota when the server can report it (OpenCode 2 `experimental/usage/limits`); null = not available. */
    suspend fun usageLimits(): QuotaInfo? = null

    /** Server-measured context window fill (OpenCode 2 only); null = compute it from message tokens instead. */
    suspend fun contextUsage(sessionId: String): ContextUsage? = null

    /** Summarize / compact the conversation. v1 needs the model that writes the summary. */
    suspend fun compact(sessionId: String, providerId: String?, modelId: String?)

    /** Undo: revert the conversation (and file changes) back to before [messageId] (a user message). */
    suspend fun revert(sessionId: String, messageId: String)

    /** Redo: cancel the last undo (v1 `unrevert`, v2 clears the staged revert). */
    suspend fun unrevert(sessionId: String)

    /** Copies the session (its whole history) into a new one. */
    suspend fun forkSession(id: String): SessionInfo

    /** Public share links exist only in OpenCode 1.x. */
    val canShare: Boolean get() = false

    /** Shares the session and returns its public URL (null when the server gave none). */
    suspend fun shareSession(id: String): String? = throw ApiException(FailureKind.NOT_FOUND, "share")

    /** Server-defined slash commands. */
    suspend fun commands(): List<CommandInfo> = emptyList()

    /** Runs a server command (`/name args`) in the session. */
    suspend fun runCommand(sessionId: String, name: String, args: String, model: ModelInfo?, agent: AgentInfo?)

    /** Path of the SSE stream. */
    fun eventPath(): String
    fun eventQuery(): Map<String, String?> = emptyMap()
    fun newMapper(): EventMapper

    /**
     * Blocks (on IO) reading the event stream until it ends or the coroutine is cancelled.
     * Throws [ApiException] when the stream cannot be opened.
     */
    suspend fun streamEvents(onEvent: (AgentEvent) -> Unit) = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(core.url(eventPath(), eventQuery()))
            .header("Accept", "text/event-stream").header("Cache-Control", "no-cache").build()
        val call = core.streamClient.newCall(req)
        val job = coroutineContext
        val reg = job[kotlinx.coroutines.Job]?.invokeOnCompletion { call.cancel() }
        try {
            val resp = try {
                call.execute()
            } catch (e: java.io.IOException) {
                throw ApiException(FailureKind.UNREACHABLE, e.message, cause = e)
            }
            resp.use { r ->
                if (!r.isSuccessful) throw ErrorClassifier.fromHttp(r.code, r.body?.string())
                val mapper = newMapper()
                val parser = SseParser { sse -> mapper.map(sse).forEach(onEvent) }
                val src = r.body?.source() ?: return@use
                while (isActive) {
                    val line = try {
                        src.readUtf8Line()
                    } catch (e: java.io.IOException) {
                        if (!isActive) break
                        throw ApiException(FailureKind.UNREACHABLE, e.message, cause = e)
                    } ?: break
                    parser.feedLine(line)
                }
            }
        } finally {
            reg?.dispose()
        }
    }
}
