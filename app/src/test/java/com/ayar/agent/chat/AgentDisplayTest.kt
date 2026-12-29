package com.ayar.agent.chat

import com.ayar.agent.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 5.16: the mode picker shows localized names/descriptions for known agents; custom agents are untouched. */
class AgentDisplayTest {

    @Test fun knownAgentsGetLocalizedLabels() {
        assertEquals(R.string.agent_build, AgentDisplay.label("build")?.nameRes)
        assertEquals(R.string.agent_build_desc, AgentDisplay.label("build")?.descriptionRes)
        assertEquals(R.string.agent_plan, AgentDisplay.label("plan")?.nameRes)
        assertEquals(R.string.agent_plan_desc, AgentDisplay.label("plan")?.descriptionRes)
        assertEquals(R.string.agent_fast, AgentDisplay.label("armanx-fast")?.nameRes)
        assertEquals(R.string.agent_fast_desc, AgentDisplay.label("armanx-fast")?.descriptionRes)
        assertEquals(R.string.agent_main, AgentDisplay.label("armanx-main")?.nameRes)
        assertEquals(R.string.agent_main_desc, AgentDisplay.label("armanx-main")?.descriptionRes)
    }

    @Test fun internalIdsAreUnchanged() {
        assertEquals("armanx-fast", FastMode.AGENT_ID)
        assertEquals("armanx-main", FastMode.MAIN_AGENT_ID)
    }

    @Test fun customAgentsKeepTheirOwnText() {
        assertNull(AgentDisplay.label("my-custom-agent"))
        assertNull(AgentDisplay.label(""))
        assertNull(AgentDisplay.label("Build"))
    }

    @Test fun everyKnownAgentHasItsOwnLabel() {
        val names = listOf("build", "plan", "armanx-fast", "armanx-main").map { AgentDisplay.label(it)!!.nameRes }
        assertEquals(names.size, names.toSet().size)
        names.forEach { assertNotEquals(0, it) }
    }
}
