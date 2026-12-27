package com.ayar.agent.api

import com.ayar.agent.api.Json.arrOrNull
import com.ayar.agent.api.Json.int
import com.ayar.agent.api.Json.num
import com.ayar.agent.api.Json.objOrNull
import com.ayar.agent.api.Json.objects
import com.ayar.agent.api.Json.str
import com.ayar.agent.api.Json.strings
import org.json.JSONObject

/** Turns one raw SSE event into zero or more normalized [AgentEvent]s. Implementations may keep state per stream. */
interface EventMapper {
    fun map(sse: SseEvent): List<AgentEvent>
}

/**
 * OpenCode 2 (`/api/event`): each SSE `data` is a JSON V2Event `{id, created, type, location, data}`.
 * Schema: docs/opencode2-openapi.json (components V2Event, session.*, permission.*).
 */
class V2EventMapper : EventMapper {
    override fun map(sse: SseEvent): List<AgentEvent> {
        val root = Json.obj(sse.data) ?: return emptyList()
        val type = root.str("type") ?: sse.event ?: return emptyList()
        val d = root.objOrNull("data") ?: root.objOrNull("properties") ?: JSONObject()
        val sid = d.str("sessionID")
        val mid = d.str("assistantMessageID") ?: ""
        fun ord() = (d.int("ordinal") ?: 0).toString()
        return when (type) {
            "server.connected" -> listOf(AgentEvent.Connected())
            "session.text.delta" -> sid?.let { listOf(AgentEvent.TextDelta(it, mid, "t" + ord(), d.str("delta") ?: "")) }
            "session.text.ended" -> sid?.let { listOf(AgentEvent.TextSet(it, mid, "t" + ord(), d.str("text") ?: "")) }
            "session.reasoning.delta" -> sid?.let { listOf(AgentEvent.ReasoningDelta(it, mid, "r" + ord(), d.str("delta") ?: "")) }
            "session.reasoning.ended" -> sid?.let { s -> d.str("text")?.let { listOf(AgentEvent.ReasoningSet(s, mid, "r" + ord(), it)) } }
            "session.tool.input.started" -> sid?.let {
                listOf(AgentEvent.ToolUpdate(it, mid, d.str("id") ?: "", d.str("name"), ToolStatus.PENDING, null, null))
            }
            "session.tool.called" -> sid?.let {
                listOf(AgentEvent.ToolUpdate(it, mid, d.str("id") ?: "", d.str("name"), ToolStatus.RUNNING, Json.compact(d.objOrNull("input")), null))
            }
            "session.tool.success" -> sid?.let {
                listOf(AgentEvent.ToolUpdate(it, mid, d.str("id") ?: "", null, ToolStatus.COMPLETED, null, toolContent(d)))
            }
            "session.tool.failed" -> sid?.let {
                val err = Json.serverError(d.objOrNull("error"))?.message
                listOf(AgentEvent.ToolUpdate(it, mid, d.str("id") ?: "", null, ToolStatus.ERROR, null, err ?: toolContent(d)))
            }
            "session.execution.started" -> sid?.let { listOf(AgentEvent.Busy(it)) }
            "session.execution.succeeded" -> sid?.let { listOf(AgentEvent.Idle(it)) }
            "session.execution.interrupted" -> sid?.let { listOf(AgentEvent.Idle(it, interrupted = true)) }
            "session.execution.failed" -> sid?.let {
                val e = Json.serverError(d.objOrNull("error")) ?: ServerError("Error", "execution failed")
                if (isInterruption(e)) listOf(AgentEvent.Idle(it, interrupted = true)) else listOf(AgentEvent.Failed(it, e), AgentEvent.Idle(it))
            }
            "session.step.ended" -> sid?.let { s ->
                Json.tokens(d.objOrNull("tokens"))?.let { t ->
                    listOf(AgentEvent.Usage(s, mid, MessageUsage(t, d.num("cost") ?: 0.0, null, null), accumulate = true))
                }
            }
            "session.compaction.ended", "session.revert.committed", "session.revert.cleared" -> sid?.let { listOf(AgentEvent.HistoryChanged(it)) }
            // 4.2.1: a declined tool call or Stop ends the step with {type:"aborted", message:"Step interrupted"}; that is
            // not an error (OpenCode's own UI hides it too): session.execution.interrupted brings the «stopped» notice
            "session.step.failed" -> sid?.let { s -> Json.serverError(d.objOrNull("error"))?.takeUnless { isInterruption(it) }?.let { listOf(AgentEvent.Failed(s, it)) } }
            "session.retry.scheduled" -> sid?.let {
                val e = Json.serverError(d.objOrNull("error"))
                listOf(AgentEvent.Retry(it, e?.message ?: "", d.int("attempt") ?: 0, e))
            }
            "session.status" -> sid?.let { statusEvent(it, d.objOrNull("status")) }
            "session.idle" -> sid?.let { listOf(AgentEvent.Idle(it)) }
            "permission.asked" -> parsePermission(d)?.let { listOf(AgentEvent.PermissionAsked(it)) }
            "permission.replied" -> sid?.let { listOf(AgentEvent.PermissionReplied(it, d.str("requestID") ?: "")) }
            "session.renamed" -> sid?.let { listOf(AgentEvent.Renamed(it, d.str("title") ?: "")) }
            "session.created", "session.deleted", "session.archived", "session.unarchived", "session.moved", "session.forked" ->
                listOf(AgentEvent.SessionsChanged(sid))
            else -> null
        } ?: emptyList()
    }

    private fun statusEvent(sid: String, st: JSONObject?): List<AgentEvent>? = when (st?.str("type")) {
        "idle" -> listOf(AgentEvent.Idle(sid))
        "busy" -> listOf(AgentEvent.Busy(sid))
        "retry" -> listOf(AgentEvent.Retry(sid, st.str("message") ?: ""))
        else -> null
    }

    companion object {
        /** v2 step error for an interrupted step (declined permission, Stop, steering): `{type:"aborted"}`. */
        fun isInterruption(e: ServerError): Boolean =
            e.type == "aborted" || e.message == "Step interrupted"

        fun toolContent(d: JSONObject): String? {
            val items = d.arrOrNull("content")?.objects() ?: return null
            val s = items.joinToString("\n") { c ->
                when (c.str("type")) {
                    "text" -> c.str("text") ?: ""
                    "file" -> "📎 " + (c.str("name") ?: c.str("uri") ?: "")
                    else -> ""
                }
            }.trim()
            return s.ifEmpty { null }
        }

        /** v2 Permission.Request `{id, sessionID, action, resources[], message?}`. */
        fun parsePermission(d: JSONObject): PermissionReq? {
            val id = d.str("id") ?: return null
            val sid = d.str("sessionID") ?: return null
            return PermissionReq(id, sid, d.str("action") ?: "?", d.arrOrNull("resources")?.strings() ?: emptyList(), d.str("message"))
        }
    }
}

/**
 * OpenCode 1 (`/event`): each SSE `data` is `{type, properties}`.
 * Schema: docs/v1.4.0-openapi.json (Event.message.part.updated / .delta, session.status, permission.asked ...).
 * Keeps track of which message ids are user messages (their parts must not be shown as assistant text) and
 * of part types (deltas carry only a part id).
 */
class V1EventMapper : EventMapper {
    private val userMessages = HashSet<String>()
    private val partTypes = HashMap<String, String>()

    override fun map(sse: SseEvent): List<AgentEvent> {
        val root = Json.obj(sse.data) ?: return emptyList()
        // /global/event wraps as {directory, payload}
        val ev = root.objOrNull("payload") ?: root
        val type = ev.str("type") ?: return emptyList()
        val p = ev.objOrNull("properties") ?: JSONObject()
        val sid = p.str("sessionID")
        return when (type) {
            "server.connected" -> listOf(AgentEvent.Connected())
            "message.updated" -> {
                val info = p.objOrNull("info") ?: return emptyList()
                val s = info.str("sessionID") ?: sid ?: return emptyList()
                if (info.str("role") == "user") {
                    info.str("id")?.let { userMessages.add(it) }; emptyList()
                } else {
                    val out = ArrayList<AgentEvent>()
                    V1Client.usage(info)?.takeIf { !it.tokens.isEmpty }?.let { out.add(AgentEvent.Usage(s, info.str("id") ?: "", it, accumulate = false)) }
                    Json.serverError(info.objOrNull("error"))
                        ?.takeIf { it.type != "MessageAbortedError" }
                        ?.let { out.add(AgentEvent.Failed(s, it)) }
                    out
                }
            }
            "message.part.updated" -> partUpdated(p)
            "message.part.delta" -> {
                val s = sid ?: return emptyList()
                val mid = p.str("messageID") ?: ""
                if (mid in userMessages) return emptyList()
                val pid = p.str("partID") ?: return emptyList()
                if (p.str("field") != "text") return emptyList()
                val delta = p.str("delta") ?: ""
                when (partTypes[pid]) {
                    "reasoning" -> listOf(AgentEvent.ReasoningDelta(s, mid, pid, delta))
                    "text", null -> listOf(AgentEvent.TextDelta(s, mid, pid, delta))
                    else -> emptyList()
                }
            }
            "session.status" -> {
                val s = sid ?: return emptyList()
                val st = p.objOrNull("status")
                when (st?.str("type")) {
                    "busy" -> listOf(AgentEvent.Busy(s))
                    "idle" -> listOf(AgentEvent.Idle(s))
                    "retry" -> listOf(AgentEvent.Retry(s, st.str("message") ?: ""))
                    else -> emptyList()
                }
            }
            "session.idle" -> sid?.let { listOf(AgentEvent.Idle(it)) } ?: emptyList()
            "session.compacted" -> sid?.let { listOf(AgentEvent.HistoryChanged(it)) } ?: emptyList()
            "session.error" -> {
                val s = sid ?: return emptyList()
                val e = Json.serverError(p.objOrNull("error")) ?: return emptyList()
                if (e.type == "MessageAbortedError") listOf(AgentEvent.Idle(s, interrupted = true)) else listOf(AgentEvent.Failed(s, e))
            }
            "permission.asked", "permission.updated" -> parsePermission(p)?.let { listOf(AgentEvent.PermissionAsked(it)) } ?: emptyList()
            "permission.replied" -> sid?.let {
                listOf(AgentEvent.PermissionReplied(it, p.str("requestID") ?: p.str("permissionID") ?: ""))
            } ?: emptyList()
            "session.updated" -> {
                val info = p.objOrNull("info")
                val s = info?.str("id") ?: sid
                val out = mutableListOf<AgentEvent>(AgentEvent.SessionsChanged(s))
                if (s != null) info?.str("title")?.let { out.add(AgentEvent.Renamed(s, it)) }
                out
            }
            "session.created", "session.deleted" -> listOf(AgentEvent.SessionsChanged(sid ?: p.objOrNull("info")?.str("id")))
            else -> emptyList()
        }
    }

    private fun partUpdated(p: JSONObject): List<AgentEvent> {
        val part = p.objOrNull("part") ?: return emptyList()
        val s = part.str("sessionID") ?: p.str("sessionID") ?: return emptyList()
        val mid = part.str("messageID") ?: ""
        val pid = part.str("id") ?: return emptyList()
        val ptype = part.str("type") ?: return emptyList()
        partTypes[pid] = ptype
        if (mid in userMessages) return emptyList()
        return when (ptype) {
            "text" -> if (part.optBoolean("synthetic") || part.optBoolean("ignored")) emptyList()
            else listOf(AgentEvent.TextSet(s, mid, pid, part.str("text") ?: ""))
            "reasoning" -> listOf(AgentEvent.ReasoningSet(s, mid, pid, part.str("text") ?: ""))
            "tool" -> listOf(toolEvent(s, mid, part))
            else -> emptyList()
        }
    }

    companion object {
        fun toolStatus(s: String?): ToolStatus = when (s) {
            "running" -> ToolStatus.RUNNING
            "completed" -> ToolStatus.COMPLETED
            "error" -> ToolStatus.ERROR
            else -> ToolStatus.PENDING
        }

        fun toolEvent(sid: String, mid: String, part: JSONObject): AgentEvent.ToolUpdate {
            val st = part.objOrNull("state") ?: JSONObject()
            val status = toolStatus(st.str("status"))
            val out = when (status) {
                ToolStatus.ERROR -> st.str("error")
                ToolStatus.COMPLETED -> st.str("output") ?: st.str("title")
                else -> st.str("title")
            }
            return AgentEvent.ToolUpdate(sid, mid, part.str("callID") ?: part.str("id") ?: "", part.str("tool"), status,
                Json.compact(st.objOrNull("input")), out)
        }

        /** v1 PermissionRequest `{id, sessionID, permission, patterns[]}`; older `{id, sessionID, type, pattern, title}`. */
        fun parsePermission(p: JSONObject): PermissionReq? {
            val id = p.str("id") ?: return null
            val sid = p.str("sessionID") ?: return null
            val action = p.str("permission") ?: p.str("type") ?: "?"
            val res = p.arrOrNull("patterns")?.strings()
                ?: p.arrOrNull("pattern")?.strings()
                ?: listOfNotNull(p.str("pattern"))
            return PermissionReq(id, sid, action, res, p.str("title"))
        }
    }
}
