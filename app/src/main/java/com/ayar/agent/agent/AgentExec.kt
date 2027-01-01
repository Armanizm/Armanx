package com.ayar.agent.agent

import com.ayar.agent.data.Settings
import com.ayar.agent.files.FileOps
import com.ayar.agent.runtime.LinuxRuntime
import com.ayar.agent.runtime.SharedLayout
import com.ayar.agent.runtime.ToolkitInstaller
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 3.0: runs the agent's tools. Shell-like tools run inside the built-in Linux (proot, never root) through the same
 * plumbing as the toolkit; file tools work on the files directly (guest rootfs, the shared Nova folder, and the phone
 * storage /sdcard/… through the file manager's [FileOps]), which is faster than starting proot and also reaches the
 * phone storage the Linux cannot see.
 */
class AgentExec(
    private val rt: LinuxRuntime,
    private val toolkit: ToolkitInstaller,
    private val settings: Settings,
    private val ws: String = AgentPaths.WORKSPACE,
) : AgentToolRunner {
    @Volatile var process: Process? = null
    /** 3.0.1: set when a tool needed the phone storage without "All files access" (the chat then shows the grant button). */
    @Volatile var storageDenied = false
    /** 3.0.1: "All files access" (MANAGE_EXTERNAL_STORAGE) granted; checked on every call (the user may grant it mid-run). */
    fun storageGranted(): Boolean = rt.sharedFolderAllowed()
    private var scripts = 0

    /** Stops the running command (stop button). proot ends its whole process tree with it. */
    fun kill() { process?.let { runCatching { it.destroyForcibly() } } }

    private fun guestHas(p: String) = rt.guest(p).exists()

    fun env(memoryWritable: Boolean): ToolEnv {
        val cmds = HashSet<String>()
        for (c in listOf("armanx-wiki", "armanx-mem", "armanx-ocr", "armanx-tts", "armanx-stt")) if (guestHas("/usr/local/bin/$c")) cmds += c
        for (c in listOf("rg", "fd", "fdfind", "curl", "w3m")) if (guestHas("/usr/bin/$c") || guestHas("/usr/local/bin/$c")) cmds += c
        return ToolEnv(cmds, python = guestHas("/usr/bin/python3"), network = settings.agentNetwork && "curl" in cmds, memoryWritable = memoryWritable,
            phoneStorage = settings.phoneStorageInLinux && storageGranted(), phone = com.ayar.agent.phone.PhoneAccess.exposedSpecs(com.ayar.agent.App.instance)) // 3.3
    }

    // ---------------------------------------------------------------- paths

    private fun storage() = rt.storageRoot()

    /** The host file for an agent path (absolute after [AgentPaths.resolve]). */
    fun host(path: String): File {
        val p = AgentPaths.resolve(path, ws)
        fun under(prefix: String) = p == prefix || p.startsWith("$prefix/")
        fun rest(prefix: String) = p.removePrefix(prefix).trimStart('/')
        AgentPaths.storageRel(p)?.let { rel -> return if (rel.isEmpty()) storage() else File(storage(), rel) } // 3.0.1: + /root/storage
        return when {
            p.startsWith("/storage/") -> File(p)
            settings.sharedFolder && under(SharedLayout.GUEST_PROJECTS) -> File(rt.sharedProjectsDir(), rest(SharedLayout.GUEST_PROJECTS))
            settings.sharedFolder && under(SharedLayout.GUEST_ROOT) -> File(rt.sharedHostDir(), rest(SharedLayout.GUEST_ROOT))
            else -> rt.guest(p)
        }
    }

    /** The root a file operation may not leave (and may never delete itself). */
    private fun rootOf(path: String): File {
        val p = AgentPaths.resolve(path, ws)
        return when {
            AgentPaths.storageRel(p) != null -> storage()
            p.startsWith("/storage/") -> File("/storage/" + p.removePrefix("/storage/").substringBefore('/'))
            else -> rt.guest("/")
        }
    }

    override fun inWorkspace(path: String) = AgentPaths.under(path, ws)
    override fun exists(path: String): Boolean {
        if (AgentPaths.isPhone(AgentPaths.resolve(path, ws)) && (!settings.phoneStorageInLinux || !storageGranted())) return false
        return runCatching { host(path).exists() }.getOrDefault(false)
    }
    // ---------------------------------------------------------------- 3.4 project mode

    /** The project folder on the host when [ws] is a source project (/root/projects/<name>), else null. */
    val projectRoot: File? get() = if (ws.startsWith(PROJECTS + "/")) host(ws) else null
    private val history: com.ayar.agent.project.ProjectHistory? get() = projectRoot?.let { com.ayar.agent.project.ProjectHistory(it) }

    /** Project-relative paths a mutating call touches (null = not a project change). */
    private fun touched(call: ToolCall): List<String>? {
        val root = projectRoot ?: return null
        val paths = when (call.name) {
            AgentTools.WRITE, AgentTools.EDIT_FILE, AgentTools.DELETE -> listOf(call.str("path"))
            AgentTools.MOVE -> listOf(call.str("src"), call.str("dest"))
            AgentTools.COPY -> listOf(call.str("dest"))
            else -> return null
        }
        return paths.filter { it.isNotBlank() && AgentPaths.under(AgentPaths.resolve(it, ws), ws) }.map { p ->
            val abs = AgentPaths.resolve(p, ws)
            var rel = abs.removePrefix(ws).trimStart('/')
            // copy/move into an existing folder lands at folder/<name>
            if ((call.name == AgentTools.MOVE || call.name == AgentTools.COPY) && p == call.str("dest") && File(root, rel).isDirectory)
                rel = (if (rel.isEmpty()) "" else "$rel/") + AgentPaths.resolve(call.str("src"), ws).substringAfterLast('/')
            rel
        }.filter { it.isNotEmpty() && !it.startsWith(".armanx") }
    }

    override fun preview(call: ToolCall): String? {
        if (call.name != AgentTools.EDIT_FILE) return null
        val path = AgentPaths.resolve(call.str("path"), ws)
        if (AgentPaths.isPhone(path) && (!settings.phoneStorageInLinux || !storageGranted())) return null
        return runCatching { editResult(call).diff.ifBlank { "(no change)" } }
            .getOrElse { "⚠ " + (it.message ?: it.javaClass.simpleName) }
    }

    private fun editResult(call: ToolCall): com.ayar.agent.project.CodeEdit.Result {
        val f = host(call.str("path"))
        val rel = AgentPaths.resolve(call.str("path"), ws).let { if (it.startsWith("$ws/")) it.removePrefix("$ws/") else it.trimStart('/') }
        val patch = call.str("patch")
        if (!f.isFile && patch.isBlank()) throw com.ayar.agent.project.CodeEdit.EditException("not found: ${call.str("path")} (to create a file use write_file)")
        if (f.isFile && f.length() > com.ayar.agent.project.ProjectFiles.MAX_TEXT) throw com.ayar.agent.project.CodeEdit.EditException("file too big to edit (${f.length()} bytes)")
        val old = if (f.isFile) f.readText() else ""
        return if (patch.isNotBlank()) com.ayar.agent.project.CodeEdit.applyPatch(old, patch, rel)
        else com.ayar.agent.project.CodeEdit.replace(old, call.str("find"), call.str("replace"), call.bool("all"), rel)
    }

    private fun editFile(call: ToolCall): ToolResult {
        val r = try { editResult(call) } catch (e: com.ayar.agent.project.CodeEdit.EditException) { return ToolResult(false, "Error: " + e.message) }
        if (r.diff.isBlank()) return ToolResult(true, "no change (the new text equals the old)")
        val f = host(call.str("path")); f.parentFile?.mkdirs(); f.writeText(r.text)
        return ToolResult(true, "edited ${AgentPaths.resolve(call.str("path"), ws)}: ${r.count} change(s), +${r.added} -${r.removed}\n" + OutputCap.cap(r.diff, 1500))
    }

    private fun zipList(call: ToolCall): ToolResult {
        val f = host(call.str("path"))
        if (!f.isFile) return ToolResult(false, "Error: not found: ${call.str("path")}")
        val l = com.ayar.agent.files.ZipInspect.list(f)
        if (l.problem != null && l.problem != com.ayar.agent.files.ZipInspect.Problem.TOO_MANY) return ToolResult(false, "Error: " + com.ayar.agent.files.ZipInspect.persian(l.problem, l.detail))
        val flt = call.str("filter")
        val shown = if (flt.isBlank()) l else l.copy(items = l.items.filter { it.path.contains(flt, true) })
        return ToolResult(true, com.ayar.agent.files.ZipInspect.tree(shown, 300))
    }

    private fun zipRead(call: ToolCall): ToolResult {
        val f = host(call.str("path"))
        if (!f.isFile) return ToolResult(false, "Error: not found: ${call.str("path")}")
        val out = com.ayar.agent.files.ZipInspect.readEntry(f, call.str("entry").trim().trimStart('/'), call.int("offset", 0), call.int("max_chars", 12_000)) { b ->
            com.ayar.agent.files.PdfText.extract(b, 60_000).text.takeIf { it.isNotBlank() } }
        return ToolResult(!out.startsWith("Error:"), out)
    }

    private fun searchCode(call: ToolCall): ToolResult {
        val root = host(call.str("path").ifBlank { ws })
        if (!root.isDirectory) return ToolResult(false, "Error: not a folder: ${call.str("path")}")
        if (call.bool("symbols")) {
            val ix = com.ayar.agent.project.ProjectIndex.build(root, File(root, ".armanx/index.json").takeIf { projectRoot != null })
            return ToolResult(true, com.ayar.agent.project.ProjectIndex.symbolList(ix, call.str("query")))
        }
        return try {
            val (hits, more) = com.ayar.agent.project.CodeSearch.search(root, call.str("query"), call.bool("regex"), call.str("glob"))
            ToolResult(true, com.ayar.agent.project.CodeSearch.format(hits, more))
        } catch (e: IllegalArgumentException) { ToolResult(false, "Error: " + e.message) }
    }

    override fun skillScript(guestPath: String): String? = runCatching { rt.guest(guestPath).takeIf { it.isFile && it.length() < 200_000 }?.readText() }.getOrNull()

    // ---------------------------------------------------------------- tools

    override suspend fun run(call: ToolCall): ToolResult {
        // 3.3 «توانایی‌های گوشی»: phone tools run on the phone (checked again there: ability on, permission granted)
        if (com.ayar.agent.phone.PhoneTools.isPhone(call.name)) return com.ayar.agent.phone.PhoneExec(com.ayar.agent.App.instance).run(call)
        // 3.4 «مهارت‌ها»: list / load / save / update (save and update were approved by the loop already)
        if (com.ayar.agent.skills.SkillTools.isSkill(call.name)) return withContext(Dispatchers.IO) { com.ayar.agent.skills.Skills.exec(com.ayar.agent.App.instance).run(call) }
        return runFiles(call)
    }

    private suspend fun runFiles(call: ToolCall): ToolResult = withContext(Dispatchers.IO) {
        rt.guest(ws).mkdirs()
        // 3.0.1: phone paths without "All files access": a clear message instead of "not found" / an empty folder
        val phoneArg = AgentPhone.phonePathIn(call, ws)
        if (phoneArg != null) {
            val denied = AgentPhone.accessDeniedMessage(phoneArg, settings.phoneStorageInLinux, storageGranted())
            if (denied != null) {
                if (settings.phoneStorageInLinux) storageDenied = !storageGranted()
                return@withContext ToolResult(false, denied)
            }
        }
        if (call.name == AgentTools.RUN_SHELL || call.name == AgentTools.PYTHON) {
            val text = call.str("command") + " " + call.str("code")
            if (AgentPhone.mentionsPhone(text)) {
                val denied = AgentPhone.accessDeniedMessage("/sdcard", settings.phoneStorageInLinux, storageGranted())
                if (denied != null) {
                    if (settings.phoneStorageInLinux) storageDenied = !storageGranted()
                    return@withContext ToolResult(false, denied)
                }
            }
        }
        // 3.4 «بازگرداندن»: a step snapshot before anything changes project files
        val rels = touched(call)
        val h = if (rels.isNullOrEmpty()) null else history
        val stepNo = h?.let { hh -> runCatching { hh.begin(call.name + " " + rels!!.joinToString(", ")).also { n -> rels.forEach { r -> hh.record(n, r) } } }.getOrNull() }
        try { runTool(call) } finally { if (h != null && stepNo != null) runCatching { h.dropIfUnchanged(stepNo) } }
    }

    private suspend fun runTool(call: ToolCall): ToolResult {
        return when (call.name) {
            AgentTools.ZIP_LIST -> zipList(call)
            AgentTools.ZIP_READ -> zipRead(call)
            AgentTools.SEARCH_CODE -> searchCode(call)
            AgentTools.EDIT_FILE -> editFile(call)
            AgentTools.RUN_SHELL -> sh(AgentCommands.shell(call.str("command"), call.int("timeout_sec", 120), ws))
            AgentTools.PYTHON -> {
                val name = ".agent/script_${System.currentTimeMillis() % 100000}_${++scripts}.py"
                File(rt.guest(ws), name).apply { parentFile?.mkdirs(); writeText(call.str("code")) }
                sh(AgentCommands.python("$ws/$name", 180, ws))
            }
            AgentTools.READ -> read(call)
            AgentTools.WRITE -> write(call)
            AgentTools.LIST -> list(call.str("path").ifBlank { "." })
            AgentTools.SEARCH -> {
                val path = call.str("path").ifBlank { ws }
                if (AgentPaths.isPhone(AgentPaths.resolve(path, ws))) phoneSearch(call.str("query"), path, call.str("mode") == "content")
                else {
                    val e = env(true).commands
                    sh(AgentCommands.search(call.str("query"), AgentPaths.resolve(path, ws), call.str("mode") == "content", "rg" in e, "fd" in e))
                }
            }
            AgentTools.MOVE, AgentTools.COPY -> transfer(call.str("src"), call.str("dest"), call.name == AgentTools.MOVE)
            AgentTools.DELETE -> delete(call.str("path"))
            AgentTools.WIKI_SEARCH -> sh(AgentCommands.wikiSearch(call.str("query"), call.str("lang")))
            AgentTools.WIKI_READ -> sh(AgentCommands.wikiRead(call.str("path")))
            AgentTools.MEM_SEARCH -> sh(AgentCommands.memSearch(call.str("query")))
            AgentTools.MEM_ADD -> if (com.ayar.agent.runtime.Memory.looksSecret(call.str("text"))) ToolResult(false, "Refused: looks like a secret.")
                                  else sh(AgentCommands.memAdd(call.str("text"), call.str("kind")))
            AgentTools.OCR -> sh(AgentCommands.ocr(inGuest(call.str("path")), call.str("lang")))
            AgentTools.STT -> sh(AgentCommands.stt(inGuest(call.str("path")), call.str("lang")))
            AgentTools.TTS -> sh(AgentCommands.tts(call.str("text"), AgentPaths.resolve(call.str("out").ifBlank { "speech_${System.currentTimeMillis() / 1000}.wav" }, ws)))
            AgentTools.FETCH -> if (!settings.agentNetwork) ToolResult(false, "Internet tools are off in the agent settings.")
                                else if (!AgentCommands.validUrl(call.str("url"))) ToolResult(false, "Error: not an http(s) URL")
                                else sh(AgentCommands.fetch(call.str("url")))
            else -> ToolResult(false, "Error: unknown tool ${call.name}")
        }
    }

    companion object { const val PROJECTS = "/root/projects" }

    private suspend fun sh(cmd: String): ToolResult {
        val (code, out) = toolkit.exec(cmd, ws, onProcess = { process = it })
        process = null
        val text = out.trimEnd()
        return ToolResult(code == 0, if (code == 0) text else (text + "\n[exit code $code]").trim())
    }

    /** A phone file the Linux cannot see is copied into the workspace inbox first (OCR / speech). */
    private fun inGuest(path: String): String {
        val p = AgentPaths.resolve(path, ws)
        if (!AgentPaths.isPhone(p)) return p
        val src = host(p)
        val dest = File(rt.guest("$ws/.inbox"), src.name).apply { parentFile?.mkdirs() }
        src.copyTo(dest, overwrite = true)
        return "$ws/.inbox/${src.name}"
    }

    private fun read(call: ToolCall): ToolResult {
        val f = host(call.str("path"))
        if (!f.exists()) return ToolResult(false, "Error: not found: ${call.str("path")}")
        if (f.isDirectory) return list(call.str("path"))
        val max = call.int("max_chars", 12_000).coerceIn(200, 60_000)
        val head = f.inputStream().use { s -> val b = ByteArray(4096); val n = s.read(b); if (n <= 0) ByteArray(0) else b.copyOf(n) }
        if (head.any { it.toInt() == 0 }) return ToolResult(true, "(binary file, ${f.length()} bytes)")
        val off = call.int("offset", 0).coerceAtLeast(0)
        val endLine = call.int("end_line", 0)
        if (endLine > 0) return readNumbered(f, off, endLine, max) // 3.4
        val sb = StringBuilder()
        var lines = 0
        // 3.0.1: bounded lines — a file with one huge line (minified JSON, a log without newlines) no longer reads whole into RAM
        f.bufferedReader().use { r ->
            com.ayar.agent.runtime.BoundedLines.forEach(r, 8_000) { l ->
                if (lines++ < off) return@forEach true
                sb.append(l).append('\n'); sb.length <= max
            }
        }
        lines = (lines - off).coerceAtLeast(0)
        val more = sb.length > max
        return ToolResult(true, sb.toString().take(max) + if (more) "\n…[more: read again with offset=${off + lines}]" else "")
    }

    /** 3.4: lines (offset, end_line] numbered "N| " (1-based), for code edits by line range. */
    private fun readNumbered(f: File, off: Int, endLine: Int, max: Int): ToolResult {
        val sb = StringBuilder(); var n = 0; var total = 0
        f.bufferedReader().use { r ->
            com.ayar.agent.runtime.BoundedLines.forEach(r, 8_000) { l ->
                n++; total = n
                if (n > off && n <= endLine && sb.length <= max) sb.append(n).append("| ").append(l).append('\n')
                true
            }
        }
        val cut = sb.length > max
        return ToolResult(true, sb.toString().take(max) + "[lines ${off + 1}-${minOf(endLine, total)} of $total" + (if (cut) "; cut, ask fewer lines" else "") + "]")
    }

    private fun write(call: ToolCall): ToolResult {
        val f = host(call.str("path"))
        f.parentFile?.mkdirs()
        if (call.bool("append")) f.appendText(call.str("content")) else f.writeText(call.str("content"))
        return ToolResult(true, "wrote ${f.length()} bytes to ${AgentPaths.resolve(call.str("path"), ws)}")
    }

    private fun list(path: String): ToolResult {
        val f = host(path)
        if (!f.exists()) return ToolResult(false, "Error: not found: $path")
        if (!f.isDirectory) return ToolResult(true, line(f))
        val all = (f.listFiles() ?: return ToolResult(false, "Error: cannot read $path (permission?)")).toList()
        val sorted = all.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
        val out = sorted.take(300).joinToString("\n") { line(it) }
        return ToolResult(true, "${AgentPaths.resolve(path, ws)} (${all.size} entries)\n" + out + if (all.size > 300) "\n…" else "")
    }

    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    private fun line(f: File) = (if (f.isDirectory) "d " else "- ") + (if (f.isDirectory) "-" else f.length().toString()) + "  " + fmt.format(Date(f.lastModified())) + "  " + f.name + if (f.isDirectory) "/" else ""

    private fun phoneSearch(query: String, path: String, content: Boolean): ToolResult {
        val dir = host(path)
        if (content) return ToolResult(false, "Content search works in the Linux only; copy the files into the workspace first.")
        val hits = FileOps.search(dir, query, limit = 200)
        return ToolResult(true, if (hits.isEmpty()) "(no matches)" else hits.joinToString("\n") { (rel, e) -> "$path/$rel".replace("//", "/") + if (e.isDir) "/" else "  ${e.size}" })
    }

    private fun transfer(src: String, dest: String, move: Boolean): ToolResult {
        val s = host(src); val sAbs = AgentPaths.resolve(src, ws); val dAbs = AgentPaths.resolve(dest, ws)
        if (!s.exists()) return ToolResult(false, "Error: not found: $src")
        val d = host(dest)
        val destDir = if (d.isDirectory) d else d.parentFile!!.apply { mkdirs() }
        val wantName = if (d.isDirectory) s.name else d.name
        if (!d.isDirectory && d.exists()) FileOps.delete(rootOf(dAbs), d) // the user approved the overwrite
        val out = if (move) FileOps.move(rootOf(sAbs), s, rootOf(dAbs), destDir) else FileOps.copy(rootOf(sAbs), s, rootOf(dAbs), destDir)
        if (out.name != wantName) FileOps.rename(rootOf(dAbs), out, wantName)
        return ToolResult(true, (if (move) "moved" else "copied") + " to " + dAbs)
    }

    private fun delete(path: String): ToolResult {
        val abs = AgentPaths.resolve(path, ws)
        if (AgentSafety.protectedPath(abs, ws)) return ToolResult(false, "Refused: $abs is protected.")
        val f = host(abs)
        if (!f.exists() && !FileOps.isLink(f)) return ToolResult(false, "Error: not found: $path")
        val n = FileOps.delete(rootOf(abs), f)
        return ToolResult(true, "deleted $abs ($n entries)")
    }
}

object AgentSafety {
    private val GUEST_SYSTEM = setOf("/", "/root", "/root/storage", "/usr", "/bin", "/sbin", "/lib", "/etc", "/var", "/opt", "/home", "/proc", "/sys", "/dev", "/tmp", "/boot", "/sdcard", "/storage", "/storage/emulated", "/storage/emulated/0")

    /** Paths the agent never deletes: system folders, the phone storage root, the workspace itself, the user's memory. */
    fun protectedPath(abs: String, ws: String = AgentPaths.WORKSPACE): Boolean =
        abs in GUEST_SYSTEM || abs == ws || abs.startsWith("/usr/") || abs.startsWith("/etc/") || abs.startsWith("/bin/") ||
            abs.startsWith("/lib") || abs == "/root/.armanx" || abs.startsWith("/root/.armanx/memory") || abs.startsWith("/opt/armanx-llm") ||
            abs == Approval.SKILLS_DIR || abs.startsWith(Approval.SKILLS_DIR + "/") // 3.4: skills change only through skill_update
}
