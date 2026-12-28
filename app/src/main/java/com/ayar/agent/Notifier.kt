package com.ayar.agent

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.ayar.agent.api.PermissionDecision
import com.ayar.agent.api.PermissionReq
import com.ayar.agent.api.ServerError
import com.ayar.agent.chat.NotifyRules
import com.ayar.agent.ui.ChatActivity

object Notifier {
    const val CH_RUN = "run"
    const val CH_ALERT = "alert"
    const val ID_RUN = 1
    const val ID_APK = 7701

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CH_RUN, ctx.getString(R.string.ch_run), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, ctx.getString(R.string.ch_alert), NotificationManager.IMPORTANCE_HIGH))
    }

    private fun canPost(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun openChat(ctx: Context, sessionId: String?, req: Int): PendingIntent {
        val i = Intent(ctx, ChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (sessionId != null) i.putExtra(ChatActivity.EXTRA_SESSION, sessionId)
        return PendingIntent.getActivity(ctx, req, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun running(base: Context, count: Int): Notification {
        val ctx = App.localized(base)
        return NotificationCompat.Builder(ctx, CH_RUN)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(ctx.getString(R.string.notif_running_title))
            .setContentText(ctx.resources.getQuantityString(R.plurals.notif_running_text, count, count))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openChat(ctx, App.hub.busySessions.firstOrNull(), 1))
            .build()
    }

    /** 2.0 ongoing notification: built-in server state, running chats, running automation. */
    fun service(base: Context): Notification {
        val ctx = App.localized(base)
        val server = App.server
        val busy = App.hub.busySessions.size
        val lines = ArrayList<String>()
        if (server.installing) lines += ctx.getString(R.string.inst_notif)
        if ((server.isRunning || server.status == com.ayar.agent.runtime.ServerStatus.CRASHED) && !server.installing) lines += ctx.getString(when (server.status) {
            com.ayar.agent.runtime.ServerStatus.RUNNING -> R.string.srv_notif_running
            com.ayar.agent.runtime.ServerStatus.CRASHED -> R.string.srv_notif_restarting
            else -> R.string.srv_notif_starting
        })
        if (server.llm.installing) lines += ctx.getString(R.string.llm_notif_download)
        else if (server.llm.isRunning) lines += ctx.getString(R.string.llm_notif_running)
        if (busy > 0) lines += ctx.resources.getQuantityString(R.plurals.notif_running_text, busy, busy)
        com.ayar.agent.auto.AutomationRunner.currentName?.let { lines += ctx.getString(R.string.auto_notif_running, it) }
        com.ayar.agent.term.TermManager.liveCount().takeIf { it > 0 }?.let { lines += ctx.resources.getQuantityString(R.plurals.term_notif, it, it) } // 2.4
        val agentRun = com.ayar.agent.agent.AgentRunner.current?.takeIf { com.ayar.agent.agent.AgentRunner.active } // 3.0
        val goalRun = agentRun?.goalId // 3.2: a background goal session
        val goalLive = com.ayar.agent.goals.GoalRunner.live
        if (goalRun != null || goalLive != null) {
            val g = com.ayar.agent.goals.GoalEngine.store(ctx).get(goalRun ?: goalLive!!.goalId)
            lines.add(0, ctx.getString(if (agentRun?.pending != null || g?.state == com.ayar.agent.goals.GoalState.WAITING_APPROVAL) R.string.goal_notif_waiting else R.string.goal_notif_running, g?.title ?: ""))
        } else agentRun?.let { lines.add(0, ctx.getString(if (it.pending != null) R.string.agent_notif_waiting else R.string.agent_notif_running, it.steps.size)) }
        val title = if (busy > 0) ctx.getString(R.string.notif_running_title) else ctx.getString(R.string.srv_notif_title)
        val b = NotificationCompat.Builder(ctx, CH_RUN)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(lines.joinToString(" · ").ifEmpty { ctx.getString(R.string.srv_notif_starting) })
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(
                if (goalRun != null || goalLive != null) openGoals(ctx, goalRun ?: goalLive!!.goalId)
                else if (agentRun != null) openOffline(ctx, agentRun.chat.id)
                else if (busy > 0) openChat(ctx, App.hub.busySessions.firstOrNull(), 1)
                else if (!server.shouldKeepService && com.ayar.agent.term.TermManager.liveCount() > 0) PendingIntent.getActivity(ctx, 4,
                    Intent(ctx, com.ayar.agent.ui.TerminalActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                else PendingIntent.getActivity(ctx, 2, Intent(ctx, com.ayar.agent.ui.RuntimeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        if (goalRun != null || goalLive != null) b.addAction(NotificationCompat.Action(0, ctx.getString(R.string.goal_pause),
            PendingIntent.getService(ctx, 6, Intent(ctx, AgentService::class.java).setAction(AgentService.ACTION_PAUSE_GOAL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)))
        else if (agentRun != null) b.addAction(NotificationCompat.Action(0, ctx.getString(R.string.agent_stop),
            PendingIntent.getService(ctx, 5, Intent(ctx, AgentService::class.java).setAction(AgentService.ACTION_STOP_AGENT),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)))
        if (server.shouldKeepService) {
            b.addAction(NotificationCompat.Action(0, ctx.getString(R.string.srv_stop),
                PendingIntent.getService(ctx, 3, Intent(ctx, AgentService::class.java).setAction(AgentService.ACTION_STOP_SERVER),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)))
        }
        return b.build()
    }

    /** Result of an automation run, with "open session". */
    fun automationResult(base: Context, task: com.ayar.agent.auto.AutoTask, run: com.ayar.agent.auto.RunRecord) {
        val ctx = App.localized(base)
        if (!alertsOn(ctx)) return
        val title = ctx.getString(when (run.status) {
            com.ayar.agent.auto.RunStatus.SUCCESS -> R.string.auto_notif_done
            com.ayar.agent.auto.RunStatus.SKIPPED -> R.string.auto_notif_skipped
            com.ayar.agent.auto.RunStatus.TIMEOUT -> R.string.auto_notif_timeout
            else -> R.string.auto_notif_failed
        }, task.name)
        val text = run.summary.ifBlank { ctx.getString(R.string.auto_no_text) }
        val open = if (run.sessionId != null) {
            val i = Intent(ctx, ChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(ChatActivity.EXTRA_SESSION, run.sessionId)
                .putExtra(ChatActivity.EXTRA_TITLE, task.name)
            if (task.directory.isNotBlank()) i.putExtra(ChatActivity.EXTRA_DIRECTORY, task.directory)
            PendingIntent.getActivity(ctx, ("auto" + run.startedAt).hashCode(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        } else {
            PendingIntent.getActivity(ctx, ("autol" + task.id).hashCode(),
                Intent(ctx, com.ayar.agent.ui.AutomationActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val b = NotificationCompat.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(open)
        if (run.sessionId != null) b.addAction(NotificationCompat.Action(0, ctx.getString(R.string.auto_open_session), open))
        post(ctx, ("auto" + task.id).hashCode(), b.build())
    }

    private fun alertsOn(ctx: Context): Boolean = ctx.getSharedPreferences("ayar", Context.MODE_PRIVATE).getBoolean("notify", true)

    private fun post(ctx: Context, id: Int, n: Notification) {
        if (!canPost(ctx)) return
        try {
            NotificationManagerCompat.from(ctx).notify(id, n)
        } catch (_: SecurityException) {
            // notification permission revoked between canPost() and notify(): nothing to show, nothing to do
        }
    }

    fun doneId(sessionId: String) = ("done$sessionId").hashCode()

    /** Broadcast that answers a permission from a notification button (and clears [alsoCancel]). */
    private fun permissionAction(ctx: Context, req: PermissionReq, d: PermissionDecision, label: Int, alsoCancel: Int? = null) =
        NotificationCompat.Action(
            0, ctx.getString(label),
            PendingIntent.getBroadcast(
                ctx, (req.id + d.wire + (alsoCancel ?: 0)).hashCode(),
                Intent(ctx, PermissionReceiver::class.java)
                    .putExtra(PermissionReceiver.EXTRA_ID, req.id)
                    .putExtra(PermissionReceiver.EXTRA_SESSION, req.sessionId)
                    .putExtra(PermissionReceiver.EXTRA_DECISION, d.wire)
                    .putExtra(PermissionReceiver.EXTRA_CANCEL, alsoCancel ?: 0),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )

    /**
     * "Task done" with an Open button; when the agent is still waiting for a permission in that session,
     * Allow / Deny buttons answer it right from the notification.
     */
    fun done(base: Context, sessionId: String) {
        val ctx = App.localized(base)
        if (!alertsOn(ctx)) return
        val open = openChat(ctx, sessionId, sessionId.hashCode())
        val pending = NotifyRules.permissionFor(sessionId, App.hub.pendingPermissions.values)
        val b = NotificationCompat.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(ctx.getString(R.string.notif_done_title))
            .setContentText(if (pending != null) ctx.getString(R.string.notif_done_perm_text) else ctx.getString(R.string.notif_done_text))
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(NotificationCompat.Action(0, ctx.getString(R.string.notif_open), open))
        if (pending != null) {
            b.setStyle(NotificationCompat.BigTextStyle().bigText(ctx.getString(R.string.notif_done_perm_text) + "\n" + NotifyRules.permissionSummary(pending)))
            b.addAction(permissionAction(ctx, pending, PermissionDecision.ONCE, R.string.perm_allow, doneId(sessionId)))
            b.addAction(permissionAction(ctx, pending, PermissionDecision.REJECT, R.string.perm_deny, doneId(sessionId)))
        }
        post(ctx, doneId(sessionId), b.build())
    }

    // ---- 3.0 offline agent

    const val ID_AGENT_DONE = 7801
    const val ID_AGENT_ASK = 7802

    private fun openOffline(ctx: Context, chatId: String): PendingIntent = PendingIntent.getActivity(ctx, chatId.hashCode(),
        Intent(ctx, com.ayar.agent.ui.OfflineChatActivity::class.java).putExtra(com.ayar.agent.ui.OfflineChatActivity.EXTRA_CHAT_ID, chatId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun agentDone(base: Context, chatId: String, ok: Boolean, answer: String) {
        val ctx = App.localized(base)
        if (!alertsOn(ctx)) return
        val b = NotificationCompat.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(ctx.getString(if (ok) R.string.agent_notif_done else R.string.agent_notif_ended))
            .setContentText(answer.take(120))
            .setStyle(NotificationCompat.BigTextStyle().bigText(answer.take(600)))
            .setAutoCancel(true)
            .setContentIntent(openOffline(ctx, chatId))
        post(ctx, ID_AGENT_DONE, b.build())
    }

    fun agentApproval(base: Context, chatId: String, what: String) {
        val ctx = App.localized(base)
        val b = NotificationCompat.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(ctx.getString(R.string.agent_notif_ask))
            .setContentText(what)
            .setStyle(NotificationCompat.BigTextStyle().bigText(what))
            .setAutoCancel(true)
            .setContentIntent(openOffline(ctx, chatId))
        post(ctx, ID_AGENT_ASK, b.build())
    }

    fun cancelAgentApproval(ctx: Context) { runCatching { androidx.core.app.NotificationManagerCompat.from(ctx).cancel(ID_AGENT_ASK) } }

    // ---- 3.2 background goals

    private fun goalId(id: String) = ("goal" + id).hashCode()
    private fun goalAskId(id: String) = ("goalask" + id).hashCode()

    fun openGoals(ctx: Context, goalId: String?, results: Boolean = false): PendingIntent {
        val cls = if (results) com.ayar.agent.ui.GoalResultsActivity::class.java else com.ayar.agent.ui.GoalsActivity::class.java
        val i = Intent(ctx, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (goalId != null) i.putExtra(com.ayar.agent.goals.GoalEngine.EXTRA_GOAL, goalId)
        return PendingIntent.getActivity(ctx, (if (results) "goalres" else "goals").hashCode() + (goalId?.hashCode() ?: 0), i,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun goalAction(ctx: Context, action: String, goalId: String, label: Int) = NotificationCompat.Action(0, ctx.getString(label),
        PendingIntent.getBroadcast(ctx, (action + goalId).hashCode(), Intent(ctx, com.ayar.agent.goals.GoalActionReceiver::class.java)
            .setAction(action).putExtra(com.ayar.agent.goals.GoalEngine.EXTRA_GOAL, goalId), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))

    /** A goal waits for «اجازه»/«رد» (buttons here, and the card in «اهداف»). */
    fun goalApproval(base: Context, g: com.ayar.agent.goals.Goal, what: String) {
        val ctx = App.localized(base)
        val b = NotificationCompat.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(ctx.getString(R.string.goal_notif_ask, g.title))
            .setContentText(what)
            .setStyle(NotificationCompat.BigTextStyle().bigText(what))
            .setContentIntent(openGoals(ctx, g.id))
            .addAction(goalAction(ctx, com.ayar.agent.goals.GoalActionReceiver.ACTION_ALLOW, g.id, R.string.agent_allow))
            .addAction(goalAction(ctx, com.ayar.agent.goals.GoalActionReceiver.ACTION_DENY, g.id, R.string.agent_deny))
        post(ctx, goalAskId(g.id), b.build())
    }

    fun cancelGoalApproval(ctx: Context, goalId: String) { runCatching { NotificationManagerCompat.from(ctx).cancel(goalAskId(goalId)) } }

    /** A goal's run finished (done / failed) or the agent is stuck. Opens «نتایج». */
    fun goalDone(base: Context, g: com.ayar.agent.goals.Goal, ok: Boolean, text: String) {
        val ctx = App.localized(base)
        if (!alertsOn(ctx)) return
        if (com.ayar.agent.selftest.SelfTestChecks.hiddenGoal(g.id)) return // 3.4: the self-test's own goal
        val b = NotificationCompat.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(ctx.getString(if (ok) R.string.goal_notif_done else R.string.goal_notif_failed, g.title))
            .setContentText(text.take(140))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text.take(700)))
            .setAutoCancel(true)
            .setContentIntent(openGoals(ctx, g.id, results = true))
        post(ctx, goalId(g.id), b.build())
    }

    /** Android refused to start the goal in the background: one tap starts it. */
    fun goalTap(base: Context, g: com.ayar.agent.goals.Goal) {
        val ctx = App.localized(base)
        val b = NotificationCompat.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(ctx.getString(R.string.goal_notif_tap, g.title))
            .setContentText(ctx.getString(R.string.goal_notif_tap_text))
            .setAutoCancel(true)
            .setContentIntent(openGoals(ctx, g.id))
        post(ctx, goalId(g.id), b.build())
    }

    /** 2.1: "New APK built" — tapping opens the installer flow for it. */
    fun newApk(base: Context, apk: com.ayar.agent.runtime.ApkEntry) {
        val ctx = App.localized(base)
        if (!alertsOn(ctx)) return
        val open = PendingIntent.getActivity(
            ctx, ("apk" + apk.guestPath).hashCode(),
            Intent(ctx, com.ayar.agent.ui.ApkActivity::class.java).putExtra(com.ayar.agent.ui.ApkActivity.EXTRA_FILE, apk.file.absolutePath)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(ctx.getString(R.string.apk_new_title))
            .setContentText(ctx.getString(R.string.apk_new_text, apk.name))
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(NotificationCompat.Action(0, ctx.getString(R.string.apk_install), open))
            .build()
        post(ctx, ID_APK, n)
    }

    fun error(base: Context, sessionId: String, e: ServerError) {
        val ctx = App.localized(base)
        if (!alertsOn(ctx)) return
        val title = ctx.getString(if (e.isQuota) R.string.err_quota_title else R.string.notif_error_title)
        val n = NotificationCompat.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(e.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(e.message))
            .setAutoCancel(true)
            .setContentIntent(openChat(ctx, sessionId, sessionId.hashCode() + 7))
            .build()
        post(ctx, ("err$sessionId").hashCode(), n)
    }

    fun permission(base: Context, req: PermissionReq) {
        val ctx = App.localized(base)
        if (!alertsOn(ctx)) return
        fun action(d: PermissionDecision, label: Int) = permissionAction(ctx, req, d, label)
        val detail = NotifyRules.permissionSummary(req)
        val n = NotificationCompat.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(ctx.getString(R.string.perm_title))
            .setContentText(req.message ?: req.action)
            .setStyle(NotificationCompat.BigTextStyle().bigText((req.message?.plus("\n") ?: "") + detail))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(openChat(ctx, req.sessionId, req.id.hashCode()))
            .addAction(action(PermissionDecision.ONCE, R.string.perm_once))
            .addAction(action(PermissionDecision.ALWAYS, R.string.perm_always))
            .addAction(action(PermissionDecision.REJECT, R.string.perm_reject))
            .build()
        post(ctx, req.id.hashCode(), n)
    }

    /** 4.6: a scheduled job is paused until the user answers (Allow once / Deny; never «always»). */
    fun jobApproval(base: Context, taskName: String, req: PermissionReq) {
        val ctx = App.localized(base)
        val detail = NotifyRules.permissionSummary(req)
        val n = NotificationCompat.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(ctx.getString(R.string.job_needs_approval, taskName))
            .setContentText(req.message ?: req.action)
            .setStyle(NotificationCompat.BigTextStyle().bigText((req.message?.plus("\n") ?: "") + detail + "\n" + ctx.getString(R.string.job_paused_hint)))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(openChat(ctx, req.sessionId, req.id.hashCode()))
            .addAction(permissionAction(ctx, req, PermissionDecision.ONCE, R.string.perm_once))
            .addAction(permissionAction(ctx, req, PermissionDecision.REJECT, R.string.perm_reject))
            .build()
        post(ctx, req.id.hashCode(), n)
    }

    fun cancelPermission(ctx: Context, requestId: String) {
        NotificationManagerCompat.from(ctx).cancel(requestId.hashCode())
    }
}
