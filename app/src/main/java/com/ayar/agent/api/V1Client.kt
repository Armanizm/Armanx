package com.ayar.agent.api

import com.ayar.agent.api.Json.arrOrNull
import com.ayar.agent.api.Json.num
import com.ayar.agent.api.Json.objOrNull
import com.ayar.agent.api.Json.objects
import com.ayar.agent.api.Json.str
import org.json.JSONArray
import org.json.JSONObject

/**
 * OpenCode 1.x HTTP API (no prefix; optional Basic auth via OPENCODE_SERVER_PASSWORD).
 * Written against the v1.4.0 spec (packages/sdk/openapi.json and docs/server.mdx at tag v1.4.0), saved in docs/.
 * The project directory is passed as `?directory=` like the official SDK does.
 */
class V1Client(override val core: HttpCore) : OpenCodeApi {
    override val version = ApiVersion.V1
    private fun d(directory: String? = core.config.directory): Map<String, String?> =
        mapOf("directory" to directory?.takeIf { it.isNotBlank() })

    override suspend fun info(): ServerInfo = parseHealth(core.call("GET", "global/health"))

    override suspend fun listSessions(directory: String?): List<SessionInfo> =
        parseSessions(core.call("GET", "session", query = d(directory)))

    override suspend fun createSession(directory: String?, title: String?): SessionInfo {
        val b = JSONObject()
        title?.let { b.put("title", it) }
        val o = Json.obj(core.call("POST", "session", b.toString(), d(directory))) ?: throw ApiException(FailureKind.BAD_RESPONSE, "session")
        return parseSession(o) ?: throw ApiException(FailureKind.BAD_RESPONSE, "session")
    }

    override suspend fun renameSession(id: String, title: String) {
        core.call("PATCH", "session/$id", JSONObject().put("title", title).toString(), d())
    }

    override suspend fun deleteSession(id: String) {
        core.call("DELETE", "session/$id", query = d())
    }

    override suspend fun messages(sessionId: String): List<HistoryItem> {
        // after an undo, v1 keeps the reverted messages until the next prompt; hide them like the TUI does
        val revertFrom = try {
            Json.obj(core.call("GET", "session/$sessionId", query = d()))?.objOrNull("revert")?.str("messageID")
        } catch (e: ApiException) {
            if (e.kind == FailureKind.UNREACHABLE || e.kind == FailureKind.UNAUTHORIZED) throw e
            null
        }
        return parseMessages(core.call("GET", "session/$sessionId/message", query = d()), revertFrom)
    }

    override suspend fun prompt(sessionId: String, text: String, model: ModelInfo?, agent: AgentInfo?, files: List<FileAttachment>, system: String?) {
        val b = JSONObject().put("parts", promptParts(text, files))
        system?.takeIf { it.isNotBlank() }?.let { b.put("system", it) } // 4.0: shared memory for this turn only
        model?.let { b.put("model", JSONObject().put("providerID", it.providerId).put("modelID", it.modelId)) }
        agent?.let { b.put("agent", it.id) }
        try {
            core.call("POST", "session/$sessionId/prompt_async", b.toString(), d())
        } catch (e: ApiException) {
            // 5.5: unknown agent on this server (stale config): resend once with the full default agent
            if (agent == null || !ErrorClassifier.isAgentNotFound(e)) throw e
            b.remove("agent")
            core.call("POST", "session/$sessionId/prompt_async", b.toString(), d())
        }
    }

    override suspend fun abort(sessionId: String) {
        core.call("POST", "session/$sessionId/abort", query = d())
    }

    override suspend fun quickAnswer(parentId: String, system: String, text: String, model: ModelInfo?, agent: String?, quiet: (String) -> Unit): String? {
        // 4.0: a hidden child session (parentID: never listed), one synchronous turn, tools off, then deleted
        val o = Json.obj(core.call("POST", "session", JSONObject().put("parentID", parentId).put("title", "armanx-memory").toString(), d())) ?: return null
        val child = parseSession(o)?.id ?: return null
        quiet(child)
        try {
            val tools = JSONObject()
            com.ayar.agent.runtime.LocalLlm.ALL_TOOLS.forEach { tools.put(it, false) }
            val b = JSONObject().put("parts", promptParts(text, emptyList())).put("system", system).put("tools", tools)
            model?.let { b.put("model", JSONObject().put("providerID", it.providerId).put("modelID", it.modelId)) }
            agent?.let { b.put("agent", it) }
            return quickText(core.callLong("POST", "session/$child/message", b.toString(), d()))
        } finally {
            try { core.call("DELETE", "session/$child", query = d()) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { /* best-effort cleanup of the temporary child session; the answer is already in hand */ }
        }
    }

    override suspend fun diff(sessionId: String): List<FileDiff> = V2Client.parseDiffs(core.call("GET", "session/$sessionId/diff", query = d()))

    override suspend fun models(): List<ModelInfo> {
        val body = core.call("GET", "config/providers", query = d())
        onlineDefaultCache = parseOnlineDefault(body); onlineDefaultKnown = true
        return parseProviders(body)
    }

    @Volatile private var onlineDefaultCache: ModelInfo? = null
    @Volatile private var onlineDefaultKnown = false

    override suspend fun onlineDefault(): ModelInfo? {
        if (!onlineDefaultKnown) try { models() } catch (e: ApiException) { if (e.kind == FailureKind.UNREACHABLE) throw e }
        return onlineDefaultCache
    }

    override suspend fun agents(): List<AgentInfo> = V2Client.parseAgents(core.call("GET", "agent", query = d()))

    override suspend fun projects(): List<ProjectInfo> = Json.listPayload(core.call("GET", "project"))?.mapNotNull { p ->
        val w = p.str("worktree") ?: return@mapNotNull null
        if (w == "/") return@mapNotNull null
        ProjectInfo(p.str("id") ?: w, w, p.str("name"))
    } ?: emptyList()

    override suspend fun pendingPermissions(): List<PermissionReq> =
        Json.listPayload(core.call("GET", "permission", query = d()))?.mapNotNull { V1EventMapper.parsePermission(it) } ?: emptyList()

    override suspend fun replyPermission(req: PermissionReq, decision: PermissionDecision) {
        try {
            core.call("POST", "permission/${req.id}/reply", JSONObject().put("reply", decision.wire).toString(), d())
        } catch (e: ApiException) {
            if (e.kind != FailureKind.NOT_FOUND) throw e
            // older 1.x servers: deprecated per-session route
            core.call("POST", "session/${req.sessionId}/permissions/${req.id}", JSONObject().put("response", decision.wire).toString(), d())
        }
    }

    override suspend fun compact(sessionId: String, providerId: String?, modelId: String?) {
        if (providerId == null || modelId == null) throw ApiException(FailureKind.BAD_RESPONSE, "no model")
        core.callLong("POST", "session/$sessionId/summarize", JSONObject().put("providerID", providerId).put("modelID", modelId).toString(), d())
    }

    override suspend fun revert(sessionId: String, messageId: String) {
        core.call("POST", "session/$sessionId/revert", JSONObject().put("messageID", messageId).toString(), d())
    }

    override suspend fun unrevert(sessionId: String) {
        core.call("POST", "session/$sessionId/unrevert", query = d())
    }

    override suspend fun forkSession(id: String): SessionInfo {
        val o = Json.obj(core.call("POST", "session/$id/fork", "{}", d())) ?: throw ApiException(FailureKind.BAD_RESPONSE, "fork")
        return parseSession(o) ?: throw ApiException(FailureKind.BAD_RESPONSE, "fork")
    }

    override val canShare: Boolean get() = true

    override suspend fun shareSession(id: String): String? =
        Json.obj(core.call("POST", "session/$id/share", query = d()))?.objOrNull("share")?.str("url")

    override suspend fun commands(): List<CommandInfo> = V2Client.parseCommands(core.call("GET", "command", query = d()))

    override suspend fun runCommand(sessionId: String, name: String, args: String, model: ModelInfo?, agent: AgentInfo?) {
        val b = JSONObject().put("command", name).put("arguments", args)
        model?.let { b.put("model", it.key) }
        agent?.let { b.put("agent", it.id) }
        // v1 answers only when the command finished; progress still arrives on the event stream
        try {
            core.callLong("POST", "session/$sessionId/command", b.toString(), d())
        } catch (e: ApiException) {
            if (agent == null || !ErrorClassifier.isAgentNotFound(e)) throw e
            b.remove("agent")
            core.callLong("POST", "session/$sessionId/command", b.toString(), d())
        }
    }

    override fun eventPath() = "event"
    override fun eventQuery() = d()
    override fun newMapper(): EventMapper = V1EventMapper()

    companion object {
        fun parseHealth(body: String): ServerInfo {
            val o = Json.obj(body) ?: throw ApiException(FailureKind.NOT_OPENCODE, body.take(200))
            if (!o.has("healthy")) throw ApiException(FailureKind.NOT_OPENCODE, body.take(200))
            return ServerInfo(o.str("version") ?: "1.x", ApiVersion.V1)
        }

        /** `TextPartInput` (when there is text or nothing else) followed by one `FilePartInput` per attachment. */
        fun promptParts(text: String, files: List<FileAttachment>): JSONArray {
            val parts = JSONArray()
            if (text.isNotBlank() || files.isEmpty()) parts.put(JSONObject().put("type", "text").put("text", text))
            for (f in files) parts.put(JSONObject().put("type", "file").put("mime", f.mime).put("filename", f.name).put("url", f.dataUrl))
            return parts
        }

        /** 4.0: the text of a `{info, parts}` answer (synthetic parts left out); null when empty. */
        fun quickText(body: String): String? {
            val o = Json.obj(body) ?: return null
            return o.arrOrNull("parts")?.objects()?.filter { it.str("type") == "text" && !it.optBoolean("synthetic") }
                ?.joinToString("\n") { it.str("text") ?: "" }?.trim()?.ifEmpty { null }
        }

        fun parseSession(o: JSONObject): SessionInfo? {
            val id = o.str("id") ?: return null
            val t = o.objOrNull("time")
            return SessionInfo(id, o.str("title") ?: "", o.str("directory"), (t?.num("updated") ?: t?.num("created") ?: 0.0).toLong(), o.str("parentID"))
        }

        fun parseSessions(body: String): List<SessionInfo> =
            (Json.listPayload(body) ?: throw ApiException(FailureKind.BAD_RESPONSE, body.take(200)))
                .mapNotNull { parseSession(it) }.filter { it.parentId == null }.sortedByDescending { it.updated }

        /** `[{info: Message, parts: Part[]}]` */
        fun parseMessages(body: String, revertFrom: String? = null): List<HistoryItem> {
            val list = Json.listPayload(body) ?: throw ApiException(FailureKind.BAD_RESPONSE, body.take(200))
            return list.mapNotNull { m ->
                val info = m.objOrNull("info") ?: return@mapNotNull null
                val id = info.str("id") ?: return@mapNotNull null
                if (revertFrom != null && id >= revertFrom) return@mapNotNull null
                val parts = m.arrOrNull("parts")?.objects() ?: emptyList()
                val created = (info.objOrNull("time")?.num("created") ?: 0.0).toLong()
                if (info.str("role") == "user") {
                    val text = parts.filter { it.str("type") == "text" && !it.optBoolean("synthetic") }
                        .joinToString("\n") { it.str("text") ?: "" }
                    HistoryItem.User(id, text).also { it.time = created }
                } else {
                    val blocks = parts.mapNotNull { p ->
                        val pid = p.str("id") ?: return@mapNotNull null
                        when (p.str("type")) {
                            "text" -> if (p.optBoolean("synthetic")) null else Block.Text(pid, p.str("text") ?: "")
                            "reasoning" -> Block.Reasoning(pid, p.str("text") ?: "")
                            "tool" -> V1EventMapper.toolEvent("", id, p).let { Block.Tool(it.callId, it.name ?: "tool", it.status, it.input, it.output, partMs(p.objOrNull("state"))) }
                            else -> null
                        }
                    }
                    val err = Json.serverError(info.objOrNull("error"))?.takeIf { it.type != "MessageAbortedError" }
                    HistoryItem.Assistant(id, blocks, err, usage(info)).also { it.time = created }
                }
            }
        }

        /** AssistantMessage `{tokens, cost, providerID, modelID}`. */
        fun usage(info: JSONObject): MessageUsage? {
            val t = Json.tokens(info.objOrNull("tokens")) ?: return null
            return MessageUsage(t, info.num("cost") ?: 0.0, info.str("providerID"), info.str("modelID"))
        }

        /** `{providers: Provider[], default: {...}}`, Provider.models is a map id -> Model with cost {input, output}. */
        /**
         * 2.6.1: with the on-phone provider listed, the model OpenCode would default to without it: the first other
         * provider in the server's order and its `default` model. null when there is no on-phone provider (nothing to fix).
         */
        fun parseOnlineDefault(body: String): ModelInfo? {
            val o = Json.obj(body) ?: return null
            val providers = (o.arrOrNull("providers") ?: o.arrOrNull("all"))?.objects() ?: return null
            if (providers.none { com.ayar.agent.runtime.LocalLlm.isLocalProvider(it.str("id")) }) return null
            val defaults = o.objOrNull("default") ?: return null
            val all = parseProviders(body)
            for (p in providers) {
                val pid = p.str("id") ?: continue
                if (com.ayar.agent.runtime.LocalLlm.isLocalProvider(pid)) continue
                val mid = defaults.str(pid) ?: continue
                return all.firstOrNull { it.providerId == pid && it.modelId == mid } ?: ModelInfo(pid, mid, mid, p.str("name") ?: pid, false)
            }
            return null
        }

        fun parseProviders(body: String): List<ModelInfo> {
            val o = Json.obj(body) ?: throw ApiException(FailureKind.BAD_RESPONSE, body.take(200))
            val providers = (o.arrOrNull("providers") ?: o.arrOrNull("all"))?.objects() ?: emptyList()
            val out = ArrayList<ModelInfo>()
            for (p in providers) {
                val pid = p.str("id") ?: continue
                val pname = p.str("name") ?: pid
                val models = p.objOrNull("models") ?: continue
                for (k in models.keys()) {
                    val m = models.optJSONObject(k) ?: continue
                    if (m.str("status") == "deprecated") continue
                    val mid = m.str("id") ?: k
                    val name = m.str("name") ?: mid
                    val cost = m.objOrNull("cost")
                    val free = mid.contains("free", true) || name.contains("free", true) ||
                        (cost != null && (cost.num("input") ?: 1.0) == 0.0 && (cost.num("output") ?: 1.0) == 0.0)
                    out.add(ModelInfo(pid, mid, name, pname, free, m.objOrNull("limit")?.num("context")?.toLong() ?: 0L))
                }
            }
            return out.sortedWith(compareByDescending<ModelInfo> { it.free }.thenBy { it.providerId }.thenBy { it.name })
        }
    }
}

/** 3.5: a tool part's run time from state.time {start, end} (epoch ms), 0 when either is missing. */
internal fun partMs(st: org.json.JSONObject?): Long {
    val t = st?.optJSONObject("time") ?: return 0L
    val a = t.optDouble("start", 0.0).toLong(); val b = t.optDouble("end", 0.0).toLong()
    return if (a > 0 && b >= a) b - a else 0L
}
