package com.ayar.agent.goals

import com.ayar.agent.agent.AgentCommands
import com.ayar.agent.agent.AgentConfig
import com.ayar.agent.agent.AgentPaths
import com.ayar.agent.agent.AgentPrompt
import com.ayar.agent.agent.AgentToolRunner
import com.ayar.agent.agent.AgentTools
import com.ayar.agent.agent.Decision
import com.ayar.agent.agent.LlamaAgentModel
import com.ayar.agent.agent.ToolCall
import com.ayar.agent.agent.ToolEnv
import com.ayar.agent.agent.ToolResult
import com.ayar.agent.runtime.LocalLlm
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * 3.2: a tiny goal over two sessions against a real llama-server + Qwen3.5-4B (like AgentE2ETest). Skipped unless
 * /tmp/e2e32/RUN holds the server's base URL. Session 1 gets 3 steps (so it must checkpoint), session 2 resumes from
 * the checkpoint saved through GoalStore. Report: /tmp/e2e32/report.txt.
 */
class GoalE2ETest {
    @Test fun realModelTwoSessionsResume() = runBlocking {
        val flag = File("/tmp/e2e32/RUN")
        assumeTrue(flag.isFile)
        val url = flag.readText().trim()
        val ws = File("/tmp/e2e32/ws").apply { deleteRecursively(); mkdirs() }
        fun map(s: String) = s.replace(AgentPaths.WORKSPACE, ws.path)
        val runner = object : AgentToolRunner {
            override fun exists(path: String) = File(map(AgentPaths.resolve(path))).exists()
            override suspend fun run(call: ToolCall): ToolResult {
                val p = map(AgentPaths.resolve(call.str("path").ifBlank { "." }))
                return when (call.name) {
                    AgentTools.RUN_SHELL -> {
                        val pr = ProcessBuilder("bash", "-c", "timeout 60 bash -c " + AgentCommands.q(map(call.str("command"))) + " 2>&1").directory(ws).redirectErrorStream(true).start()
                        val out = pr.inputStream.bufferedReader().readText(); val code = pr.waitFor()
                        ToolResult(code == 0, out.trimEnd())
                    }
                    AgentTools.READ -> File(p).let { if (it.isFile) ToolResult(true, it.readText().take(8000)) else ToolResult(false, "Error: not found") }
                    AgentTools.WRITE -> File(p).let { it.parentFile?.mkdirs(); if (call.bool("append")) it.appendText(call.str("content")) else it.writeText(call.str("content")); ToolResult(true, "wrote ${it.length()} bytes") }
                    AgentTools.LIST -> File(p).let { d -> if (!d.isDirectory) ToolResult(false, "Error: not a directory") else ToolResult(true, d.listFiles()!!.sortedBy { it.name }.joinToString("\n") { it.name }) }
                    else -> ToolResult(false, "Error: tool not available in this test")
                }
            }
        }
        val m = LocalLlm.model("qwen3.5-4b")!!
        val http = OkHttpClient.Builder().readTimeout(15, TimeUnit.MINUTES).build()
        val model = LlamaAgentModel(http, url, "e2e", m, 768, thinking = false)
        val tools = AgentTools.available(ToolEnv())
        val store = GoalStore(File("/tmp/e2e32/goals").apply { deleteRecursively(); mkdirs() })
        var g = Goal("e2e", "سه فایل", "در پوشهٔ کاری سه فایل a.txt و b.txt و c.txt بساز؛ در هر کدام فقط نام خودش را بنویس. در هر جلسه حداکثر یک فایل بساز.",
            budget = GoalBudget(3, 3, 60), state = GoalState.PENDING, nextAt = 0)
        store.save(g)
        val sb = StringBuilder()
        val t0 = System.currentTimeMillis()
        for (n in 1..3) {
            g = GoalPlanner.begin(store.get("e2e")!!, System.currentTimeMillis())
            val ck = store.checkpoint("e2e")
            val cfg = AgentConfig(maxSteps = g.budget.maxSteps, stepTimeoutMs = 900_000, toolTimeoutMs = 120_000, ctx = 8192, maxTokens = 768)
            val s = GoalSession(g, ck, model, runner, { _, c, r -> sb.append("approval ${c.name} (${r.reason}) → allowed\n"); Decision(true) }, tools, cfg,
                AgentPrompt.system(tools, AgentPaths.WORKSPACE, cfg.maxSteps, null), log = { sb.append(String.format("[%6.1fs] %s\n", (System.currentTimeMillis() - t0) / 1000.0, it)) })
            val (end, _) = s.run()
            sb.append("SESSION $n END ${end.kind} status ${end.checkpoint.status} progress=${end.checkpoint.progress.take(300)} next=${end.checkpoint.next} files=${end.checkpoint.files}\n")
            for (st in s.steps) sb.append("  - ${st.index} ${st.status} ${st.tool} ${st.args.replace("\n", " ").take(160)}\n")
            val merged = ck?.then(end.checkpoint) ?: end.checkpoint
            val after = GoalPlanner.after(g, end.copy(checkpoint = merged), System.currentTimeMillis(), ZoneId.of("Asia/Tehran"))
            if (after.cycleEnded) store.clearCheckpoint("e2e") else store.saveCheckpoint(merged)
            store.save(after.goal)
            sb.append("  → state ${after.goal.state} sessions ${after.goal.sessions}\n")
            if (after.goal.state != GoalState.PENDING) break
        }
        sb.append("\nworkspace: " + ws.list()!!.sorted().joinToString(", ") + "\ntotal ${(System.currentTimeMillis() - t0) / 1000.0}s\n")
        File("/tmp/e2e32/report.txt").writeText(sb.toString())
        println(sb)
    }
}
