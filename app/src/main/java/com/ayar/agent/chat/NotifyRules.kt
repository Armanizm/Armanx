package com.ayar.agent.chat

import com.ayar.agent.api.PermissionReq

/** Which permission a "task done" notification can answer, and how it is summarized (pure, unit tested). */
object NotifyRules {
    /** The first still-pending permission request of [sessionId], if any. */
    fun permissionFor(sessionId: String, pending: Collection<PermissionReq>): PermissionReq? =
        pending.firstOrNull { it.sessionId == sessionId }

    /** "bash\nnpm install\n…": the action and up to three resources, one per line. */
    fun permissionSummary(req: PermissionReq): String {
        val res = req.resources.filter { it.isNotBlank() }
        val shown = res.take(3) + if (res.size > 3) listOf("…") else emptyList()
        return (listOf(req.action).filter { it.isNotBlank() } + shown).joinToString("\n")
    }
}
