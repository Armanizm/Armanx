package com.ayar.agent.goals

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.ayar.agent.AgentService
import com.ayar.agent.App
import com.ayar.agent.Notifier
import com.ayar.agent.agent.AgentRunner
import com.ayar.agent.agent.Decision
import java.io.File
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** 3.2: what the phone is doing now (battery, charger, Wi‑Fi, screen, heat). */
object GoalDevice {
    fun read(ctx: Context): DeviceState {
        val i: Intent? = runCatching { ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
        val st = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else
            runCatching { ctx.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1 }.getOrDefault(-1)
        val pm = ctx.getSystemService(PowerManager::class.java)
        val thermal = if (Build.VERSION.SDK_INT >= 29) runCatching { pm?.currentThermalStatus ?: 0 }.getOrDefault(0) else 0
        var wifi = false; var online = false
        runCatching {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
            online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            wifi = caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }
        return DeviceState(
            charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL || plugged,
            wifi = wifi, online = online, battery = pct.coerceIn(-1, 100), screenOn = pm?.isInteractive ?: true, thermal = thermal,
        )
    }
}

/**
 * 3.2: the goal scheduler. WorkManager wakes the app at a goal's due time (with its charging / Wi‑Fi / battery
 * constraints; it survives app kills and reboots), an exact alarm at the same time lets Android start the foreground
 * service from the background, and a 15-minute watchdog re-checks waiting goals. Every path ends in [onDue] → [kick],
 * which starts at most one goal session in AgentService.
 */
object GoalEngine {
    private const val WATCHDOG = "goals-watchdog"
    const val ACTION_ALARM = "com.ayar.agent.GOAL_ALARM"
    const val EXTRA_GOAL = "goal"
    private val zone: ZoneId get() = ZoneId.systemDefault()

    @Volatile private var storeRef: GoalStore? = null
    fun store(ctx: Context): GoalStore = storeRef ?: synchronized(this) {
        storeRef ?: GoalStore(File(ctx.applicationContext.filesDir, "goals").apply { mkdirs() }).also { storeRef = it }
    }

    private val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    fun changed() { main.post { listeners.forEach { it() } } }

    // ------------------------------------------------------------------------------------------ user actions

    /** Saves a new or edited goal and plans its first start. */
    fun saveGoal(ctx: Context, g0: Goal): Goal {
        val now = System.currentTimeMillis()
        val old = store(ctx).get(g0.id)
        val state = if (old == null) GoalState.PENDING else GoalMachine.next(old.state, GoalEvent.EDIT) ?: old.state
        val g = g0.copy(
            state = state, createdAt = old?.createdAt ?: now, updatedAt = now, budget = g0.budget.clamp(),
            nextAt = if (state == GoalState.PENDING) GoalPlanner.firstDue(g0.schedule, now, zone) else null,
            note = if (state == GoalState.PAUSED) old?.note ?: "" else "",
            sessions = if (old != null && old.description != g0.description) 0 else old?.sessions ?: 0,
            usedMs = if (old != null && old.description != g0.description) 0 else old?.usedMs ?: 0,
        )
        if (old != null && old.description != g0.description) store(ctx).clearCheckpoint(g.id)
        store(ctx).save(g)
        crumb("goal saved ${g.id} state ${g.state.key} next ${g.nextAt ?: "-"}")
        schedule(ctx, g); ensureWatchdog(ctx); changed()
        if (g.nextAt != null && g.nextAt <= now) kick(ctx)
        return g
    }

    fun startNow(ctx: Context, id: String) {
        val now = System.currentTimeMillis()
        val g = store(ctx).update(id) { g ->
            val st = GoalMachine.next(g.state, GoalEvent.START_NOW) ?: return@update g
            val fresh = g.state == GoalState.DONE || g.state == GoalState.FAILED || g.note == GoalNote.CANCELLED
            g.copy(state = st, nextAt = now, note = "", updatedAt = now,
                sessions = if (fresh) 0 else g.sessions, usedMs = if (fresh) 0 else g.usedMs, failures = 0)
        } ?: return
        crumb("goal start now $id")
        schedule(ctx, g); ensureWatchdog(ctx); changed()
        kick(ctx)
    }

    fun pause(ctx: Context, id: String) {
        if (GoalRunner.isLive(id)) { GoalRunner.stopLive(EndKind.PAUSED); return }
        store(ctx).update(id) { g -> GoalMachine.next(g.state, GoalEvent.PAUSE)?.let { g.copy(state = it, nextAt = null, note = GoalNote.PAUSED, updatedAt = System.currentTimeMillis()) } ?: g }
            ?.let { schedule(ctx, it) }
        Notifier.cancelGoalApproval(ctx, id)
        changed()
    }

    fun resume(ctx: Context, id: String) {
        val now = System.currentTimeMillis()
        val g = store(ctx).update(id) { g ->
            GoalMachine.next(g.state, GoalEvent.RESUME)?.let {
                // a paused cycle goes on now; a cancelled / blocked goal waits for its schedule (or now)
                val next = if (g.sessions > 0 && g.note != GoalNote.CANCELLED) now else GoalPlanner.firstDue(g.schedule, now, zone) ?: now
                g.copy(state = it, nextAt = next, note = "", failures = 0, updatedAt = now)
            } ?: g
        } ?: return
        schedule(ctx, g); ensureWatchdog(ctx); changed(); kick(ctx)
    }

    fun cancel(ctx: Context, id: String) {
        if (GoalRunner.isLive(id)) { GoalRunner.stopLive(EndKind.CANCELLED); return }
        store(ctx).update(id) { g ->
            GoalMachine.next(g.state, GoalEvent.CANCEL)?.let { g.copy(state = it, nextAt = null, sessions = 0, usedMs = 0, failures = 0, pending = null, note = GoalNote.CANCELLED) } ?: g
        }?.let { schedule(ctx, it) }
        store(ctx).clearCheckpoint(id)
        Notifier.cancelGoalApproval(ctx, id)
        changed()
    }

    fun delete(ctx: Context, id: String) {
        if (GoalRunner.isLive(id)) GoalRunner.stopLive(EndKind.CANCELLED)
        cancelWork(ctx, id)
        Notifier.cancelGoalApproval(ctx, id)
        store(ctx).delete(id)
        changed()
    }

    fun duplicate(ctx: Context, id: String, title: String): Goal? {
        val g = store(ctx).get(id) ?: return null
        return store(ctx).duplicate(g, title, System.currentTimeMillis()).also { changed() }
    }

    /** «اجازه» / «رد» for a goal waiting for approval (from the card or the notification). */
    fun answer(ctx: Context, id: String, allow: Boolean) {
        Notifier.cancelGoalApproval(ctx, id)
        if (GoalRunner.isLive(id) && AgentRunner.current?.pending != null) { AgentRunner.decide(Decision(allow, reason = if (allow) "" else "denied")); return }
        if (GoalRunner.isLive(id) && GoalRunner.answerOnline(allow)) return
        val st = store(ctx)
        val g = st.get(id) ?: return
        val p = g.pending ?: return
        val ck = st.checkpoint(id) ?: Checkpoint(id, g.cycle.coerceAtLeast(1), g.sessions)
        st.saveCheckpoint(if (allow) ck.copy(approved = (ck.approved + p.key).distinct())
                          else ck.copy(denied = (ck.denied + (p.tool + " " + p.args.take(200))).distinct()))
        val now = System.currentTimeMillis()
        val ng = st.update(id) { it.copy(state = GoalMachine.next(it.state, GoalEvent.APPROVAL_ANSWERED) ?: it.state, pending = null, nextAt = now, note = GoalNote.NEXT_SESSION, updatedAt = now) }
        crumb("goal $id approval answered later: ${if (allow) "allow" else "deny"}")
        ng?.let { schedule(ctx, it) }
        changed(); kick(ctx)
    }

    // ------------------------------------------------------------------------------------------ scheduling

    /** WorkManager job (+ exact alarm) at the goal's next due time; cancelled for goals that wait for nothing. */
    fun schedule(ctx: Context, g: Goal) {
        val at = g.nextAt
        if (g.state != GoalState.PENDING || at == null) { cancelWork(ctx, g.id); return }
        val delay = (at - System.currentTimeMillis()).coerceAtLeast(0)
        runCatching {
            val c = Constraints.Builder()
                .setRequiresCharging(g.conditions.chargingOnly)
                .setRequiredNetworkType(when { g.conditions.wifiOnly -> NetworkType.UNMETERED; g.model.online -> NetworkType.CONNECTED; else -> NetworkType.NOT_REQUIRED })
                .setRequiresBatteryNotLow(g.conditions.minBattery > 0)
                .build()
            val req = OneTimeWorkRequestBuilder<GoalWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).setConstraints(c)
                .setInputData(workDataOf(EXTRA_GOAL to g.id)).addTag("goals").build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("goal-" + g.id, ExistingWorkPolicy.REPLACE, req)
        }.onFailure { crumb("goal ${g.id}: WorkManager: ${it.javaClass.simpleName}") }
        // exact alarm: lets the alarm's receiver start the foreground service from the background (Android 12+)
        runCatching {
            val am = ctx.getSystemService(AlarmManager::class.java) ?: return@runCatching
            val pi = alarm(ctx, g.id)
            am.cancel(pi)
            if (delay > 30_000 && com.ayar.agent.auto.AutoScheduler.canExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    private fun alarm(ctx: Context, id: String): PendingIntent = PendingIntent.getBroadcast(ctx, ("goal" + id).hashCode(),
        Intent(ctx, GoalAlarmReceiver::class.java).setAction(ACTION_ALARM).putExtra(EXTRA_GOAL, id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun cancelWork(ctx: Context, id: String) {
        runCatching { WorkManager.getInstance(ctx).cancelUniqueWork("goal-$id") }
        runCatching { ctx.getSystemService(AlarmManager::class.java)?.cancel(alarm(ctx, id)) }
    }

    /** A periodic check every 15 min while any goal waits (conditions such as "screen off" have no WorkManager constraint). */
    fun ensureWatchdog(ctx: Context) {
        val any = store(ctx).all().any { it.state == GoalState.PENDING || it.state.live }
        runCatching {
            val wm = WorkManager.getInstance(ctx)
            if (any) wm.enqueueUniquePeriodicWork(WATCHDOG, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<GoalWorker>(15, TimeUnit.MINUTES).addTag("goals").build())
            else wm.cancelUniqueWork(WATCHDOG)
        }
    }

    // ------------------------------------------------------------------------------------------ waking up

    /** App start / boot / update: goals a killed process left RUNNING resume from their checkpoint; plan everything again. */
    fun recover(ctx: Context, reason: String) {
        val st = store(ctx)
        val now = System.currentTimeMillis()
        val live = GoalRunner.liveId
        for (g in GoalQueue.orphans(st.all(), live)) {
            crumb("goal ${g.id} was running when the process ended ($reason): resumes from its checkpoint")
            st.update(g.id) { it.copy(state = GoalState.PENDING, nextAt = now, sessions = it.sessions + 1, failures = it.failures + 1,
                note = GoalNote.NEXT_SESSION, updatedAt = now) }
        }
        for (g in GoalQueue.staleAsks(st.all(), live)) {
            st.update(g.id) { it.copy(pending = it.pending?.copy(live = false)) }
            g.pending?.let { Notifier.goalApproval(ctx, g, it.tool + " " + it.args.take(200)) }
        }
        st.all().forEach { schedule(ctx, it) }
        ensureWatchdog(ctx)
        changed()
    }

    /** WorkManager / alarm / watchdog: a goal may be due. */
    fun onDue(ctx: Context, id: String?, source: String) {
        if (id == null) recover(ctx, "watchdog") // the periodic check also heals what a kill left behind
        crumb("goals: wake ($source${if (id != null) " $id" else ""})")
        kick(ctx)
    }

    private val kickLock = Any()

    /** Starts the next due goal whose conditions hold, if the single slot is free. */
    fun kick(ctx: Context) = synchronized(kickLock) {
        val app = ctx.applicationContext
        val st = store(app)
        val now = System.currentTimeMillis()
        val goals = st.all()
        if (GoalQueue.due(goals, now).isEmpty()) return@synchronized
        val dev = GoalDevice.read(app)
        val busy = AgentRunner.active || GoalRunner.active
        val pick = GoalQueue.pick(goals, now, if (GoalRunner.active) 1 else 0, AgentRunner.active) { g -> ready(g, dev) == null }
        // say why the others wait
        for (g in GoalQueue.due(goals, now)) {
            if (g.id == pick?.id) continue
            val why = ready(g, dev) ?: if (busy) (if (GoalRunner.active) GoalNote.WAIT_QUEUE else GoalNote.WAIT_BUSY) else GoalNote.WAIT_QUEUE
            if (g.note != why) st.update(g.id) { it.copy(note = why) }
            if (why.startsWith(GoalNote.WAIT_CONDITIONS) || why.startsWith(GoalNote.WAIT_GUARD)) {
                // check again later (WorkManager also wakes us when its own constraints become true)
                st.update(g.id) { it.copy(nextAt = now + GoalPlanner.RECHECK_MS) }?.let { schedule(app, it) }
            }
        }
        changed()
        if (pick == null) return@synchronized
        if (!GoalPlanner.budgetLeft(pick)) {
            // a cycle whose budget the guards / restarts used up
            GoalRunner.failCycle(app, pick, GoalNote.BUDGET); return@synchronized
        }
        val ok = AgentService.start(app, Intent(app, AgentService::class.java).setAction(AgentService.ACTION_RUN_GOAL).putExtra(EXTRA_GOAL, pick.id))
        if (!ok) {
            // Android refused a background start (no exact-alarm / battery exemption): the user taps to start it
            crumb("goal ${pick.id}: background start refused")
            st.update(pick.id) { it.copy(note = GoalNote.WAIT_TAP, nextAt = now + GoalPlanner.RECHECK_MS) }?.let { schedule(app, it) }
            st.get(pick.id)?.let { Notifier.goalTap(app, it) }
            changed()
        }
    }

    fun kickLater(ctx: Context) {
        val app = ctx.applicationContext
        main.postDelayed({ runCatching { kick(app) } }, 1500)
    }

    /** Why [g] cannot start now (a [GoalNote] with detail), or null. */
    fun ready(g: Goal, d: DeviceState): String? {
        GoalGuards.trip(d)?.let { return GoalNote.WAIT_GUARD + ":" + it }
        val unmet = g.conditions.unmet(d, needsNetwork = g.model.online)
        if (unmet.isNotEmpty()) return GoalNote.WAIT_CONDITIONS + ":" + unmet.joinToString(",")
        // the user is in the offline chat with another model loaded: do not swap the model under them
        if (!g.model.online && AgentRunner.visibleChat != null) {
            val llm = App.server.llm
            val want = g.model.id.ifBlank { runCatching { llm.selected().id }.getOrDefault("") }
            if (llm.isRunning && llm.runningModel?.id != null && llm.runningModel?.id != want) return GoalNote.WAIT_BUSY
        }
        return null
    }

    fun crumb(line: String) = runCatching { com.ayar.agent.crash.CrashReporter.event(line) }
}

/** WorkManager entry: one goal's due time (input "goal") or the 15-minute watchdog (no input). */
class GoalWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString(GoalEngine.EXTRA_GOAL)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { runCatching { GoalEngine.onDue(applicationContext, id, if (id == null) "watchdog" else "work") } }
        return Result.success()
    }
}

/** Exact alarm at a goal's due time (its receiver may start the foreground service from the background). */
class GoalAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runCatching { GoalEngine.onDue(context, intent.getStringExtra(GoalEngine.EXTRA_GOAL), "alarm") }
    }
}

/** «اجازه» / «رد» / «شروع» buttons on goal notifications. */
class GoalActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(GoalEngine.EXTRA_GOAL) ?: return
        when (intent.action) {
            ACTION_ALLOW -> GoalEngine.answer(context, id, true)
            ACTION_DENY -> GoalEngine.answer(context, id, false)
        }
    }

    companion object {
        const val ACTION_ALLOW = "com.ayar.agent.GOAL_ALLOW"
        const val ACTION_DENY = "com.ayar.agent.GOAL_DENY"
    }
}
