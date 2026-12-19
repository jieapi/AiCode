package com.aicode.feature.agent.domain.workflow

import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.prompt.SystemPromptProvider
import com.aicode.feature.agent.domain.tool.ToolCall
import io.mockk.every
import io.mockk.mockk
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentModeTransitionsTest {
    private val prompts = mockk<SystemPromptProvider>()
    private val transitions = AgentModeTransitions(prompts, mockk<android.content.Context>(relaxed = true))
    private val context = AgentContext(null, null, "/workspace", null)

    private fun planModeCall(action: String) =
        ToolCall("call", "planMode", mapOf("action" to JsonPrimitive(action)))

    @Test
    fun planModeEnterAndExitRestoreTheModeBeforePlan() {
        val (entered, enteredChanged) = transitions.checkAndUpdateMode(
            planModeCall("enter"), isError = false, currentContext = context.copy(mode = AgentMode.AUTO)
        )
        assertTrue(enteredChanged)
        assertEquals(AgentMode.PLAN, entered.mode)
        assertEquals(AgentMode.AUTO, entered.modeBeforePlan)

        val (exited, exitedChanged) = transitions.checkAndUpdateMode(
            planModeCall("exit"), isError = false, currentContext = entered
        )
        assertTrue(exitedChanged)
        assertEquals(AgentMode.AUTO, exited.mode)
        assertNull(exited.modeBeforePlan)
    }

    @Test
    fun failedPlanModeCallKeepsCurrentMode() {
        val (next, changed) = transitions.checkAndUpdateMode(
            planModeCall("enter"), isError = true, currentContext = context.copy(mode = AgentMode.AUTO)
        )
        assertFalse(changed)
        assertEquals(AgentMode.AUTO, next.mode)
    }

    @Test
    fun externalChangeToPlanKeepsTheModeToReturnTo() {
        val toPlan = transitions.applyExternalModeChange(context.copy(mode = AgentMode.AUTO), AgentMode.PLAN)
        assertEquals(AgentMode.PLAN, toPlan.mode)
        assertEquals(AgentMode.AUTO, toPlan.modeBeforePlan)

        val stillPlan = transitions.applyExternalModeChange(toPlan, AgentMode.PLAN)
        assertEquals(AgentMode.AUTO, stillPlan.modeBeforePlan)

        val toBuild = transitions.applyExternalModeChange(toPlan, AgentMode.BUILD)
        assertEquals(AgentMode.BUILD, toBuild.mode)
        assertNull(toBuild.modeBeforePlan)
    }

    @Test
    fun modeReminderIsInjectedOnlyWhenTheSessionModeChanges() {
        every { prompts.resolvePrompt("agent/plan-mode.md") } returns "<!-- note -->\nplan reminder"
        every { prompts.resolvePrompt("agent/auto-mode.md") } returns "auto reminder"

        assertEquals("【模式提醒】plan reminder", transitions.takeModeReminderIfChanged("session", AgentMode.PLAN))
        assertNull(transitions.takeModeReminderIfChanged("session", AgentMode.PLAN))
        assertEquals("【模式提醒】auto reminder", transitions.takeModeReminderIfChanged("session", AgentMode.AUTO))
        assertEquals("【模式提醒】plan reminder", transitions.takeModeReminderIfChanged("other-session", AgentMode.PLAN))
        assertNull(transitions.takeModeReminderIfChanged("session", AgentMode.BUILD))
        assertEquals("【模式提醒】plan reminder", transitions.takeModeReminderIfChanged(null, AgentMode.PLAN))
    }
}
