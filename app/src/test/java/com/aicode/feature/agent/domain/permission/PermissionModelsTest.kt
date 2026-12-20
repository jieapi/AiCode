package com.aicode.feature.agent.domain.permission

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionModelsTest {

    @Test
    fun deniedWholeTools_onlyCountsWholeToolDeny() {
        val rules = listOf(
            PermissionRule("Bash", PermissionRule.WHOLE_TOOL, PermissionDecision.DENY),
            PermissionRule("websearch", PermissionRule.WHOLE_TOOL, PermissionDecision.DENY),
            PermissionRule("Bash", "rm *", PermissionDecision.DENY),
            PermissionRule("writeFile", PermissionRule.WHOLE_TOOL, PermissionDecision.ALLOW)
        )

        assertEquals(setOf("Bash", "websearch"), rules.deniedWholeTools())
    }

    @Test
    fun isUserToggleableTool_excludesInfrastructureAndExternalTools() {
        assertTrue(isUserToggleableTool("Bash"))
        assertTrue(isUserToggleableTool("task"))
        assertFalse(isUserToggleableTool("readFile"))
        assertFalse(isUserToggleableTool("planMode"))
        assertFalse(isUserToggleableTool("goalStatus"))
        assertFalse(isUserToggleableTool("messageParent"))
        assertFalse(isUserToggleableTool("mcp__fs__read"))
        assertFalse(isUserToggleableTool("plugin__demo__tool"))
    }
}
