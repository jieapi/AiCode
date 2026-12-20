package com.aicode.feature.settings.domain.model

import com.aicode.feature.agent.domain.model.AgentMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 新会话初始模式的解析：显式设置优先；「记住上次」只沿用 BUILD / AUTO，PLAN 回落 BUILD。 */
class DefaultSessionModeTest {

    @Test
    fun resolve_explicitSetting_ignoresLastMode() {
        DefaultSessionMode.entries.filter { it != DefaultSessionMode.REMEMBER_LAST }.forEach { setting ->
            val expected = AgentMode.valueOf(setting.name)
            assertEquals(expected, resolveNewSessionMode(setting, null))
            assertEquals(expected, resolveNewSessionMode(setting, AgentMode.AUTO))
        }
    }

    @Test
    fun resolve_rememberLast_withoutHistory_fallsBackToBuild() {
        assertEquals(AgentMode.BUILD, resolveNewSessionMode(DefaultSessionMode.REMEMBER_LAST, null))
    }

    @Test
    fun resolve_rememberLast_withAuto_reusesAuto() {
        assertEquals(AgentMode.AUTO, resolveNewSessionMode(DefaultSessionMode.REMEMBER_LAST, AgentMode.AUTO))
    }

    @Test
    fun resolve_rememberLast_withPlan_fallsBackToBuild() {
        assertEquals(AgentMode.BUILD, resolveNewSessionMode(DefaultSessionMode.REMEMBER_LAST, AgentMode.PLAN))
    }

    @Test
    fun resolve_rememberLast_withBuild_reusesBuild() {
        assertEquals(AgentMode.BUILD, resolveNewSessionMode(DefaultSessionMode.REMEMBER_LAST, AgentMode.BUILD))
    }

    @Test
    fun explicitMode_isNullOnlyForRememberLast() {
        assertNull(DefaultSessionMode.REMEMBER_LAST.explicitMode())
        assertEquals(AgentMode.PLAN, DefaultSessionMode.PLAN.explicitMode())
    }
}
