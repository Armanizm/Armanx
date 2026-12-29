package com.ayar.agent.chat

import com.ayar.agent.R

/**
 * 5.16: friendly display for the known agents in the mode picker. The server reports English names and
 * descriptions («Build», «armanx-fast», …), which showed through in the Persian UI. Only the display is
 * localized here — the internal ids (`build`, `plan`, `armanx-fast`, `armanx-main`) never change, and a
 * user's own custom agent keeps its own name and description untouched.
 */
object AgentDisplay {

    /** String resources for a known agent's name and description; null = show the server's own text. */
    data class Label(val nameRes: Int, val descriptionRes: Int)

    fun label(agentId: String): Label? = when (agentId) {
        "build" -> Label(R.string.agent_build, R.string.agent_build_desc)
        "plan" -> Label(R.string.agent_plan, R.string.agent_plan_desc)
        FastMode.AGENT_ID -> Label(R.string.agent_fast, R.string.agent_fast_desc)
        FastMode.MAIN_AGENT_ID -> Label(R.string.agent_main, R.string.agent_main_desc)
        else -> null
    }
}
