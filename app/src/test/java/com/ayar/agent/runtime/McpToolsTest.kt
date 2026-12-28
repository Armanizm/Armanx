package com.ayar.agent.runtime

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** 4.4: the Armanx MCP server: its OpenCode 2.6.7 config entry and the server's own behaviour (run with python3). */
class McpToolsTest {
    private fun fixture(n: String) = javaClass.getResource("/oc2/$n")!!.readText()

    @Test fun entryHasTheShapeOpenCode267Accepted() {
        // fixture: the `mcp` section the real 2.6.7 server connected and listed the tools of
        val accepted = JSONObject(fixture("mcp-config-accepted.json")).getJSONObject("mcp").getJSONObject("armanx")
        val e = McpTools.entry(false)
        assertEquals(accepted.keys().asSequence().toSet(), e.keys().asSequence().toSet())
        assertEquals("local", e.getString("type"))
        assertEquals(listOf("python3", McpTools.SCRIPT_PATH), (0 until 2).map { e.getJSONArray("command").getString(it) })
        assertTrue(e.getBoolean("enabled"))
        assertFalse("plain function tools, not Code Mode", e.getBoolean("codemode"))
        assertTrue("minutes, not OpenCode's 5 s default", e.getInt("timeout") >= 600_000)
        assertEquals("0", e.getJSONObject("environment").getString("ARMANX_PRIVATE"))
        assertEquals("1", McpTools.entry(true).getJSONObject("environment").getString("ARMANX_PRIVATE"))
        assertTrue(e.getJSONObject("environment").getString("ARMANX_PRIVATE_FOLDERS").split(":").containsAll(listOf("DCIM", "WhatsApp")))
    }

    @Test fun toolNamesMatchWhatTheModelSaw() {
        val seen = JSONObject(fixture("mcp-tools-seen.txt").let { it.substring(0, it.indexOf(", \"last\"")) + "}" }).getJSONArray("tools")
        val names = (0 until seen.length()).map { seen.getString(it) }
        // the 4.4 tools as the real 2.6.7 listed them; 4.6's schedule_* follow the same `armanx_<tool>` naming
        assertTrue(names.containsAll(McpTools.OPENCODE_TOOLS.take(7)))
        assertEquals(listOf("armanx_schedule_create", "armanx_schedule_list", "armanx_schedule_delete"), McpTools.OPENCODE_TOOLS.drop(7))
        assertTrue(fixture("mcp-list.json").contains("\"connected\""))
    }

    @Test fun configAddsAndRemovesOnlyOurServer() {
        val withOther = JSONObject().put("mcp", JSONObject().put("other", JSONObject().put("type", "remote").put("url", "https://x")))
        McpTools.applyToConfig(withOther, true, false)
        assertTrue(withOther.getJSONObject("mcp").has("armanx")); assertTrue(withOther.getJSONObject("mcp").has("other"))
        McpTools.applyToConfig(withOther, false, false)
        assertFalse(withOther.getJSONObject("mcp").has("armanx")); assertTrue(withOther.getJSONObject("mcp").has("other"))
        val alone = JSONObject(); McpTools.applyToConfig(alone, true, false); McpTools.applyToConfig(alone, false, false)
        assertFalse("empty section removed", alone.has("mcp"))
    }

    @Test fun opencodeConfigCarriesTheSwitchAndPrivateMode() {
        val on = GuestSetup.opencodeConfig(true, armanxTools = true, privateMode = true)
        assertTrue(McpTools.isRegistered(on))
        assertEquals("1", JSONObject(on).getJSONObject("mcp").getJSONObject("armanx").getJSONObject("environment").getString("ARMANX_PRIVATE"))
        val off = GuestSetup.opencodeConfig(true, existing = on, armanxTools = false)
        assertFalse(McpTools.isRegistered(off))
        assertFalse(McpTools.isRegistered(GuestSetup.opencodeConfig(true)))
    }

    @Test fun generatedScriptIsTheRepoScript() {
        val f = listOf(File("../scripts/armanx-mcp.py"), File("scripts/armanx-mcp.py")).firstOrNull { it.exists() }
        assumeTrue(f != null)
        assertEquals(f!!.readText(), McpTools.SCRIPT)
        assertFalse(McpTools.SCRIPT.contains("import requests")) // standard library only
    }

    // ---- the server itself, run with python3 (skipped where there is none) ----

    private val python = listOf("/usr/bin/python3", "/usr/local/bin/python3").firstOrNull { File(it).canExecute() }

    private fun session(env: Map<String, String>, vararg calls: Pair<String, JSONObject>): List<JSONObject> {
        assumeTrue(python != null)
        val script = File.createTempFile("armanx-mcp", ".py").apply { writeText(McpTools.SCRIPT); deleteOnExit() }
        val pb = ProcessBuilder(python, script.path)
        pb.environment().putAll(env)
        val p = pb.start()
        val lines = buildList {
            add(JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "initialize").put("params", JSONObject().put("protocolVersion", "2025-06-18")))
            add(JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized"))
            add(JSONObject().put("jsonrpc", "2.0").put("id", 2).put("method", "tools/list"))
            calls.forEachIndexed { i, (n, a) -> add(JSONObject().put("jsonrpc", "2.0").put("id", 10 + i).put("method", "tools/call")
                .put("params", JSONObject().put("name", n).put("arguments", a))) }
        }
        p.outputStream.bufferedWriter().use { w -> lines.forEach { w.write(it.toString()); w.newLine() } }
        val out = p.inputStream.bufferedReader().readLines().map { JSONObject(it) }
        p.waitFor(30, TimeUnit.SECONDS)
        return out
    }

    private fun text(r: JSONObject) = r.getJSONObject("result").getJSONArray("content").getJSONObject(0).getString("text")
    private fun isError(r: JSONObject) = r.getJSONObject("result").getBoolean("isError")

    private fun tmp(): File = kotlin.io.path.createTempDirectory("mcpt").toFile().apply { deleteOnExit() }

    @Test fun handshakeAndToolList() {
        val r = session(mapOf("ARMANX_BIN" to tmp().path))
        assertEquals("one answer per request, none for the notification", 2, r.size)
        assertEquals("2025-06-18", r[0].getJSONObject("result").getString("protocolVersion"))
        val tools = r[1].getJSONObject("result").getJSONArray("tools")
        assertEquals(McpTools.TOOLS, (0 until tools.length()).map { tools.getJSONObject(it).getString("name") })
        for (i in 0 until tools.length()) assertEquals("object", tools.getJSONObject(i).getJSONObject("inputSchema").getString("type"))
    }

    @Test fun everyToolDegradesWithAClearMessageWhenNotInstalled() {
        val empty = tmp()
        val args = mapOf("wiki_search" to JSONObject().put("query", "x"), "wiki_read" to JSONObject().put("path", "A/x"),
            "memory_search" to JSONObject().put("query", "x"), "memory_save" to JSONObject().put("text", "x"),
            "ocr_image" to JSONObject().put("path", "/tmp/x.png"), "transcribe_audio" to JSONObject().put("path", "/tmp/x.wav"),
            "speak_text" to JSONObject().put("text", "سلام"))
        val r = session(mapOf("ARMANX_BIN" to empty.path, "ARMANX_ZIM_DIR" to empty.path), *args.map { it.key to it.value }.toTypedArray())
        assertEquals(2 + args.size, r.size)
        for (x in r.drop(2)) { assertTrue(isError(x)); assertTrue(text(x), text(x).contains("not installed") && text(x).contains("Agent toolkit")) }
    }

    @Test fun wikiWithoutAZimFileSaysSo() {
        val bin = tmp(); File(bin, "armanx-wiki").apply { writeText("#!/bin/sh\necho hit\n"); setExecutable(true) }
        val r = session(mapOf("ARMANX_BIN" to bin.path, "ARMANX_ZIM_DIR" to tmp().path), "wiki_search" to JSONObject().put("query", "تهران"))
        assertTrue(isError(r[2])); assertTrue(text(r[2]).contains("No offline Wikipedia file"))
    }

    private fun fakeOcr(): File = tmp().also { File(it, "armanx-ocr").apply { writeText("#!/bin/sh\necho \"TEXT OF $1\"\n"); setExecutable(true) } }

    @Test fun privateModeRefusesPersonalFoldersForOcrAndTranscribe() {
        val sd = tmp(); val dcim = File(sd, "DCIM/Camera").apply { mkdirs() }; val img = File(dcim, "a.jpg").apply { writeText("x") }
        val music = File(sd, "Music").apply { mkdirs() }; val ok = File(music, "b.png").apply { writeText("x") }
        val bin = fakeOcr(); File(bin, "armanx-stt").apply { writeText("#!/bin/sh\necho spoken\n"); setExecutable(true) }
        val env = mapOf("ARMANX_BIN" to bin.path, "ARMANX_PRIVATE" to "1", "ARMANX_PRIVATE_ROOTS" to sd.path)
        val r = session(env, "ocr_image" to JSONObject().put("path", img.path), "transcribe_audio" to JSONObject().put("path", img.path),
            "ocr_image" to JSONObject().put("path", "${sd.path}/Music/../DCIM/Camera/a.jpg"), "ocr_image" to JSONObject().put("path", ok.path))
        for (i in 2..4) { assertTrue(isError(r[i])); assertTrue(text(r[i]), text(r[i]).contains("Private mode is on")) }
        assertFalse(isError(r[5])); assertEquals("TEXT OF ${ok.path}", text(r[5]))
        // private mode off: the same DCIM file is read
        val off = session(env + ("ARMANX_PRIVATE" to "0"), "ocr_image" to JSONObject().put("path", img.path))
        assertFalse(isError(off[2])); assertEquals("TEXT OF ${img.path}", text(off[2]))
    }

    @Test fun missingFileAndSpeakTextPath() {
        val bin = fakeOcr(); File(bin, "armanx-tts").apply { writeText("#!/bin/sh\ncat > /dev/null; echo x > \"$2\"; echo \"$2\"\n"); setExecutable(true) }
        val outDir = tmp()
        val r = session(mapOf("ARMANX_BIN" to bin.path, "ARMANX_OUT_DIR" to outDir.path),
            "ocr_image" to JSONObject().put("path", "/nope/x.png"), "speak_text" to JSONObject().put("text", "سلام دنیا"),
            "no_such_tool" to JSONObject())
        assertTrue(text(r[2]).startsWith("No such file"))
        assertFalse(isError(r[3])); assertTrue(text(r[3]), text(r[3]).startsWith("Audio written to ${outDir.path}/speech-"))
        assertTrue(isError(r[4]))
    }

    // ---- 4.6 scheduled jobs: the tools only write requests; the app saves after the user's Confirm ----

    @Test fun scheduleCreateWritesARequestNotAJob() {
        val jobs = tmp()
        val r = session(mapOf("ARMANX_JOBS_DIR" to jobs.path),
            "schedule_create" to JSONObject().put("title", "گزارش فضا").put("prompt", "df -h").put("schedule", "daily").put("time", "۲۳:۰۰")
                .put("permissions", org.json.JSONArray().put("bash").put("rm").put("*")),
            "schedule_create" to JSONObject().put("title", "x").put("prompt", "y").put("schedule", "weekly").put("time", "9:00"),
            "schedule_create" to JSONObject().put("title", "x").put("prompt", "y"),
            "schedule_create" to JSONObject().put("title", "w").put("prompt", "y").put("when", "هر ۳ ساعت").put("mode", "offline"),
            "schedule_list" to JSONObject(),
            "schedule_delete" to JSONObject().put("id", "abc"))
        assertFalse(isError(r[2])); assertTrue(text(r[2]), text(r[2]).contains("Confirm"))
        assertTrue(isError(r[3])); assertTrue(text(r[3]).contains("weekly needs days"))
        assertTrue(isError(r[4]))
        assertFalse(isError(r[5]))
        assertFalse(File(jobs, "jobs.json").exists()) // nothing saved by the tool
        assertTrue(text(r[6]), text(r[6]).contains("2 request(s) waiting"))
        assertFalse(isError(r[7]))
        val files = File(jobs, "pending").listFiles()!!.filter { it.name.endsWith(".json") }.map { JSONObject(it.readText()) }
        assertEquals(3, files.size)
        val c = files.first { it.optString("title") == "گزارش فضا" }
        assertEquals("create", c.getString("op"))
        assertEquals("23:00", c.getJSONObject("schedule").getString("time"))
        assertEquals(listOf("bash"), (0 until c.getJSONArray("permissions").length()).map { c.getJSONArray("permissions").getString(it) })
        assertEquals("offline", files.first { it.optString("title") == "w" }.getString("mode"))
        assertEquals("abc", files.first { it.getString("op") == "delete" }.getString("id"))
        // the app reads them back as drafts
        files.forEach { assertFalse(com.ayar.agent.auto.JobRequest.parse(it.toString(), 0, java.time.ZoneId.of("Asia/Tehran")) is com.ayar.agent.auto.JobRequest.Invalid) }
    }

    @Test fun scheduleListShowsTheAppsMirror() {
        val jobs = tmp()
        File(jobs, "jobs.json").writeText("""[{"id":"j1","title":"Storage","when":"Every day at 23:00","enabled":true,"next":"2026-12-28T23:00","last":null}]""")
        val r = session(mapOf("ARMANX_JOBS_DIR" to jobs.path), "schedule_list" to JSONObject())
        assertTrue(text(r[2]), text(r[2]).contains("j1 | Storage | Every day at 23:00 | on | next: 2026-12-28T23:00"))
    }
}
