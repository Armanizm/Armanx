package com.ayar.agent.auto

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.ayar.agent.AgentService
import java.time.ZoneId
import java.util.UUID

/** Tasks and their run history, in private preferences (JSON). */
class AutoStore(context: Context) {
    private val prefs = context.getSharedPreferences("ayar_auto", Context.MODE_PRIVATE)

    @Synchronized fun tasks(): List<AutoTask> = AutoCodec.decodeTasks(prefs.getString("tasks", null))
    @Synchronized fun task(id: String): AutoTask? = tasks().firstOrNull { it.id == id }

    @Synchronized fun save(t: AutoTask) {
        val list = tasks().filterNot { it.id == t.id } + t
        prefs.edit().putString("tasks", AutoCodec.encodeTasks(list.sortedBy { it.createdAt })).apply()
    }

    @Synchronized fun delete(id: String) {
        prefs.edit()
            .putString("tasks", AutoCodec.encodeTasks(tasks().filterNot { it.id == id }))
            .putString("history", AutoCodec.encodeHistory(history().filterNot { it.taskId == id }))
            .apply()
    }

    @Synchronized fun history(): List<RunRecord> = AutoCodec.decodeHistory(prefs.getString("history", null))
    fun history(taskId: String): List<RunRecord> = history().filter { it.taskId == taskId }

    @Synchronized fun addRun(r: RunRecord) {
        prefs.edit().putString("history", AutoCodec.encodeHistory(AutoCodec.addRun(history(), r))).apply()
    }

    /** Next planned run per task (for the list screen). */
    @Synchronized fun setNext(id: String, at: Long?) {
        prefs.edit().apply { if (at == null) remove("next_$id") else putLong("next_$id", at) }.apply()
    }
    fun next(id: String): Long? = prefs.getLong("next_$id", -1).takeIf { it > 0 }

    companion object {
        fun newId(): String = UUID.randomUUID().toString().take(12)
    }
}

/**
 * AlarmManager scheduling. Exact alarms when allowed (USE_EXACT_ALARM on 13+, SCHEDULE_EXACT_ALARM on 12),
 * otherwise inexact `setAndAllowWhileIdle` (may run a few minutes late in doze). An exact alarm also lets the app
 * start its foreground service from the background (Android 12+ exemption), which the run needs.
 */
object AutoScheduler {
    fun canExact(ctx: Context): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return false
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }

    private fun pending(ctx: Context, id: String, flags: Int = PendingIntent.FLAG_UPDATE_CURRENT): PendingIntent? =
        PendingIntent.getBroadcast(
            ctx, id.hashCode(),
            Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_FIRE).putExtra(AgentService.EXTRA_TASK, id),
            flags or PendingIntent.FLAG_IMMUTABLE,
        )

    fun schedule(ctx: Context, t: AutoTask, now: Long = System.currentTimeMillis()) {
        val store = AutoStore(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = pending(ctx, t.id) ?: return
        am.cancel(pi)
        val at = if (t.enabled) t.schedule.next(now, ZoneId.systemDefault()) else null
        store.setNext(t.id, at)
        JobInbox.mirror(ctx) // 4.6: jobs.json for the MCP schedule_list tool
        if (at == null) return
        try {
            if (canExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun cancel(ctx: Context, id: String) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        pending(ctx, id)?.let { am.cancel(it) }
        AutoStore(ctx).setNext(id, null)
        JobInbox.mirror(ctx)
    }

    fun rescheduleAll(ctx: Context) {
        AutoStore(ctx).tasks().forEach { schedule(ctx, it) }
    }

    const val ACTION_FIRE = "com.ayar.agent.AUTO_FIRE"
}

/** An alarm fired: plan the next one first, then run the task in the foreground service. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(AgentService.EXTRA_TASK) ?: return
        val store = AutoStore(context)
        val task = store.task(id) ?: return
        if (task.schedule is Schedule.Once) store.save(task.copy(enabled = false))
        AutoScheduler.schedule(context, store.task(id) ?: task, System.currentTimeMillis() + 1000)
        if (!task.enabled) return
        if (!AgentService.runTask(context, id, manual = false)) {
            // background start refused (no exact-alarm exemption): record it so the user sees why
            store.addRun(RunRecord(id, System.currentTimeMillis(), 0, RunStatus.SKIPPED, null, "background-start-blocked"))
        }
    }
}

/** Alarms do not survive a reboot / app update: plan them again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED, "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED" ->
            {
                AutoScheduler.rescheduleAll(context)
                runCatching { com.ayar.agent.goals.GoalEngine.recover(context, intent.action ?: "boot") ; com.ayar.agent.goals.GoalEngine.kickLater(context) } // 3.2
                com.ayar.agent.phone.Reminders.rearm(context) // 3.3: Armanx reminders survive reboots / time changes
            }
        }
    }
}
