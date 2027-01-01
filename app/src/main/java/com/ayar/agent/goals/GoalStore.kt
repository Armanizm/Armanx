package com.ayar.agent.goals

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * 3.2: goals on disk (no Android): `<root>/<id>/goal.json`, `checkpoint.json`, `results.json`, `checkpoints/` (history of
 * the current cycle). Every write goes to a temp file first and is renamed over the old one, so a kill mid-write never
 * leaves half a file. One lock for the whole store (goals change rarely; sessions are minutes long).
 */
internal interface GoalStoreFileOps {
    fun write(file: File, text: String)
    fun move(source: File, target: File, atomic: Boolean)
}

private object NioGoalStoreFileOps : GoalStoreFileOps {
    override fun write(file: File, text: String) = file.writeText(text)

    override fun move(source: File, target: File, atomic: Boolean) {
        if (atomic) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } else {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

class GoalStore internal constructor(
    val root: File,
    private val fileOps: GoalStoreFileOps = NioGoalStoreFileOps,
) {
    private val lock = Any()

    fun dir(id: String) = File(root, safe(id))

    fun all(): List<Goal> = synchronized(lock) {
        (root.listFiles()?.filter { it.isDirectory } ?: emptyList()).mapNotNull { d -> read(File(d, GOAL))?.let { Goal.fromJson(it) } }
            .sortedWith(compareByDescending<Goal> { it.state.live }.thenByDescending { it.createdAt })
    }

    fun get(id: String): Goal? = synchronized(lock) { read(File(dir(id), GOAL))?.let { Goal.fromJson(it) } }

    fun save(g: Goal) = synchronized(lock) { write(File(dir(g.id).apply { mkdirs() }, GOAL), g.toJson()) }

    /** Read-modify-write under the lock; returns the saved goal (null when it no longer exists). */
    fun update(id: String, f: (Goal) -> Goal): Goal? = synchronized(lock) {
        val g = get(id) ?: return null
        f(g).also { save(it) }
    }

    fun delete(id: String) = synchronized(lock) { dir(id).deleteRecursively() }

    fun checkpoint(id: String): Checkpoint? = synchronized(lock) { Checkpoint.fromJson(read(File(dir(id), CHECKPOINT))) }

    fun saveCheckpoint(c: Checkpoint) = synchronized(lock) {
        val d = dir(c.goalId).apply { mkdirs() }
        write(File(d, CHECKPOINT), c.toJson())
        // history of this cycle's checkpoints (newest 30)
        val h = File(d, "checkpoints").apply { mkdirs() }
        write(File(h, "c${c.cycle}-s${c.session}.json"), c.toJson())
        h.listFiles()?.sortedByDescending { it.lastModified() }?.drop(30)?.forEach { it.delete() }
    }

    /**
     * 3.5: the checkpoint that ended the last cycle. A short goal can finish in one session; its cycle-end clears the
     * working checkpoint, so this copy is what «نتایج» and the self-test read to see that a checkpoint was really written.
     */
    fun saveLastCheckpoint(c: Checkpoint) = synchronized(lock) { write(File(dir(c.goalId).apply { mkdirs() }, LAST_CHECKPOINT), c.toJson()) }

    fun lastCheckpoint(id: String): Checkpoint? = synchronized(lock) { Checkpoint.fromJson(read(File(dir(id), LAST_CHECKPOINT))) }

    fun clearCheckpoint(id: String) = synchronized(lock) { File(dir(id), CHECKPOINT).delete(); File(dir(id), "checkpoints").deleteRecursively() }

    fun results(id: String): List<GoalResult> = synchronized(lock) {
        val a = readArray(File(dir(id), RESULTS)) ?: return emptyList()
        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { o -> GoalResult.fromJson(o) } }.sortedByDescending { it.ended }
    }

    fun addResult(id: String, r: GoalResult) = synchronized(lock) {
        val list = (listOf(r) + results(id)).take(MAX_RESULTS)
        File(dir(id).apply { mkdirs() }, RESULTS).let { f -> atomic(f, JSONArray(list.map { it.toJson() }).toString(1)) }
    }

    /** «تکثیر»: a copy with a new id, waiting, with no history. */
    fun duplicate(g: Goal, title: String, now: Long): Goal = g.copy(
        id = newId(), title = title, state = GoalState.PAUSED, createdAt = now, updatedAt = now, nextAt = null, cycle = 0, sessions = 0,
        usedMs = 0, failures = 0, note = GoalNote.PAUSED, pending = null, lastResult = "", lastRunAt = 0,
    ).also { save(it) }

    private fun read(f: File): JSONObject? = try { if (f.isFile) JSONObject(f.readText()) else null } catch (_: Exception) {
        // a damaged file: keep it aside for the crash report, start clean
        runCatching { f.renameTo(File(f.parentFile, f.name + ".bad")) }; null
    }

    private fun readArray(f: File): JSONArray? = try { if (f.isFile) JSONArray(f.readText()) else null } catch (_: Exception) { null }

    private fun write(f: File, o: JSONObject) = atomic(f, o.toString(1))

    private fun atomic(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        try {
            fileOps.write(tmp, text)
            try {
                fileOps.move(tmp, f, atomic = true)
            } catch (_: AtomicMoveNotSupportedException) {
                // Same-directory replacement is still preferable to deleting the last good copy first.
                fileOps.move(tmp, f, atomic = false)
            }
        } finally {
            // A failed write/move must leave the previous destination intact and not accumulate stale temp files.
            if (tmp.exists()) tmp.delete()
        }
    }

    companion object {
        const val GOAL = "goal.json"
        const val CHECKPOINT = "checkpoint.json"
        const val RESULTS = "results.json"
        const val LAST_CHECKPOINT = "last-checkpoint.json"
        const val MAX_RESULTS = 50
        fun newId(): String = "g" + UUID.randomUUID().toString().replace("-", "").take(10)
        private fun safe(id: String) = id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "x" }
    }
}
