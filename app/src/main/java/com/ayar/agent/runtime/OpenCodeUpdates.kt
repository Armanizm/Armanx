package com.ayar.agent.runtime

import android.content.Context
import android.widget.Toast
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.data.ServerMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 4.1: keeping the built-in OpenCode current without a screen.
 *  - An install still on OpenCode 1.x moves to 2.x at the first app start (1.x lost its free models, every chat
 *    answered «Free usage exceeded»). Uses the same path as the Linux screen's «به‌روزرسانی OpenCode».
 *  - Otherwise a quiet weekly check: a newer version is installed by itself only while the agent is idle (no chat
 *    answering, no build running); when busy it tries again at the next start.
 * The decisions are pure ([needsMajorUpgrade], [weeklyDue], [idle]) and unit-tested.
 */
object OpenCodeUpdates {
    const val WEEK_MS = 7L * 24 * 60 * 60 * 1000

    /** True for an installed OpenCode older than 2 (unknown version = an old install that never wrote VERSION). */
    fun needsMajorUpgrade(installed: String?): Boolean {
        val major = installed?.trim()?.removePrefix("v")?.substringBefore('.')?.toIntOrNull() ?: return true
        return major < 2
    }

    fun weeklyDue(lastCheck: Long, now: Long): Boolean = lastCheck <= 0L || now - lastCheck >= WEEK_MS || now < lastCheck

    fun idle(busySessions: Int, toolchainRunning: Boolean, installing: Boolean): Boolean =
        busySessions == 0 && !toolchainRunning && !installing

    @Volatile private var checking = false

    /** Called at app entry (main chat start). Never blocks; never asks. */
    fun maybeRun(ctx: Context) {
        val hub = App.hub
        val s = hub.settings
        if (s.mode != ServerMode.BUILTIN || checking) return
        val server = App.server
        if (!runCatching { server.runtime.isInstalled }.getOrDefault(false) || server.installing) return
        val installed = runCatching { server.runtime.installedOpenCodeVersion() }.getOrNull()
        if (needsMajorUpgrade(installed)) {
            if (!idle(hub.busySessions.size, server.toolchain.running, server.installing)) return
            Toast.makeText(ctx, R.string.oc_upgrading_v2, Toast.LENGTH_LONG).show()
            s.lastOpenCodeCheck = System.currentTimeMillis()
            server.beginInstall(update = true) // restarts the server by itself when it was running
            return
        }
        if (!s.openCodeAutoUpdate) return
        val now = System.currentTimeMillis()
        if (!weeklyDue(s.lastOpenCodeCheck, now)) return
        checking = true
        hub.scope.launch {
            try {
                val abi = server.runtime.abi ?: return@launch
                val rel = withContext(Dispatchers.IO) { server.installer.latestRelease(abi) } ?: return@launch // offline: next start
                s.lastOpenCodeCheck = now
                if (!NpmMeta.newer(rel.version, installed)) return@launch
                if (idle(hub.busySessions.size, server.toolchain.running, server.installing)) {
                    Toast.makeText(ctx.applicationContext, ctx.getString(R.string.oc_updating_to, rel.version), Toast.LENGTH_LONG).show()
                    server.beginInstall(update = true)
                } else s.lastOpenCodeCheck = 0L // busy now: try again at the next start
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // background check only (offline / registry down is normal): keep a breadcrumb, retry at the next start
                com.ayar.agent.crash.CrashReporter.event("opencode update check failed: " + e.javaClass.simpleName)
            } finally {
                checking = false
            }
        }
    }
}
