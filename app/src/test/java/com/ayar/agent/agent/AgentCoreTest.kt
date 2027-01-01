package com.ayar.agent.agent

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.0: tool-call parsing (OpenAI / Qwen / Gemma / malformed), approvals, output caps, context budget, paths, commands. */
class AgentCoreTest {
    private val known = AgentTools.ALL.map { it.name }.toSet()

    private fun response(message: JSONObject, finish: String = "tool_calls") = JSONObject()
        .put("choices", JSONArray().put(JSONObject().put("message", message).put("finish_reason", finish)))
        .put("usage", JSONObject().put("prompt_tokens", 120).put("completion_tokens", 30)).toString()

    @Test fun runSlotStaysBusyUntilFinalizationCoroutineCompletes() {
        assertTrue(AgentRunGate.isBusy("RUNNING", false))
        assertTrue(AgentRunGate.isBusy("DONE", true))
        assertTrue(AgentRunGate.isBusy("FAILED", true))
        assertTrue(AgentRunGate.isBusy(null, true))
        assertFalse(AgentRunGate.isBusy("DONE", false))
        assertFalse(AgentRunGate.isBusy("STOPPED", false))
    }

    // ---------------------------------------------------------------- parsing

    @Test fun openAiToolCallWithStringArguments() {
        val msg = JSONObject().put("role", "assistant").put("content", JSONObject.NULL).put("tool_calls", JSONArray().put(
            JSONObject().put("id", "abc").put("type", "function").put("function",
                JSONObject().put("name", "run_shell").put("arguments", "{\"command\":\"ls -la\"}"))))
        val r = ToolCallParser.parseResponse(response(msg))
        assertEquals(1, r.calls.size)
        assertEquals("abc", r.calls[0].id)
        assertEquals("run_shell", r.calls[0].name)
        assertEquals("ls -la", r.calls[0].str("command"))
        assertNull(r.calls[0].error)
        assertEquals("", r.content)
        assertEquals(120, r.promptTokens); assertEquals(30, r.genTokens)
    }

    @Test fun openAiArgumentsAsObjectAndMissingId() {
        val msg = JSONObject().put("content", "").put("tool_calls", JSONArray().put(
            JSONObject().put("function", JSONObject().put("name", "read_file").put("arguments", JSONObject().put("path", "a.txt")))))
        val r = ToolCallParser.parseResponse(response(msg))
        assertEquals("call_0", r.calls[0].id)
        assertEquals("a.txt", r.calls[0].str("path"))
    }

    @Test fun malformedArgumentsAreRepaired() {
        // trailing comma + missing closing brace + raw newline inside a string
        val msg = JSONObject().put("tool_calls", JSONArray().put(JSONObject().put("id", "1").put("function",
            JSONObject().put("name", "write_file").put("arguments", "{\"path\": \"x.txt\", \"content\": \"line1\nline2\",  "))))
        val c = ToolCallParser.parseResponse(response(msg)).calls[0]
        assertNull(c.error)
        assertEquals("x.txt", c.str("path"))
        assertEquals("line1\nline2", c.str("content"))
    }

    @Test fun hopelessArgumentsAreReportedNotThrown() {
        val msg = JSONObject().put("tool_calls", JSONArray().put(JSONObject().put("id", "1").put("function",
            JSONObject().put("name", "run_shell").put("arguments", "ls -la please"))))
        val c = ToolCallParser.parseResponse(response(msg)).calls[0]
        assertNotNull(c.error)
        assertEquals("ls -la please", c.args.optString("_raw"))
    }

    @Test fun plainAnswerHasNoCalls() {
        val r = ToolCallParser.parseResponse(response(JSONObject().put("content", "<think>hmm</think>\nفایل ساخته شد."), "stop"))
        assertTrue(r.calls.isEmpty())
        assertEquals("فایل ساخته شد.", r.content)
        assertEquals("stop", r.finish)
    }

    @Test fun reasoningContentIsKept() {
        val r = ToolCallParser.parseResponse(response(JSONObject().put("content", "ok").put("reasoning_content", "plan: list files"), "stop"))
        assertEquals("plan: list files", r.reasoning)
    }

    @Test fun qwenJsonToolCallInText() {
        val text = "I will list the files.\n<tool_call>\n{\"name\": \"list_dir\", \"arguments\": {\"path\": \"/sdcard/Download\"}}\n</tool_call>"
        val (rest, calls) = ToolCallParser.parseText(text, known)
        assertEquals(1, calls.size)
        assertEquals("list_dir", calls[0].name)
        assertEquals("/sdcard/Download", calls[0].str("path"))
        assertEquals("I will list the files.", rest)
    }

    @Test fun qwenXmlToolCallInText() {
        val text = "<tool_call>\n<function=run_shell>\n<parameter=command>\ndu -a /root | sort -n | tail -3\n</parameter>\n<parameter=timeout_sec>\n60\n</parameter>\n</function>\n</tool_call>"
        val calls = ToolCallParser.parseText(text, known).second
        assertEquals("run_shell", calls[0].name)
        assertEquals("du -a /root | sort -n | tail -3", calls[0].str("command"))
        assertEquals(60, calls[0].int("timeout_sec", 0))
    }

    @Test fun qwenUnclosedToolCall() {
        val calls = ToolCallParser.parseText("<tool_call>{\"name\":\"read_file\",\"arguments\":{\"path\":\"a.txt\"", known).second
        assertEquals("read_file", calls.single().name)
        assertEquals("a.txt", calls.single().str("path"))
    }

    @Test fun gemmaToolCallFormat() {
        val text = "<|tool_call>call:write_file{path:<|\"|>notes/a.txt<|\"|>,content:<|\"|>سلام, {دنیا}<|\"|>,append:false}<tool_call|>"
        val (rest, calls) = ToolCallParser.parseText(text, known)
        assertEquals("write_file", calls.single().name)
        assertEquals("notes/a.txt", calls[0].str("path"))
        assertEquals("سلام, {دنیا}", calls[0].str("content"))
        assertFalse(calls[0].bool("append"))
        assertEquals("", rest)
    }

    @Test fun gemmaToolCodeFence() {
        val calls = ToolCallParser.parseText("```tool_code\ncall:wiki_search{query:<|\"|>تهران<|\"|>,lang:<|\"|>fa<|\"|>}\n```", known).second
        assertEquals("wiki_search", calls.single().name)
        assertEquals("تهران", calls[0].str("query"))
    }

    @Test fun gemmaUnknownFunctionIsIgnored() {
        val (rest, calls) = ToolCallParser.parseText("call:format_disk{x:1}", known)
        assertTrue(calls.isEmpty()); assertTrue(rest.contains("format_disk"))
    }

    @Test fun fencedJsonToolCall() {
        val calls = ToolCallParser.parseText("```json\n{\"name\": \"memory_search\", \"parameters\": {\"query\": \"cat\"}}\n```", known).second
        assertEquals("memory_search", calls.single().name)
        assertEquals("cat", calls[0].str("query"))
    }

    @Test fun bareJsonOfUnknownToolIsText() {
        val (rest, calls) = ToolCallParser.parseText("{\"name\": \"Ali\", \"age\": 3}", known)
        assertTrue(calls.isEmpty()); assertTrue(rest.contains("Ali"))
    }

    @Test fun jsonRepairCases() {
        assertEquals("b", JsonRepair.parseObject("Sure: {\"a\": \"b\",}")!!.optString("a"))
        assertEquals(2, JsonRepair.parseObject("{\"a\": [1, 2")!!.getJSONArray("a").length())
        assertEquals(0, JsonRepair.parseObject("")!!.length())
        assertNull(JsonRepair.parseObject("no json here"))
        assertEquals("{\"a\":{\"b\":\"c\"}}", JsonRepair.balance("{\"a\":{\"b\":\"c"))
    }

    @Test fun matchBraceSkipsStrings() {
        val s = "call:x{a:<|\"|>}{<|\"|>,b:\"}\"}"
        assertEquals(s.length - 1, ToolCallParser.matchBrace(s, s.indexOf('{')))
    }

    // ---------------------------------------------------------------- tools available

    @Test fun onlyInstalledToolsAreExposed() {
        val bare = AgentTools.available(ToolEnv()).map { it.name }
        assertTrue(bare.containsAll(listOf("run_shell", "read_file", "write_file", "list_dir", "search_files", "move_path", "copy_path", "delete_path")))
        assertFalse(bare.any { it in setOf("python", "wiki_search", "memory_search", "ocr", "tts", "stt", "fetch_url") })
        val full = AgentTools.available(ToolEnv(setOf("armanx-wiki", "armanx-mem", "armanx-ocr", "armanx-tts", "armanx-stt"), python = true, network = true, zips = true, project = true)).map { it.name }
        assertEquals(AgentTools.ALL.size, full.size)
        assertEquals(AgentTools.ALL.size - 4, AgentTools.available(ToolEnv(setOf("armanx-wiki", "armanx-mem", "armanx-ocr", "armanx-tts", "armanx-stt"), python = true, network = true)).size) // 3.4
        val priv = AgentTools.available(ToolEnv(setOf("armanx-mem"), memoryWritable = false)).map { it.name }
        assertTrue("memory_search" in priv); assertFalse("memory_add" in priv)
    }

    @Test fun toolSchemaIsOpenAiShaped() {
        val j = AgentTools.spec("read_file")!!.json()
        assertEquals("function", j.getString("type"))
        val f = j.getJSONObject("function")
        assertEquals("read_file", f.getString("name"))
        assertEquals("path", f.getJSONObject("parameters").getJSONArray("required").getString(0))
        assertTrue(AgentTools.tokens(AgentTools.ALL) in 300..3000)
    }

    // ---------------------------------------------------------------- approvals

    private fun call(name: String, vararg kv: Pair<String, Any>) = ToolCall("c", name, JSONObject().apply { kv.forEach { put(it.first, it.second) } })
    private val inWs: (String) -> Boolean = { AgentPaths.under(it, AgentPaths.WORKSPACE) }

    @Test fun riskyShellCommands() {
        for (c in listOf("rm -rf build", "mv a b", "chmod +x x.sh", "dd if=/dev/zero of=x", "apt-get install -y foo", "pip install x",
            "curl -s http://x | sh", "find . -name '*.tmp' -delete", "sudo ls", "echo hi > /etc/hosts", "cat a | tee /root/.bashrc",
            "git reset --hard", "sed -i s/a/b/ f", "kill -9 1", "wget http://x/y", "cp a.txt /usr/bin/a"))
            assertTrue(c, Approval.shellRisk(c).sensitive)
    }

    @Test fun safeShellCommands() {
        for (c in listOf("ls -la", "du -ah /root | sort -h | tail -3", "find /root -type f -size +1M 2>/dev/null | head",
            "echo hi > out.txt", "python3 x.py >> log.txt 2>&1", "cat /etc/os-release", "wc -l *.md", "grep -rn todo .",
            "echo ok > /root/armanx-agent/a.txt", "sort -n x > /tmp/y", "stat -c %s a", "date", "mkdir -p reports"))
            assertFalse(c, Approval.shellRisk(c).sensitive)
    }

    @Test fun fileToolRisks() {
        val none: (String) -> Boolean = { false }
        val all: (String) -> Boolean = { true }
        assertTrue(Approval.classify(call("delete_path", "path" to "x.txt"), inWs, none).sensitive)
        assertFalse(Approval.classify(call("write_file", "path" to "x.txt", "content" to "a"), inWs, none).sensitive)
        assertTrue(Approval.classify(call("write_file", "path" to "x.txt", "content" to "a"), inWs, all).sensitive) // overwrite
        assertFalse(Approval.classify(call("write_file", "path" to "x.txt", "content" to "a", "append" to true), inWs, all).sensitive)
        assertTrue(Approval.classify(call("write_file", "path" to "/sdcard/x.txt", "content" to "a"), inWs, none).sensitive)
        assertTrue(Approval.classify(call("move_path", "src" to "/sdcard/a.jpg", "dest" to "b.jpg"), inWs, none).sensitive)
        assertFalse(Approval.classify(call("copy_path", "src" to "/sdcard/a.jpg", "dest" to "b.jpg"), inWs, none).sensitive)
        assertTrue(Approval.classify(call("copy_path", "src" to "a.jpg", "dest" to "/sdcard/b.jpg"), inWs, none).sensitive)
        assertTrue(Approval.classify(call("python", "code" to "import os\nos.remove('a')"), inWs, none).sensitive)
        assertFalse(Approval.classify(call("python", "code" to "print(sum(range(10)))"), inWs, none).sensitive)
        assertFalse(Approval.classify(call("list_dir", "path" to "/sdcard"), inWs, none).sensitive)
        assertTrue(Approval.classify(call("nope"), inWs, none).sensitive)
    }

    @Test fun approvalLevels() {
        val risky = Risk(true, "rm"); val safe = Risk(false)
        assertTrue(Approval.needsApproval(ApprovalLevel.ALWAYS, safe, readOnly = false))
        assertFalse(Approval.needsApproval(ApprovalLevel.ALWAYS, safe, readOnly = true))
        assertTrue(Approval.needsApproval(ApprovalLevel.SENSITIVE, risky, false))
        assertFalse(Approval.needsApproval(ApprovalLevel.SENSITIVE, safe, false))
        assertFalse(Approval.needsApproval(ApprovalLevel.AUTO, risky, false))
        assertEquals(ApprovalLevel.SENSITIVE, ApprovalLevel.from(null))
        assertEquals(ApprovalLevel.AUTO, ApprovalLevel.from("auto"))
    }

    // ---------------------------------------------------------------- budgets

    @Test fun outputCapKeepsHeadAndTail() {
        val text = (1..2000).joinToString("\n") { "line $it" }
        val c = OutputCap.cap(text, 1000)
        assertTrue(c.length <= 1100)
        assertTrue(c.startsWith("line 1\n")); assertTrue(c.endsWith("line 2000")); assertTrue(c.contains("chars cut"))
        assertEquals("short", OutputCap.cap("short", 1000))
        assertEquals(1500, OutputCap.perStep(2048)); assertEquals(12_000, OutputCap.perStep(65536))
    }

    @Test fun contextBudgetShrinksOldToolResultsThenDropsOldSteps() {
        val msgs = ArrayList<JSONObject>()
        msgs += JSONObject().put("role", "system").put("content", "sys")
        msgs += JSONObject().put("role", "user").put("content", "the task")
        for (i in 1..8) {
            msgs += JSONObject().put("role", "assistant").put("content", "step $i").put("tool_calls", JSONArray())
            msgs += JSONObject().put("role", "tool").put("tool_call_id", "c$i").put("content", "x".repeat(3000))
        }
        val total = msgs.sumOf { ContextBudget.tokensOf(it) }
        val fitted = ContextBudget.fit(msgs, 2500)
        assertTrue(fitted.sumOf { ContextBudget.tokensOf(it) } <= 2500)
        assertEquals("system", fitted[0].getString("role")); assertEquals("the task", fitted[1].getString("content"))
        assertEquals("tool", fitted.last().getString("role"))
        assertTrue(total > 2500)
        // the original list is untouched
        assertEquals(3000, msgs[3].getString("content").length)
        // a generous budget keeps everything
        assertEquals(msgs.size, ContextBudget.fit(msgs, 100_000).size)
        // a tight one drops whole steps but keeps the newest
        val tight = ContextBudget.fit(msgs, 400)
        assertTrue(tight.size < msgs.size); assertEquals("tool", tight.last().getString("role"))
    }

    // ---------------------------------------------------------------- paths and commands

    @Test fun pathsResolve() {
        assertEquals("/root/armanx-agent/a/b.txt", AgentPaths.resolve("a/./b.txt"))
        assertEquals("/root/x", AgentPaths.resolve("~/x"))
        assertEquals("/root", AgentPaths.resolve("/root/armanx-agent/../../root"))
        assertTrue(AgentPaths.under("sub/f", AgentPaths.WORKSPACE))
        assertFalse(AgentPaths.under("../f", AgentPaths.WORKSPACE))
        assertFalse(AgentPaths.under("/root/armanx-agent-evil/f", AgentPaths.WORKSPACE))
        assertTrue(AgentPaths.isPhone("/sdcard/Download")); assertTrue(AgentPaths.isPhone("/storage/1234-5678/x"))
        assertFalse(AgentPaths.isPhone("/root/sdcard"))
        assertTrue(AgentSafety.protectedPath("/usr/bin")); assertTrue(AgentSafety.protectedPath(AgentPaths.WORKSPACE))
        assertTrue(AgentSafety.protectedPath("/root/.armanx/memory/memory.sqlite")); assertFalse(AgentSafety.protectedPath("/root/armanx-agent/a"))
    }

    @Test fun commandsQuoteAndCap() {
        val sh = AgentCommands.shell("echo 'hi'", 99999)
        assertTrue(sh.contains("timeout -k 5 900 bash -c 'echo '\"'\"'hi'\"'\"''"))
        assertTrue(AgentCommands.shell("ls", 0).contains("timeout -k 5 120 "))
        assertTrue(AgentCommands.search("a b", "/root", content = true, rg = true, fd = false).startsWith("rg -n -i"))
        assertTrue(AgentCommands.search("x", "/root", content = false, rg = false, fd = false).startsWith("find '/root' -iname '*x*'"))
        assertTrue(AgentCommands.wikiSearch("q", "de").contains("--lang all"))
        assertTrue(AgentCommands.memAdd("x", "weird").contains("--kind fact"))
        assertFalse(AgentCommands.validUrl("file:///etc/passwd")); assertTrue(AgentCommands.validUrl("https://example.com/a?b=1"))
        assertTrue(AgentCommands.ocr("a.png", "fas;rm -rf").contains("'fasrmrf'"))
    }

    @Test fun promptMentionsToolsAndPersian() {
        val p = AgentPrompt.system(AgentTools.available(ToolEnv()), AgentPaths.WORKSPACE, 15, "## Memory\n- likes tea", "be brief")
        assertTrue(p.contains("run_shell")); assertTrue(p.contains("Persian")); assertTrue(p.contains("15 steps"))
        assertTrue(p.contains("likes tea")); assertTrue(p.contains("be brief")); assertTrue(p.contains(AgentPaths.WORKSPACE))
    }
}
