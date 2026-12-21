package com.aicode.feature.agent.domain.session

import android.content.Context
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.repository.ChatSessionRepository
import com.aicode.feature.agent.domain.repository.MessageRepository
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 子会话模式的继承规则：默认继承父会话，自定义子代理的定义只能往更严的方向收。
 *
 * 背景：权限引擎按会话 mode 判定写拦截。若允许定义把 mode 放宽，PLAN 下派一个 `mode: build`
 * 的子代理就能绕过只读限制改文件——业界把「子代理不继承父权限」列为安全漏洞，这里守住它。
 */
class SessionUseCaseModeTest {

    private val useCase = SessionUseCase(
        chatSessionRepository = mockk<ChatSessionRepository>(relaxed = true),
        messageRepository = mockk<MessageRepository>(relaxed = true),
        appContext = mockk<Context>(relaxed = true),
        observationEvents = mockk<ChatObservationEvents>(relaxed = true)
    )

    @Test
    fun child_inheritsParentModeWhenDefinitionSaysNothing() {
        assertEquals(AgentMode.PLAN, useCase.resolveChildMode(null, AgentMode.PLAN))
        assertEquals(AgentMode.BUILD, useCase.resolveChildMode(null, AgentMode.BUILD))
        assertEquals(AgentMode.AUTO, useCase.resolveChildMode(null, AgentMode.AUTO))
    }

    /** PLAN 父会话下，定义写的 BUILD/AUTO 一律降级为 PLAN——这是要堵的那条绕过路径。 */
    @Test
    fun child_cannotWidenBeyondPlanParent() {
        assertEquals(AgentMode.PLAN, useCase.resolveChildMode(AgentMode.BUILD, AgentMode.PLAN))
        assertEquals(AgentMode.PLAN, useCase.resolveChildMode(AgentMode.AUTO, AgentMode.PLAN))
    }

    /** BUILD 父会话下可以收窄到 PLAN，但不能放宽到 AUTO。 */
    @Test
    fun child_canNarrowButNotWidenFromBuildParent() {
        assertEquals(AgentMode.PLAN, useCase.resolveChildMode(AgentMode.PLAN, AgentMode.BUILD))
        assertEquals(AgentMode.BUILD, useCase.resolveChildMode(AgentMode.BUILD, AgentMode.BUILD))
        assertEquals(AgentMode.BUILD, useCase.resolveChildMode(AgentMode.AUTO, AgentMode.BUILD))
    }

    /** AUTO 父会话权限最宽，子代理可自由收窄（AUTO 下弹授权窗反而会打扰用户）。 */
    @Test
    fun child_canNarrowFromAutoParent() {
        assertEquals(AgentMode.PLAN, useCase.resolveChildMode(AgentMode.PLAN, AgentMode.AUTO))
        assertEquals(AgentMode.BUILD, useCase.resolveChildMode(AgentMode.BUILD, AgentMode.AUTO))
        assertEquals(AgentMode.AUTO, useCase.resolveChildMode(AgentMode.AUTO, AgentMode.AUTO))
    }

    /** 端到端：创建子会话时确实写入了压平后的 mode。 */
    @Test
    fun newSubSession_persistsClampedMode() {
        val parent = ChatSession(
            id = "p1",
            title = "parent",
            workspacePath = "~/workspace",
            createdAt = 0,
            updatedAt = 0,
            mode = AgentMode.PLAN
        )

        val child = useCase.newSubSession(
            title = "sub",
            parentId = "p1",
            parent = parent,
            subagentType = "writer",
            mode = AgentMode.BUILD
        )

        assertEquals(AgentMode.PLAN, child.mode)
    }
}
