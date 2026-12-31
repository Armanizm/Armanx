package com.ayar.agent.goals

import com.ayar.agent.agent.AgentApprover
import com.ayar.agent.agent.AgentConfig
import com.ayar.agent.agent.AgentModel
import com.ayar.agent.agent.AgentToolRunner
import com.ayar.agent.agent.AgentTools
import com.ayar.agent.agent.ApprovalLevel
import com.ayar.agent.agent.Decision
import com.ayar.agent.agent.ModelReply
import com.ayar.agent.agent.ToolCall
import com.ayar.agent.agent.ToolEnv
import com.ayar.agent.agent.ToolResult
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.ZoneId

/**
 * 3.2: goal sessions on the real agent loop with a scripted model and an in-memory "disk": a two-session goal that
 * writes a checkpoint, is saved and reloaded through [GoalStore], resumes from it and finishes; plus the store itself
 * (atomic files, results, duplicate, damaged files) and the ways a session can end.
 */
class GoalSessionTest {
    @get:Rule val tmp = TemporaryFolder()
    private val zone = ZoneId.of("Asia/Tehran")

    private fun tc(name: String, vararg kv: Pair<String, Any>) = ToolCall("c" + System.nanoTime(), name, JSONObject().apply { kv.forEach { put(it.first, it.second) } })

    class Script(private val replies: List<ModelReply>, private val delayMs: Long = 0) : AgentModel {
        val seen = ArrayList<JSONArray>()
        private var i = 0
        override suspend fun complete(messages: JSONArray, tools: JSONArray?): ModelReply {
            seen += messages
            if (delayMs > 0) delay(delayMs)
            return replies.getOrElse(i++) { replies.last() }
        }
        fun taskText(n: Int = 0): String = (0 until seen[n].length()).map { seen[n].getJSONObject(it) }.first { it.getString("role") == "user" }.getString("content")
        fun toolNames(n: Int = 0): String = seen[n].toString()
    }

    /** A tiny fake disk for write_file / list_dir. */
    class Disk : AgentToolRunner {
        val files = LinkedHashMap<String, String>()
        override fun exists(path: String) = com.ayar.agent.agent.AgentPaths.resolve(path) in files
        override suspend fun run(call: ToolCall): ToolResult = when (call.name) {
            AgentTools.WRITE -> { files[com.ayar.agent.agent.AgentPaths.resolve(call.str("path"))] = call.str("content"); ToolResult(true, "wrote") }
            AgentTools.LIST -> ToolResult(true, files.keys.joinToString("\n"))
            AgentTools.DELETE -> { files.remove(com.ayar.agent.agent.AgentPaths.resolve(call.str("path"))); ToolResult(true, "deleted") }
            else -> ToolResult(true, "ok")
        }
    }

    private val tools = AgentTools.available(ToolEnv(python = true))
    private fun cfg(steps: Int = 8, level: ApprovalLevel = ApprovalLevel.SENSITIVE) = AgentConfig(maxSteps = steps, stepTimeoutMs = 5_000, toolTimeoutMs = 5_000, level = level)
    private val allow = AgentApprover { _, _, _ -> Decision(true) }

    private fun newGoal() = Goal("g1", "گزارش", "دو بخش گزارش را در دو جلسه بنویس", budget = GoalBudget(8, 4, 60), cycle = 1, state = GoalState.RUNNING)

    @Test fun two_sessions_checkpoint_then_resume_and_finish() = runBlocking {
        val store = GoalStore(tmp.newFolder("goals"))
        val disk = Disk()
        var g = newGoal(); store.save(g)
        // ---- session 1: writes part 1, then checkpoints "continue"
        val m1 = Script(listOf(
            ModelReply("plan", calls = listOf(tc("write_file", "path" to "part1.md", "content" to "بخش ۱"))),
            ModelReply("", calls = listOf(tc(GoalPrompt.TOOL, "status" to "continue", "progress" to "بخش ۱ نوشته شد", "next_steps" to "بخش ۲ را بنویس", "files" to "part1.md"))),
        ))
        val s1 = GoalSession(g, store.checkpoint(g.id), m1, disk, allow, tools, cfg(), "SYSTEM")
        val (e1, _) = s1.run()
        assertEquals(EndKind.CHECKPOINT, e1.kind)
        assertEquals(CheckpointStatus.CONTINUE, e1.checkpoint.status)
        assertEquals(listOf("/root/armanx-agent/part1.md"), e1.checkpoint.files)
        assertTrue("first session says so", "first session" in m1.taskText())
        assertTrue("goal tool offered", GoalPrompt.TOOL in m1.toolNames())
        val a1 = GoalPlanner.after(g, e1, 1000, zone)
        assertEquals(GoalState.PENDING, a1.goal.state); assertEquals(1, a1.goal.sessions)
        store.saveCheckpoint(e1.checkpoint); store.save(a1.goal)

        // ---- the process dies here; everything comes back from disk
        val store2 = GoalStore(store.root)
        g = GoalPlanner.begin(store2.get("g1")!!, 2000)
        assertEquals(1, g.cycle)
        val ck = store2.checkpoint("g1")!!
        assertEquals("بخش ۱ نوشته شد", ck.progress)

        // ---- session 2: sees the checkpoint, writes part 2, says done
        val m2 = Script(listOf(
            ModelReply("", calls = listOf(tc("write_file", "path" to "part2.md", "content" to "بخش ۲"))),
            ModelReply("", calls = listOf(tc(GoalPrompt.TOOL, "status" to "done", "progress" to "هر دو بخش نوشته شد"))),
        ))
        val s2 = GoalSession(g, ck, m2, disk, allow, tools, cfg(), "SYSTEM")
        assertEquals(2, s2.number)
        val (e2, _) = s2.run()
        val task2 = m2.taskText()
        assertTrue("resumes from the checkpoint", "CHECKPOINT from session 1" in task2 && "بخش ۱ نوشته شد" in task2 && "بخش ۲ را بنویس" in task2)
        assertTrue("system prompt says session 2", (0 until m2.seen[0].length()).any { "session 2 of at most 4" in m2.seen[0].getJSONObject(it).optString("content") })
        assertEquals(EndKind.CHECKPOINT, e2.kind); assertEquals(CheckpointStatus.DONE, e2.checkpoint.status)
        val merged = ck.then(e2.checkpoint)
        assertEquals(listOf("/root/armanx-agent/part1.md", "/root/armanx-agent/part2.md"), merged.files)
        val a2 = GoalPlanner.after(g, e2, 3000, zone)
        assertEquals(GoalState.DONE, a2.goal.state); assertTrue(a2.cycleEnded)
        store2.addResult("g1", GoalResult(g.cycle, g.cycleStart, 3000, a2.result!!, merged.progress, merged.files, merged.runs, 2))
        store2.clearCheckpoint("g1"); store2.save(a2.goal)
        assertEquals(setOf("/root/armanx-agent/part1.md", "/root/armanx-agent/part2.md"), disk.files.keys)
        val r = GoalStore(store.root).results("g1").single()
        assertEquals(GoalState.DONE, r.state); assertEquals("هر دو بخش نوشته شد", r.summary); assertEquals(2, r.sessions)
        assertEquals(null, store2.checkpoint("g1"))
    }

    @Test fun last_step_tag_checkpoint_when_steps_run_out() = runBlocking {
        val m = Script(listOf(
            ModelReply("", calls = listOf(tc("list_dir", "path" to "."))),
            ModelReply("", calls = listOf(tc("list_dir", "path" to "/sdcard"))),
            ModelReply("نیمه کاره.\n<checkpoint>{\"status\":\"continue\",\"progress\":\"فهرست شد\",\"next_steps\":\"مرتب کن\"}</checkpoint>"),
        ))
        val (e, res) = GoalSession(newGoal(), null, m, Disk(), allow, tools, cfg(steps = 3), "S").run()
        assertEquals(EndKind.CHECKPOINT, e.kind); assertEquals("فهرست شد", e.checkpoint.progress); assertEquals(listOf("مرتب کن"), e.checkpoint.next)
        assertNotNull(res)
        // the last-step note asked for the tag
        assertTrue(m.seen.last().toString().contains("<checkpoint>"))
    }

    @Test fun answer_on_forced_last_step_without_tag_is_not_done() = runBlocking {
        val m = Script(listOf(
            ModelReply("", calls = listOf(tc("list_dir", "path" to "."))),
            ModelReply("", calls = listOf(tc("list_dir", "path" to "a"))),
            ModelReply("فعلاً همین."),
        ))
        val (e, _) = GoalSession(newGoal(), null, m, Disk(), allow, tools, cfg(steps = 3), "S").run()
        assertEquals(EndKind.MAX_STEPS, e.kind); assertEquals(CheckpointStatus.CONTINUE, e.checkpoint.status)
        assertEquals(GoalState.PENDING, GoalPlanner.after(newGoal(), e, 0, zone).goal.state)
    }

    @Test fun early_plain_answer_is_done() = runBlocking {
        val m = Script(listOf(ModelReply("کاری لازم نبود؛ پوشه از قبل مرتب است.")))
        val (e, _) = GoalSession(newGoal(), null, m, Disk(), allow, tools, cfg(), "S").run()
        assertEquals(EndKind.ANSWER, e.kind); assertEquals(CheckpointStatus.DONE, e.checkpoint.status)
    }

    @Test fun approver_hold_closes_the_session_as_waiting() = runBlocking {
        val m = Script(listOf(ModelReply("", calls = listOf(tc("delete_path", "path" to "/sdcard/Download/x.apk")))))
        val hold = AgentApprover { _, _, _ -> throw GoalSession.HoldException() }
        val disk = Disk().apply { files["/sdcard/Download/x.apk"] = "x" }
        val (e, res) = GoalSession(newGoal(), null, m, disk, hold, tools, cfg(), "S").run()
        assertEquals(EndKind.APPROVAL_HOLD, e.kind); assertEquals(null, res)
        assertTrue("nothing was deleted", "/sdcard/Download/x.apk" in disk.files)
    }

    @Test fun pre_approved_key_is_recognised() {
        val call = tc("delete_path", "path" to "/sdcard/Download/x.apk")
        val same = ToolCall("other-id", "delete_path", JSONObject().put("path", "/sdcard/Download/x.apk"))
        assertEquals(call.approvalKey(), same.approvalKey())
    }

    @Test fun sensitive_steps_still_ask_in_background_without_confirmed_auto() = runBlocking {
        var asked = 0
        val counting = AgentApprover { _, _, _ -> asked++; Decision(false, reason = "no") }
        val m = Script(listOf(ModelReply("", calls = listOf(tc("delete_path", "path" to "/sdcard/Download/x"))), ModelReply("باشد، حذف نکردم.")))
        val g = newGoal().copy(approval = ApprovalLevel.AUTO, autoConfirmed = false)
        GoalSession(g, null, m, Disk(), counting, tools, cfg(level = g.effectiveLevel), "S").run()
        assertEquals(1, asked)
        // confirmed auto: no question
        asked = 0
        val g2 = g.copy(autoConfirmed = true)
        GoalSession(g2, null, Script(listOf(ModelReply("", calls = listOf(tc("delete_path", "path" to "y"))), ModelReply("حذف شد"))), Disk(), counting, tools, cfg(level = g2.effectiveLevel), "S").run()
        assertEquals(0, asked)
    }

    @Test fun guard_stop_keeps_its_detail() = runBlocking {
        val s = GoalSession(newGoal(), null, Script(listOf(ModelReply("", calls = listOf(tc("list_dir", "path" to ".")))), delayMs = 5_000), Disk(), allow, tools, cfg(), "S")
        var end: SessionEnd? = null
        val outer = launch { end = s.run().first }
        delay(200)
        s.stop(EndKind.GUARD, GoalGuards.HOT)
        s.stop(EndKind.PAUSED) // the first reason wins
        outer.cancel(); outer.join()
        assertEquals(EndKind.GUARD, end?.kind); assertEquals(GoalGuards.HOT, end?.detail)
        val a = GoalPlanner.after(newGoal(), end!!, 0, zone)
        assertEquals(GoalState.PENDING, a.goal.state); assertEquals("guard:thermal", a.goal.note)
    }

    @Test fun stopped_session_end_kind_via_coroutine_scope() = runBlocking {
        val s = GoalSession(newGoal(), null, Script(listOf(ModelReply("x")), delayMs = 5_000), Disk(), allow, tools, cfg(), "S")
        var end: SessionEnd? = null
        val outer = launch {
            end = try { s.run().first } finally { }
        }
        delay(200)
        s.stop(EndKind.TIME_BUDGET)
        outer.cancel(); outer.join()
        // run() caught the cancellation and returned its end before the launch finished
        assertEquals(EndKind.TIME_BUDGET, end?.kind)
    }

    // ------------------------------------------------------------------ store

    @Test fun store_atomic_files_results_duplicate() {
        val st = GoalStore(tmp.newFolder("s"))
        val g = newGoal().copy(createdAt = 10)
        st.save(g)
        assertEquals(g, st.get("g1"))
        assertFalse(java.io.File(st.dir("g1"), "goal.json.tmp").exists())
        st.update("g1") { it.copy(title = "تازه") }
        assertEquals("تازه", st.get("g1")!!.title)
        repeat(GoalStore.MAX_RESULTS + 5) { st.addResult("g1", GoalResult(it, it.toLong(), it.toLong() + 1, GoalState.DONE, "r$it", emptyList(), emptyList(), 1)) }
        val rs = st.results("g1")
        assertEquals(GoalStore.MAX_RESULTS, rs.size); assertEquals("r54", rs.first().summary)
        val d = st.duplicate(st.get("g1")!!, "کپی", 99)
        assertTrue(d.id != "g1"); assertEquals(GoalState.PAUSED, d.state); assertEquals(0, d.cycle); assertTrue(st.results(d.id).isEmpty())
        assertEquals(2, st.all().size)
        st.delete("g1"); assertEquals(null, st.get("g1")); assertEquals(1, st.all().size)
    }

    @Test fun store_write_failure_preserves_previous_file_and_cleans_partial_temp() {
        val root = tmp.newFolder("write-failure")
        val stable = newGoal().copy(title = "stable")
        GoalStore(root).save(stable)
        val failing = GoalStore(root, object : GoalStoreFileOps {
            override fun write(file: java.io.File, text: String) {
                file.writeText("partial")
                throw IOException("simulated disk full")
            }
            override fun move(source: java.io.File, target: java.io.File, atomic: Boolean) {
                fail("move must not run after a failed temp write")
            }
        })
        try {
            failing.save(stable.copy(title = "corrupt"))
            fail("expected write failure")
        } catch (expected: IOException) {
            assertEquals("simulated disk full", expected.message)
        }
        assertEquals("stable", GoalStore(root).get("g1")!!.title)
        assertFalse(java.io.File(GoalStore(root).dir("g1"), "goal.json.tmp").exists())
    }

    @Test fun store_falls_back_when_atomic_move_is_unsupported() {
        val root = tmp.newFolder("move-fallback")
        val stable = newGoal().copy(title = "before")
        GoalStore(root).save(stable)
        var atomicAttempts = 0
        var fallbackAttempts = 0
        val fallback = GoalStore(root, object : GoalStoreFileOps {
            override fun write(file: java.io.File, text: String) = file.writeText(text)
            override fun move(source: java.io.File, target: java.io.File, atomic: Boolean) {
                if (atomic) {
                    atomicAttempts++
                    throw AtomicMoveNotSupportedException(source.path, target.path, "simulated filesystem")
                }
                fallbackAttempts++
                Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        })
        fallback.save(stable.copy(title = "after"))
        assertEquals(1, atomicAttempts)
        assertEquals(1, fallbackAttempts)
        assertEquals("after", GoalStore(root).get("g1")!!.title)
        assertFalse(java.io.File(GoalStore(root).dir("g1"), "goal.json.tmp").exists())
    }

    @Test fun store_move_failure_preserves_previous_file_and_cleans_temp() {
        val root = tmp.newFolder("move-failure")
        val stable = newGoal().copy(title = "stable")
        GoalStore(root).save(stable)
        val failing = GoalStore(root, object : GoalStoreFileOps {
            override fun write(file: java.io.File, text: String) = file.writeText(text)
            override fun move(source: java.io.File, target: java.io.File, atomic: Boolean) {
                throw IOException(if (atomic) "atomic move failed" else "fallback move failed")
            }
        })
        try {
            failing.save(stable.copy(title = "must-not-replace"))
            fail("expected move failure")
        } catch (expected: IOException) {
            assertEquals("atomic move failed", expected.message)
        }
        assertEquals("stable", GoalStore(root).get("g1")!!.title)
        assertFalse(java.io.File(GoalStore(root).dir("g1"), "goal.json.tmp").exists())
    }

    @Test fun store_fallback_move_failure_preserves_previous_file_and_cleans_temp() {
        val root = tmp.newFolder("fallback-failure")
        val stable = newGoal().copy(title = "stable")
        GoalStore(root).save(stable)
        val failing = GoalStore(root, object : GoalStoreFileOps {
            override fun write(file: java.io.File, text: String) = file.writeText(text)
            override fun move(source: java.io.File, target: java.io.File, atomic: Boolean) {
                if (atomic) throw AtomicMoveNotSupportedException(source.path, target.path, "simulated filesystem")
                throw IOException("fallback move failed")
            }
        })
        try {
            failing.save(stable.copy(title = "must-not-replace"))
            fail("expected fallback move failure")
        } catch (expected: IOException) {
            assertEquals("fallback move failed", expected.message)
        }
        assertEquals("stable", GoalStore(root).get("g1")!!.title)
        assertFalse(java.io.File(GoalStore(root).dir("g1"), "goal.json.tmp").exists())
    }

    @Test fun store_failed_temp_write_preserves_previous_goal_and_cleans_temp_path() {
        val st = GoalStore(tmp.newFolder("write-failure"))
        val original = newGoal()
        st.save(original)
        val goalFile = java.io.File(st.dir("g1"), GoalStore.GOAL)
        val before = goalFile.readText()
        // A directory at the temp-file path makes the real writeText operation fail.
        val temp = java.io.File(st.dir("g1"), GoalStore.GOAL + ".tmp")
        assertTrue(temp.mkdir())

        val failure = runCatching { st.save(original.copy(title = "must not replace")) }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(before, goalFile.readText())
        assertEquals(original, st.get("g1"))
        assertFalse("empty temp directory is removed in finally", temp.exists())
    }

    @Test fun store_failed_move_preserves_destination_and_cleans_temp_file() {
        val st = GoalStore(tmp.newFolder("move-failure"))
        val goalDir = st.dir("g1")
        val destination = java.io.File(goalDir, GoalStore.GOAL)
        assertTrue(destination.mkdir())
        val sentinel = java.io.File(destination, "keep.txt")
        sentinel.writeText("previous destination")

        val failure = runCatching { st.save(newGoal()) }.exceptionOrNull()

        assertNotNull("replacing a non-empty destination directory must fail", failure)
        assertTrue(destination.isDirectory)
        assertEquals("previous destination", sentinel.readText())
        assertFalse("temporary file is removed after move failure",
            java.io.File(goalDir, GoalStore.GOAL + ".tmp").exists())
    }

    @Test fun store_survives_a_damaged_file() {
        val st = GoalStore(tmp.newFolder("bad"))
        st.save(newGoal())
        java.io.File(st.dir("g1"), GoalStore.GOAL).writeText("{ broken")
        assertEquals(null, st.get("g1"))
        assertTrue(java.io.File(st.dir("g1"), GoalStore.GOAL + ".bad").exists())
        assertTrue(st.all().isEmpty())
    }

    @Test fun store_checkpoint_history_is_capped() {
        val st = GoalStore(tmp.newFolder("h"))
        for (i in 1..40) st.saveCheckpoint(Checkpoint("g1", 1, i, progress = "p$i"))
        assertEquals("p40", st.checkpoint("g1")!!.progress)
        assertTrue(java.io.File(st.dir("g1"), "checkpoints").listFiles()!!.size <= 30)
        st.clearCheckpoint("g1"); assertEquals(null, st.checkpoint("g1"))
    }

    @Test fun store_ids_are_path_safe() {
        val st = GoalStore(tmp.newFolder("ids"))
        assertEquals("etcpasswd", st.dir("../../etc/passwd").name)
        assertTrue(GoalStore.newId().matches(Regex("g[0-9a-f]{10}")))
    }
}
