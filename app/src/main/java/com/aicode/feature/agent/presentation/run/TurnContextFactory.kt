package com.aicode.feature.agent.presentation.run

import com.aicode.core.workspace.model.BrowserWorkspaceToken
import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.model.GoalStatus
import com.aicode.feature.agent.domain.session.MessagePersistenceUseCase
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.domain.subagent.AgentDefinition
import com.aicode.feature.agent.domain.subagent.AgentDefinitionRepository
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.tool.ToolRegistry
import com.aicode.feature.agent.domain.workflow.AgentEvent
import com.aicode.feature.agent.domain.workflow.LlmCallStats
import com.aicode.feature.agent.domain.workflow.SessionRef
import com.aicode.feature.agent.domain.workflow.TurnAttachment
import com.aicode.feature.agent.domain.workflow.TurnPersistence
import com.aicode.feature.agent.domain.workflow.WorkflowTurnContext
import com.aicode.feature.agent.domain.model.AgentAttachment
import com.aicode.feature.agent.domain.model.MessageRole
import com.aicode.feature.agent.domain.permission.PermissionRulesRepository
import com.aicode.feature.agent.domain.permission.deniedWholeTools
import com.aicode.feature.agent.domain.provider.WorkspaceModelPreferences
import com.aicode.feature.agent.data.repository.DefaultModelSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** 一次运行交给工作流的上下文与可用工具集；[goalActive] 记录开轮时会话是否处于目标自主循环。 */
internal data class PreparedTurnContext(
    val context: AgentContext,
    val tools: List<AgentTool>,
    val goalActive: Boolean = false
)

/**
 * 组装各类运行的 [AgentContext]（含其回写端口）与可用工具集：Room 会话轮次、外部会话轮次、标题生成、手动压缩、回滚估算。
 * 会话未绑定模型时的默认模型回退、子代理定义解析与按会话角色的工具过滤也在这里。
 */
@Singleton
class TurnContextFactory @Inject constructor(
    private val toolRegistry: ToolRegistry,
    private val permissionRulesRepository: PermissionRulesRepository,
    private val sessionUseCase: SessionUseCase,
    private val messagePersistenceUseCase: MessagePersistenceUseCase,
    private val llmCallUsageStore: LlmCallUsageStore,
    private val defaultModelSettingsRepository: DefaultModelSettingsRepository,
    private val workspaceModelPreferences: WorkspaceModelPreferences,
    private val agentDefinitionRepository: AgentDefinitionRepository
) {
    /** Room 会话的回写端口：工作流状态、用户续写、模式变更与 LLM 调用记录落库。 */
    fun roomPersistence(sessionId: String): TurnPersistence = object : TurnPersistence {
        override suspend fun persistWorkflowState(state: String?) {
            sessionUseCase.updateWorkflowState(sessionId, state)
        }

        override suspend fun persistUserContinuation(message: AgentMessage.UserMessage) {
            messagePersistenceUseCase.persist(sessionId, MessageRole.USER, message.content, id = message.id)
            messagePersistenceUseCase.invalidateHistory(sessionId)
        }

        override suspend fun publishTransientInstruction(messageId: String, text: String) {
            messagePersistenceUseCase.persist(sessionId, MessageRole.TOOL, text, id = messageId)
        }

        override suspend fun persistMode(mode: AgentMode, modeBeforePlan: AgentMode?) {
            sessionUseCase.updateMode(sessionId, mode.name)
        }

        override suspend fun recordLlmCall(stats: LlmCallStats) {
            llmCallUsageStore.record(sessionId, stats)
        }
    }

    /** 外部会话的回写端口：已提交的事件原样转交插件回调。 */
    fun externalPersistence(onCommittedEvent: suspend (AgentEvent) -> Unit): TurnPersistence = object : TurnPersistence {
        override suspend fun persistWorkflowState(state: String?) {
            onCommittedEvent(AgentEvent.WorkflowStateChanged(state))
        }

        override suspend fun persistUserContinuation(message: AgentMessage.UserMessage) {
            onCommittedEvent(AgentEvent.TransientInstruction(message.id, message.content))
        }

        override suspend fun publishTransientInstruction(messageId: String, text: String) {
            onCommittedEvent(AgentEvent.TransientInstruction(messageId, text))
        }

        override suspend fun persistMode(mode: AgentMode, modeBeforePlan: AgentMode?) {
            onCommittedEvent(AgentEvent.ModeChanged(mode, "workflow"))
        }

        override suspend fun recordLlmCall(stats: LlmCallStats) {
            onCommittedEvent(AgentEvent.ContextUsage(stats.inputTokens, 0, stats.tokensEstimated))
        }
    }

    /** 会话未绑定模型时：先取插件为该会话所在工作区声明的默认模型，再回退「新会话默认模型」。 */
    suspend fun effectiveRoomModel(session: ChatSession): Pair<String?, String?> {
        if (session.providerId.isNullOrBlank() || session.model.isNullOrBlank()) {
            val declared = session.workspaceRef?.let { ref ->
                workspaceModelPreferences.defaultModelFor(ref.backendInstanceId, ref.workspaceId)
            }
            val providerId = declared?.first
                ?: defaultModelSettingsRepository.getDefaultProviderId().takeIf { it.isNotBlank() }
            val model = declared?.second
                ?: defaultModelSettingsRepository.getDefaultModel().takeIf { it.isNotBlank() }
            if (providerId != null && model != null) return providerId to model
        }
        return session.providerId to session.model
    }

    /** 子代理会话按 subagentType 解析定义（含已禁用的）。 */
    suspend fun resolveAgentDefinition(session: ChatSession?): AgentDefinition? =
        withContext(Dispatchers.IO) {
            session?.takeIf { it.parentId != null }?.subagentType?.let { agentDefinitionRepository.findIncludingDisabled(it) }
        }

    /**
     * 按会话角色过滤工具：子代理只留定义允许的，普通会话去掉父子消息工具；目标未激活时隐藏 goalStatus；
     * 最后去掉被整工具禁止的工具（[deniedWholeTools]，禁止即不下发给模型）。
     */
    fun toolsForRoomSession(
        definition: AgentDefinition?,
        isSub: Boolean,
        goalActive: Boolean,
        disabledTools: Set<String>
    ): List<AgentTool> =
        toolRegistry.getAvailableTools().let { all ->
            when {
                definition != null -> {
                    val allowed = definition.filterToolNames(all.map { it.name }).toSet()
                    all.filter { it.name in allowed }
                }
                isSub -> all.filterNot { it.name == AgentDefinition.NESTED_TOOL }
                else -> all.filterNot { it.name == AgentDefinition.PARENT_MESSAGE_TOOL }
            }.filterNot { it.name == if (goalActive) "planMode" else "goalStatus" }
                .filterNot { it.name in disabledTools }
        }

    internal suspend fun forRoomTurn(
        sessionId: String,
        runId: String,
        session: ChatSession?,
        isSub: Boolean,
        history: List<AgentMessage>,
        request: String,
        userMsgId: String,
        currentFile: String?,
        selectedCode: String?,
        workspacePath: String,
        browserToken: BrowserWorkspaceToken?,
        inputImages: List<AgentImage>,
        inputAttachments: List<AgentAttachment>,
        persistence: TurnPersistence
    ): PreparedTurnContext {
        val mode = session?.mode ?: AgentMode.BUILD
        val agentDefinition = resolveAgentDefinition(session)
        val goalActive = session?.goalStatus == GoalStatus.ACTIVE
        val context = AgentContext(
            currentFile = currentFile,
            selectedCode = selectedCode,
            projectRoot = workspacePath,
            language = currentFile?.let { detectLanguage(it) },
            history = history,
            inputImages = inputImages,
            sessionId = sessionId,
            inputMessageId = userMsgId,
            lastInputTokens = session?.lastInputTokens ?: 0,
            mode = mode,
            modeBeforePlan = session?.modeBeforePlan,
            goal = session?.goal,
            goalStatus = session?.goalStatus,
            reasoningEffort = session?.reasoningEffort?.apiValue,
            fastMode = session?.fastMode ?: false,
            agentDefinition = agentDefinition,
            browserWorkspaceToken = browserToken,
            turn = WorkflowTurnContext(
                runId = runId,
                sessionRef = SessionRef.Room(sessionId),
                providerId = session?.providerId,
                model = session?.model,
                workflowState = session?.workflowState,
                permissionMode = if (goalActive) AgentMode.AUTO else mode,
                persistence = persistence,
                rawUserRequest = request,
                attachments = inputAttachments.map { it.toTurnAttachment() }
            )
        )
        return PreparedTurnContext(
            context,
            toolsForRoomSession(agentDefinition, isSub, goalActive, deniedToolsFor(workspacePath)),
            goalActive
        )
    }

    /** 该工作区生效规则（项目 + 全局）中被整工具禁止的工具名。 */
    private suspend fun deniedToolsFor(workspacePath: String): Set<String> =
        permissionRulesRepository.loadEffectiveForProject(permissionRulesRepository.captureProject(workspacePath))
            .deniedWholeTools()

    internal suspend fun forExternalTurn(
        sessionId: String,
        runId: String,
        sessionRef: SessionRef,
        request: String,
        history: List<AgentMessage>,
        inputImages: List<AgentImage>,
        inputAttachments: List<AgentAttachment>,
        providerId: String?,
        model: String?,
        reasoningEffort: String?,
        mode: AgentMode,
        workflowState: String?,
        workspacePath: String,
        browserToken: BrowserWorkspaceToken?,
        persistence: TurnPersistence
    ): PreparedTurnContext {
        val context = AgentContext(
            currentFile = null,
            selectedCode = null,
            projectRoot = workspacePath,
            language = null,
            history = history,
            inputImages = inputImages,
            sessionId = sessionId,
            inputMessageId = UUID.randomUUID().toString(),
            mode = mode,
            reasoningEffort = reasoningEffort,
            browserWorkspaceToken = browserToken,
            turn = WorkflowTurnContext(
                runId = runId,
                sessionRef = sessionRef,
                providerId = providerId,
                model = model,
                workflowState = workflowState,
                permissionMode = mode,
                persistence = persistence,
                rawUserRequest = request,
                attachments = inputAttachments.map { it.toTurnAttachment() }
            )
        )
        val disabledTools = deniedToolsFor(workspacePath)
        val tools = toolRegistry.getAvailableTools()
            .filterNot { it.name == AgentDefinition.PARENT_MESSAGE_TOOL }
            .filterNot { it.name == "goalStatus" }
            .filterNot { it.name in disabledTools }
        return PreparedTurnContext(context, tools)
    }

    /** 回滚后估算上下文用量：以重放后的历史为输入，不绑定持久化。 */
    internal suspend fun forEstimate(
        session: ChatSession,
        history: List<AgentMessage>,
        workspacePath: String
    ): PreparedTurnContext {
        val definition = resolveAgentDefinition(session)
        val (providerId, model) = effectiveRoomModel(session)
        val context = AgentContext(
            currentFile = null,
            selectedCode = null,
            projectRoot = workspacePath,
            language = null,
            history = history,
            sessionId = session.id,
            mode = session.mode,
            goal = session.goal,
            goalStatus = session.goalStatus,
            agentDefinition = definition,
            turn = WorkflowTurnContext(
                runId = "",
                sessionRef = SessionRef.Room(session.id),
                providerId = providerId,
                model = model,
                workflowState = session.workflowState,
                permissionMode = session.mode,
                persistence = TurnPersistence.Noop
            )
        )
        return PreparedTurnContext(
            context,
            toolsForRoomSession(
                definition,
                session.parentId != null,
                session.goalStatus == GoalStatus.ACTIVE,
                deniedToolsFor(workspacePath)
            ),
            session.goalStatus == GoalStatus.ACTIVE
        )
    }

    fun forCompaction(
        session: ChatSession?,
        sessionId: String,
        workspacePath: String,
        persistence: TurnPersistence
    ): AgentContext {
        val mode = session?.mode ?: AgentMode.BUILD
        return AgentContext(
            currentFile = null,
            selectedCode = null,
            projectRoot = workspacePath,
            language = null,
            sessionId = sessionId,
            mode = mode,
            turn = WorkflowTurnContext(
                runId = UUID.randomUUID().toString(),
                sessionRef = SessionRef.Room(sessionId),
                providerId = session?.providerId,
                model = session?.model,
                workflowState = session?.workflowState,
                permissionMode = mode,
                persistence = persistence
            )
        )
    }

    fun forTitle(
        session: ChatSession?,
        sessionId: String,
        workspacePath: String,
        persistence: TurnPersistence
    ): AgentContext {
        val mode = session?.mode ?: AgentMode.BUILD
        return AgentContext(
            currentFile = null,
            selectedCode = null,
            projectRoot = workspacePath,
            language = null,
            sessionId = sessionId,
            mode = mode,
            turn = WorkflowTurnContext(
                runId = UUID.randomUUID().toString(),
                sessionRef = SessionRef.Room(sessionId),
                providerId = session?.providerId,
                model = session?.model,
                workflowState = session?.workflowState,
                permissionMode = mode,
                persistence = persistence
            )
        )
    }

    fun detectLanguage(filePath: String): String {
        return when (filePath.substringAfterLast(".").lowercase()) {
            "kt", "kotlin" -> "kotlin"
            "java" -> "java"
            "dart" -> "dart"
            "py" -> "python"
            "js" -> "javascript"
            "ts" -> "typescript"
            "tsx" -> "typescript"
            "jsx" -> "javascript"
            "go" -> "go"
            "rs" -> "rust"
            else -> "text"
        }
    }

    private fun AgentAttachment.toTurnAttachment(): TurnAttachment = TurnAttachment(
        fileName = fileName,
        containerPath = containerPath,
        localPath = localPath,
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        isImage = isImage
    )
}
