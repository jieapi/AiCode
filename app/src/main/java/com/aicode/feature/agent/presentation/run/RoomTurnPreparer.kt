package com.aicode.feature.agent.presentation.run

import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.checkpoint.CheckpointManager
import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.notification.AgentNotificationCenter
import com.aicode.feature.agent.domain.session.MessagePersistenceUseCase
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.domain.workflow.AgentWorkflowRegistry
import com.aicode.feature.agent.domain.model.AgentAttachment
import com.aicode.feature.agent.domain.model.MessageRole
import com.aicode.feature.execution.domain.BackendExecutionContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Room 会话一轮开跑前的准备结果。 */
internal data class RoomTurnSetup(
    val session: ChatSession?,
    val turn: PreparedTurnContext,
    /** 首轮标题生成：等第一段可见内容到达后再启动，避免为空回复浪费一次调用。 */
    val pendingTitleRequest: (() -> Unit)?
)

/**
 * Room 会话一轮开跑前的准备：补齐会话默认模型、构建历史、落库用户消息、建检查点并组装工作流上下文。
 * 运行准入、状态切换与收尾仍由 [AgentRunManager] 掌握。
 */
@Singleton
class RoomTurnPreparer @Inject constructor(
    private val sessionUseCase: SessionUseCase,
    private val messagePersistenceUseCase: MessagePersistenceUseCase,
    private val checkpointManager: CheckpointManager,
    private val agentNotificationCenter: AgentNotificationCenter,
    private val workflowRegistry: AgentWorkflowRegistry,
    private val turnContextFactory: TurnContextFactory
) {
    /** 会话未绑定模型时写入「新会话默认模型」；返回补齐前的会话快照供后续步骤使用。 */
    suspend fun bindDefaultModel(sessionId: String): ChatSession? {
        val currentSession = sessionUseCase.getSessionById(sessionId)
        if (currentSession != null && (currentSession.providerId.isNullOrBlank() || currentSession.model.isNullOrBlank())) {
            val (providerId, model) = turnContextFactory.effectiveRoomModel(currentSession)
            if (!providerId.isNullOrBlank() && !model.isNullOrBlank()) {
                sessionUseCase.updateProviderModel(sessionId, providerId, model)
            }
        }
        return currentSession
    }

    internal suspend fun prepare(
        scope: CoroutineScope,
        sessionId: String,
        runContext: RunContext,
        runId: String,
        currentSession: ChatSession?,
        request: String,
        modelRequest: String,
        currentFile: String?,
        selectedCode: String?,
        inputImages: List<AgentImage>,
        inputAttachments: List<AgentAttachment>,
        isAutoTrigger: Boolean,
        persistUserMessage: Boolean,
        userMessageId: String? = null,
        skipTitleUpdate: Boolean,
        notificationSeqs: List<Long>
    ): RoomTurnSetup {
        val historyStartedNs = System.nanoTime()
        FileLogger.memoryCheckpoint(
            TAG,
            "history.start",
            details = "operation=$historyStartedNs requestChars=${request.length} attachments=${inputAttachments.size}"
        )
        val history = messagePersistenceUseCase.buildHistory(sessionId, SessionUseCase.PENDING_TOOL_MARKER)
        FileLogger.memoryCheckpoint(
            TAG,
            "history.ready",
            elapsedMs = (System.nanoTime() - historyStartedNs) / 1_000_000,
            details = "operation=$historyStartedNs messages=${history.size}"
        )
        val isFirst = history.isEmpty()

        val userMsgId = userMessageId ?: UUID.randomUUID().toString()
        var pendingTitleRequest: (() -> Unit)? = null
        if (!persistUserMessage) {
            // 目标续跑等内部轮次：不落库、不建检查点。
        } else if (!isAutoTrigger) {
            if (notificationSeqs.isEmpty()) {
                messagePersistenceUseCase.persist(
                    sessionId, MessageRole.USER, request, id = userMsgId, attachments = inputAttachments
                )
            } else {
                withContext(NonCancellable) {
                    messagePersistenceUseCase.persist(
                        sessionId, MessageRole.USER, request, id = userMsgId, attachments = inputAttachments
                    )
                    agentNotificationCenter.ack(sessionId, notificationSeqs)
                }
            }
            checkpointManager.createCheckpoint(sessionId, userMsgId, request)
            if (isFirst && !skipTitleUpdate) {
                sessionUseCase.updateTitle(sessionId, sessionUseCase.deriveTitle(request))
                pendingTitleRequest = {
                    scope.launch(BackendExecutionContext.bind(runContext.backend, runContext.workspace)) {
                        workflowRegistry.resolve(currentSession?.workflowId)
                            .generateTitle(
                                turnContextFactory.forTitle(
                                    session = currentSession,
                                    sessionId = sessionId,
                                    workspacePath = runContext.workspacePath,
                                    persistence = turnContextFactory.roomPersistence(sessionId)
                                ),
                                request
                            )?.let {
                                sessionUseCase.updateTitle(sessionId, it)
                            }
                    }
                }
            }
        } else {
            messagePersistenceUseCase.persist(
                sessionId, MessageRole.USER, modelRequest, id = userMsgId, attachments = inputAttachments
            )
        }
        messagePersistenceUseCase.invalidateHistory(sessionId)
        sessionUseCase.touch(sessionId, messagePersistenceUseCase.nextTimestamp())

        val session = sessionUseCase.getSessionById(sessionId)
        val turn = turnContextFactory.forRoomTurn(
            sessionId = sessionId,
            runId = runId,
            session = session,
            isSub = currentSession?.parentId != null,
            history = history,
            request = request,
            userMsgId = userMsgId,
            currentFile = currentFile,
            selectedCode = selectedCode,
            workspacePath = runContext.workspacePath,
            browserToken = runContext.browserToken,
            inputImages = inputImages,
            inputAttachments = inputAttachments,
            persistence = turnContextFactory.roomPersistence(sessionId)
        )
        return RoomTurnSetup(
            session = session,
            turn = turn,
            pendingTitleRequest = pendingTitleRequest
        )
    }

    private companion object {
        // 日志标签沿用拆分前的名字，既有日志过滤仍能命中。
        const val TAG = "AgentRunManager"
    }
}
