package com.ayar.agent.selftest

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.ayar.agent.App
import com.ayar.agent.crash.CrashReporter
import com.ayar.agent.crash.ReportText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 3.4 «خودآزمایی»: the one self-test of the app (outside the activity, so rotating or leaving the screen does not stop
 * it). Holds the foreground service while it runs; the finished report is saved to «گزارش خطاها» (kind selftest).
 */
object SelfTestRun {
    enum class State { IDLE, RUNNING, DONE, STOPPED }

    /** What the screen offers for the UI checks (chat stress test, theme render); null while the screen is closed. */
    interface Host {
        suspend fun chatStress(ms: Long, note: (String) -> Unit): Outcome
        fun themeCheck(note: (String) -> Unit): Outcome
        /** 3.5 «سراغ ظاهر تازه»: Home rows, filters, the step timeline and the settings categories draw in light and dark. */
        fun homeCheck(note: (String) -> Unit): Outcome = Outcome.skip("not available")
    }

    @Volatile var state = State.IDLE; private set
    @Volatile var results: List<CheckResult> = emptyList(); private set
    @Volatile var report: SelfTestReport? = null; private set
    @Volatile var reportFile: File? = null; private set
    @Volatile var level: TestLevel = TestLevel.QUICK; private set
    @Volatile var started = 0L; private set
    @Volatile var host: Host? = null
    /** Keeps [com.ayar.agent.AgentService] in the foreground while a test runs (also the «سرویس پیش‌زمینه» check). */
    @Volatile var holdService = false
    private var job: Job? = null
    private val listeners = LinkedHashSet<() -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    val running: Boolean get() = state == State.RUNNING

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() = main.post { listeners.toList().forEach { runCatching { it() } } }

    fun start(ctx: Context, options: SelfTestOptions) {
        if (running) return
        val app = ctx.applicationContext
        level = options.level
        started = System.currentTimeMillis()
        report = null; reportFile = null
        state = State.RUNNING
        val checks = SelfTestChecks.all(app)
        results = checks.map { CheckResult(it.id, it.fa, it.en, level = it.level) }
        changed()
        holdService = true
        runCatching { com.ayar.agent.AgentService.refresh(app) }
        CrashReporter.event("self-test start ${options.level.key}")
        val guard = CoroutineExceptionHandler { _, e -> CrashReporter.nonFatal("self-test", e); state = State.DONE; holdService = false; changed() }
        job = App.hub.scope.launch(guard + kotlinx.coroutines.CoroutineName("self-test")) {
            val runner = SelfTestRunner(checks, options, onUpdate = { results = it; changed() }, main = Dispatchers.Main)
            var stopped = false
            try {
                runner.run()
            } catch (e: CancellationException) {
                stopped = true
            } finally {
                withContext(NonCancellable) {
                    results = runner.snapshot()
                    val rep = withContext(Dispatchers.IO) { build(app, options.level, runner, stopped) }
                    report = rep
                    reportFile = withContext(Dispatchers.IO) { runCatching { CrashReporter.store?.save(rep.doc()) }.getOrNull() }
                    state = if (stopped) State.STOPPED else State.DONE
                    holdService = false
                    runCatching { com.ayar.agent.AgentService.refresh(app) }
                    CrashReporter.event("self-test end: " + rep.headline)
                    changed()
                }
            }
        }
    }

    fun stop() { job?.cancel() }

    private fun build(app: Context, level: TestLevel, runner: SelfTestRunner, stopped: Boolean): SelfTestReport {
        val crashes = runCatching {
            CrashReporter.store?.list().orEmpty().filter { it.kind != com.ayar.agent.crash.ReportKind.SELFTEST }.take(6)
                .joinToString("\n") { "${ReportText.stamp(it.time)} · ${it.kind.key} · ${it.headline.take(200)}" }
        }.getOrDefault("")
        val logcat = runCatching { CrashReporter.logcat(160).joinToString("\n") { if (it.length > 300) it.take(300) + " …" else it } }.getOrDefault("")
        return SelfTestReport(level, started, System.currentTimeMillis(), runner.snapshot(), header(app), runner.cleanupLines, crashes, logcat, stopped,
            known = runCatching { CrashReporter.knownSecrets() }.getOrDefault(emptyList()))
    }

    /** Versions and the phone (no personal data). */
    fun header(app: Context): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        fun add(k: String, v: () -> String) { runCatching { out += k to v() } }
        add("app") { CrashReporter.appText(app).lines().take(2).joinToString(" · ") }
        add("device") { CrashReporter.deviceText().replace('\n', ' ').replace("  ", " ") }
        add("memory") { CrashReporter.memoryText(app).lines().let { listOf(it.first(), it.lastOrNull().orEmpty()) }.joinToString(" · ") }
        add("linux") {
            val rt = App.server.runtime
            "installed ${rt.isInstalled} · supported ${rt.isSupported} · opencode ${rt.installedOpenCodeVersion() ?: "-"} · server ${App.server.status}"
        }
        add("offline models") {
            val llm = App.server.llm
            val ms = llm.installedModels()
            (if (ms.isEmpty()) "none" else ms.joinToString(", ") { it.id + if (it.vision && llm.modelInstalledVision(it)) " (+vision)" else "" }) +
                " · selected ${runCatching { llm.selected().id }.getOrDefault("?")} · engine ${llm.engineInstalled()} · ctx ${llm.ctx()} · threads ${llm.threads()}"
        }
        add("toolkit") { App.server.toolkit.installedItems().joinToString(",") { it.id }.ifBlank { "none" } +
            " · wiki ${App.server.toolkit.installedZims().size} · embeddings ${App.server.toolkit.installedEmbeds().size}" }
        add("skills") { com.ayar.agent.skills.Skills.store(app).all().let { s -> "${s.size} (enabled ${s.count { k -> k.enabled }})" } }
        return out
    }
}

/** The mmproj (vision) file of [m] is on disk. */
fun com.ayar.agent.runtime.LocalLlmController.modelInstalledVision(m: com.ayar.agent.runtime.LocalModel): Boolean =
    m.mmprojGuestPath?.let { App.server.runtime.guest(it).isFile } == true

/** «زمان‌بندی پس‌زمینه» check: proves WorkManager runs our work (writes a time stamp). */
class SelfTestWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_WORK, System.currentTimeMillis()).commit()
        return Result.success()
    }
    companion object { const val PREFS = "selftest"; const val KEY_WORK = "worker_ran"; const val KEY_ALARM = "alarm_fired" }
}

/** «آلارم دقیق» check: the exact alarm fired. */
class SelfTestAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        context.getSharedPreferences(SelfTestWorker.PREFS, Context.MODE_PRIVATE).edit().putLong(SelfTestWorker.KEY_ALARM, System.currentTimeMillis()).commit()
    }
}
