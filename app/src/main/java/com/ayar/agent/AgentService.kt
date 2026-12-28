package com.ayar.agent

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.ayar.agent.api.PermissionDecision
import com.ayar.agent.api.PermissionReq
import com.ayar.agent.auto.AutomationRunner

/**
 * Foreground service that keeps the process alive while (a) the agent is working, (b) the built-in OpenCode server
 * runs, or (c) an automation runs. 2.0: type `specialUse` (declared with a PROPERTY_SPECIAL_USE_FGS_SUBTYPE), because
 * Android 15 caps `dataSync` services at 6 h/day and forbids starting them from BOOT_COMPLETED.
 */
class AgentService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onDestroy() {
        instance = null
        // 3.0.1: the service ending while an agent run is still going = the run is now only alive while the app is visible
        val agent = com.ayar.agent.agent.AgentRunner.active
        com.ayar.agent.crash.CrashReporter.serviceEvent("AgentService destroyed" + if (agent) " while the offline agent was running" else "", abnormal = agent)
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always enter the foreground first: a service started with startForegroundService() that stops before
        // calling startForeground() crashes the app.
        try {
            ServiceCompat.startForeground(this, Notifier.ID_RUN, Notifier.service(this), fgsType())
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException etc.: work still continues while the app is visible
            com.ayar.agent.crash.CrashReporter.serviceEvent("startForeground failed: ${e.javaClass.simpleName}: ${e.message}", abnormal = true)
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP_SERVER -> App.server.stop()
            ACTION_STOP_AGENT -> com.ayar.agent.agent.AgentRunner.stop() // 3.0
            ACTION_PAUSE_GOAL -> com.ayar.agent.goals.GoalRunner.stopLive(com.ayar.agent.goals.EndKind.PAUSED)
            ACTION_RUN_GOAL -> intent.getStringExtra(com.ayar.agent.goals.GoalEngine.EXTRA_GOAL)?.let { com.ayar.agent.goals.GoalRunner.launch(applicationContext, it) } // 3.2
            ACTION_RUN_TASK -> intent.getStringExtra(EXTRA_TASK)?.let { AutomationRunner.launch(applicationContext, it, intent.getBooleanExtra(EXTRA_MANUAL, false)) }
        }
        update()
        return START_NOT_STICKY
    }

    /** Re-evaluates: refresh the notification, take/release the wake lock, or stop when nothing needs us. */
    fun update() {
        if (!needed()) {
            releaseWakeLock()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        try {
            androidx.core.app.NotificationManagerCompat.from(this).notify(Notifier.ID_RUN, Notifier.service(this))
        } catch (_: SecurityException) {
            // notification permission was revoked: the service keeps working, only its notification is missing
        }
        // 3.0: an agent run always holds a partial wake lock (long tasks continue with the screen off)
        if (com.ayar.agent.agent.AgentRunner.active || com.ayar.agent.goals.GoalRunner.active || (App.server.shouldKeepService && App.hub.settings.wakeLock)) acquireWakeLock() else releaseWakeLock()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        wakeLock = runCatching {
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ayar:server").apply {
                setReferenceCounted(false)
                acquire(12 * 60 * 60 * 1000L) // re-acquired on every update; never held forever by a bug
            }
        }.getOrNull()
    }

    private fun releaseWakeLock() {
        // 3.0.1: a lock that timed out between isHeld and release() threw "WakeLock under-locked" on some ROMs
        wakeLock?.let { runCatching { if (it.isHeld) it.release() } }
        wakeLock = null
    }

    override fun onTimeout(startId: Int) {
        com.ayar.agent.crash.CrashReporter.serviceEvent("onTimeout (system time limit for the foreground service)", abnormal = true)
        stopSelf()
    }

    /** 3.0.1: Android 15 calls this variant (with the service type) when a time-limited type runs out. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        com.ayar.agent.crash.CrashReporter.serviceEvent("onTimeout type $fgsType", abnormal = true)
        stopSelf()
    }

    companion object {
        const val ACTION_STOP_SERVER = "com.ayar.agent.STOP_SERVER"
        const val ACTION_RUN_TASK = "com.ayar.agent.RUN_TASK"
        const val ACTION_STOP_AGENT = "com.ayar.agent.STOP_AGENT"
        const val ACTION_RUN_GOAL = "com.ayar.agent.RUN_GOAL" // 3.2
        const val ACTION_PAUSE_GOAL = "com.ayar.agent.PAUSE_GOAL"
        const val EXTRA_TASK = "task"
        const val EXTRA_MANUAL = "manual"

        @Volatile private var instance: AgentService? = null

        private fun fgsType(): Int = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0

        fun needed(): Boolean =
            App.hub.busySessions.isNotEmpty() || App.server.shouldKeepService || AutomationRunner.active ||
                com.ayar.agent.agent.AgentRunner.active || // 3.0
                com.ayar.agent.goals.GoalRunner.active || // 3.2 (online goal sessions; offline ones are AgentRunner runs)
                com.ayar.agent.term.TermManager.liveCount() > 0 || // 2.4: open terminal tabs
                com.ayar.agent.selftest.SelfTestRun.holdService // 3.4: «خودآزمایی»

        /** 3.4: the service is up (self-test «سرویس پیش‌زمینه»). */
        val isUp: Boolean get() = instance != null

        /** Starts, updates or stops the service to match what is running. Safe to call from anywhere. */
        fun refresh(ctx: Context) {
            val app = ctx.applicationContext
            main.post {
                val running = instance
                if (running != null) running.update()
                else if (needed()) start(app, null)
            }
        }

        private val main = android.os.Handler(android.os.Looper.getMainLooper())

        fun start(ctx: Context, intent: Intent?): Boolean = try {
            ContextCompat.startForegroundService(ctx, intent ?: Intent(ctx, AgentService::class.java))
            true
        } catch (e: Exception) {
            // background start not allowed right now
            if (com.ayar.agent.agent.AgentRunner.active) com.ayar.agent.crash.CrashReporter.event("service start refused while the agent runs: ${e.javaClass.simpleName}")
            false
        }

        fun runTask(ctx: Context, taskId: String, manual: Boolean): Boolean =
            start(ctx, Intent(ctx, AgentService::class.java).setAction(ACTION_RUN_TASK).putExtra(EXTRA_TASK, taskId).putExtra(EXTRA_MANUAL, manual))

        // 1.x callers
        fun update(ctx: Context) = refresh(ctx)
        fun stop(ctx: Context) = refresh(ctx)
    }
}

/** Handles Approve once / Always / Deny buttons on the permission notification. */
class PermissionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val decision = PermissionDecision.entries.firstOrNull { it.wire == intent.getStringExtra(EXTRA_DECISION) } ?: return
        val hub = App.hub
        // after a process restart the hub may not know the request yet; id + session is all a reply needs
        val req = hub.pendingPermissions[id]
            ?: PermissionReq(id, intent.getStringExtra(EXTRA_SESSION) ?: return, "", emptyList(), null)
        val pending = goAsync()
        hub.reply(req, decision) { }
        Notifier.cancelPermission(context, id)
        intent.getIntExtra(EXTRA_CANCEL, 0).takeIf { it != 0 }?.let { androidx.core.app.NotificationManagerCompat.from(context).cancel(it) }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ pending.finish() }, 3000)
    }

    companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_DECISION = "decision"
        const val EXTRA_SESSION = "session"
        const val EXTRA_CANCEL = "cancel"
    }
}
