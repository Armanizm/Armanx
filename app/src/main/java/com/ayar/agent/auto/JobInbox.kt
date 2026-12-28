package com.ayar.agent.auto

import android.content.Context
import com.ayar.agent.App
import java.io.File
import java.time.ZoneId

/**
 * 4.6: job requests the chat model wrote through the MCP tool (`/root/armanx/jobs/pending/<id>.json` in the built-in
 * Linux). Nothing is saved until the user taps Confirm on the card ([confirm]); Cancel deletes the request. The app
 * mirrors the job list to `/root/armanx/jobs/jobs.json` for the `schedule_list` tool.
 */
object JobInbox {
    const val DIR = "/root/armanx/jobs"

    data class Pending(val file: File, val request: JobRequest)

    private fun guest(path: String): File? = runCatching { App.server.runtime.guest(path) }.getOrNull()
    fun pendingDir(): File? = guest("$DIR/pending")

    fun pending(now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): List<Pending> {
        val files = pendingDir()?.listFiles { f -> f.isFile && f.name.endsWith(".json") }?.sortedBy { it.name } ?: return emptyList()
        return files.mapNotNull { f ->
            val r = runCatching { JobRequest.parse(f.readText(), now, zone) }.getOrNull()
            if (r == null || r is JobRequest.Invalid) { f.delete(); null } else Pending(f, r)
        }
    }

    /** The user tapped Confirm: save (and schedule) the job or delete it. Returns the job id. */
    fun confirm(ctx: Context, p: Pending, now: Long = System.currentTimeMillis()): String? {
        val store = AutoStore(ctx)
        val id = when (val r = p.request) {
            is JobRequest.Create -> AutoStore.newId().also { id -> val t = r.draft.toTask(id, now); store.save(t); AutoScheduler.schedule(ctx, t, now) }
            is JobRequest.Delete -> r.jobId.takeIf { store.task(it) != null }?.also { AutoScheduler.cancel(ctx, it); store.delete(it) }
            is JobRequest.Invalid -> null
        }
        p.file.delete()
        mirror(ctx)
        return id
    }

    fun decline(p: Pending) { p.file.delete() }

    /** Saves a confirmed draft that did not come from a file (templates, plain words in the form). */
    fun save(ctx: Context, d: JobDraft, now: Long = System.currentTimeMillis()): AutoTask {
        val t = d.toTask(AutoStore.newId(), now)
        AutoStore(ctx).save(t); AutoScheduler.schedule(ctx, t, now)
        return t
    }

    fun mirror(ctx: Context) {
        runCatching {
            if (guest("/root")?.isDirectory != true) return // Linux not installed yet
            val f = guest("$DIR/jobs.json") ?: return
            if (f.parentFile?.let { it.isDirectory || it.mkdirs() } != true) return
            val store = AutoStore(ctx)
            val hist = store.history()
            f.writeText(JobsMirror.encode(store.tasks(), { store.next(it) }, { id -> hist.firstOrNull { it.taskId == id } }, ZoneId.systemDefault()))
        }
    }
}
