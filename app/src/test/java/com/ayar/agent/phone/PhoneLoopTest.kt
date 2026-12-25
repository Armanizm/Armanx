package com.ayar.agent.phone

import com.ayar.agent.agent.AgentApprover
import com.ayar.agent.agent.AgentConfig
import com.ayar.agent.agent.AgentLoop
import com.ayar.agent.agent.AgentLoopTest
import com.ayar.agent.agent.AgentTools
import com.ayar.agent.agent.ApprovalLevel
import com.ayar.agent.agent.Decision
import com.ayar.agent.agent.ModelReply
import com.ayar.agent.agent.StepStatus
import com.ayar.agent.agent.StopReason
import com.ayar.agent.agent.ToolCall
import com.ayar.agent.agent.ToolEnv
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.3: phone tools inside the 3.0 agent loop: validation before approval, always-ask in «خودکار», hidden tools, the model's tool list. */
class PhoneLoopTest {
    private fun tc(name: String, json: String) = ToolCall("c" + System.nanoTime(), name, JSONObject(json))
    private fun cfg(level: ApprovalLevel) = AgentConfig(maxSteps = 6, stepTimeoutMs = 5_000, toolTimeoutMs = 5_000, ctx = 8192, level = level)
    private val all = PhoneChoices(Ability.entries.toSet(), setOf("com.whatsapp"))
    private val perms = PhonePerm.entries.toSet()
    private fun tools(c: PhoneChoices = all) = AgentTools.available(ToolEnv(phone = PhoneGate.exposedSpecs(c, perms)))

    private class Counting(private val allow: Boolean) : AgentApprover {
        val asked = ArrayList<String>()
        override suspend fun approve(step: com.ayar.agent.agent.AgentStep, call: ToolCall, risk: com.ayar.agent.agent.Risk): Decision { asked += call.name; return Decision(allow) }
    }

    @Test fun sms_asks_even_in_auto_and_runs_after_yes() = runBlocking {
        val m = AgentLoopTest.Script(listOf(ModelReply("", calls = listOf(tc(PhoneTools.SMS, """{"to":"09123456789","text":"دیر می‌رسم"}"""))), ModelReply("آماده شد.")))
        val t = AgentLoopTest.Tools(); val ap = Counting(true)
        val r = AgentLoop(m, t, ap, tools(), cfg(ApprovalLevel.AUTO)).run("sys", emptyList(), "پیامک بده")
        assertEquals(listOf(PhoneTools.SMS), ap.asked); assertEquals(1, t.ran.size); assertEquals(StopReason.DONE, r.reason)
    }

    @Test fun denied_screen_action_is_not_run() = runBlocking {
        val m = AgentLoopTest.Script(listOf(ModelReply("", calls = listOf(tc(PhoneTools.SCREEN_ACT, """{"action":"back"}"""))), ModelReply("باشه.")))
        val t = AgentLoopTest.Tools(); val ap = Counting(false)
        val r = AgentLoop(m, t, ap, tools(), cfg(ApprovalLevel.AUTO)).run("sys", emptyList(), "برگرد")
        assertEquals(1, ap.asked.size); assertTrue(t.ran.isEmpty()); assertEquals(StepStatus.DENIED, r.steps[0].status)
    }

    @Test fun bad_arguments_fail_before_any_approval() = runBlocking {
        val m = AgentLoopTest.Script(listOf(ModelReply("", calls = listOf(tc(PhoneTools.DIAL, """{"number":"*#06#"}"""))), ModelReply("نشد.")))
        val t = AgentLoopTest.Tools(); val ap = Counting(true)
        val r = AgentLoop(m, t, ap, tools(), cfg(ApprovalLevel.ALWAYS)).run("sys", emptyList(), "زنگ بزن")
        assertTrue(ap.asked.isEmpty()); assertTrue(t.ran.isEmpty())
        assertEquals(StepStatus.FAILED, r.steps[0].status); assertTrue(r.steps[0].result.contains("no * or #"))
    }

    @Test fun device_status_runs_without_asking_in_sensitive_mode() = runBlocking {
        val m = AgentLoopTest.Script(listOf(ModelReply("", calls = listOf(tc(PhoneTools.DEVICE_STATUS, "{}"))), ModelReply("باتری ۸۰٪")))
        val t = AgentLoopTest.Tools(); val ap = Counting(true)
        AgentLoop(m, t, ap, tools(), cfg(ApprovalLevel.SENSITIVE)).run("sys", emptyList(), "باتری؟")
        assertTrue(ap.asked.isEmpty()); assertEquals(1, t.ran.size)
    }

    @Test fun alarm_asks_in_always_mode_only() = runBlocking {
        for ((lv, expect) in listOf(ApprovalLevel.ALWAYS to 1, ApprovalLevel.SENSITIVE to 0)) {
            val m = AgentLoopTest.Script(listOf(ModelReply("", calls = listOf(tc(PhoneTools.SET_ALARM, """{"hour":6,"minute":45}"""))), ModelReply("ok")))
            val ap = Counting(true)
            AgentLoop(m, AgentLoopTest.Tools(), ap, tools(), cfg(lv)).run("sys", emptyList(), "زنگ ۶:۴۵")
            assertEquals(lv.key, expect, ap.asked.size)
        }
    }

    @Test fun a_disabled_ability_is_an_unknown_tool_to_the_loop() = runBlocking {
        val only = all.copy(enabled = setOf(Ability.DEVICE))
        val m = AgentLoopTest.Script(listOf(ModelReply("", calls = listOf(tc(PhoneTools.SMS, """{"to":"0912","text":"x"}"""))), ModelReply("نمی‌توانم.")))
        val t = AgentLoopTest.Tools(); val ap = Counting(true)
        val r = AgentLoop(m, t, ap, tools(only), cfg(ApprovalLevel.AUTO)).run("sys", emptyList(), "پیامک")
        assertTrue(t.ran.isEmpty()); assertTrue(ap.asked.isEmpty()); assertTrue(r.steps[0].result.startsWith("Error: unknown tool"))
        // and the model was never shown the SMS tool
        val shown = m.toolsSeen.first()!!.toString()
        assertFalse(shown.contains("compose_sms")); assertTrue(shown.contains("device_status"))
    }

    @Test fun model_sees_no_phone_tool_when_everything_is_off() = runBlocking {
        val m = AgentLoopTest.Script(listOf(ModelReply("سلام")))
        AgentLoop(m, AgentLoopTest.Tools(), Counting(true), tools(PhoneChoices()), cfg(ApprovalLevel.SENSITIVE)).run("sys", emptyList(), "hi")
        val shown = m.toolsSeen.first()!!.toString()
        assertTrue(PhoneTools.NAMES.none { shown.contains("\"$it\"") })
    }

    @Test fun edited_phone_call_is_validated_again() = runBlocking {
        val m = AgentLoopTest.Script(listOf(ModelReply("", calls = listOf(tc(PhoneTools.SMS, """{"to":"09123456789","text":"x"}"""))), ModelReply("ok")))
        val t = AgentLoopTest.Tools()
        val ap = AgentApprover { _, c, _ -> Decision(true, c.copy(args = JSONObject("""{"to":"*99#","text":"x"}"""))) }
        val r = AgentLoop(m, t, ap, tools(), cfg(ApprovalLevel.SENSITIVE)).run("sys", emptyList(), "sms")
        assertTrue(t.ran.isEmpty()); assertEquals(StepStatus.FAILED, r.steps[0].status)
    }
}
