package com.ayar.agent.selftest

import com.ayar.agent.runtime.ProcScan
import android.app.ActivityManager
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import com.ayar.agent.App
import com.ayar.agent.agent.AgentApprover
import com.ayar.agent.agent.AgentConfig
import com.ayar.agent.agent.AgentExec
import com.ayar.agent.agent.AgentLoop
import com.ayar.agent.agent.AgentPaths
import com.ayar.agent.agent.AgentPrompt
import com.ayar.agent.agent.AgentToolRunner
import com.ayar.agent.agent.AgentTools
import com.ayar.agent.agent.ApprovalLevel
import com.ayar.agent.agent.Decision
import com.ayar.agent.agent.LlamaAgentModel
import com.ayar.agent.agent.StopReason
import com.ayar.agent.agent.ToolCall
import com.ayar.agent.agent.ToolCallParser
import com.ayar.agent.agent.ToolParam
import com.ayar.agent.agent.ToolResult
import com.ayar.agent.agent.ToolSpec
import com.ayar.agent.crash.CrashReporter
import com.ayar.agent.goals.Goal
import com.ayar.agent.goals.GoalBudget
import com.ayar.agent.goals.GoalEngine
import com.ayar.agent.goals.GoalModel
import com.ayar.agent.goals.GoalState
import com.ayar.agent.phone.Ability
import com.ayar.agent.phone.PhoneAccess
import com.ayar.agent.phone.PhoneExec
import com.ayar.agent.phone.PhoneGate
import com.ayar.agent.phone.PhoneSettings
import com.ayar.agent.phone.PhoneTools
import com.ayar.agent.runtime.LocalLlm
import com.ayar.agent.runtime.Memory
import com.ayar.agent.runtime.ServerStatus
import com.ayar.agent.runtime.Toolkit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * 3.4 «خودآزمایی»: the checks themselves. Quick (≈ 1 min, nothing heavy is loaded) and full (also the installed offline
 * model, short agent runs, a hidden test goal, OCR/speech). Every check is wrapped by [SelfTestRunner] (own coroutine,
 * timeout, errors caught); whatever a check creates is registered with [Cleanup] and removed at the end.
 * Test files live only in Download/Armanx/selftest (phone) and /tmp/armanx-selftest (Linux).
 */
object SelfTestChecks {
    const val DIR_REL = "Download/Armanx/selftest"
    const val GUEST_DIR = "/sdcard/Download/Armanx/selftest"
    const val GUEST_TMP = "/tmp/armanx-selftest"
    const val GOAL_PREFIX = "selftest-"
    const val MEM_TAG = "armanx-selftest"

    fun hiddenGoal(id: String) = id.startsWith(GOAL_PREFIX)

    private val rt get() = App.server.runtime
    private val tk get() = App.server.toolkit
    private val llm get() = App.server.llm

    private fun yes(b: Boolean) = if (b) "✓" else "✗"
    private fun mb(b: Long) = com.ayar.agent.crash.ReportText.mb(b)

    private fun hostDir(): File = File(rt.storageRoot(), DIR_REL)

    /** Linux shell with a hard timeout; returns exit code and output (capped). */
    private suspend fun sh(cmd: String, timeoutSec: Int = 60): Pair<Int, String> =
        tk.exec("timeout $timeoutSec bash -c " + Memory.q(cmd) + " 2>&1", cap = 40_000)

    private fun availRam(ctx: Context): Long {
        val mi = ActivityManager.MemoryInfo(); ctx.getSystemService(ActivityManager::class.java)?.getMemoryInfo(mi); return mi.availMem
    }

    /** Creates the phone test folder once (and removes it at the end only if this test created it). */
    private fun ensureDir(s: CheckScope): File {
        val d = hostDir()
        if (!d.isDirectory) {
            d.mkdirs()
            s.cleanup.add("delete $DIR_REL") { hostDir().deleteRecursively(); hostDir().parentFile?.let { p -> if (p.name == "Armanx" && (p.list()?.isEmpty() == true)) p.delete() } }
        }
        return d
    }

    private fun ensureTmp(s: CheckScope): File {
        val d = rt.guest(GUEST_TMP)
        if (!d.isDirectory) { d.mkdirs(); s.cleanup.add("delete $GUEST_TMP") { rt.guest(GUEST_TMP).deleteRecursively() } }
        return d
    }

    fun all(ctx: Context): List<SelfCheck> = listOf(
        appInfo(ctx), permissions(ctx), service(ctx), linuxBoot(), linuxStorage(), fileTools(), openCode(), toolkit(),
        memory(), wiki(), ocr(), tts(), stt(), workManager(ctx), exactAlarm(ctx), phone(ctx), android16(ctx), zipProject(ctx), chatStress(), theme(), home(),
        llmLoad(ctx), llmSpeed(), llmTools(), llmVision(), agentRun(), goalRun(ctx), llmUnload(ctx),
    )

    // ------------------------------------------------------------------------------------------ device & permissions

    private fun appInfo(ctx: Context) = SelfCheck("device", "اطلاعات برنامه و دستگاه", "App and device info", timeoutMs = 10_000) {
        note(CrashReporter.appText(ctx).lines().first())
        CrashReporter.deviceText().lines().forEach { note(it) }
        CrashReporter.memoryText(ctx).lines().forEach { note(it) }
        val exempt = ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) == true
        val xiaomi = Build.MANUFACTURER.lowercase() in setOf("xiaomi", "redmi", "poco")
        val lines = ArrayList<String>()
        lines += "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.SUPPORTED_ABIS.firstOrNull()}"
        lines += "RAM free ${mb(availRam(ctx))} · app storage free ${mb(rt.freeBytes())}"
        lines += "battery optimization exempt: ${yes(exempt)}"
        if (xiaomi) lines += "HyperOS/MIUI: «شروع خودکار» (Autostart) cannot be read by apps — turn it on for Armanx in Settings › Apps › Armanx."
        if (Build.SUPPORTED_ABIS.firstOrNull() != "arm64-v8a") return@SelfCheck Outcome.warn((lines + "not arm64: the offline model needs arm64-v8a").joinToString("\n"))
        if (!exempt) Outcome.warn((lines + "battery: not «بدون محدودیت» — background goals may be stopped").joinToString("\n")) else Outcome.pass(lines.joinToString("\n"))
    }

    private fun permissions(ctx: Context) = SelfCheck("permissions", "وضعیت اجازه‌ها", "Permissions", timeoutMs = 10_000) {
        val allFiles = rt.sharedFolderAllowed()
        val notif = androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()
        val exact = com.ayar.agent.auto.AutoScheduler.canExact(ctx)
        val battery = ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) == true
        val bgRestricted = Build.VERSION.SDK_INT >= 28 && ctx.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true
        val lines = arrayListOf(
            "${yes(allFiles)} all files access", "${yes(notif)} notifications", "${yes(exact)} exact alarms",
            "${yes(battery)} battery unrestricted", "${yes(!bgRestricted)} background not restricted",
        )
        val ps = PhoneSettings(ctx)
        val granted = PhoneAccess.granted(ctx)
        val choices = ps.choices()
        var abilityMissing = false
        for (a in Ability.entries) {
            val st = PhoneGate.status(a, choices, granted)
            if (st == PhoneGate.Status.OFF) continue
            val missing = PhoneGate.missing(a, granted)
            if (missing.isNotEmpty()) abilityMissing = true
            lines += "${yes(missing.isEmpty())} ability ${a.key}" + if (missing.isNotEmpty()) " (missing ${missing.joinToString(",") { it.name.lowercase() }})" else ""
        }
        if (ps.enabled.isEmpty()) lines += "phone abilities: none on"
        val missing = !allFiles || !notif || !exact || !battery || bgRestricted || abilityMissing
        if (missing) Outcome.warn(lines.joinToString("\n")) else Outcome.pass(lines.joinToString("\n"))
    }

    private fun service(ctx: Context) = SelfCheck("service", "سرویس پیش‌زمینه", "Foreground service", timeoutMs = 15_000) {
        SelfTestRun.holdService = true
        val started = withContext(Dispatchers.Main) { com.ayar.agent.AgentService.start(ctx, null) }
        var up = false
        repeat(40) { if (!up) { up = com.ayar.agent.AgentService.isUp; if (!up) delay(200) } }
        when {
            !started -> Outcome.fail("startForegroundService refused (from the foreground)")
            !up -> Outcome.fail("the service did not reach onStartCommand in 8 s")
            else -> Outcome.pass("started from the foreground and running")
        }
    }

    /**
     * 3.4: Android 15/16 rules Armanx depends on, read from the installed package: the foreground service declares a type
     * and holds its FOREGROUND_SERVICE_<TYPE> permission (else Android 14+ throws on start), edge-to-edge is enforced for
     * target 35+ (the screens pad for the bars themselves), predictive back (files and editor register OnBackInvokedCallback).
     */
    private fun android16(ctx: Context) = SelfCheck("android16", "قواعد اندروید ۱۵/۱۶ (سرویس، لبه‌تالبه، برگشت)", "Android 15/16 rules (FGS type, edge-to-edge, back)", timeoutMs = 10_000) {
        val pm = ctx.packageManager
        val lines = ArrayList<String>(); var bad = false
        val target = ctx.applicationInfo.targetSdkVersion
        lines += "API ${Build.VERSION.SDK_INT}, targetSdk $target"
        val svc = runCatching { pm.getServiceInfo(android.content.ComponentName(ctx, com.ayar.agent.AgentService::class.java), 0) }.getOrNull()
        if (svc == null) { bad = true; lines += "✗ AgentService not found in the manifest" }
        else if (Build.VERSION.SDK_INT >= 29) {
            val type = svc.foregroundServiceType
            val special = Build.VERSION.SDK_INT >= 34 && type and android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE != 0
            lines += "${yes(type != 0)} AgentService foregroundServiceType=0x${Integer.toHexString(type)}" + if (special) " (specialUse)" else ""
            if (type == 0 && Build.VERSION.SDK_INT >= 34) bad = true
            if (Build.VERSION.SDK_INT >= 34) {
                val perm = "android.permission.FOREGROUND_SERVICE_SPECIAL_USE"
                val ok = ctx.checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED
                lines += "${yes(ok)} $perm"; if (!ok) bad = true
            }
        }
        lines += if (Build.VERSION.SDK_INT >= 35 && target >= 35) "edge-to-edge enforced: screens pad for status/navigation bars (Insets)" else "edge-to-edge not enforced on this API"
        lines += if (Build.VERSION.SDK_INT >= 33) "predictive back: OnBackInvokedCallback (files, editor)" else "predictive back: n/a below API 33"
        if (bad) Outcome.fail(lines.joinToString("\n")) else Outcome.pass(lines.joinToString("\n"))
    }

    /**
     * 3.4: zip + project mode without the model: a small source zip in the app cache is listed, guarded (a ../ entry and
     * an encrypted flag are refused), opened as a project, indexed, searched, edited (find/replace and diff), undone and
     * exported with its patch. Everything is in the cache and deleted at the end.
     */
    private fun zipProject(ctx: Context) = SelfCheck("zip.project", "زیپ و حالت پروژه (باز کردن، ویرایش، بازگرداندن، خروجی)", "Zip + project mode (open, edit, undo, export)", timeoutMs = 30_000) {
        val dir = File(ctx.cacheDir, "selftest-project-${System.currentTimeMillis()}").apply { mkdirs() }
        cleanup.add("delete ${dir.name}") { dir.deleteRecursively() }
        val zip = File(dir, "demo.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { z ->
            fun put(n: String, t: String) { z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() }
            put("demo/README.md", "# Demo\nA tiny app.\n")
            put("demo/build.gradle", "plugins { id 'com.android.application' }\n")
            put("demo/src/Main.kt", "/** Entry point of the demo. */\nfun main() {\n    println(\"hello\")\n}\n")
        }
        val l = com.ayar.agent.files.ZipInspect.list(zip)
        if (!l.ok || l.files.size != 3) return@SelfCheck Outcome.fail("listing: ${l.problem} ${l.files.size}")
        note("listed ${l.files.size} files; guard on ../: " + com.ayar.agent.files.ZipInspect.check(listOf(com.ayar.agent.files.ZipInspect.Item("../x", 1, 1, 0, false, false))).firstOrNull()?.first)
        val root = com.ayar.agent.project.ProjectOpen.open(zip, "demo.zip", File(dir, "projects"))
        val ix = com.ayar.agent.project.ProjectIndex.build(root, File(root, ".armanx/index.json"))
        val block = com.ayar.agent.project.ProjectIndex.block(ix, 1500)
        if (!block.contains("src/Main.kt")) return@SelfCheck Outcome.fail("index misses src/Main.kt:\n$block")
        val (hits, _) = com.ayar.agent.project.CodeSearch.search(root, "println")
        if (hits.singleOrNull()?.line != 3) return@SelfCheck Outcome.fail("search_code: $hits")
        val h = com.ayar.agent.project.ProjectHistory(root)
        val n = h.begin("edit_file src/Main.kt"); h.record(n, "src/Main.kt")
        val f = File(root, "src/Main.kt")
        f.writeText(com.ayar.agent.project.CodeEdit.replace(f.readText(), "\"hello\"", "\"سلام\"").text)
        val exp = File(dir, "out.zip")
        val sum = com.ayar.agent.project.ProjectExport.export(root, exp, "selftest")
        if (sum.changes.size != 1 || !sum.patch.contains("+    println(\"سلام\")")) return@SelfCheck Outcome.fail("export: ${sum.changes}")
        h.undo()
        if (!f.readText().contains("\"hello\"")) return@SelfCheck Outcome.fail("undo did not restore the file")
        Outcome.pass("open → index (${ix.files.size} files) → search → edit → export (${exp.length()} B, patch) → undo: ok")
    }

    // ------------------------------------------------------------------------------------------ Linux & files

    private fun linuxBoot() = SelfCheck("linux", "راه‌اندازی لینوکس (proot)", "Linux boots (proot)", timeoutMs = 90_000) {
        if (!rt.isSupported) return@SelfCheck Outcome.fail("proot is not supported on this phone (ABI ${Build.SUPPORTED_ABIS.joinToString()})")
        if (!rt.isInstalled) return@SelfCheck Outcome.skip("the built-in Linux is not installed")
        val t0 = System.currentTimeMillis()
        val (code, out) = sh("uname -srm; id -u; . /etc/os-release && echo \"\$PRETTY_NAME\"; df -h / | tail -1", 60)
        val ms = System.currentTimeMillis() - t0
        out.lines().forEach { if (it.isNotBlank()) note(it) }
        when {
            code != 0 -> Outcome.fail("exit $code: " + out.take(600))
            !out.contains("Linux") -> Outcome.fail("unexpected uname: " + out.take(300))
            ms > 20_000 -> Outcome.warn("boot ${ms / 1000} s (slow): " + out.lines().take(3).joinToString(" · "))
            else -> Outcome.pass("${ms} ms · " + out.lines().take(3).joinToString(" · "))
        }
    }

    private fun linuxStorage() = SelfCheck("linux.storage", "دیدن حافظهٔ گوشی در لینوکس", "Phone storage inside Linux", timeoutMs = 60_000, needs = listOf("linux")) {
        if (!rt.sharedFolderAllowed()) return@SelfCheck Outcome.warn("no «All files access»: /sdcard is not mounted in the Linux")
        val (code, out) = sh("ls -d /sdcard /sdcard/Download /storage/emulated/0/Download /root/storage && echo entries=\$(ls -A /sdcard/Download | wc -l)", 45)
        out.lines().forEach { if (it.isNotBlank()) note(it) }
        if (code == 0 && out.contains("entries=")) Outcome.pass(out.lines().last { it.startsWith("entries=") }.replace("entries=", "Download entries: "))
        else Outcome.fail("exit $code: " + out.take(600))
    }

    private fun fileTools() = SelfCheck("files", "ابزارهای فایل (Download/Armanx/selftest)", "File tools (Download/Armanx/selftest)", timeoutMs = 60_000) {
        if (!rt.sharedFolderAllowed()) return@SelfCheck Outcome.warn("no «All files access»: the agent cannot reach /sdcard")
        ensureDir(this)
        val ex = AgentExec(rt, tk, App.hub.settings)
        val probe = "$GUEST_DIR/probe-${System.currentTimeMillis() % 100000}.txt"
        val text = "Armanx self-test آزمایش ✓ " + System.currentTimeMillis()
        val w = ex.run(ToolCall("t1", AgentTools.WRITE, JSONObject().put("path", probe).put("content", text)))
        note("write_file: " + w.output.take(200))
        if (!w.ok) return@SelfCheck Outcome.fail("write_file: " + w.output.take(400))
        cleanup.add("delete probe file") { File(rt.storageRoot(), probe.removePrefix("/sdcard/")).delete() }
        val l = ex.run(ToolCall("t2", AgentTools.LIST, JSONObject().put("path", GUEST_DIR)))
        note("list_dir: " + l.output.lines().first())
        if (!l.ok || !l.output.contains(probe.substringAfterLast('/'))) return@SelfCheck Outcome.fail("list_dir does not show the file: " + l.output.take(400))
        val r = ex.run(ToolCall("t3", AgentTools.READ, JSONObject().put("path", probe)))
        if (!r.ok || r.output.trim() != text) return@SelfCheck Outcome.fail("read_file gave something else: " + r.output.take(300))
        var linux = "Linux not installed"
        if (rt.isInstalled) {
            val (code, out) = sh("cat " + Memory.q(probe), 40)
            linux = if (code == 0 && out.trim() == text) "same file visible in Linux ✓" else "Linux sees: exit $code " + out.take(200)
            note(linux)
        }
        val d = ex.run(ToolCall("t4", AgentTools.DELETE, JSONObject().put("path", probe)))
        if (!d.ok || File(rt.storageRoot(), probe.removePrefix("/sdcard/")).exists()) return@SelfCheck Outcome.fail("delete_path: " + d.output.take(300))
        if (linux.contains("✓") || !rt.isInstalled) Outcome.pass("list ✓ write ✓ read ✓ delete ✓ · $linux") else Outcome.warn("file tools ✓, but $linux")
    }

    private fun openCode() = SelfCheck("opencode", "سرور OpenCode", "OpenCode server", timeoutMs = 150_000, needs = listOf("linux")) {
        val server = App.server
        if (!rt.isInstalled) return@SelfCheck Outcome.skip("not installed")
        val ver = rt.installedOpenCodeVersion() ?: "?"
        if (server.status == ServerStatus.RUNNING) {
            val ok = withContext(Dispatchers.IO) { server.healthy() }
            return@SelfCheck if (ok) Outcome.pass("running, healthy · opencode $ver") else Outcome.fail("running but /health does not answer · opencode $ver")
        }
        if (level != TestLevel.FULL) return@SelfCheck Outcome.pass("installed (opencode $ver), not running — the full test starts it")
        val t0 = System.currentTimeMillis()
        val ok = server.start()
        val ms = System.currentTimeMillis() - t0
        cleanup.add("stop the OpenCode server (started by the test)") { App.server.stop() }
        val healthy = ok && withContext(Dispatchers.IO) { server.healthy() }
        if (healthy) Outcome.pass("started in ${ms / 1000} s, healthy · opencode $ver") else Outcome.fail("start ${if (ok) "ok" else "failed"} after ${ms / 1000} s, healthy=$healthy · opencode $ver")
    }

    private fun toolkit() = SelfCheck("toolkit", "جعبه‌ابزار ایجنت (وجود)", "Agent toolkit (presence)", timeoutMs = 10_000) {
        val items = tk.installedItems().map { it.id }
        val zims = tk.installedZims().map { it.id }
        val embeds = tk.installedEmbeds().map { it.id }
        val ms = llm.installedModels()
        val lines = listOf(
            "items: " + items.joinToString(",").ifBlank { "none" },
            "wiki ZIM: " + zims.joinToString(",").ifBlank { "none" },
            "embedding model: " + embeds.joinToString(",").ifBlank { "none" },
            "OCR ${yes("ocr" in items)} · whisper ${yes("stt" in items)} · piper ${yes("tts" in items)} · memory ${yes(tk.memoryReady())}",
            "offline models: " + ms.joinToString(", ") { it.id + if (it.vision) " (vision ${yes(llm.modelInstalledVision(it))})" else "" }.ifBlank { "none" },
        )
        Outcome.pass(lines.joinToString("\n"))
    }

    // ------------------------------------------------------------------------------------------ memory, wiki, ocr, speech

    private fun memory() = SelfCheck("memory", "حافظهٔ مشترک (افزودن/جست‌وجو/حذف)", "Shared memory (add/search/delete)", timeoutMs = 120_000, needs = listOf("linux")) {
        if (!tk.memoryReady()) return@SelfCheck Outcome.skip("armanx-mem is not installed")
        if (tk.refreshMemScript()) note("armanx-mem updated to this version") // 3.5
        // quick: keyword-only (no embedding model start); full: with vectors when an embedding model is there
        val env = if (level == TestLevel.QUICK) "ARMANX_EMBED_DIR=/nonexistent-selftest " else ""
        val token = MEM_TAG + "-" + System.currentTimeMillis()
        cleanup.add("forget the test memory") {
            val out = tk.exec(env + Memory.listCommand(token)).second
            val ids = Memory.items(Memory.jsonOf(out)?.optJSONArray("items")).filter { it.text.contains(MEM_TAG) }.map { it.id }
            if (ids.isNotEmpty()) tk.exec(env + Memory.forgetCommand(ids))
        }
        val add = tk.exec(env + Memory.addCommand("$token: Armanx self-test entry (temporary)", "note", source = "selftest"))
        val id = Memory.jsonOf(add.second)?.optLong("id", -1L) ?: -1L
        if (add.first != 0 || id < 0) return@SelfCheck Outcome.fail("add: exit ${add.first} " + add.second.take(400))
        val found = tk.exec(env + Memory.listCommand(token))
        val items = Memory.items(Memory.jsonOf(found.second)?.optJSONArray("items"))
        val hit = items.any { it.id == id }
        val mode = Memory.jsonOf(found.second)?.optString("mode").orEmpty()
        val del = tk.exec(env + Memory.forgetCommand(listOf(id)))
        val again = Memory.items(Memory.jsonOf(tk.exec(env + Memory.listCommand(token)).second)?.optJSONArray("items")).any { it.id == id }
        when {
            !hit -> Outcome.fail("search did not find the new entry (mode $mode): " + found.second.take(300))
            del.first != 0 || again -> Outcome.fail("forget failed: " + del.second.take(300))
            else -> Outcome.pass("add ✓ search ✓ (${mode.ifBlank { "keyword" }}) delete ✓")
        }
    }

    private fun wiki() = SelfCheck("wiki", "ویکی‌پدیای آفلاین (یک جست‌وجو)", "Offline Wikipedia (one lookup)", level = TestLevel.FULL, timeoutMs = 150_000, needs = listOf("linux")) {
        if (!tk.installed(Toolkit.WIKI)) return@SelfCheck Outcome.skip("armanx-wiki is not installed")
        if (tk.installedZims().isEmpty()) return@SelfCheck Outcome.skip("no Wikipedia ZIM downloaded")
        val q = if (tk.installedZims().any { Toolkit.zimLang(it) == "fa" }) "تهران" else "Tehran"
        val (code, out) = tk.exec(com.ayar.agent.agent.AgentCommands.wikiSearch(q, "all"), cap = 20_000)
        note(out.lines().take(4).joinToString(" | ").take(400))
        if (code == 0 && out.isNotBlank() && !out.contains("no results", ignoreCase = true)) Outcome.pass("search «$q»: ${out.lines().count { it.isNotBlank() }} lines")
        else Outcome.fail("exit $code: " + out.take(500))
    }

    private fun ocr() = SelfCheck("ocr", "OCR روی تصویر کوچک", "OCR on a tiny image", level = TestLevel.FULL, timeoutMs = 180_000, needs = listOf("linux")) {
        if (!tk.installed(Toolkit.OCR)) return@SelfCheck Outcome.skip("armanx-ocr is not installed")
        val dir = ensureTmp(this)
        val bmp = Bitmap.createBitmap(520, 140, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply { drawColor(Color.WHITE); drawText("ARMANX 4527", 20f, 95f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 64f; isFakeBoldText = true }) }
        File(dir, "ocr.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        val (code, out) = tk.exec(com.ayar.agent.agent.AgentCommands.ocr("$GUEST_TMP/ocr.png", "eng"), cap = 10_000)
        note("ocr: " + out.trim().take(200))
        when {
            code != 0 -> Outcome.fail("exit $code: " + out.take(400))
            out.contains("4527") -> Outcome.pass("read «" + out.trim().take(40) + "»")
            else -> Outcome.warn("ran, but read «" + out.trim().take(60) + "» instead of ARMANX 4527")
        }
    }

    private fun tts() = SelfCheck("tts", "متن به گفتار (piper)", "Text to speech (piper)", level = TestLevel.FULL, timeoutMs = 180_000, needs = listOf("linux")) {
        if (!tk.installed(Toolkit.TTS)) return@SelfCheck Outcome.skip("armanx-tts is not installed")
        ensureTmp(this)
        val (code, out) = tk.exec(com.ayar.agent.agent.AgentCommands.tts("سلام، این یک آزمایش است.", "$GUEST_TMP/tts.wav"), cap = 10_000)
        val f = rt.guest("$GUEST_TMP/tts.wav")
        if (code == 0 && f.isFile && f.length() > 2000) Outcome.pass("wav ${f.length() / 1024} KB") else Outcome.fail("exit $code, wav ${f.length()} bytes: " + out.take(400))
    }

    private fun stt() = SelfCheck("stt", "گفتار به متن (whisper)", "Speech to text (whisper)", level = TestLevel.FULL, timeoutMs = 300_000, needs = listOf("linux")) {
        if (!tk.installed(Toolkit.STT)) return@SelfCheck Outcome.skip("armanx-stt is not installed")
        if (!rt.guest("$GUEST_TMP/tts.wav").isFile) return@SelfCheck Outcome.skip("needs the wav from the text-to-speech check")
        val (code, out) = tk.exec(com.ayar.agent.agent.AgentCommands.stt("$GUEST_TMP/tts.wav", "fa"), cap = 10_000)
        note("heard: " + out.trim().take(160))
        when {
            code != 0 -> Outcome.fail("exit $code: " + out.take(400))
            out.isBlank() -> Outcome.warn("ran but returned no text")
            else -> Outcome.pass("heard «" + out.trim().take(60) + "»")
        }
    }

    // ------------------------------------------------------------------------------------------ background

    private fun workManager(ctx: Context) = SelfCheck("workmanager", "زمان‌بندی پس‌زمینه (WorkManager)", "Background scheduling (WorkManager)", timeoutMs = 45_000) {
        val prefs = ctx.getSharedPreferences(SelfTestWorker.PREFS, Context.MODE_PRIVATE)
        val before = prefs.getLong(SelfTestWorker.KEY_WORK, 0)
        val b = OneTimeWorkRequestBuilder<SelfTestWorker>().addTag("selftest")
        if (Build.VERSION.SDK_INT >= 31) b.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        val wm = WorkManager.getInstance(ctx)
        wm.enqueueUniqueWork("selftest-ping", ExistingWorkPolicy.REPLACE, b.build())
        cleanup.add("cancel the test work") { WorkManager.getInstance(ctx).cancelUniqueWork("selftest-ping"); WorkManager.getInstance(ctx).pruneWork() }
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 35_000) {
            if (prefs.getLong(SelfTestWorker.KEY_WORK, 0) > before) return@SelfCheck Outcome.pass("expedited work ran after ${System.currentTimeMillis() - t0} ms")
            delay(300)
        }
        Outcome.fail("the work did not run within 35 s (battery saver / restricted background?)")
    }

    private fun exactAlarm(ctx: Context) = SelfCheck("alarm", "آلارم دقیق (تنظیم، اجرا، لغو)", "Exact alarm (set, fire, cancel)", timeoutMs = 30_000) {
        if (!com.ayar.agent.auto.AutoScheduler.canExact(ctx)) return@SelfCheck Outcome.warn("exact alarms are not allowed (Settings › Apps › Armanx › Alarms & reminders)")
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return@SelfCheck Outcome.fail("no AlarmManager")
        val prefs = ctx.getSharedPreferences(SelfTestWorker.PREFS, Context.MODE_PRIVATE)
        val before = prefs.getLong(SelfTestWorker.KEY_ALARM, 0)
        fun pi(code: Int, flags: Int) = PendingIntent.getBroadcast(ctx, code, Intent(ctx, SelfTestAlarmReceiver::class.java).setAction("com.ayar.agent.SELFTEST_ALARM.$code"),
            flags or PendingIntent.FLAG_IMMUTABLE)
        cleanup.add("cancel the test alarms") { for (c in listOf(77301, 77302)) pi(c, PendingIntent.FLAG_NO_CREATE)?.let { am.cancel(it); it.cancel() } }
        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 3000, pi(77301, PendingIntent.FLAG_UPDATE_CURRENT))
        // a second one far ahead: set, then cancel
        val far = pi(77302, PendingIntent.FLAG_UPDATE_CURRENT)
        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 600_000, far)
        val existed = pi(77302, PendingIntent.FLAG_NO_CREATE) != null
        am.cancel(far); far.cancel()
        val gone = pi(77302, PendingIntent.FLAG_NO_CREATE) == null
        val t0 = System.currentTimeMillis()
        var fired = false
        while (System.currentTimeMillis() - t0 < 20_000 && !fired) { fired = prefs.getLong(SelfTestWorker.KEY_ALARM, 0) > before; if (!fired) delay(250) }
        val d = "set ${yes(existed)} · cancel ${yes(gone)} · fired ${yes(fired)}" + if (fired) " (${System.currentTimeMillis() - t0 + 0} ms wait)" else ""
        if (fired && existed && gone) Outcome.pass(d) else if (existed && gone) Outcome.warn("$d — the 3 s alarm did not fire within 20 s") else Outcome.fail(d)
    }

    // ------------------------------------------------------------------------------------------ phone abilities

    private fun phone(ctx: Context) = SelfCheck("phone", "توانایی‌های گوشی (فقط روشن‌ها)", "Phone abilities (enabled only)", timeoutMs = 60_000) {
        val on = PhoneSettings(ctx).enabled
        if (on.isEmpty()) return@SelfCheck Outcome.skip("no ability is on")
        val ex = PhoneExec(ctx)
        val lines = ArrayList<String>()
        var bad = 0
        suspend fun call(tool: String, args: JSONObject = JSONObject(), show: Boolean = true): ToolResult {
            val r = runCatching { ex.run(ToolCall("st-$tool", tool, args)) }.getOrElse { ToolResult(false, "Error: " + it.javaClass.simpleName + ": " + it.message) }
            if (!r.ok) bad++
            lines += "${yes(r.ok)} $tool: " + if (r.ok && !show) "ok (${r.output.length} chars, hidden)" else r.output.replace('\n', ' ').take(160)
            return r
        }
        if (Ability.DEVICE in on) call(PhoneTools.DEVICE_STATUS)
        if (Ability.NOTIFY in on) call(PhoneTools.NOTIFY, JSONObject().put("title", "آرمانکس · خودآزمایی").put("text", "اعلان آزمایشی خودآزمایی — می‌توانید پاکش کنید."))
        if (Ability.APPS in on) {
            val cm = ctx.getSystemService(ClipboardManager::class.java)
            val old = withContext(Dispatchers.Main) { runCatching { cm?.primaryClip }.getOrNull() }
            cleanup.add("restore the clipboard") { withContext(Dispatchers.Main) { runCatching { if (old != null) cm?.setPrimaryClip(old) else if (Build.VERSION.SDK_INT >= 28) cm?.clearPrimaryClip() else Unit } } }
            call(PhoneTools.CLIP_WRITE, JSONObject().put("text", "armanx-selftest"))
            val now = withContext(Dispatchers.Main) { runCatching { cm?.primaryClip?.getItemAt(0)?.text?.toString() }.getOrNull() }
            lines += "${yes(now == "armanx-selftest")} clipboard read back"
        }
        if (Ability.MEDIA in on) {
            val r = call(PhoneTools.MEDIA_SEARCH, JSONObject().put("kind", "any").put("limit", 100), show = false)
            if (r.ok) lines[lines.size - 1] = "✓ media_search: ${r.output.lines().count { it.startsWith("- ") || it.contains("/") }} files (names hidden)"
        }
        val ticked = options.sensitive
        fun sensitive(a: Ability) = a in on && a.key in ticked
        if (sensitive(Ability.LOCATION)) call(PhoneTools.LOCATION, show = false)
        if (sensitive(Ability.CONTACTS)) call(PhoneTools.FIND_CONTACT, JSONObject().put("name", "a"), show = false)
        if (sensitive(Ability.CALENDAR)) call(PhoneTools.CAL_LIST, show = false)
        if (sensitive(Ability.NOTIF_READ)) call(PhoneTools.READ_NOTIFS, JSONObject().put("limit", 3), show = false)
        if (sensitive(Ability.COMMS)) {
            // never opens anything: only whether Messages / Phone can take the prefilled intent
            val pm = ctx.packageManager
            val sms = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")).resolveActivity(pm) != null
            val dial = Intent(Intent.ACTION_DIAL, Uri.parse("tel:")).resolveActivity(pm) != null
            lines += "${yes(sms)} Messages app found · ${yes(dial)} Phone app found (nothing was opened)"
            if (!sms || !dial) bad++
        }
        if (sensitive(Ability.SCREEN)) lines += "${yes(com.ayar.agent.phone.ScreenControlService.instance != null)} screen-control service connected (no action taken)"
        val skipped = on.filter { it in setOf(Ability.LOCATION, Ability.CONTACTS, Ability.CALENDAR, Ability.NOTIF_READ, Ability.COMMS, Ability.SCREEN) && it.key !in ticked }
        if (skipped.isNotEmpty()) lines += "⏭ sensitive, not ticked: " + skipped.joinToString(",") { it.key }
        val other = on.filter { it in setOf(Ability.ALARMS, Ability.SPEAK) }
        if (other.isNotEmpty()) lines += "⏭ not run (would ring/speak): " + other.joinToString(",") { it.key }
        if (bad == 0) Outcome.pass(lines.joinToString("\n")) else Outcome.warn(lines.joinToString("\n"))
    }

    // ------------------------------------------------------------------------------------------ UI

    private fun chatStress() = SelfCheck("ui.chat", "آزمون فشار گفتگو (۱۰ ثانیه)", "Chat stress test (10 s)", timeoutMs = 30_000, ui = true) {
        val h = SelfTestRun.host ?: return@SelfCheck Outcome.skip("the self-test screen is not open")
        h.chatStress(10_000) { note(it) }
    }

    private fun theme() = SelfCheck("ui.theme", "نمایش روشن و تیره", "Light and dark rendering", timeoutMs = 15_000, ui = true) {
        val h = SelfTestRun.host ?: return@SelfCheck Outcome.skip("the self-test screen is not open")
        h.themeCheck { note(it) }
    }

    private fun home() = SelfCheck("ui.home", "ظاهر تازه (صفحهٔ اصلی)", "New look (home screen)", timeoutMs = 15_000, ui = true) {
        val h = SelfTestRun.host ?: return@SelfCheck Outcome.skip("the self-test screen is not open")
        h.homeCheck { note(it) }
    }

    // ------------------------------------------------------------------------------------------ offline model (full)

    @Volatile private var ramBefore = 0L
    @Volatile private var ramLoaded = 0L

    private fun http(readSec: Long) = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).connectTimeout(5, TimeUnit.SECONDS).readTimeout(readSec, TimeUnit.SECONDS).build()

    private suspend fun chat(body: JSONObject, readSec: Long = 240): JSONObject = withContext(Dispatchers.IO) {
        val s = App.hub.settings
        val req = Request.Builder().url(LocalLlm.baseUrl(s.offlinePort) + "/chat/completions").header("Authorization", "Bearer " + s.ensureOfflineApiKey())
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        http(readSec).newCall(req).execute().use { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}: " + t.take(300))
            JSONObject(t)
        }
    }

    private fun com.ayar.agent.data.Settings.ensureOfflineApiKey() = ensureOfflineApiKey()

    private fun base(m: com.ayar.agent.runtime.LocalModel, messages: JSONArray, maxTokens: Int): JSONObject {
        val b = JSONObject().put("model", m.id).put("messages", messages).put("stream", false).put("max_tokens", maxTokens)
            .put("temperature", 0).put("cache_prompt", false)
        if (m.thinking) b.put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
        return b
    }

    private fun current() = llm.runningModel ?: llm.selected()

    private fun llmLoad(ctx: Context) = SelfCheck("llm.load", "بارگذاری مدل آفلاین (llama-server)", "Load the offline model (llama-server)", level = TestLevel.FULL, timeoutMs = 300_000, needs = listOf("linux")) {
        if (!llm.supported) return@SelfCheck Outcome.skip("the offline model needs arm64")
        if (!llm.anyReady()) return@SelfCheck Outcome.skip("no offline model (or engine) installed")
        if (com.ayar.agent.agent.AgentRunner.active || com.ayar.agent.goals.GoalRunner.active) return@SelfCheck Outcome.skip("an agent run or goal is using the model")
        val m = llm.selected().takeIf { llm.modelInstalled(it) && llm.engineDirFor(it) != null } ?: llm.installedModels().first { llm.engineDirFor(it) != null }
        if (llm.isRunning) { llm.stop(); delay(2500) }
        ramBefore = availRam(ctx)
        cleanup.add("stop llama-server") { App.server.llm.stop() }
        val t0 = System.currentTimeMillis()
        val ok = llm.start(m)
        val ms = System.currentTimeMillis() - t0
        ramLoaded = availRam(ctx)
        App.server.llm.log.snapshot().takeLast(6).forEach { note(it.take(300)) }
        if (!ok) return@SelfCheck Outcome.fail("start failed after ${ms / 1000} s: ${llm.startError ?: "?"}")
        Outcome.pass("${m.id} loaded in ${ms / 1000} s · ctx ${llm.ctx()} · threads ${llm.threads()} · RAM free ${mb(ramBefore)} → ${mb(ramLoaded)}")
    }

    private fun llmSpeed() = SelfCheck("llm.speed", "سرعت تولید (توکن بر ثانیه)", "Generation speed (tokens/s)", level = TestLevel.FULL, timeoutMs = 240_000, needs = listOf("llm.load")) {
        val m = current()
        val msgs = JSONArray().put(JSONObject().put("role", "user").put("content", "Count from 1 to 30, numbers only, separated by spaces."))
        val t0 = System.currentTimeMillis()
        val o = chat(base(m, msgs, 96))
        val ms = System.currentTimeMillis() - t0
        val t = o.optJSONObject("timings")
        val gen = t?.optDouble("predicted_per_second", 0.0) ?: 0.0
        val pp = t?.optDouble("prompt_per_second", 0.0) ?: 0.0
        val n = o.optJSONObject("usage")?.optInt("completion_tokens") ?: 0
        val text = o.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty()
        note("answer: " + ToolCallParser.stripThink(text).take(120))
        val d = String.format(java.util.Locale.US, "%.1f tok/s generation · %.1f tok/s prompt · %d tokens in %.1f s", gen, pp, n, ms / 1000.0)
        when { n == 0 -> Outcome.fail("no tokens: " + o.toString().take(300)); gen in 0.01..2.0 -> Outcome.warn("$d (slow)"); else -> Outcome.pass(d) }
    }

    private val TIME_TOOL = ToolSpec("get_time", "Get the current time in a time zone.", listOf(ToolParam("zone", "string", "IANA time zone, e.g. Asia/Tehran")))

    private fun llmTools() = SelfCheck("llm.tools", "فراخوانی ابزار (JSON رفت و برگشت)", "Tool call JSON round trip", level = TestLevel.FULL, timeoutMs = 300_000, needs = listOf("llm.load")) {
        val m = current()
        val msgs = JSONArray()
            .put(JSONObject().put("role", "system").put("content", "You can call tools. Use get_time when asked for the time."))
            .put(JSONObject().put("role", "user").put("content", "What time is it in Tehran? Use the tool."))
        val b1 = base(m, msgs, 256).put("tools", AgentTools.json(listOf(TIME_TOOL))).put("tool_choice", "auto")
        val r1 = ToolCallParser.parseResponse(chat(b1).toString(), setOf("get_time"))
        val c = r1.calls.firstOrNull() ?: return@SelfCheck Outcome.fail("no tool call; answer: " + r1.content.take(300))
        note("call: ${c.name} ${c.args}")
        if (c.name != "get_time") return@SelfCheck Outcome.fail("called ${c.name}")
        val zone = c.str("zone")
        val tc = JSONArray().put(JSONObject().put("id", c.id).put("type", "function").put("function", JSONObject().put("name", c.name).put("arguments", c.args.toString())))
        msgs.put(JSONObject().put("role", "assistant").put("content", "").put("tool_calls", tc))
        msgs.put(JSONObject().put("role", "tool").put("tool_call_id", c.id).put("name", c.name).put("content", "14:05"))
        val r2 = ToolCallParser.parseResponse(chat(base(m, msgs, 200).put("tools", AgentTools.json(listOf(TIME_TOOL)))).toString(), setOf("get_time"))
        note("answer: " + r2.content.take(160))
        when {
            r2.content.contains("14:05") || r2.content.contains("۱۴:۰۵") || r2.content.contains("14") || r2.content.contains("۱۴") -> Outcome.pass("get_time{zone=$zone} → result → answer uses it")
            r2.calls.isNotEmpty() -> Outcome.warn("tool call ✓, but after the result it called ${r2.calls.first().name} again")
            else -> Outcome.warn("tool call ✓ (zone=$zone), answer did not use the result: " + r2.content.take(160))
        }
    }

    private fun llmVision() = SelfCheck("llm.vision", "تصویر (mmproj)", "Vision (mmproj)", level = TestLevel.FULL, timeoutMs = 300_000, needs = listOf("llm.load")) {
        val m = current()
        if (!m.vision) return@SelfCheck Outcome.skip("${m.id} has no vision part")
        if (!llm.modelInstalledVision(m)) return@SelfCheck Outcome.skip("mmproj file of ${m.id} not downloaded")
        val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(Color.rgb(220, 20, 20))
        val png = java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray(); bmp.recycle()
        val url = "data:image/png;base64," + android.util.Base64.encodeToString(png, android.util.Base64.NO_WRAP)
        val content = JSONArray().put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", url)))
            .put(JSONObject().put("type", "text").put("text", "What colour fills this image? Answer with one English word."))
        val o = chat(base(m, JSONArray().put(JSONObject().put("role", "user").put("content", content)), 32))
        val text = ToolCallParser.stripThink(o.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty())
        if (text.contains("red", ignoreCase = true) || text.contains("قرمز")) Outcome.pass("red square → «${text.take(30)}»") else Outcome.warn("answered «${text.take(60)}» for a red square")
    }

    /** The agent loop end to end: «خودکار», but every path must stay inside the self-test folder. */
    private fun agentRun() = SelfCheck("agent", "اجرای کامل ایجنت (کار بی‌خطر)", "Agent loop end to end (harmless task)", level = TestLevel.FULL, timeoutMs = 600_000,
        needs = listOf("llm.load", "files")) {
        val m = current()
        val s = App.hub.settings
        val ex = AgentExec(rt, tk, s)
        val dir = ensureDir(this)
        File(dir, "a.txt").writeText("alpha\n"); File(dir, "b.txt").writeText("beta\n")
        val allowed = listOf(AgentTools.LIST, AgentTools.READ, AgentTools.WRITE)
        val tools = AgentTools.ALL.filter { it.name in allowed }
        val inside: (String) -> Boolean = { p -> AgentPaths.under(AgentPaths.resolve(p, GUEST_DIR), GUEST_DIR) }
        val confined = object : AgentToolRunner {
            override suspend fun run(call: ToolCall): ToolResult {
                val p = call.str("path")
                if (p.isBlank() || !inside(p)) return ToolResult(false, "Refused by the self-test: only $GUEST_DIR is allowed.")
                return ex.run(call.copy(args = JSONObject(call.args.toString()).put("path", AgentPaths.resolve(p, GUEST_DIR))))
            }
            override fun inWorkspace(path: String) = inside(path)
            override fun exists(path: String) = ex.exists(AgentPaths.resolve(path, GUEST_DIR))
        }
        val cfg = AgentConfig(maxSteps = 6, stepTimeoutMs = 180_000, toolTimeoutMs = 60_000, ctx = llm.ctx(), level = ApprovalLevel.AUTO)
        val model = LlamaAgentModel(http(200), LocalLlm.baseUrl(s.offlinePort), s.ensureOfflineApiKey(), m, cfg.maxTokens, false)
        val system = AgentPrompt.system(tools, GUEST_DIR, cfg.maxSteps, null, "", true)
        val task = "List the folder $GUEST_DIR, then write the file $GUEST_DIR/result.txt containing the number of .txt files you saw (just the number). Then answer in one short Persian sentence."
        val loop = AgentLoop(model, confined, AgentApprover { _, _, _ -> Decision(true) }, tools, cfg, log = { note(it.take(200)) })
        val res = loop.run(system, emptyList(), task)
        val out = File(dir, "result.txt")
        val got = if (out.isFile) out.readText().trim() else null
        val d = "${res.reason} in ${res.steps.size} steps · result.txt=" + (got ?: "missing") + " · answer: " + res.answer.take(120)
        when {
            res.reason == StopReason.DONE && got != null && got.filter { it.isDigit() || it in '۰'..'۹' }.isNotEmpty() -> Outcome.pass(d)
            got != null -> Outcome.warn(d)
            else -> Outcome.fail(d)
        }
    }

    /** A hidden goal: saved, scheduled through WorkManager, one session with a checkpoint, then deleted. */
    private fun goalRun(ctx: Context) = SelfCheck("goal", "هدف آزمایشی پنهان (یک جلسه)", "Hidden test goal (one session)", level = TestLevel.FULL, timeoutMs = 600_000,
        needs = listOf("llm.load")) {
        val id = GOAL_PREFIX + System.currentTimeMillis()
        val file = "selftest-goal-$id.txt"
        cleanup.add("delete the test goal") { GoalEngine.delete(ctx, id) }
        cleanup.add("delete the goal's file") { rt.guest(AgentPaths.WORKSPACE + "/" + file).delete() }
        val g = Goal(id, "خودآزمایی (پنهان)", "Write the word OK into the file $file in your workspace, check it, then finish with a checkpoint (status done).",
            model = GoalModel(false, current().id), approval = ApprovalLevel.SENSITIVE, budget = GoalBudget(4, 1, 5))
        GoalEngine.saveGoal(ctx, g)
        val st = GoalEngine.store(ctx)
        val work = runCatching { WorkManager.getInstance(ctx).getWorkInfosForUniqueWork("goal-$id").get(5, TimeUnit.SECONDS).map { it.state.name } }.getOrDefault(emptyList())
        note("WorkManager: " + work.joinToString().ifBlank { "(started directly)" })
        val t0 = System.currentTimeMillis()
        var last: Goal? = null
        while (System.currentTimeMillis() - t0 < 540_000) {
            delay(1500)
            last = st.get(id)
            val l = last ?: break
            if (l.state == GoalState.DONE || l.state == GoalState.FAILED || (l.state == GoalState.PAUSED) || (l.sessions >= 1 && l.state == GoalState.PENDING && !com.ayar.agent.goals.GoalRunner.isLive(id))) break
        }
        val l = last ?: return@SelfCheck Outcome.fail("the goal disappeared")
        val results = st.results(id)
        // 3.5: a one-session goal ends its cycle at once (sessions back to 0, working checkpoint cleared): read the last cycle
        val ck = com.ayar.agent.goals.GoalTally.checkpoint(st.checkpoint(id), st.lastCheckpoint(id))
        val sessions = com.ayar.agent.goals.GoalTally.sessions(l, results)
        val wrote = rt.guest(AgentPaths.WORKSPACE + "/" + file).let { it.isFile && it.readText().contains("OK") }
        val d = "state ${l.state.key} · sessions $sessions · checkpoint ${yes(ck != null)}${ck?.let { " (" + it.status.name.lowercase() + ")" } ?: ""} · results ${results.size} · file ${yes(wrote)} · ${(System.currentTimeMillis() - t0) / 1000} s · note ${l.note.substringBefore(':').ifBlank { "-" }}"
        when {
            l.state == GoalState.PENDING && sessions == 0 -> Outcome.fail("never started: $d")
            (ck != null || results.isNotEmpty()) && wrote -> Outcome.pass(d)
            ck != null || results.isNotEmpty() -> Outcome.warn(d)
            else -> Outcome.fail(d)
        }
    }

    private fun llmUnload(ctx: Context) = SelfCheck("llm.unload", "بستن مدل و آزاد شدن RAM", "Model shutdown, RAM freed", level = TestLevel.FULL, timeoutMs = 60_000, needs = listOf("llm.load")) {
        // 3.5: judge the llama-server process itself (PID gone, its RSS given back), not the phone's free RAM, which
        // other apps and the page cache move by gigabytes in either direction while the full test runs.
        val proc = java.io.File("/proc")
        val before = llm.serverProcesses()
        val rssBefore = before.sumOf { it.rssKb }
        val ramStart = availRam(ctx)
        val wasRunning = llm.status != ServerStatus.STOPPED
        val t0 = System.currentTimeMillis()
        llm.stop()
        while (llm.status != ServerStatus.STOPPED && System.currentTimeMillis() - t0 < 25_000) delay(300)
        // settle: let the kernel reap the processes and hand the pages back
        val pids = before.map { it.pid }
        while (ProcScan.survivors(proc, pids).isNotEmpty() && System.currentTimeMillis() - t0 < 35_000) delay(250)
        delay(1500)
        val left = ProcScan.survivors(proc, pids) + llm.serverProcesses().map { it.pid }.filter { it !in pids }
        val ramEnd = availRam(ctx)
        note("pids before: " + (if (pids.isEmpty()) "none" else before.joinToString { "${it.pid} (${ProcScan.mb(it.rssKb)} MB)" }))
        note("RAM free (info only): ${mb(ramStart)} → ${mb(ramEnd)} · at load ${mb(ramLoaded)} · before load ${mb(ramBefore)}")
        val secs = (System.currentTimeMillis() - t0) / 1000
        val d = when {
            !wasRunning && pids.isEmpty() -> "already stopped (the goal frees the model after its session) · no llama-server process left ${yes(left.isEmpty())}"
            else -> "stopped ${yes(llm.status == ServerStatus.STOPPED)} in $secs s · llama-server pid ${pids.joinToString().ifBlank { "-" }} exited ${yes(left.isEmpty())} · process RSS released ≈ ${ProcScan.mb(rssBefore)} MB"
        }
        when {
            llm.status != ServerStatus.STOPPED -> Outcome.fail(d)
            left.isNotEmpty() -> Outcome.warn("$d · still alive: pid ${left.joinToString()} (${left.sumOf { ProcScan.mb(ProcScan.rssKb(proc, it)) }} MB)")
            else -> Outcome.pass(d)
        }
    }
}
