package com.ayar.agent.agent

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Durable write-ahead journal for agent tool calls.
 *
 * A STARTED record is written before entering a tool. If the process dies before a terminal
 * record is committed, the call is ambiguous and must be reconciled by a person; it is never
 * automatically replayed.
 */
data class AgentToolCheckpoint(
    val runId: String,
    val chatId: String,
    val stepIndex: Int,
    val callId: String,
    val tool: String,
    val args: String,
    val state: State,
    val updatedAt: Long = System.currentTimeMillis(),
    val result: String = "",
) {
    enum class State { STARTED, SUCCEEDED, FAILED, UNKNOWN }

    fun json(): JSONObject = JSONObject()
        .put("runId", runId).put("chatId", chatId).put("stepIndex", stepIndex)
        .put("callId", callId).put("tool", tool).put("args", args)
        .put("state", state.name).put("updatedAt", updatedAt).put("result", result)

    companion object {
        fun from(o: JSONObject) = AgentToolCheckpoint(
            runId = o.optString("runId"), chatId = o.optString("chatId"),
            stepIndex = o.optInt("stepIndex"), callId = o.optString("callId"),
            tool = o.optString("tool"), args = o.optString("args"),
            state = runCatching { State.valueOf(o.optString("state")) }.getOrDefault(State.UNKNOWN),
            updatedAt = o.optLong("updatedAt"), result = o.optString("result"),
        )
    }
}

/** Atomic, append-only per-run tool journal. Files are private to the app's internal storage. */
class AgentCheckpointStore(private val root: File) {
    @Synchronized
    fun record(checkpoint: AgentToolCheckpoint) {
        require(checkpoint.runId.matches(Regex("[A-Za-z0-9._-]{1,100}"))) { "invalid run id" }
        require(checkpoint.callId.length <= 200 && checkpoint.tool.length <= 120)
        root.mkdirs()
        val target = File(root, "${checkpoint.runId}.checkpoints.json")
        val events = runCatching { JSONArray(target.readText()) }.getOrElse { JSONArray() }
        // A state transition for one call is a new event; keep the latest 300 events per run.
        events.put(checkpoint.json())
        val bounded = JSONArray()
        for (i in maxOf(0, events.length() - MAX_EVENTS) until events.length()) bounded.put(events.getJSONObject(i))
        val temp = File(root, target.name + ".tmp")
        FileOutputStream(temp).use { stream ->
            stream.write(bounded.toString().toByteArray(StandardCharsets.UTF_8))
            stream.fd.sync()
        }
        try {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        pruneRuns()
    }

    /** Returns calls whose last durable state is not a known success. Never returns replay instructions. */
    @Synchronized
    fun unresolved(): List<AgentToolCheckpoint> {
        if (!root.isDirectory) return emptyList()
        return root.listFiles()?.filter { it.isFile && it.name.endsWith(".checkpoints.json") }
            ?.flatMap { file ->
                val latest = LinkedHashMap<String, AgentToolCheckpoint>()
                runCatching { JSONArray(file.readText()) }.getOrNull()?.let { a ->
                    for (i in 0 until a.length()) {
                        val cp = runCatching { AgentToolCheckpoint.from(a.getJSONObject(i)) }.getOrNull() ?: continue
                        latest[cp.callId] = cp
                    }
                }
                latest.values.filter { it.state != AgentToolCheckpoint.State.SUCCEEDED }
                    .map { it.copy(state = if (it.state == AgentToolCheckpoint.State.STARTED) AgentToolCheckpoint.State.UNKNOWN else it.state) }
            } ?: emptyList()
    }

    private fun pruneRuns() {
        root.listFiles()?.filter { it.isFile && it.name.endsWith(".checkpoints.json") }
            ?.sortedByDescending { it.lastModified() }?.drop(MAX_RUNS)?.forEach { it.delete() }
    }

    companion object {
        const val MAX_EVENTS = 300
        const val MAX_RUNS = 100
    }
}
