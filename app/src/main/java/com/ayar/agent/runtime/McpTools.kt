package com.ayar.agent.runtime

import org.json.JSONArray
import org.json.JSONObject

/**
 * 4.4 «ابزارهای آرمانکس برای مدل آنلاین»: a small local MCP server (stdio, Python 3 standard library, generated from
 * scripts/armanx-mcp.py) that gives the online model wiki_search / wiki_read / memory_search / memory_save / ocr_image /
 * transcribe_audio / speak_text. It wraps the Agent Toolkit commands; a tool whose part is not installed answers with
 * a clear message.
 *
 * Checked against the real OpenCode 2.6.7 (stub model, 2026-12-27): the `mcp` section takes
 * `{type:"local", command:[…], environment:{…}, enabled, timeout, codemode}`; the tools reach the model as
 * `armanx_<tool>` (e.g. `armanx_ocr_image`) and `GET /api/mcp` reports `{"name":"armanx","status":{"status":"connected"}}`.
 * `codemode` is set false so the tools are plain function tools (not hidden behind Code Mode), and `timeout` is raised
 * from OpenCode's 5 s default because OCR / speech to text take minutes on a phone. Pure; unit-tested (McpToolsTest).
 */
object McpTools {
    const val NAME = "armanx"
    const val SCRIPT_PATH = "${Toolkit.LIB_DIR}/armanx_mcp.py"
    const val PYTHON = "/usr/bin/python3"
    const val TIMEOUT_MS = 900_000
    val TOOLS = listOf("wiki_search", "wiki_read", "memory_search", "memory_save", "ocr_image", "transcribe_audio", "speak_text",
        "schedule_create", "schedule_list", "schedule_delete") // 4.6: scheduled jobs (confirmed in the app)
    /** The names OpenCode gives them (server name + "_" + tool). */
    val OPENCODE_TOOLS = TOOLS.map { "${NAME}_$it" }

    fun entry(privateMode: Boolean): JSONObject = JSONObject()
        .put("type", "local")
        .put("command", JSONArray().put("python3").put(SCRIPT_PATH))
        .put("enabled", true)
        .put("environment", JSONObject().put("ARMANX_PRIVATE", if (privateMode) "1" else "0")
            .put("ARMANX_PRIVATE_ROOTS", PrivateMode.ROOTS.joinToString(":"))
            .put("ARMANX_PRIVATE_FOLDERS", PrivateMode.FOLDERS.joinToString(":")))
        .put("codemode", false)
        .put("timeout", TIMEOUT_MS)

    /** Adds (or removes, when [enabled] is false) our server in the config's `mcp` section; other servers stay. */
    fun applyToConfig(o: JSONObject, enabled: Boolean, privateMode: Boolean) {
        val mcp = o.optJSONObject("mcp") ?: JSONObject()
        if (enabled) mcp.put(NAME, entry(privateMode)) else mcp.remove(NAME)
        if (mcp.length() == 0) o.remove("mcp") else o.put("mcp", mcp)
    }

    fun isRegistered(config: String?): Boolean =
        runCatching { JSONObject(config ?: return false).optJSONObject("mcp")?.has(NAME) == true }.getOrDefault(false)

    /** The program text written to [SCRIPT_PATH]. */
    val SCRIPT: String get() = GeneratedScripts.MCP
}
