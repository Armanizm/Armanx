package com.ayar.agent.agent

import com.ayar.agent.runtime.LocalLlm
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 3.0: a real end-to-end run against llama-server (b13605, --jinja) with the pinned Qwen3.5-4B GGUF. Skipped unless
 * the file /tmp/e2e30/RUN exists and holds the server's base URL (http://127.0.0.1:PORT/v1). Tools run with the
 * host's bash in /tmp/e2e30/ws (the agent's /root/armanx-agent is mapped there); the report goes to /tmp/e2e30/report.txt.
 */
class AgentE2ETest {
    @Test fun realModelLargestFiles() = runBlocking {
        val flag = File("/tmp/e2e30/RUN")
        assumeTrue(flag.isFile)
        val url = flag.readText().trim()
        val ws = File("/tmp/e2e30/ws").apply { mkdirs() }
        fun map(s: String) = s.replace(AgentPaths.WORKSPACE, ws.path)
        val runner = object : AgentToolRunner {
            override fun exists(path: String) = File(map(AgentPaths.resolve(path))).exists()
            override suspend fun run(call: ToolCall): ToolResult {
                val p = map(AgentPaths.resolve(call.str("path").ifBlank { "." }))
                return when (call.name) {
                    AgentTools.RUN_SHELL, AgentTools.PYTHON -> {
                        val cmd = if (call.name == AgentTools.PYTHON) { File(ws, "s.py").writeText(call.str("code")); "python3 s.py" } else map(call.str("command"))
                        val pr = ProcessBuilder("bash", "-c", "timeout 120 bash -c " + AgentCommands.q(cmd) + " 2>&1").directory(ws).redirectErrorStream(true).start()
                        val out = pr.inputStream.bufferedReader().readText(); val code = pr.waitFor()
                        ToolResult(code == 0, out.trimEnd() + if (code != 0) "\n[exit code $code]" else "")
                    }
                    AgentTools.READ -> File(p).let { if (it.isFile) ToolResult(true, it.readText().take(12000)) else ToolResult(false, "Error: not found") }
                    AgentTools.WRITE -> File(p).let { it.parentFile?.mkdirs(); if (call.bool("append")) it.appendText(call.str("content")) else it.writeText(call.str("content")); ToolResult(true, "wrote ${it.length()} bytes to ${call.str("path")}") }
                    AgentTools.LIST -> File(p).let { d -> if (!d.isDirectory) ToolResult(false, "Error: not a directory") else
                        ToolResult(true, d.listFiles()!!.sortedBy { it.name }.joinToString("\n") { (if (it.isDirectory) "d " else "- ") + it.length() + "  " + it.name }) }
                    AgentTools.SEARCH -> {
                        val pr = ProcessBuilder("bash", "-c", AgentCommands.search(call.str("query"), map(AgentPaths.resolve(call.str("path").ifBlank { AgentPaths.WORKSPACE })), call.str("mode") == "content", false, false)).start()
                        ToolResult(true, pr.inputStream.bufferedReader().readText())
                    }
                    else -> ToolResult(false, "Error: tool not available in this test")
                }
            }
        }
        val m = LocalLlm.model("qwen3.5-4b")!!
        val http = OkHttpClient.Builder().readTimeout(15, TimeUnit.MINUTES).build()
        val model = LlamaAgentModel(http, url, "e2e", m, 1024, thinking = false)
        val tools = AgentTools.available(ToolEnv(python = true))
        val cfg = AgentConfig(maxSteps = 10, stepTimeoutMs = 900_000, toolTimeoutMs = 150_000, ctx = 8192)
        val sb = StringBuilder()
        val t0 = System.currentTimeMillis()
        var stepStart = t0
        val loop = AgentLoop(model, runner, { _, c, r -> sb.append("APPROVAL asked: ${c.name} (${r.reason}) → allowed\n"); Decision(true) }, tools, cfg,
            log = { line -> val now = System.currentTimeMillis(); sb.append(String.format("[%6.1fs +%5.1fs] %s\n", (now - t0) / 1000.0, (now - stepStart) / 1000.0, line)); stepStart = now })
        val task = "سه فایل بزرگ پوشهٔ /tmp/e2e30/data را پیدا کن، فهرست آن‌ها (نام و اندازه) را در فایلی به نام largest.txt در پوشهٔ کاری بنویس و اندازه‌هایشان را به من بگو."
        val res = loop.run(AgentPrompt.system(tools, AgentPaths.WORKSPACE, cfg.maxSteps, null), emptyList(), task)
        sb.append("\nREASON: ${res.reason}  total ${(System.currentTimeMillis() - t0) / 1000.0}s  steps ${res.steps.size}\n")
        for (s in res.steps) sb.append("--- ${s.index} ${s.status} ${s.tool} ${s.durationMs / 1000.0}s\nthought: ${s.thought}\nargs: ${s.args}\nresult: ${s.result.take(800)}\n")
        sb.append("\nANSWER:\n${res.answer}\n\nlargest.txt:\n" + (File(ws, "largest.txt").takeIf { it.isFile }?.readText() ?: "(missing)"))
        File("/tmp/e2e30/report.txt").writeText(sb.toString())
        println(sb)
    }
}
