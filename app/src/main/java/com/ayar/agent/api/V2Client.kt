package com.ayar.agent.api

import com.ayar.agent.api.Json.arrOrNull
import com.ayar.agent.api.Json.int
import com.ayar.agent.api.Json.num
import com.ayar.agent.api.Json.objOrNull
import com.ayar.agent.api.Json.objects
import com.ayar.agent.api.Json.str
import org.json.JSONArray
import org.json.JSONObject

/**
 * OpenCode 2.x HTTP API (everything under `/api`, Basic auth user `opencode`).
 * Written against https://opencode.ai/docs/openapi.json (OpenAPI 3.1.0, "opencode HttpApi"), saved in docs/.
 */
class V2Client(override val core: HttpCore) : OpenCodeApi {
    override val version = ApiVersion.V2
    private val dir get() = core.config.directory?.takeIf { it.isNotBlank() }
    private fun loc(): Map<String, String?> = mapOf("location[directory]" to dir)

    override suspend fun info(): ServerInfo = parseInfo(core.call("GET", "api/info"))

    override suspend fun listSessions(directory: String?): List<SessionInfo> {
        val body = core.call("GET", "api/session", query = mapOf(
            "limit" to "100", "order" to "desc", "parentID" to "null", "archived" to "false",
            "directory" to directory?.takeIf { it.isNotBlank() },
        ))
        return parseSessions(body)
    }

    override suspend fun createSession(directory: String?, title: String?): SessionInfo {
        val b = JSONObject()
        directory?.takeIf { it.isNotBlank() }?.let { b.put("location", JSONObject().put("directory", it)) }
        title?.let { b.put("title", it) }
        val o = Json.obj(core.call("POST", "api/session", b.toString())) ?: throw ApiException(FailureKind.BAD_RESPONSE, "session")
        return parseSession(o.objOrNull("data") ?: o) ?: throw ApiException(FailureKind.BAD_RESPONSE, "session")
    }

    override suspend fun renameSession(id: String, title: String) {
        core.call("PATCH", "api/session/$id", JSONObject().put("title", title).toString())
    }

    override suspend fun deleteSession(id: String) {
        core.call("DELETE", "api/session/$id")
    }

    /** Sessions with an undo staged by this app (committed before the next prompt; DELETE /revert redoes it). */
    private val staged: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    override suspend fun messages(sessionId: String): List<HistoryItem> {
        // a staged revert hides its messages until it is committed (or cleared by redo)
        val revertFrom = try {
            Json.obj(core.call("GET", "api/session/$sessionId"))?.let { it.objOrNull("data") ?: it }?.objOrNull("revert")?.str("messageID")
        } catch (e: ApiException) {
            if (e.kind == FailureKind.UNREACHABLE || e.kind == FailureKind.UNAUTHORIZED) throw e
            null
        }
        if (revertFrom != null) staged.add(sessionId) else staged.remove(sessionId)
        return parseMessages(core.call("GET", "api/session/$sessionId/message", query = mapOf("limit" to "200", "order" to "desc")), revertFrom)
    }

    /** Makes a staged undo permanent before new work starts (as the TUI does when you send again). */
    private suspend fun commitStaged(sessionId: String) {
        if (!staged.remove(sessionId)) return
        try {
            core.call("POST", "api/session/$sessionId/revert/commit")
        } catch (e: ApiException) {
            if (e.kind == FailureKind.UNREACHABLE || e.kind == FailureKind.UNAUTHORIZED) { staged.add(sessionId); throw e }
        }
    }

    override suspend fun prompt(sessionId: String, text: String, model: ModelInfo?, agent: AgentInfo?, files: List<FileAttachment>, system: String?) {
        commitStaged(sessionId)
        // v2: model and agent are session state, switched by their own calls before the prompt.
        if (model != null) {
            val m = JSONObject().put("id", model.modelId).put("providerID", model.providerId)
            core.call("POST", "api/session/$sessionId/model", JSONObject().put("model", m).toString())
        }
        selectAgent(sessionId, agent)
        // 4.0: no per-turn system field in v2: the context rides in front of the text (hidden again by parseMessages)
        try {
            core.call("POST", "api/session/$sessionId/prompt", promptBody(HiddenContext.wrap(system, text), files).toString())
        } catch (e: ApiException) {
            // 5.5: agent unknown to this server (stale config): fall back to the full agent and resend once;
            // the prompt was not accepted, so nothing is duplicated
            if (agent == null || agent.id == DEFAULT_AGENT || !ErrorClassifier.isAgentNotFound(e)) throw e
            selectAgent(sessionId, null)
            core.call("POST", "api/session/$sessionId/prompt", promptBody(HiddenContext.wrap(system, text), files).toString())
        }
    }

    /**
     * 4.2.1: in OpenCode 2 the agent is sticky session state. A turn on the on-phone model switches the session to the
     * offline agent (tools off: shell/webfetch denied), and a later online turn that sent no agent stayed on it, so the
     * online model's shell and web requests were refused ("Permission denied: shell"). Every turn now names its agent;
     * «پیش‌فرض» = OpenCode's default agent `build`.
     */
    private suspend fun selectAgent(sessionId: String, agent: AgentInfo?) {
        try {
            core.call("POST", "api/session/$sessionId/agent", agentBody(agent).toString())
        } catch (e: ApiException) {
            // 5.5: «Agent not found: "armanx-fast"» when the server started with a config older than the agent
            // (the config is now rewritten at every server start, but an already-running or external server may
            // still lack it): quietly use the full default agent for this turn instead of failing the message
            if (agent == null || agent.id == DEFAULT_AGENT || !ErrorClassifier.isAgentNotFound(e)) throw e
            core.call("POST", "api/session/$sessionId/agent", agentBody(null).toString())
        }
    }

    override suspend fun abort(sessionId: String) {
        core.call("POST", "api/session/$sessionId/interrupt")
    }

    override suspend fun diff(sessionId: String): List<FileDiff> = parseDiffs(core.call("GET", "api/session/$sessionId/diff", query = mapOf("context" to "3")))

    @Volatile private var modelCache: List<ModelInfo>? = null

    override suspend fun models(): List<ModelInfo> = parseModels(core.call("GET", "api/model", query = loc())).also { modelCache = it }

    /**
     * 4.1: «پیش‌فرض» = a free OpenCode model (never the on-phone one, never a paid one). OpenCode 2 would otherwise pick
     * its own default, which may be the offline provider written into the config. null = leave it to the server.
     */
    override suspend fun onlineDefault(): ModelInfo? {
        val list = modelCache ?: try { models() } catch (e: ApiException) { if (e.kind == FailureKind.UNREACHABLE) throw e; return null }
        return pickFreeDefault(list)
    }

    override suspend fun agents(): List<AgentInfo> = parseAgents(core.call("GET", "api/agent", query = loc()))

    override suspend fun projects(): List<ProjectInfo> = Json.listPayload(core.call("GET", "api/project"))?.mapNotNull { p ->
        val d = p.str("canonical") ?: return@mapNotNull null
        ProjectInfo(p.str("id") ?: d, d, p.str("name"))
    } ?: emptyList()

    override suspend fun removeProject(id: String): Boolean = try {
        core.call("DELETE", "api/project/" + java.net.URLEncoder.encode(id, "UTF-8"))
        true
    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false } // 404/405 until the server has the route

    override suspend fun pendingPermissions(): List<PermissionReq> =
        Json.listPayload(core.call("GET", "api/permission/request", query = loc()))?.mapNotNull { V2EventMapper.parsePermission(it) } ?: emptyList()

    override suspend fun replyPermission(req: PermissionReq, decision: PermissionDecision) {
        core.call("POST", "api/session/${req.sessionId}/permission/${req.id}/reply", JSONObject().put("decision", decision.wire).toString())
    }

    override suspend fun usageLimits(): QuotaInfo? = try {
        parseUsageLimits(core.call("GET", "api/experimental/usage/limits", query = loc()))
    } catch (e: ApiException) {
        if (e.kind == FailureKind.NOT_FOUND || e.kind == FailureKind.SERVER || e.kind == FailureKind.BAD_RESPONSE) null else throw e
    }

    override suspend fun contextUsage(sessionId: String): ContextUsage? = try {
        parseContextUsage(core.call("GET", "api/experimental/session/$sessionId/context/usage"))
    } catch (e: ApiException) {
        if (e.kind == FailureKind.NOT_FOUND || e.kind == FailureKind.SERVER || e.kind == FailureKind.BAD_RESPONSE) null else throw e
    }

    override suspend fun compact(sessionId: String, providerId: String?, modelId: String?) {
        core.call("POST", "api/session/$sessionId/compact", "{}")
    }

    /** Stages the revert (files restored now) so it can still be redone; it is committed before the next prompt. */
    override suspend fun revert(sessionId: String, messageId: String) {
        core.call("POST", "api/session/$sessionId/revert/stage", JSONObject().put("messageID", messageId).put("files", true).toString())
        staged.add(sessionId)
    }

    override suspend fun unrevert(sessionId: String) {
        core.call("DELETE", "api/session/$sessionId/revert")
        staged.remove(sessionId)
    }

    override suspend fun forkSession(id: String): SessionInfo {
        val o = Json.obj(core.call("POST", "api/session/$id/fork", "{}")) ?: throw ApiException(FailureKind.BAD_RESPONSE, "fork")
        return parseSession(o.objOrNull("data") ?: o) ?: throw ApiException(FailureKind.BAD_RESPONSE, "fork")
    }

    override suspend fun commands(): List<CommandInfo> = parseCommands(core.call("GET", "api/command", query = loc()))

    override suspend fun runCommand(sessionId: String, name: String, args: String, model: ModelInfo?, agent: AgentInfo?) {
        commitStaged(sessionId)
        if (model != null) {
            val m = JSONObject().put("id", model.modelId).put("providerID", model.providerId)
            core.call("POST", "api/session/$sessionId/model", JSONObject().put("model", m).toString())
        }
        selectAgent(sessionId, agent)
        core.call("POST", "api/session/$sessionId/command", JSONObject().put("name", name).put("text", args).toString())
    }

    override fun eventPath() = "api/event"
    override fun newMapper(): EventMapper = V2EventMapper()

    companion object {
        /** OpenCode's built-in default agent (all tools, permissions from the config). */
        const val DEFAULT_AGENT = "build"

        /** Body of `POST /api/session/{id}/agent`: the chosen agent, else [DEFAULT_AGENT] (never left to the session). */
        fun agentBody(agent: AgentInfo?): JSONObject = JSONObject().put("agent", agent?.id?.takeIf { it.isNotBlank() } ?: DEFAULT_AGENT)

        fun parseInfo(body: String): ServerInfo {
            val o = Json.obj(body) ?: throw ApiException(FailureKind.BAD_RESPONSE, body.take(200))
            val v = o.str("version") ?: throw ApiException(FailureKind.NOT_OPENCODE, body.take(200))
            return ServerInfo(v, ApiVersion.V2)
        }

        fun parseSession(o: JSONObject): SessionInfo? {
            val id = o.str("id") ?: return null
            val t = o.objOrNull("time")
            return SessionInfo(
                id = id,
                title = o.str("title") ?: "",
                directory = o.objOrNull("location")?.str("directory"),
                updated = (t?.num("updated") ?: t?.num("created") ?: 0.0).toLong(),
                parentId = o.str("parentID"),
            )
        }

        fun parseSessions(body: String): List<SessionInfo> =
            (Json.listPayload(body) ?: throw ApiException(FailureKind.BAD_RESPONSE, body.take(200)))
                .mapNotNull { parseSession(it) }.filter { it.parentId == null }

        /** `{text, files: [{uri, name}]}`: attachments as `data:` URLs (PromptInput.FileAttachment). */
        fun promptBody(text: String, files: List<FileAttachment>): JSONObject {
            val b = JSONObject().put("text", text)
            if (files.isNotEmpty()) {
                val arr = JSONArray()
                files.forEach { f -> arr.put(JSONObject().put("uri", f.dataUrl).put("name", f.name)) }
                b.put("files", arr)
            }
            return b
        }

        fun parseMessages(body: String, revertFrom: String? = null): List<HistoryItem> {
            val list = Json.listPayload(body) ?: throw ApiException(FailureKind.BAD_RESPONSE, body.take(200))
            var sorted = list.sortedBy { it.objOrNull("time")?.num("created") ?: 0.0 }
            if (revertFrom != null) {
                val cut = sorted.indexOfFirst { it.str("id") == revertFrom }
                if (cut >= 0) sorted = sorted.subList(0, cut)
            }
            return sorted.mapNotNull { m ->
                val id = m.str("id") ?: return@mapNotNull null
                val created = (m.objOrNull("time")?.num("created") ?: 0.0).toLong()
                when (m.str("type")) {
                    "user" -> HistoryItem.User(id, HiddenContext.strip(m.str("text") ?: "")) // 4.0
                    "assistant" -> HistoryItem.Assistant(id, parseContent(m.arrOrNull("content")),
                        Json.serverError(m.objOrNull("error"))?.takeUnless { V2EventMapper.isInterruption(it) }, usage(m))
                    "shell" -> HistoryItem.Assistant(id, listOf(Block.Tool(id, "shell", shellStatus(m.str("status")), m.str("command"), m.str("output"))), null)
                    else -> null
                }?.also { it.time = created }
            }
        }

        /** Assistant message `{tokens, cost, model:{id, providerID}}`. */
        fun usage(m: JSONObject): MessageUsage? {
            val t = Json.tokens(m.objOrNull("tokens")) ?: return null
            val model = m.objOrNull("model")
            return MessageUsage(t, m.num("cost") ?: 0.0, model?.str("providerID"), model?.str("id"))
        }

        /** `{data: UsageLimits.Info | null}`: Go windows (percent used) and Zen budgets (spent / limit). */
        fun parseUsageLimits(body: String): QuotaInfo? {
            val d = Json.obj(body)?.objOrNull("data") ?: return null
            val meters = ArrayList<QuotaMeter>()
            d.objOrNull("go")?.let { go ->
                for (k in listOf("rolling", "weekly", "monthly")) go.objOrNull(k)?.let { m ->
                    meters.add(QuotaMeter(k, (m.num("percent") ?: 0.0).coerceIn(0.0, 100.0), m.optBoolean("limited"), m.num("resetsAt")?.toLong() ?: 0L))
                }
            }
            d.arrOrNull("budgets")?.objects()?.forEach { b ->
                val limit = b.num("limit") ?: return@forEach
                if (limit <= 0.0) return@forEach
                val spent = b.num("spent") ?: 0.0
                val pct = (spent / limit * 100.0).coerceIn(0.0, 100.0)
                meters.add(QuotaMeter("budget:" + (b.str("id") ?: ""), pct, pct >= 100.0, b.num("resetsAt")?.toLong() ?: 0L))
            }
            if (meters.isEmpty()) return null
            return QuotaInfo(meters, d.objOrNull("workspace")?.str("usageURL"))
        }

        /** `{data: {window: {measured, limit}}}` */
        fun parseContextUsage(body: String): ContextUsage? {
            val w = Json.obj(body)?.objOrNull("data")?.objOrNull("window") ?: return null
            val limit = w.num("limit")?.toLong() ?: return null
            if (limit <= 0) return null
            return ContextUsage(w.num("measured")?.toLong() ?: 0L, limit)
        }

        fun parseCommands(body: String): List<CommandInfo> =
            (Json.listPayload(body) ?: emptyList()).mapNotNull { c ->
                val n = c.str("name")?.trim()?.removePrefix("/") ?: return@mapNotNull null
                if (n.isEmpty()) null else CommandInfo(n, c.str("description"))
            }

        private fun shellStatus(s: String?) = if (s == "running") ToolStatus.RUNNING else ToolStatus.COMPLETED

        fun parseContent(arr: JSONArray?): List<Block> {
            if (arr == null) return emptyList()
            var t = 0
            var r = 0
            return arr.objects().mapNotNull { c ->
                when (c.str("type")) {
                    "text" -> Block.Text("t" + (t++), c.str("text") ?: "")
                    "reasoning" -> Block.Reasoning("r" + (r++), c.str("text") ?: "")
                    "tool" -> {
                        val st = c.objOrNull("state") ?: JSONObject()
                        val status = V1EventMapper.toolStatus(st.str("status"))
                        val out = when (status) {
                            ToolStatus.ERROR -> Json.serverError(st.objOrNull("error"))?.message ?: V2EventMapper.toolContent(st)
                            ToolStatus.COMPLETED -> V2EventMapper.toolContent(st)
                            else -> null
                        }
                        Block.Tool(c.str("id") ?: "tool", c.str("name") ?: "tool", status, Json.compact(st.objOrNull("input")), out, partMs(st))
                    }
                    else -> null
                }
            }
        }

        fun parseDiffs(body: String): List<FileDiff> =
            (Json.listPayload(body) ?: throw ApiException(FailureKind.BAD_RESPONSE, body.take(200))).mapNotNull { f ->
                val file = f.str("file") ?: return@mapNotNull null
                FileDiff(file, f.str("patch") ?: "", f.int("additions") ?: 0, f.int("deletions") ?: 0, f.str("status"))
            }

        fun parseModels(body: String): List<ModelInfo> =
            (Json.listPayload(body) ?: throw ApiException(FailureKind.BAD_RESPONSE, body.take(200))).mapNotNull { m ->
                val pid = m.str("providerID") ?: return@mapNotNull null
                val mid = m.str("id") ?: return@mapNotNull null
                if (m.has("enabled") && !m.optBoolean("enabled", true)) return@mapNotNull null
                val type = m.str("type")
                if (type != null && type != "chat") return@mapNotNull null
                val name = m.str("name") ?: mid
                val ctx = m.objOrNull("limit")?.num("context")?.toLong() ?: 0L
                val free = isFree(mid, name, m.arrOrNull("cost"))
                // 4.1: OpenRouter is the free backup: its ~350 paid models would bury the picker
                if (pid == OPENROUTER && !free) return@mapNotNull null
                ModelInfo(pid, mid, name, pid, free, ctx)
            }.sortedWith(compareByDescending<ModelInfo> { it.free }.thenBy { it.providerId }.thenBy { it.name })

        const val OPENROUTER = "openrouter"
        /** OpenRouter's own router over its free models (verified in the 2.6.7 catalog). */
        const val OPENROUTER_FREE_ROUTER = "openrouter/free"
        /** Free OpenCode models known to answer (big-pickle verified 2026-12-26 with OpenCode 2.6.7). */
        val PREFERRED_FREE = listOf("big-pickle", "deepseek-v4.1-flash-free", "mimo-v2.6-flash-free")

        /** The online default: a free model of the `opencode` provider (preferred order), else any free non-local one. */
        fun pickFreeDefault(list: List<ModelInfo>): ModelInfo? {
            val oc = list.filter { it.providerId == "opencode" && it.free }
            PREFERRED_FREE.forEach { id -> oc.firstOrNull { it.modelId == id }?.let { return it } }
            return oc.firstOrNull() ?: list.firstOrNull { it.free && it.providerId != com.ayar.agent.runtime.LocalLlm.PROVIDER_ID && it.providerId != OPENROUTER }
        }

        /** 4.1: the OpenRouter backup model (the free router, else the first free OpenRouter model); null = no key / none. */
        fun openRouterBackup(list: List<ModelInfo>): ModelInfo? {
            val or = list.filter { it.providerId == OPENROUTER && it.free }
            return or.firstOrNull { it.modelId == OPENROUTER_FREE_ROUTER } ?: or.firstOrNull()
        }

        /** Free when the id/name says so, or every cost tier is 0 for input and output. */
        fun isFree(id: String, name: String, cost: JSONArray?): Boolean {
            if (id.contains("free", true) || name.contains("free", true)) return true
            val tiers = cost?.objects() ?: return false
            if (tiers.isEmpty()) return false
            return tiers.all { (it.num("input") ?: 1.0) == 0.0 && (it.num("output") ?: 1.0) == 0.0 }
        }

        fun parseAgents(body: String): List<AgentInfo> =
            (Json.listPayload(body) ?: throw ApiException(FailureKind.BAD_RESPONSE, body.take(200))).mapNotNull { a ->
                if (a.optBoolean("hidden") || a.str("mode") == "subagent") return@mapNotNull null
                val id = a.str("id") ?: a.str("name") ?: return@mapNotNull null
                AgentInfo(id, a.str("name") ?: id, a.str("description"))
            }
    }
}
