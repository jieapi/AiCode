package com.aicode.feature.agent.presentation.input

import com.aicode.feature.agent.domain.command.SlashCommandContext
import com.aicode.feature.agent.domain.command.SlashCommandRegistry
import com.aicode.feature.agent.domain.skill.Skill
import com.aicode.feature.agent.presentation.run.AgentRunManager
import com.aicode.feature.agent.presentation.session.SessionCoordinator
import javax.inject.Inject

/**
 * 斜杠命令在当前会话上的执行上下文：命令只拿到本接口暴露的最小能力，不持有聊天页 ViewModel。
 *
 * 运行中的斜杠命令仍由 [AgentRunManager] 为每次执行构造绑定会话的上下文；本实现供 Hilt 注入的
 * 调用方在当前选中会话上触发命令。
 */
class SlashCommandContextImpl @Inject constructor(
    private val agentRunManager: AgentRunManager,
    private val sessionCoordinator: SessionCoordinator
) : SlashCommandContext {

    private val currentSessionId: String? get() = sessionCoordinator.currentSessionId.value

    override fun compactCurrentSession() {
        val sessionId = currentSessionId ?: return
        agentRunManager.compactSession(sessionId)
    }

    override fun showUsage() {
        val sessionId = currentSessionId ?: return
        agentRunManager.showUsage(sessionId)
    }

    override fun initProject(prompt: String) {
        val sessionId = currentSessionId ?: return
        agentRunManager.enqueueAgentRequest(
            request = prompt,
            projectRoot = sessionCoordinator.currentWorkspace.value,
            targetSessionId = sessionId,
            isAutoTrigger = true
        )
    }

    override fun runSkill(skill: Skill, args: String) {
        val sessionId = currentSessionId ?: return
        agentRunManager.enqueueAgentRequest(
            request = SlashCommandRegistry.buildSkillPrompt(skill, args),
            projectRoot = sessionCoordinator.currentWorkspace.value,
            targetSessionId = sessionId,
            isAutoTrigger = true
        )
    }

    override fun setSessionGoal(rawArgs: String) {
        val sessionId = currentSessionId ?: return
        agentRunManager.setSessionGoal(sessionId, rawArgs, sessionCoordinator.currentWorkspace.value)
    }
}
