package com.ayar.agent.crash

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.Process
import android.os.StatFs
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 3.0.1 crash reporter. Everything stays on the phone (app files/crash, last [ReportStore.KEEP] reports); nothing is
 * sent anywhere. The user copies or shares a report from the dialog after a crash or from «گزارش خطاها».
 *
 *  - Java/Kotlin: a default uncaught-exception handler writes the report, then chains to the previous handler
 *    (so Android still shows its own dialog / kills the process exactly as before).
 *  - Native crashes, ANRs, memory kills: on the next launch from ActivityManager.getHistoricalProcessExitReasons
 *    (Android 11+), with the ANR traces / tombstone strings when the system kept them.
 *  - Coroutines: [coroutineHandler] on every app scope turns an uncaught failure into a NONFATAL report instead of a crash.
 *  - Breadcrumbs: current screen, agent run, offline model, llama-server state (a small state file that survives a
 *    native crash or an OOM kill) and an events log (trim-memory, service ends, llama-server exits).
 */
object CrashReporter {
    private const val TAG = "ArmanxCrash"
    private const val PREFS = "armanx_crash"
    private const val MAX_NONFATAL_PER_PROCESS = 8

    @Volatile private var app: Application? = null
    @Volatile var store: ReportStore? = null; private set
    @Volatile private var installed = false
    @Volatile private var nonFatalCount = 0
    private val nonFatalGate = NonFatalGate()
    /** Breadcrumb of the previous process (read before this one overwrites it). */
    @Volatile var previousState: JSONObject? = null; private set
    @Volatile var screen: String = ""; private set

    private val events = ArrayDeque<String>()

    // ------------------------------------------------------------------ install

    fun install(a: Application) {
        if (installed) return
        installed = true
        app = a
        val dir = File(a.filesDir, "crash")
        store = ReportStore(dir)
        previousState = runCatching { JSONObject(File(dir, "state.json").readText()) }.getOrNull()
        runCatching { File(dir, "events.log").takeIf { it.isFile }?.readLines()?.takeLast(60)?.let { old -> synchronized(events) { old.forEach { events.addLast(it) } } } }
        event("process start pid=${Process.myPid()} v${versionName(a)}")
        saveState()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val doc = crashDoc(t, e)
                store?.save(doc)
                Log.e(TAG, "crash report saved")
            } catch (x: Throwable) {
                runCatching { Log.e(TAG, "report failed", x) }
            }
            if (previous != null) previous.uncaughtException(t, e)
            else { Process.killProcess(Process.myPid()); kotlin.system.exitProcess(10) }
        }
        Thread({ runCatching { checkExitReasons(a) }.onFailure { Log.w(TAG, "exit reasons", it) } }, "armanx-exitinfo").start()
    }

    /** For every app CoroutineScope: an uncaught failure becomes a report, not a crash of the whole app. */
    val coroutineHandler = CoroutineExceptionHandler { ctx, e ->
        nonFatal("coroutine " + (ctx[CoroutineName]?.name ?: ""), e)
    }

    /** A caught failure worth a report (no dialog). */
    fun nonFatal(where: String, e: Throwable) {
        // 4.8: one record per place per minute (a loop of the same failure cannot flood the log); local only, redacted
        if (!nonFatalGate.allow(where, System.currentTimeMillis())) return
        runCatching { Log.w(TAG, Redactor.redact("non-fatal in $where: $e", knownSecrets())) }
        event(NonFatalGate.line(where, e))
        if (nonFatalCount++ >= MAX_NONFATAL_PER_PROCESS || app == null) return
        runCatching { store?.save(crashDoc(Thread.currentThread(), e, ReportKind.NONFATAL, where)) }
            .onFailure { runCatching { Log.e(TAG, "save failed", it) } }
    }

    // ------------------------------------------------------------------ breadcrumbs

    fun event(line: String) {
        val l = ReportText.stamp(System.currentTimeMillis()).substring(5, 19) + " " + Redactor.redact(line.take(400), knownSecrets())
        val snapshot: List<String>
        synchronized(events) {
            events.addLast(l)
            while (events.size > 120) events.removeFirst()
            snapshot = events.toList()
        }
        val dir = store?.dir ?: return
        runCatching { dir.mkdirs(); File(dir, "events.log").writeText(snapshot.takeLast(120).joinToString("\n")) }
    }

    fun eventsText(): String = synchronized(events) { events.joinToString("\n") }

    fun screen(name: String) {
        if (screen == name) return
        screen = name
        saveState()
    }

    /** Small state file read after a native crash / OOM kill (who was doing what when the process died). */
    fun saveState() {
        val dir = store?.dir ?: return
        runCatching {
            val o = JSONObject().put("pid", Process.myPid()).put("time", System.currentTimeMillis()).put("screen", screen)
            runCatching {
                val run = com.ayar.agent.agent.AgentRunner.current
                o.put("agent", com.ayar.agent.agent.AgentRunner.active).put("agentModel", run?.model ?: "").put("agentSteps", run?.steps?.size ?: 0)
            }
            runCatching {
                val llm = com.ayar.agent.App.server.llm
                o.put("llm", llm.status.name).put("llmModel", llm.runningModel?.id ?: "")
            }
            runCatching { o.put("busySessions", com.ayar.agent.App.hub.busySessions.size) }
            dir.mkdirs()
            File(dir, "state.json").writeText(o.toString())
        }
    }

    // ------------------------------------------------------------------ process / service events

    /** llama-server (or another Linux process) ended abnormally: an event and a PROCESS report with its last output. */
    fun processExit(name: String, code: Int?, why: String, tail: List<String>) {
        event("$name exited: code=${code ?: "?"} ($why)")
        val a = app ?: return
        runCatching {
            val doc = ReportDoc(ReportKind.PROCESS, System.currentTimeMillis(), "$name exited abnormally: code ${code ?: "?"} · $why")
            doc.add("process", "name: $name\nexit code: ${code ?: "?"}\nmeaning: ${exitMeaning(code)}\nwhy: $why")
            addContext(a, doc, logcatLines = 150)
            doc.add("process output", ReportText.logLines(tail, 60, known = knownSecrets()))
            store?.save(doc)
        }
    }

    fun serviceEvent(what: String, abnormal: Boolean) {
        event("service: $what")
        if (!abnormal) return
        val a = app ?: return
        runCatching {
            val doc = ReportDoc(ReportKind.SERVICE, System.currentTimeMillis(), "foreground service: $what")
            addContext(a, doc, logcatLines = 150)
            store?.save(doc)
        }
    }

    fun exitMeaning(code: Int?): String = when (code) {
        null -> "unknown"
        0 -> "normal"
        137 -> "killed (SIGKILL) — usually the system's low-memory killer"
        143 -> "terminated (SIGTERM)"
        134 -> "aborted (SIGABRT) — assertion / ggml abort"
        139 -> "segmentation fault (SIGSEGV)"
        132 -> "illegal instruction (SIGILL) — wrong CPU build"
        135 -> "bus error (SIGBUS)"
        else -> if (code > 128) "signal ${code - 128}" else "error exit"
    }

    // ------------------------------------------------------------------ reports

    fun crashDoc(t: Thread, e: Throwable, kind: ReportKind = ReportKind.CRASH, where: String = ""): ReportDoc {
        val a = app
        val root = StackText.rootCause(e)
        val headline = (if (where.isNotBlank()) "[$where] " else "") + Redactor.redact(root.toString().take(300), knownSecrets())
        val doc = ReportDoc(kind, System.currentTimeMillis(), headline)
        doc.add("thread", "${t.name} (id ${t.id}, ${if (t === android.os.Looper.getMainLooper().thread) "main" else "background"})")
        doc.add("stack", Redactor.redact(StackText.of(e), knownSecrets()))
        if (a != null) addContext(a, doc, logcatLines = 300)
        return doc
    }

    /** «ساخت گزارش وضعیت»: everything useful for a bug that did not crash. */
    fun statusDoc(ctx: Context): ReportDoc {
        val doc = ReportDoc(ReportKind.STATUS, System.currentTimeMillis(), "status report (no crash)")
        runCatching { doc.add("install", installText(ctx)) }
        addContext(ctx, doc, logcatLines = 300)
        return doc
    }

    private fun addContext(ctx: Context, doc: ReportDoc, logcatLines: Int) {
        val known = knownSecrets()
        runCatching { doc.add("app", appText(ctx)) }
        runCatching { doc.add("device", deviceText()) }
        runCatching { doc.add("memory", memoryText(ctx)) }
        runCatching { doc.add("screen", "current: ${screen.ifBlank { "(none)" }}\nforeground: ${com.ayar.agent.App.foreground}") }
        runCatching { doc.add("agent", agentText()) }
        runCatching {
            val run = com.ayar.agent.agent.AgentRunner.current
            if (run != null) doc.add("agent log", ReportText.logLines(synchronized(run.log) { run.log.toList().map { com.ayar.agent.phone.PersonalRedactor.logLine(it) } }, 30, 300, known))
        }
        runCatching { doc.add("phone abilities", phoneText(ctx)) } // 3.3
        runCatching { doc.add("goals", goalsText(ctx)) } // 3.2
        runCatching { doc.add("offline model", llmText()) }
        runCatching { doc.add("llama-server log", ReportText.logLines(com.ayar.agent.App.server.llm.log.snapshot(), 40, 300, known)) }
        runCatching { doc.add("events", eventsText()) }
        runCatching { doc.add("logcat", ReportText.logLines(logcat(logcatLines), logcatLines, 500, known)) }
    }

    fun appText(ctx: Context): String {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        @Suppress("DEPRECATION") val code = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
        return "package: ${ctx.packageName}\nversion: ${pi.versionName} ($code)\ninstalled: ${ReportText.stamp(pi.firstInstallTime)} · updated: ${ReportText.stamp(pi.lastUpdateTime)}\n" +
            "process: pid ${Process.myPid()} · uptime ${(android.os.SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()) / 1000} s"
    }

    fun deviceText(): String = buildString {
        append("device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" (").append(Build.DEVICE).append(")\n")
        append("android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")")
        if (Build.VERSION.SDK_INT >= 23) append(" · patch ").append(Build.VERSION.SECURITY_PATCH)
        append('\n')
        val hyper = sysProp("ro.mi.os.version.name").ifBlank { sysProp("ro.mi.os.version.incremental") }
        val miui = sysProp("ro.miui.ui.version.name")
        append("rom: ").append(Build.DISPLAY)
        if (hyper.isNotBlank()) append(" · HyperOS ").append(hyper)
        if (miui.isNotBlank()) append(" · MIUI ").append(miui)
        sysProp("ro.build.version.incremental").takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
        append('\n')
        append("abi: ").append(Build.SUPPORTED_ABIS.joinToString(", ")).append(" · cores: ").append(Runtime.getRuntime().availableProcessors())
    }

    fun memoryText(ctx: Context): String = buildString {
        val am = ctx.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)
        append("ram: total ").append(ReportText.mb(mi.totalMem)).append(" · free ").append(ReportText.mb(mi.availMem))
            .append(" · low-memory threshold ").append(ReportText.mb(mi.threshold)).append(" · lowMemory=").append(mi.lowMemory).append('\n')
        val rt = Runtime.getRuntime()
        append("java heap: used ").append(ReportText.mb(rt.totalMemory() - rt.freeMemory())).append(" / max ").append(ReportText.mb(rt.maxMemory()))
            .append(" · memoryClass ").append(am?.memoryClass ?: 0).append(" MB, large ").append(am?.largeMemoryClass ?: 0).append(" MB\n")
        append("native heap: ").append(ReportText.mb(Debug.getNativeHeapAllocatedSize())).append('\n')
        runCatching {
            val st = StatFs(ctx.filesDir.path)
            append("app storage free: ").append(ReportText.mb(st.availableBytes)).append(" of ").append(ReportText.mb(st.totalBytes))
        }
    }

    fun agentText(): String {
        val run = com.ayar.agent.agent.AgentRunner.current ?: return "agent mode: no run in this process"
        val s = com.ayar.agent.App.hub.settings
        return "running: ${com.ayar.agent.agent.AgentRunner.active} · state ${run.state} · reason ${run.reason ?: "-"} · phase ${run.phase.ifBlank { "-" }}\n" +
            "model: ${run.model} · steps ${run.steps.size} · started ${ReportText.stamp(run.started)}\n" +
            "approvals ${s.agentApproval} · max steps ${s.agentMaxSteps} · step timeout ${s.agentStepTimeout}s · internet ${s.agentNetwork}\n" +
            "task (first 160 chars): " + Redactor.redact(run.task.take(160), knownSecrets())
    }

    /** 3.2: the live goal session (goal, session, cycle, model, state) and the goals' states, no descriptions. */
    fun goalsText(ctx: Context): String = buildString {
        val live = com.ayar.agent.goals.GoalRunner.live
        val st = com.ayar.agent.goals.GoalEngine.store(ctx)
        val goals = st.all()
        if (live == null && goals.isEmpty()) return "no goals"
        if (live != null) {
            val g = st.get(live.goalId)
            append("live session: goal ").append(live.goalId).append(" · ").append(if (live.online) "online" else "offline")
            if (g != null) append(" · model ").append(g.model.id.ifBlank { "default" }).append(" · session ").append(g.sessions + 1).append('/').append(g.budget.maxSessions)
                .append(" · cycle ").append(g.cycle).append(" · state ").append(g.state.key).append(" · approvals ").append(g.effectiveLevel.key)
            append(" · for ").append((System.currentTimeMillis() - live.started) / 1000).append(" s\n")
            val run = com.ayar.agent.agent.AgentRunner.current
            if (run?.goalId == live.goalId) append("agent run ").append(run.id).append(" · steps ").append(run.steps.size).append(" · phase ").append(run.phase.ifBlank { "-" }).append('\n')
        } else append("live session: none\n")
        for (g in goals.take(20)) append("goal ").append(g.id).append(": ").append(g.state.key).append(" · sessions ").append(g.sessions)
            .append(" · used ").append(g.usedMs / 1000).append(" s · next ").append(g.nextAt?.let { ReportText.stamp(it) } ?: "-")
            .append(" · note ").append(g.note.substringBefore(':')).append('\n')
    }

    /** 3.3: which abilities are on / permitted, the switches and services (no personal data). */
    fun phoneText(ctx: Context): String = buildString {
        val ps = com.ayar.agent.phone.PhoneSettings(ctx)
        val granted = com.ayar.agent.phone.PhoneAccess.granted(ctx)
        append("on: ").append(ps.enabled.joinToString(",") { it.key }.ifBlank { "none" }).append('\n')
        append("granted: ").append(granted.joinToString(",") { it.name.lowercase() }.ifBlank { "none" }).append('\n')
        append("exposed tools: ").append(com.ayar.agent.phone.PhoneAccess.exposedSpecs(ctx).size).append(" · online switch ").append(ps.allowOnline)
            .append(" · bridge ").append(if (com.ayar.agent.phone.PhoneBridge.running) "running" else "off").append(" · redact ").append(ps.redactLogs).append('\n')
        append("notification apps: ").append(ps.notifApps.size).append(" · listener connected ").append(com.ayar.agent.phone.NotifListener.instance != null)
            .append(" · screen service ").append(com.ayar.agent.phone.ScreenControlService.instance != null)
    }

    fun llmText(): String {
        val llm = com.ayar.agent.App.server.llm
        val s = com.ayar.agent.App.hub.settings
        return "selected: ${runCatching { llm.selected().id }.getOrDefault("?")} · running: ${llm.runningModel?.id ?: "-"} · status ${llm.status}" +
            " · last start error ${llm.startError ?: "-"}\nctx ${runCatching { llm.ctx() }.getOrDefault(0)} · threads ${runCatching { llm.threads() }.getOrDefault(0)}" +
            " · idle stop ${s.offlineIdleMinutes} min · thinking ${s.offlineThinking}"
    }

    private fun installText(ctx: Context): String = buildString {
        val server = com.ayar.agent.App.server
        val llm = server.llm
        val rt = server.runtime
        append("linux installed: ").append(rt.isInstalled).append(" · opencode server: ").append(server.status).append('\n')
        append("all-files access: ").append(rt.sharedFolderAllowed()).append(" · notifications: ")
            .append(androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()).append('\n')
        runCatching {
            val pm = ctx.getSystemService(android.os.PowerManager::class.java)
            append("battery optimization exempt: ").append(pm?.isIgnoringBatteryOptimizations(ctx.packageName)).append('\n')
        }
        append("models installed: ")
        val models = llm.installedModels()
        append(if (models.isEmpty()) "none" else models.joinToString(", ") { m -> m.id + " (" + ReportText.mb(rt.guest(m.guestPath).length()) + ")" }).append('\n')
        append("toolkit: ").append(server.toolkit.installedItems().joinToString(", ") { it.id }.ifBlank { "none" })
            .append(" · memory ready: ").append(server.toolkit.memoryReady()).append('\n')
        val s = com.ayar.agent.App.hub.settings
        append("settings: mode ${s.mode} · agent mode ${s.agentMode} · wake lock ${s.wakeLock} · memory use ${s.memoryUse} · shared folder ${s.sharedFolder}\n")
        runCatching { append("agent runs saved: ").append(com.ayar.agent.agent.AgentRunner.runsDir(ctx).list()?.size ?: 0).append('\n') }
        previousState?.let { append("previous process: ").append(it.toString()).append('\n') }
    }

    /** The app's own recent log (Android lets an app read its own lines). Bounded in time and size. */
    fun logcat(lines: Int): List<String> {
        val out = ArrayList<String>()
        var p: java.lang.Process? = null
        try {
            p = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", lines.toString(), "--pid", Process.myPid().toString())
                .redirectErrorStream(true).start()
            val proc = p
            val reader = Thread {
                runCatching { proc.inputStream.bufferedReader().use { r -> while (true) { val l = r.readLine() ?: break; synchronized(out) { if (out.size < lines * 2) out += l } } } }
            }.apply { isDaemon = true; start() }
            proc.waitFor(2500, TimeUnit.MILLISECONDS)
            reader.join(500)
        } catch (_: Throwable) {
            // logcat is optional in a report: no binary or not allowed on this ROM → the section stays empty
        } finally {
            runCatching { p?.destroy() }
        }
        return synchronized(out) { out.takeLast(lines) }
    }

    // ------------------------------------------------------------------ exit reasons (next launch)

    private fun checkExitReasons(a: Application) {
        if (Build.VERSION.SDK_INT < 30) return
        val am = a.getSystemService(ActivityManager::class.java) ?: return
        val prefs = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        // first run of 3.0.1: look back 3 days (this also catches the 3.0 crash that made us add this)
        val seen = prefs.getLong("exit_seen", now - TimeUnit.DAYS.toMillis(3))
        val list = am.getHistoricalProcessExitReasons(a.packageName, 0, 16)
        var newest = seen
        val reportTimes = store?.list()?.filter { it.kind == ReportKind.CRASH }?.map { it.time } ?: emptyList()
        for (info in list.sortedBy { it.timestamp }) {
            if (info.timestamp <= seen) continue
            newest = maxOf(newest, info.timestamp)
            if (info.processName != a.packageName) continue
            val st = previousState?.takeIf { it.optInt("pid") == info.pid }
            val busy = st != null && (st.optBoolean("agent") || st.optString("llm") == "RUNNING" || st.optString("llm") == "STARTING" || st.optInt("busySessions") > 0)
            val kind = ExitReasons.classify(info.reason, info.status, info.importance, busy, info.description) ?: continue
            if (kind == ReportKind.CRASH && ExitReasons.alreadyReported(info.timestamp, reportTimes)) continue
            val doc = ReportDoc(kind, info.timestamp, "previous run ended: ${ExitReasons.name(info.reason)}" +
                (if (info.reason == ExitReasons.SIGNALED) " (signal ${info.status})" else "") + (info.description?.let { " · " + it.take(120) } ?: ""))
            doc.add("exit info", buildString {
                append("reason: ").append(ExitReasons.name(info.reason)).append(" · status ").append(info.status)
                append(" · importance ").append(info.importance).append('\n')
                append("time: ").append(ReportText.stamp(info.timestamp)).append(" · pid ").append(info.pid).append('\n')
                append("pss ").append(info.pss / 1024).append(" MB · rss ").append(info.rss / 1024).append(" MB\n")
                append("description: ").append(info.description ?: "-")
                ExitReasons.memoryNote(kind, info.reason)?.let { append("\n\n").append(it) }
            })
            if (st != null) doc.add("state at death", st.toString(1))
            else doc.add("state at death", "unknown (no breadcrumb for pid ${info.pid}; app version before 3.0.1?)")
            runCatching {
                info.traceInputStream?.use { input ->
                    val bytes = readCapped(input, 768 * 1024)
                    if (bytes.isNotEmpty()) {
                        val text = if (Printable.looksBinary(bytes)) "[tombstone, printable strings]\n" + Printable.strings(bytes) else String(bytes)
                        doc.add("trace", Redactor.redact(ReportText.cut(text, 60_000), knownSecrets()))
                    }
                }
            }
            runCatching { doc.add("app", appText(a)) }
            runCatching { doc.add("device", deviceText()) }
            runCatching { doc.add("memory now", memoryText(a)) }
            doc.add("events", eventsText())
            store?.save(doc)
        }
        prefs.edit().putLong("exit_seen", newest).apply()
    }

    private fun readCapped(input: java.io.InputStream, cap: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < cap) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, minOf(n, cap - out.size())) }
        return out.toByteArray()
    }

    // ------------------------------------------------------------------ helpers

    @Volatile private var secretsCache: List<String>? = null
    @Volatile private var secretsAt = 0L

    /** The app's own secrets (server password, pairing token, offline API key), masked wherever they appear. Cached 60 s. */
    fun knownSecrets(): List<String> {
        val now = System.currentTimeMillis()
        secretsCache?.takeIf { now - secretsAt < 60_000 }?.let { return it }
        return readSecrets().also { secretsCache = it; secretsAt = now }
    }

    private fun readSecrets(): List<String> = runCatching {
        val s = com.ayar.agent.App.hub.settings
        listOfNotNull(runCatching { s.password }.getOrNull(), runCatching { s.builtinPassword }.getOrNull(), runCatching { s.offlineApiKey }.getOrNull(),
            runCatching { s.openRouterKey }.getOrNull(), runCatching { s.tarsKey }.getOrNull(),
            // 5.8: free-provider keys too
            *com.ayar.agent.runtime.FreeProviders.Provider.entries.map { runCatching { s.freeProviderKey(it) }.getOrNull() }.toTypedArray(),
            runCatching { s.anthropicKey }.getOrNull())
            .filter { it.length >= 6 }
    }.getOrDefault(emptyList())

    private fun versionName(ctx: Context) = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"

    private fun sysProp(k: String): String = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, k) as? String
    }.getOrNull().orEmpty()
}
