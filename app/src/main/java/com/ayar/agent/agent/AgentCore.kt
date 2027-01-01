package com.ayar.agent.agent

import org.json.JSONArray
import org.json.JSONObject

/** A run owns the shared execution slot until its coroutine has fully completed finalization. */
object AgentRunGate {
    fun isBusy(runState: String?, jobActive: Boolean): Boolean = jobActive || runState == "RUNNING"
}

/*
 * 3.0 «حالت عامل»: the pure logic of the offline agent (no Android): tool specs, tool-call parsing for llama-server's
 * OpenAI format and the raw Qwen / Gemma formats, approval classification, output caps, the context budget and the
 * loop guard. Everything here is unit tested (AgentCoreTest, AgentLoopTest).
 */

/** One tool call the model asked for. [error] is set when its arguments could not be read even after repair. */
data class ToolCall(val id: String, val name: String, val args: JSONObject, val error: String? = null) {
    fun str(k: String): String = args.optString(k, "").let { if (it == "null") "" else it }
    fun int(k: String, def: Int): Int = args.opt(k)?.toString()?.trim()?.toDoubleOrNull()?.toInt() ?: def
    fun bool(k: String): Boolean = args.opt(k)?.toString()?.trim()?.lowercase() in setOf("true", "1", "yes")
    /** Stable key for loop detection (same tool, same arguments). */
    val key: String get() = name + ":" + canonical(args)

    companion object {
        fun canonical(o: Any?): String = when (o) {
            is JSONObject -> o.keys().asSequence().toList().sorted().joinToString(",", "{", "}") { "$it=" + canonical(o.opt(it)) }
            is JSONArray -> (0 until o.length()).joinToString(",", "[", "]") { canonical(o.opt(it)) }
            is String -> o.trim().replace(Regex("\\s+"), " ")
            else -> o.toString()
        }
    }
}

/** What one model turn gave back. */
data class ModelReply(
    val content: String,
    val reasoning: String = "",
    val calls: List<ToolCall> = emptyList(),
    val finish: String? = null,
    val promptTokens: Int = 0,
    val genTokens: Int = 0,
)

// ------------------------------------------------------------------------------------------------ tools

data class ToolParam(val name: String, val type: String, val desc: String, val required: Boolean = true)
data class ToolSpec(val name: String, val desc: String, val params: List<ToolParam>, val readOnly: Boolean = false) {
    fun json(): JSONObject {
        val props = JSONObject()
        for (p in params) props.put(p.name, JSONObject().put("type", p.type).put("description", p.desc))
        val req = JSONArray(); params.filter { it.required }.forEach { req.put(it.name) }
        return JSONObject().put("type", "function").put("function", JSONObject().put("name", name).put("description", desc)
            .put("parameters", JSONObject().put("type", "object").put("properties", props).put("required", req)))
    }
}

/** What is installed / allowed right now; decides which tools the model sees. */
data class ToolEnv(
    val commands: Set<String> = emptySet(),
    val python: Boolean = false,
    val network: Boolean = false,
    val memoryWritable: Boolean = true,
    /** 3.0.1: "All files access" granted ⇒ /sdcard is reachable by the file tools and inside the Linux (run_shell). */
    val phoneStorage: Boolean = true,
    /** 3.3 «توانایی‌های گوشی»: the phone tools that are on and permitted (decided by PhoneGate). */
    val phone: List<ToolSpec> = emptyList(),
    /** 3.4: the chat has a zip attached (zip_list / zip_read are shown). */
    val zips: Boolean = false,
    /** 3.4 «حالت پروژه»: the agent works in a source project (search_code / edit_file are shown). */
    val project: Boolean = false,
)

object AgentTools {
    const val RUN_SHELL = "run_shell"; const val PYTHON = "python"; const val READ = "read_file"; const val WRITE = "write_file"
    const val LIST = "list_dir"; const val SEARCH = "search_files"; const val MOVE = "move_path"; const val COPY = "copy_path"
    const val DELETE = "delete_path"; const val WIKI_SEARCH = "wiki_search"; const val WIKI_READ = "wiki_read"
    const val MEM_SEARCH = "memory_search"; const val MEM_ADD = "memory_add"; const val OCR = "ocr"; const val TTS = "tts"
    const val STT = "stt"; const val FETCH = "fetch_url"
    // 3.4: zips and source projects
    const val ZIP_LIST = "zip_list"; const val ZIP_READ = "zip_read"; const val SEARCH_CODE = "search_code"; const val EDIT_FILE = "edit_file"
    val PROJECT_TOOLS = setOf(SEARCH_CODE, EDIT_FILE)
    val ZIP_TOOLS = setOf(ZIP_LIST, ZIP_READ)

    private fun p(n: String, d: String, t: String = "string", r: Boolean = true) = ToolParam(n, t, d, r)

    val ALL = listOf(
        ToolSpec(RUN_SHELL, "Run a bash command in the agent workspace (Ubuntu arm64 under proot on the phone). Output is capped.",
            listOf(p("command", "bash command"), p("timeout_sec", "max seconds (default 120)", "integer", false))),
        ToolSpec(PYTHON, "Run a Python 3 script (cwd = workspace). Print what you need.", listOf(p("code", "the script"))),
        ToolSpec(READ, "Read a text file. Paths: Linux paths, or phone storage as /sdcard/...", listOf(p("path", "file path"),
            p("offset", "start line (0-based)", "integer", false), p("max_chars", "max characters", "integer", false),
            p("end_line", "last line (1-based); with it lines are numbered 'N| '", "integer", false)), readOnly = true),
        ToolSpec(WRITE, "Write (or append to) a text file. Relative paths are in the workspace.", listOf(p("path", "file path"),
            p("content", "full text"), p("append", "append instead of replace", "boolean", false))),
        ToolSpec(LIST, "List a directory with sizes (bytes) and dates.", listOf(p("path", "directory")), readOnly = true),
        ToolSpec(SEARCH, "Find files by name or text inside a folder.", listOf(p("query", "text or name pattern"),
            p("path", "folder (default workspace)", r = false), p("mode", "name or content (default name)", r = false)), readOnly = true),
        ToolSpec(MOVE, "Move or rename a file/folder (also in phone storage /sdcard/...).", listOf(p("src", "source"), p("dest", "destination path"))),
        ToolSpec(COPY, "Copy a file/folder (also in phone storage /sdcard/...).", listOf(p("src", "source"), p("dest", "destination path"))),
        ToolSpec(DELETE, "Delete a file or folder.", listOf(p("path", "path to delete"))),
        ToolSpec(WIKI_SEARCH, "Search offline Wikipedia. Prefer it over your own memory for facts.",
            listOf(p("query", "search words"), p("lang", "fa, en or all (default all)", r = false)), readOnly = true),
        ToolSpec(WIKI_READ, "Read an offline Wikipedia article (path from wiki_search).", listOf(p("path", "article path")), readOnly = true),
        ToolSpec(MEM_SEARCH, "Search the user's long-term memory (facts, preferences, past chats).", listOf(p("query", "what to look for")), readOnly = true),
        ToolSpec(MEM_ADD, "Save a lasting fact the user stated (never secrets).", listOf(p("text", "the fact"),
            p("kind", "fact, preference, project, event or note", r = false))),
        ToolSpec(OCR, "Text from a picture or scanned PDF (Persian+English).", listOf(p("path", "image or pdf"), p("lang", "fas+eng (default)", r = false)), readOnly = true),
        ToolSpec(TTS, "Persian text to speech into a .wav file.", listOf(p("text", "text"), p("out", "output .wav path", r = false))),
        ToolSpec(STT, "Speech to text from an audio file.", listOf(p("path", "audio file"), p("lang", "fa, en or auto", r = false)), readOnly = true),
        ToolSpec(FETCH, "Download a web page as text (only when the internet is on).", listOf(p("url", "http(s) url")), readOnly = true),
        ToolSpec(ZIP_LIST, "List the files inside a .zip (path, size, date) without unpacking it.", listOf(p("path", "the .zip file"),
            p("filter", "only paths containing this text", r = false)), readOnly = true),
        ToolSpec(ZIP_READ, "Read one file inside a .zip (text, code, PDF text) without unpacking it.", listOf(p("path", "the .zip file"),
            p("entry", "path inside the zip (from zip_list)"), p("offset", "start line (0-based)", "integer", false), p("max_chars", "max characters", "integer", false)), readOnly = true),
        ToolSpec(SEARCH_CODE, "Search the project's code: text or regex in all source files (path:line: text), or symbols=true to list classes/functions.",
            listOf(p("query", "text, regex or symbol name"), p("regex", "query is a regex", "boolean", false), p("glob", "only files like *.kt or src/**/*.java", r = false),
                p("symbols", "list declarations instead", "boolean", false), p("path", "folder (default project)", r = false)), readOnly = true),
        ToolSpec(EDIT_FILE, "Change part of a file. Either find (exact current text, unique, no line numbers) + replace, or patch (unified diff with @@ -line,count +line,count @@ hunks). Small changes only; the user sees the diff.",
            listOf(p("path", "file path"), p("find", "exact text to replace", r = false), p("replace", "new text", r = false),
                p("all", "replace every occurrence", "boolean", false), p("patch", "unified diff instead of find/replace", r = false))),
    )

    fun spec(name: String): ToolSpec? = ALL.firstOrNull { it.name == name } ?: com.ayar.agent.phone.PhoneTools.get(name)?.spec
        ?: com.ayar.agent.skills.SkillTools.spec(name) // 3.4

    /** Only the tools that work now: toolkit commands installed, python present, network allowed, memory writable. */
    fun available(env: ToolEnv): List<ToolSpec> = ALL.filter {
        when (it.name) {
            PYTHON -> env.python
            WIKI_SEARCH, WIKI_READ -> "armanx-wiki" in env.commands
            MEM_SEARCH -> "armanx-mem" in env.commands
            MEM_ADD -> "armanx-mem" in env.commands && env.memoryWritable
            OCR -> "armanx-ocr" in env.commands
            TTS -> "armanx-tts" in env.commands
            STT -> "armanx-stt" in env.commands
            FETCH -> env.network
            ZIP_LIST, ZIP_READ -> env.zips || env.project
            SEARCH_CODE, EDIT_FILE -> env.project
            else -> true
        }
    } + env.phone.filter { com.ayar.agent.phone.PhoneTools.isPhone(it.name) }

    fun json(tools: List<ToolSpec>): JSONArray = JSONArray().also { a -> tools.forEach { a.put(it.json()) } }

    /** Rough token cost of the tool block in the prompt (the template prints the schemas). */
    fun tokens(tools: List<ToolSpec>): Int = ContextBudget.estimate(json(tools).toString())
}

// ------------------------------------------------------------------------------------------------ parsing

object JsonRepair {
    /** Parses a JSON object leniently: code fences, prose around it, trailing commas, missing closing brackets/quotes. */
    fun parseObject(raw: String?): JSONObject? {
        if (raw == null) return null
        var s = raw.trim()
        if (s.isEmpty()) return JSONObject()
        s = s.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        tryParse(s)?.let { return it }
        val start = s.indexOf('{')
        if (start < 0) return null
        s = s.substring(start)
        tryParse(s)?.let { return it }
        val end = s.lastIndexOf('}')
        if (end > 0) tryParse(s.substring(0, end + 1))?.let { return it }
        val fixed = balance(escapeNewlinesInStrings(s).replace(Regex(",\\s*([}\\]])"), "$1"))
        return tryParse(fixed)
    }

    private fun tryParse(s: String): JSONObject? = try {
        val t = org.json.JSONTokener(s)
        val v = t.nextValue()
        if (v is JSONObject && t.nextClean().code == 0) v else if (v is JSONObject && s.trim().endsWith("}")) v else null
    } catch (_: Exception) { null }

    private fun escapeNewlinesInStrings(s: String): String {
        val b = StringBuilder(); var inStr = false; var esc = false
        for (c in s) {
            if (inStr) {
                when {
                    esc -> { esc = false; b.append(c) }
                    c == '\\' -> { esc = true; b.append(c) }
                    c == '"' -> { inStr = false; b.append(c) }
                    c == '\n' -> b.append("\\n")
                    c == '\t' -> b.append("\\t")
                    c == '\r' -> {}
                    else -> b.append(c)
                }
            } else { if (c == '"') inStr = true; b.append(c) }
        }
        return b.toString()
    }

    /** Closes an unterminated string and any open { [ in the right order. */
    fun balance(s: String): String {
        val stack = ArrayDeque<Char>(); var inStr = false; var esc = false
        for (c in s) {
            if (inStr) { if (esc) esc = false else if (c == '\\') esc = true else if (c == '"') inStr = false; continue }
            when (c) { '"' -> inStr = true; '{' -> stack.addLast('}'); '[' -> stack.addLast(']'); '}', ']' -> if (stack.isNotEmpty()) stack.removeLast() }
        }
        val b = StringBuilder(s.trimEnd())
        if (inStr) b.append('"')
        while (b.isNotEmpty() && (b.last() == ',' || b.last() == ':')) b.setLength(b.length - 1)
        while (stack.isNotEmpty()) b.append(stack.removeLast())
        return b.toString()
    }
}

object ToolCallParser {
    private val THINK = Regex("(?s)<think>.*?(</think>|$)")
    private val QWEN_BLOCK = Regex("(?s)<tool_call>(.*?)(</tool_call>|$)")
    private val QWEN_FN = Regex("(?s)<function=([A-Za-z_][\\w.-]*)>(.*?)(</function>|$)")
    private val QWEN_PARAM = Regex("(?s)<parameter=([A-Za-z_][\\w.-]*)>\\n?(.*?)\\n?</parameter>")
    private val GEMMA_START = Regex("(<\\|tool_call>|<start_function_call>|```tool_code\\s*)?call:([A-Za-z_][\\w.-]*)\\s*\\{")
    private val GEMMA_END = Regex("^\\s*(<tool_call\\|>|<end_function_call>|```)?")
    private const val GQ = "<|\"|>"
    private val FENCE = Regex("(?s)```(?:json|tool_call|tool)?\\s*(\\{.*?\\})\\s*```")

    /** Parses a non-streamed `/v1/chat/completions` response body. */
    fun parseResponse(body: String, known: Set<String> = AgentTools.ALL.map { it.name }.toSet()): ModelReply {
        val o = JSONObject(body)
        val ch = o.optJSONArray("choices")?.optJSONObject(0) ?: throw IllegalArgumentException("no choices")
        val msg = ch.optJSONObject("message") ?: JSONObject()
        val content = msg.optString("content", "").let { if (msg.isNull("content")) "" else it }
        val reasoning = msg.optString("reasoning_content", "").let { if (msg.isNull("reasoning_content")) "" else it }
        val usage = o.optJSONObject("usage")
        val calls = ArrayList<ToolCall>()
        val tc = msg.optJSONArray("tool_calls")
        if (tc != null) for (i in 0 until tc.length()) {
            val c = tc.optJSONObject(i) ?: continue
            val fn = c.optJSONObject("function") ?: c
            val name = fn.optString("name").trim()
            if (name.isEmpty()) continue
            val id = c.optString("id").ifBlank { "call_$i" }
            calls += when (val a = fn.opt("arguments")) {
                is JSONObject -> ToolCall(id, name, a)
                null -> ToolCall(id, name, JSONObject())
                else -> JsonRepair.parseObject(a.toString())?.let { ToolCall(id, name, it) }
                    ?: ToolCall(id, name, JSONObject().put("_raw", a.toString()), "arguments are not valid JSON")
            }
        }
        val parsed = if (calls.isEmpty()) parseText(content, known) else Pair(stripThink(content), emptyList())
        return ModelReply(parsed.first, reasoning, calls.ifEmpty { parsed.second }, ch.optString("finish_reason").ifBlank { null },
            usage?.optInt("prompt_tokens") ?: 0, usage?.optInt("completion_tokens") ?: 0)
    }

    fun stripThink(s: String): String = s.replace(THINK, "").trim()

    /** Tool calls written as text (the server's parser missed them): Qwen JSON / XML, Gemma `call:name{…}`, fenced JSON. */
    fun parseText(text: String, known: Set<String>): Pair<String, List<ToolCall>> {
        var rest = stripThink(text)
        val calls = ArrayList<ToolCall>()
        // Qwen: <tool_call>{"name":…,"arguments":…}</tool_call> or <tool_call><function=x><parameter=y>…
        QWEN_BLOCK.findAll(rest).forEach { m ->
            val inner = m.groupValues[1]
            val fn = QWEN_FN.find(inner)
            if (fn != null) {
                val args = JSONObject()
                QWEN_PARAM.findAll(fn.groupValues[2]).forEach { p -> args.put(p.groupValues[1], typed(p.groupValues[2])) }
                calls += ToolCall("call_${calls.size}", fn.groupValues[1], args)
            } else fromJson(inner, calls.size, known)?.let { calls += it }
        }
        if (calls.isNotEmpty()) return Pair(rest.replace(QWEN_BLOCK, "").trim(), calls)
        // Gemma: <|tool_call>call:name{k:<|"|>v<|"|>,n:3}<tool_call|>
        var pos = 0
        val sb = StringBuilder()
        while (true) {
            val m = GEMMA_START.find(rest, pos) ?: break
            val name = m.groupValues[2]
            if (name !in known) { sb.append(rest, pos, m.range.last + 1); pos = m.range.last + 1; continue }
            val open = m.range.last
            val close = matchBrace(rest, open)
            val body = if (close > 0) rest.substring(open, close + 1) else rest.substring(open)
            val args = JsonRepair.parseObject(gemmaToJson(body))
            calls += if (args != null) ToolCall("call_${calls.size}", name, args)
                     else ToolCall("call_${calls.size}", name, JSONObject().put("_raw", body), "arguments are not valid JSON")
            sb.append(rest, pos, m.range.first)
            pos = if (close > 0) close + 1 else rest.length
            GEMMA_END.find(rest.substring(pos))?.let { e -> pos += e.value.length }
        }
        if (calls.isNotEmpty()) { sb.append(rest.substring(pos.coerceAtMost(rest.length))); return Pair(sb.toString().trim(), calls) }
        // fenced or bare JSON {"name": known, "arguments": {...}}
        FENCE.findAll(rest).forEach { m -> fromJson(m.groupValues[1], calls.size, known)?.let { calls += it } }
        if (calls.isNotEmpty()) return Pair(rest.replace(FENCE, "").trim(), calls)
        val t = rest.trim()
        if (t.startsWith("{") && t.contains("\"name\"")) fromJson(t, 0, known)?.let { return Pair("", listOf(it)) }
        return Pair(rest, emptyList())
    }

    private fun fromJson(s: String, n: Int, known: Set<String>): ToolCall? {
        val o = JsonRepair.parseObject(s) ?: return null
        val fn = o.optJSONObject("function") ?: o
        val name = fn.optString("name").trim()
        if (name.isEmpty() || name !in known) return null
        val a = fn.opt("arguments") ?: fn.opt("parameters")
        val args = when (a) {
            is JSONObject -> a
            is String -> JsonRepair.parseObject(a) ?: return ToolCall("call_$n", name, JSONObject().put("_raw", a), "arguments are not valid JSON")
            else -> JSONObject()
        }
        return ToolCall("call_$n", name, args)
    }

    private fun typed(v: String): Any {
        val t = v.trim()
        return when {
            t == "true" -> true; t == "false" -> false
            Regex("-?\\d{1,9}").matches(t) -> t.toInt()
            else -> v
        }
    }

    /** Index of the brace closing the one at [open], skipping Gemma's <|"|> strings and JSON strings; -1 if none. */
    fun matchBrace(s: String, open: Int): Int {
        var depth = 0; var i = open; var inG = false; var inStr = false
        while (i < s.length) {
            if (s.startsWith(GQ, i)) { inG = !inG; i += GQ.length; continue }
            val c = s[i]
            if (!inG) {
                if (inStr) { if (c == '\\') i++ else if (c == '"') inStr = false }
                else when (c) { '"' -> inStr = true; '{' -> depth++; '}' -> { depth--; if (depth == 0) return i } }
            }
            i++
        }
        return -1
    }

    /** Gemma's `{k:<|"|>text<|"|>,n:3}` → JSON `{"k":"text","n":3}`. */
    fun gemmaToJson(body: String): String {
        val b = StringBuilder(); var i = 0
        while (i < body.length) {
            if (body.startsWith(GQ, i)) {
                val end = body.indexOf(GQ, i + GQ.length).let { if (it < 0) body.length else it }
                b.append(JSONObject.quote(body.substring(i + GQ.length, end)))
                i = if (end >= body.length) body.length else end + GQ.length
                continue
            }
            b.append(body[i]); i++
        }
        // quote bare keys: {key: or ,key:
        return b.toString().replace(Regex("([{,]\\s*)([A-Za-z_][\\w-]*)\\s*:"), "$1\"$2\":")
    }
}

// ------------------------------------------------------------------------------------------------ approvals

enum class ApprovalLevel(val key: String) {
    ALWAYS("always"), SENSITIVE("sensitive"), AUTO("auto");
    companion object { fun from(k: String?) = entries.firstOrNull { it.key == k } ?: SENSITIVE }
}

/** 3.3: [always] = ask in every mode, also «خودکار» (SMS, calls, screen control). */
data class Risk(val sensitive: Boolean, val reason: String = "", val always: Boolean = false)

object Approval {
    /** Shell patterns that change or remove things, install from the network, or touch permissions/devices. */
    private val RISKY = listOf(
        "\\brm\\b" to "rm", "\\brmdir\\b" to "rmdir", "\\bunlink\\b" to "unlink", "\\bshred\\b" to "shred", "\\bdd\\b" to "dd",
        "\\bmkfs" to "mkfs", "\\bchmod\\b" to "chmod", "\\bchown\\b" to "chown", "\\bchattr\\b" to "chattr",
        "\\btruncate\\b" to "truncate", "\\bmv\\b" to "mv", "\\bfind\\b[^|;&]*-delete" to "find -delete",
        "\\bfind\\b[^|;&]*-exec\\s+rm" to "find -exec rm", "\\bxargs\\b[^|;&]*\\brm\\b" to "xargs rm",
        "\\b(apt|apt-get|dpkg|pip3?|npm|gem|cargo)\\s+(install|remove|purge|uninstall|-i|-r)" to "install/remove packages",
        "\\b(curl|wget)\\b[^|;&]*\\|\\s*(ba|z)?sh\\b" to "download and run",
        "\\b(curl|wget|git\\s+clone|git\\s+push|ssh|scp|rsync|nc)\\b" to "network",
        "\\b(sudo|su)\\b" to "sudo/su", "\\b(kill|pkill|killall|reboot|shutdown|poweroff)\\b" to "kill/shutdown",
        ":\\(\\)\\s*\\{" to "fork bomb", "\\bgit\\s+(reset\\s+--hard|clean\\s+-[a-z]*f)" to "git reset/clean",
        "\\bsed\\b[^|;&]*\\s-i" to "sed -i", "\\bcrontab\\b" to "crontab", "\\bmount\\b|\\bumount\\b" to "mount",
    ).map { Regex(it.first) to it.second }
    /** Redirections / tee / cp targets given as absolute paths. */
    private val ABS_TARGET = Regex("(?:(?:^|[^>&0-9<])>{1,2}|\\btee\\s+(?:-a\\s+)?|\\bcp\\b[^|;&]*\\s|\\bln\\b[^|;&]*\\s|\\btouch\\s+|\\bmkdir\\s+(?:-p\\s+)?)\\s*['\"]?(/[^\\s'\"|;&]*)")
    private val SAFE_PREFIX = listOf("/dev/null", "/dev/stdout", "/dev/stderr", "/tmp/")

    private val PY_RISKY = Regex("\\b(os\\.(remove|unlink|rmdir|removedirs|rename|replace|system|chmod|chown|kill)|shutil\\.(rmtree|move)|subprocess|Path\\([^)]*\\)\\.(unlink|rmdir|rename|replace)|\\.unlink\\(|open\\([^)]*['\"][wa]b?\\+?['\"])")

    /** Shell command risk (patterns above). */
    fun shellRisk(cmd: String, workspace: String = AgentPaths.WORKSPACE): Risk {
        for ((re, why) in RISKY) if (re.containsMatchIn(cmd)) return Risk(true, why)
        for (m in ABS_TARGET.findAll(cmd)) {
            val t = m.groupValues[1]
            if (SAFE_PREFIX.none { t == it.trimEnd('/') || t.startsWith(it) } && !AgentPaths.under(t, workspace))
                return Risk(true, "write outside workspace: $t")
        }
        return Risk(false)
    }

    /**
     * Whether a call needs the user's OK at [level]. [inWorkspace] answers for an absolute path; [exists] tells an
     * overwrite from a new file. Read-only tools never ask except at ALWAYS.
     */
    fun classify(call: ToolCall, inWorkspace: (String) -> Boolean, exists: (String) -> Boolean,
                 /** 3.4: the current text of a skill script (guest path), for run_shell commands that run one. */
                 skillScript: (String) -> String? = { null }): Risk {
        val spec = AgentTools.spec(call.name)
        if (com.ayar.agent.phone.PhoneTools.isPhone(call.name)) return com.ayar.agent.phone.PhoneApproval.classify(call) // 3.3
        skillRisk(call)?.let { return it } // 3.4
        return when (call.name) {
            AgentTools.RUN_SHELL -> shellRisk(call.str("command")).takeIf { it.sensitive } ?: scriptRisk(call.str("command"), skillScript)
            AgentTools.PYTHON -> if (PY_RISKY.containsMatchIn(call.str("code"))) Risk(true, "python changes files/processes") else Risk(false)
            AgentTools.DELETE -> Risk(true, "delete")
            AgentTools.WRITE -> {
                val p = call.str("path")
                when { !inWorkspace(p) -> Risk(true, "write outside workspace"); exists(p) && !call.bool("append") -> Risk(true, "overwrite"); else -> Risk(false) }
            }
            AgentTools.MOVE, AgentTools.COPY -> {
                val s = call.str("src"); val d = call.str("dest")
                when {
                    call.name == AgentTools.MOVE && !inWorkspace(s) -> Risk(true, "move from outside workspace")
                    !inWorkspace(d) -> Risk(true, "destination outside workspace")
                    exists(d) -> Risk(true, "overwrite")
                    else -> Risk(false)
                }
            }
            AgentTools.TTS -> call.str("out").let { if (it.isNotBlank() && !inWorkspace(it)) Risk(true, "write outside workspace") else Risk(false) }
            // 3.4: every code edit shows its diff and asks (except «خودکار»)
            AgentTools.EDIT_FILE -> if (!inWorkspace(call.str("path"))) Risk(true, "edit outside the project/workspace") else Risk(true, "edit code")
            else -> if (spec == null) Risk(true, "unknown tool") else Risk(false)
        }
    }

    /**
     * 3.4 «مهارت‌ها»: saving or changing a skill always asks (in every mode, also «خودکار»); the agent may not write,
     * move or delete inside the skills folder itself (changes go through skill_update and the user's OK).
     */
    fun skillRisk(call: ToolCall): Risk? {
        if (call.name == com.ayar.agent.skills.SkillTools.SAVE || call.name == com.ayar.agent.skills.SkillTools.UPDATE)
            return Risk(true, if (call.name == com.ayar.agent.skills.SkillTools.SAVE) "save a new skill" else "change a skill", always = true)
        if (com.ayar.agent.skills.SkillTools.isSkill(call.name)) return Risk(false)
        val paths = when (call.name) {
            AgentTools.WRITE, AgentTools.DELETE, AgentTools.EDIT_FILE -> listOf(call.str("path"))
            AgentTools.MOVE, AgentTools.COPY -> listOf(call.str("src"), call.str("dest"))
            AgentTools.TTS -> listOf(call.str("out"))
            else -> emptyList()
        }
        if (paths.any { it.isNotBlank() && AgentPaths.under(AgentPaths.resolve(it), SKILLS_DIR) } && call.name != AgentTools.COPY)
            return Risk(true, "skills folder (use skill_update)", always = true)
        if (call.name == AgentTools.COPY && AgentPaths.under(AgentPaths.resolve(call.str("dest")), SKILLS_DIR)) return Risk(true, "skills folder (use skill_update)", always = true)
        return null
    }

    const val SKILLS_DIR = "/root/.armanx/skills"

    /**
     * 3.4: a command that runs a skill script is judged by the script's content (same patterns as run_shell, or the
     * python ones for .py), so a skill cannot hide a delete or a move behind `bash script.sh`. A script that cannot be
     * read counts as sensitive.
     */
    fun scriptRisk(cmd: String, skillScript: (String) -> String?): Risk {
        for (m in com.ayar.agent.skills.SkillMirror.SCRIPT_IN_CMD.findAll(cmd)) {
            val path = com.ayar.agent.skills.SkillMirror.guestScript(m.groupValues[1], m.groupValues[2])
            val text = skillScript(path) ?: return Risk(true, "skill script ${m.groupValues[1]}/${m.groupValues[2]} (could not be read)")
            val r = if (path.endsWith(".py")) (if (PY_RISKY.containsMatchIn(text)) Risk(true, "python changes files/processes") else Risk(false)) else shellRisk(text)
            if (r.sensitive) return Risk(true, "skill script ${m.groupValues[1]}/${m.groupValues[2]}: ${r.reason}")
        }
        if (cmd.contains(".armanx/skills") && Regex("(>|\\btee\\b|\\bsed\\b[^|;&]*\\s-i|\\bcp\\b|\\bmv\\b|\\brm\\b|\\bchmod\\b)").containsMatchIn(cmd))
            return Risk(true, "skills folder (use skill_update)", always = true)
        return Risk(false)
    }

    fun needsApproval(level: ApprovalLevel, risk: Risk, readOnly: Boolean): Boolean = risk.always || when (level) {
        ApprovalLevel.ALWAYS -> !readOnly || risk.sensitive
        ApprovalLevel.SENSITIVE -> risk.sensitive
        ApprovalLevel.AUTO -> false
    }
}

// ------------------------------------------------------------------------------------------------ budgets

object OutputCap {
    /** Keeps the head and the tail of a long tool output, with a note of what was cut. */
    fun cap(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val head = (maxChars * 0.6).toInt(); val tail = maxChars - head - 60
        val cut = text.length - head - tail.coerceAtLeast(0)
        return text.take(head) + "\n…[$cut chars cut]…\n" + (if (tail > 0) text.takeLast(tail) else "")
    }

    /** Tool output budget per step from the context size (≈ 1/6 of the context in characters, 1 500…12 000). */
    fun perStep(ctx: Int): Int = (ctx / 6 * 3).coerceIn(1500, 12_000)
}

object ContextBudget {
    /** Same estimate as the chat (≈ 3 chars/token for mixed text; Persian costs more). */
    fun estimate(text: String): Int {
        var t = 0.0
        for (c in text) t += if (c.code < 128) 0.3 else 0.8
        return t.toInt() + 4
    }

    fun tokensOf(m: JSONObject): Int = estimate(m.optString("content")) + (m.optJSONArray("tool_calls")?.toString()?.let { estimate(it) } ?: 0) + 4

    /**
     * Fits the messages into [limit] tokens: first old tool results are shrunk to a short head (newest two kept whole),
     * then the oldest steps are dropped (whole assistant+tool groups). The system message and the task (first user
     * message) always stay. Returns a new list.
     */
    fun fit(messages: List<JSONObject>, limit: Int, shrinkTo: Int = 300): List<JSONObject> {
        val out = messages.map { JSONObject(it.toString()) }.toMutableList()
        fun total() = out.sumOf { tokensOf(it) }
        if (total() <= limit) return out
        val toolIdx = out.indices.filter { out[it].optString("role") == "tool" }
        for (i in toolIdx.dropLast(2)) {
            val c = out[i].optString("content")
            if (c.length > shrinkTo) out[i].put("content", c.take(shrinkTo) + "\n…[older output trimmed]")
            if (total() <= limit) return out
        }
        val firstUser = out.indexOfFirst { it.optString("role") == "user" }
        while (total() > limit) {
            // drop the oldest assistant turn after the task, with its tool results
            val i = (firstUser + 1 until out.size).firstOrNull { out[it].optString("role") == "assistant" } ?: break
            if (out.size - i <= 2) break // keep the newest step
            out.removeAt(i)
            while (i < out.size && out[i].optString("role") == "tool") out.removeAt(i)
            if (i < out.size && out[i].optString("role") == "user" && out[i].optString("content").startsWith(AgentPrompt.NOTE_PREFIX)) out.removeAt(i)
        }
        if (total() > limit) for (m in out) if (m.optString("role") == "tool" && m.optString("content").length > shrinkTo)
            m.put("content", m.optString("content").take(shrinkTo) + "\n…[trimmed]")
        return out
    }
}

// ------------------------------------------------------------------------------------------------ loop guard

enum class StopReason { DONE, MAX_STEPS, CANCELLED, LOOP, ERROR, TIMEOUT }

class LoopDetector(private val window: Int = 6) {
    private val recent = ArrayDeque<String>()
    private var errors = 0

    /** 0 = fine, 1 = repeated once (warn the model), 2 = stuck (stop). */
    fun record(call: ToolCall): Int {
        val k = call.key
        val same = recent.count { it == k }
        recent.addLast(k); if (recent.size > window) recent.removeFirst()
        return when { same >= 2 -> 2; same == 1 -> 1; else -> 0 }
    }

    /** Consecutive failing calls; 4 in a row ends the run. */
    fun result(ok: Boolean): Boolean { errors = if (ok) 0 else errors + 1; return errors >= 4 }

    /** A text-only answer that repeats itself (reuses the chat's [com.ayar.agent.runtime.LoopGuard]). */
    fun textLooping(text: String): Boolean = com.ayar.agent.runtime.LoopGuard.looping(text)
}

// ------------------------------------------------------------------------------------------------ prompt

object AgentPrompt {
    const val NOTE_PREFIX = "[agent note]"

    /** 3.0.1: the exact phone paths (the 3.0 agent told the user it had no access to Downloads). */
    fun storageLine(granted: Boolean): String =
        if (granted) "Phone storage (internal shared storage) is /sdcard — the same folder as /storage/emulated/0 and ~/storage. " +
            "Downloads folder: /sdcard/Download. Also /sdcard/DCIM, /sdcard/Pictures, /sdcard/Documents, /sdcard/Music. " +
            "Use list_dir/read_file/move_path/copy_path/delete_path or run_shell (ls, find, du) there.\n"
        else "Phone storage (/sdcard, Downloads = /sdcard/Download) is NOT accessible right now: the app lacks Android's " +
            "\"All files access\" permission. If the task needs phone files, say in Persian that the user must tap " +
            "«اجازهٔ دسترسی به همهٔ فایل‌ها» and allow Nova, then try again. Do not pretend you looked.\n"

    /** 3.3: phone local time for the phone-abilities block ("2026-12-23 23:10 Wed, Asia/Tehran"). */
    fun phoneNow(): String = java.time.ZonedDateTime.now().let { it.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm EEE", java.util.Locale.US)) + ", " + it.zone.id }

    fun system(tools: List<ToolSpec>, workspace: String, maxSteps: Int, memoryBlock: String?, persona: String = "", phoneStorage: Boolean = true,
               now: String = phoneNow(), skills: String? = null, project: String? = null): String = buildString {
        append("You are Nova, an autonomous agent running fully offline on the user's Android phone. ")
        append("You control a private Ubuntu arm64 Linux (proot, no root) through tools. Your workspace is $workspace (relative paths go there). ")
        append(storageLine(phoneStorage))
        append("How to work:\n")
        append("1. Think briefly, then make a short plan (1-4 steps).\n")
        append("2. Use one tool per step; read each result and check it before going on. Verify your work (e.g. list or read the file you wrote).\n")
        append("   Compute with tools, not in your head: sizes, counts, sorting, dates and math via run_shell (find, du, sort, wc) or python.\n")
        append("   Save new files with relative paths (e.g. result.txt goes to $workspace) unless the user names a folder.\n")
        append(WikiGrounding.PROMPT_RULE) // 3.5.2: answer only from the retrieved excerpts, about the current question
        append("4. Do not repeat a call that already gave a result. If something fails, try a different way. You have at most $maxSteps steps.\n")
        append("5. Some actions need the user's approval; if one is denied, do not retry it — find another way or explain.\n")
        append("6. Never ask for or save passwords or secrets. Do not try to leave the sandbox.\n")
        append("7. When finished, reply WITHOUT a tool call: a short final answer in the language the user wrote in (Persian or English) with the results (paths, numbers).\n")
        append("Tools: ").append(tools.joinToString(", ") { it.name }).append('.')
        append("\n").append(com.ayar.agent.chat.AppLink.PROMPT_SHORT) // 4.1: in-chat buttons
        append(com.ayar.agent.phone.PhonePrompt.block(tools, now)) // 3.3: only the phone tools that are on and permitted
        if (!skills.isNullOrBlank()) append("\n\n").append(skills) // 3.4 «مهارت‌ها»: names + descriptions only
        if (!project.isNullOrBlank()) append("\n\n").append(projectRules(workspace)).append(project) // 3.4 «حالت پروژه»
        if (persona.isNotBlank()) append("\n\nUser's instructions for you: ").append(persona.trim())
        if (!memoryBlock.isNullOrBlank()) append("\n\n").append(memoryBlock)
    }

    /** 3.4 «حالت پروژه»: how to work on a source project with a small context. */
    fun projectRules(root: String) = "SOURCE PROJECT MODE: your workspace $root is the user's app source (opened from a zip). " +
        "Never guess code: find it with search_code (text/regex, or symbols=true), then read_file with offset/end_line around the lines you need. " +
        "Change code ONLY with edit_file (small exact find/replace or a unified diff), one focused change per step; never rewrite whole files with write_file. " +
        "Every edit is saved as a step the user can undo («بازگرداندن»). Build or run tests with run_shell only when the user asked. " +
        "At the end explain in Persian what you changed, in which files, and why.\n"

    fun repeatNote(call: ToolCall) = "$NOTE_PREFIX You already called ${call.name} with the same arguments; the result is above. Do something different or give the final answer."
    fun deniedNote(reason: String) = "Denied by the user" + (if (reason.isNotBlank()) ": $reason" else "") + ". Do not retry this; choose another way or explain."
    fun parseErrorNote(call: ToolCall) = "Error: the arguments for ${call.name} were not valid JSON. Call the tool again with a JSON object of arguments."
    fun unknownToolNote(name: String, tools: List<ToolSpec>) = "Error: unknown tool '$name'. Available: " + tools.joinToString(", ") { it.name }
    const val LAST_STEP_NOTE = "$NOTE_PREFIX This is your last step: do not call tools; write the final answer in Persian now."
    const val EMPTY_NOTE = "$NOTE_PREFIX Your reply was empty. Call a tool or give the final answer in Persian."
}

// ------------------------------------------------------------------------------------------------ paths

object AgentPaths {
    /** The agent's own folder inside the built-in Linux (survives runs; files the user asked for go here by default). */
    const val WORKSPACE = "/root/armanx-agent"
    val PHONE_PREFIXES = listOf("/sdcard", "/storage/emulated/0", "/storage/", "/root/storage")
    /** 3.0.1: the guest names of the internal phone storage root (all three show the same folder). */
    val STORAGE_ROOTS = listOf("/sdcard", "/storage/emulated/0", "/root/storage")

    /** Path inside the internal phone storage ("" = its root), or null when [abs] is not under it. */
    fun storageRel(abs: String): String? {
        for (r in STORAGE_ROOTS) if (abs == r || abs.startsWith("$r/")) return abs.removePrefix(r).trimStart('/')
        return null
    }

    fun isPhone(p: String): Boolean = PHONE_PREFIXES.any { p == it || p.startsWith(it.trimEnd('/') + "/") || (it.endsWith("/") && p.startsWith(it)) }

    /** Absolute, normalized path ("." and ".." resolved); relative paths are inside [workspace]. */
    fun resolve(p: String, workspace: String = WORKSPACE): String {
        val raw = p.trim().removeSurrounding("\"").removeSurrounding("'").ifEmpty { "." }
        val abs = when {
            raw.startsWith("/") -> raw
            raw == "~" -> "/root"
            raw.startsWith("~/") -> "/root/" + raw.removePrefix("~/")
            else -> workspace.trimEnd('/') + "/" + raw
        }
        val parts = ArrayList<String>()
        for (s in abs.split('/')) when (s) { "", "." -> {}; ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1); else -> parts += s }
        return "/" + parts.joinToString("/")
    }

    fun under(p: String, dir: String): Boolean { val r = resolve(p, dir); val d = dir.trimEnd('/'); return r == d || r.startsWith("$d/") }
}
