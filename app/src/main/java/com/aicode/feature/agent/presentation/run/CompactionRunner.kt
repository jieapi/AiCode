package com.aicode.feature.agent.presentation.run

import android.content.Context
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.session.MessagePersistenceUseCase
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.domain.workflow.AgentEvent
import com.aicode.feature.agent.domain.workflow.AgentWorkflowRegistry
import com.aicode.feature.agent.domain.model.COMPACTION_FAILURE_TOOL_NAME
import com.aicode.feature.agent.domain.model.MessageRole
import com.aicode.feature.execution.domain.BackendExecutionContext
import kotlinx.coroutines.CancellationException

/**
 * /compress：手动压缩当前会话上下文。压缩失败原因与「无需压缩」的提示都落为会话消息；
 * 命令占用、取消与队列接续由 [AgentRunManager] 掌握。
 */
internal class CompactionRunner(
    private val context: Context,
    private val workflowRegistry: AgentWorkflowRegistry,
    private val sessionUseCase: SessionUseCase,
    private val messagePersistenceUseCase: MessagePersistenceUseCase,
    private val turnContextFactory: TurnContextFactory,
    private val stream: RunStreamState
) {
    suspend fun run(sessionId: String) {
        stream.clearStreamingAssistant(sessionId)
        stream.setCompacting(sessionId, true)
        var failed = false
        try {
            val session = sessionUseCase.getSessionById(sessionId)
            val workspacePath = BackendExecutionContext.binding()?.workspace?.path ?: session?.workspacePath.orEmpty()
            val compactionContext = turnContextFactory.forCompaction(
                session = session,
                sessionId = sessionId,
                workspacePath = workspacePath,
                persistence = turnContextFactory.roomPersistence(sessionId)
            )
            val changed = workflowRegistry.resolve(session?.workflowId).compactSession(compactionContext) { event ->
                when (event) {
                    is AgentEvent.CompactionStarted -> stream.setCompacting(sessionId, true)
                    AgentEvent.CompactionFinished -> {
                        stream.setCompacting(sessionId, false)
                        if (!failed) stream.clearUsage(sessionId)
                    }
                    is AgentEvent.CompactionFailed -> {
                        failed = true
                        stream.setCompacting(sessionId, false)
                        messagePersistenceUseCase.persist(
                            sessionId = sessionId,
                            role = MessageRole.TOOL,
                            content = event.reason,
                            toolName = COMPACTION_FAILURE_TOOL_NAME,
                            isError = true
                        )
                    }
                    else -> {}
                }
            }
            if (!failed && !changed) {
                messagePersistenceUseCase.persist(
                    sessionId = sessionId,
                    role = MessageRole.ASSISTANT,
                    content = context.getString(R.string.agent_context_no_compaction)
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.e(TAG, "手动压缩失败: session=$sessionId", e)
            messagePersistenceUseCase.persist(
                sessionId = sessionId,
                role = MessageRole.ASSISTANT,
                content = context.getString(R.string.agent_compaction_failed, e.message)
            )
        } finally {
            stream.setCompacting(sessionId, false)
        }
    }

    private companion object {
        // 日志标签沿用拆分前的名字，既有日志过滤仍能命中。
        const val TAG = "AgentRunManager"
    }
}
