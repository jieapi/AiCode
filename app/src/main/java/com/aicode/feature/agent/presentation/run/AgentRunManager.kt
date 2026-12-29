package com.aicode.feature.agent.presentation.run

import android.content.Context
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.core.util.runCancellationSafeTail
import com.aicode.core.util.toUserMessage
import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.feature.agent.domain.command.SlashCommandContext
import com.aicode.feature.agent.domain.command.SlashCommandRegistry
import com.aicode.feature.agent.domain.command.SlashCommandRegistry.ResolvedCommand
import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.model.GoalStatus
import com.aicode.feature.agent.domain.notification.AgentNotificationCenter
import com.aicode.feature.agent.domain.notification.AgentNotificationFormatter
import com.aicode.feature.agent.domain.notification.AgentNotificationKind
import com.aicode.feature.agent.domain.notification.NotificationOutcome
import com.aicode.feature.agent.domain.notification.PendingNotification
import com.aicode.feature.agent.domain.preferences.AgentRuntimeSettings
import com.aicode.feature.agent.domain.repository.ChatSessionRepository
import com.aicode.feature.agent.domain.repository.MessageRepository
import com.aicode.feature.agent.domain.skill.Skill
import com.aicode.feature.agent.domain.session.AgentChatRequest
import com.aicode.feature.agent.domain.session.AgentChatRequestBus
import com.aicode.feature.agent.domain.session.AgentRunStateStore
import com.aicode.feature.agent.domain.session.ChatObservationEvents
import com.aicode.feature.agent.domain.session.MessagePersistenceUseCase
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.domain.subagent.SubAgentEvent
import com.aicode.feature.agent.domain.subagent.SubAgentEventBus
import com.aicode.feature.agent.domain.subagent.SubAgentEventType
import com.aicode.feature.agent.domain.tool.ToolPermissionManager
import com.aicode.feature.agent.domain.workflow.AgentEvent
import com.aicode.feature.agent.domain.workflow.AgentWorkflowRegistry
import com.aicode.feature.agent.domain.workflow.ContextUsageEstimate
import com.aicode.feature.agent.domain.workflow.SessionRef
import com.aicode.feature.agent.domain.model.AgentAttachment
import com.aicode.feature.agent.presentation.AgentUIState
import com.aicode.feature.agent.domain.model.MessageRole
import com.aicode.feature.agent.presentation.QueuedRequest
import com.aicode.feature.agent.presentation.SubAgentCardState
import com.aicode.feature.agent.presentation.SubAgentCardStatus
import com.aicode.feature.agent.presentation.WorkflowStatus
import com.aicode.feature.execution.domain.BackendExecutionContext
import com.aicode.feature.execution.domain.TabFinishedEvent
import com.aicode.feature.execution.domain.TerminalSessionProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

sealed interface RewindContextUsage {
    class Calculating : RewindContextUsage
    data class Ready(
        val estimate: ContextUsageEstimate,
        val workspaceRef: WorkspaceRef?,
        val workspacePath: String
    ) : RewindContextUsage
}

/**
 * 进程级 AI 执行器：承载 agent 运行态与执行协程，不随 Activity 重建销毁。
 *
 * 本类只做编排——准入与 job 登记、请求队列消费、停止与回滚的生命周期、斜杠命令路由与各类接续；
 * 运行态展示由 [RunStreamState] 持有，通知由 [RunNotifier] 发出，一轮内部的事件翻译与落库交给
 * [RoomTurnCollector] / [ExternalTurnCollector]。
 *
 * 聊天页在 Activity 重建后通过 ViewModel 重新订阅这里的 StateFlow，接上进行中的流式输出与工具进度；
 * 进程被杀时运行态随之丢失（不在本类处理）。
 */
@Singleton
class AgentRunManager @Inject constructor(
    private val workflowRegistry: AgentWorkflowRegistry,
    private val messageRepository: MessageRepository,
    private val chatSessionRepository: ChatSessionRepository,
    private val toolPermissionManager: ToolPermissionManager,
    private val sessionUseCase: SessionUseCase,
    private val messagePersistenceUseCase: MessagePersistenceUseCase,
    private val slashCommandRegistry: SlashCommandRegistry,
    private val agentChatRequestBus: AgentChatRequestBus,
    private val agentRunStateStore: AgentRunStateStore,
    private val terminalSessionProvider: TerminalSessionProvider,
    private val generalSettingsRepository: AgentRuntimeSettings,
    private val subAgentEventBus: SubAgentEventBus,
    private val agentNotificationCenter: AgentNotificationCenter,
    private val observationEvents: ChatObservationEvents,
    private val runNotifier: RunNotifier,
    private val runKeepalive: RunKeepalive,
    private val runContextResolver: RunContextResolver,
    private val turnContextFactory: TurnContextFactory,
    private val llmCallUsageStore: LlmCallUsageStore,
    private val roomTurnPreparer: RoomTurnPreparer,
    private val stoppedRunPersistence: StoppedRunPersistence,
    @ApplicationContext private val context: Context
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val sessionJobs = ConcurrentHashMap<String, Job>()
    private val externalSessionIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val commandJobs = ConcurrentHashMap<String, Job>()
    private val localJobs = mutableMapOf<String, MutableSet<Job>>()
    private val rewindingSessions = MutableStateFlow<Set<String>>(emptySet())

    /**
     * 已点「停止」但 job 尚未真正退出的会话。
     *
     * 用户停止时 UI 立刻切到 Idle（见 [stopAgentSession]），准入判定却不能跟着立刻放行——
     * 旧 job 的 finally 还在落库，放行新 run 会重现「同会话并发多个 run」（issue #81）。
     * 这段真空期里进来的请求照常入队，但由 [processNextInQueue] 在旧 job 结束时立刻消费，
     * 队列面板据此展示「正在停止上一轮」而不是常规排队，避免用户误以为消息被丢弃。
     */
    private val _cancellingSessions = MutableStateFlow<Set<String>>(emptySet())
    val cancellingSessions: StateFlow<Set<String>> = _cancellingSessions.asStateFlow()

    private val requestQueue = RequestQueue()

    /** 各会话的待执行请求；准入与消费时机见 [processNextInQueue]。 */
    val queuedRequests: StateFlow<Map<String, List<QueuedRequest>>> = requestQueue.requests

    private val stream = RunStreamState(context)

    val agentStates: StateFlow<Map<String, AgentUIState>> = stream.agentStates

    val completedSessions: StateFlow<Set<String>> = stream.completedSessions

    val runningTools = stream.runningTools

    val preparingTools = stream.preparingTools

    val compactingSessions = stream.compactingSessions

    val contextUsages = stream.contextUsages

    private val _rewindContextUsages = MutableStateFlow<Map<String, RewindContextUsage>>(emptyMap())
    val rewindContextUsages: StateFlow<Map<String, RewindContextUsage>> = _rewindContextUsages.asStateFlow()

    val llmCallEvents = stream.llmCallEvents

    val reasoningDurationEvents = stream.reasoningDurationEvents

    val streamingAssistants = stream.streamingAssistants

    fun acknowledgeRenderedAssistant(sessionId: String, messageId: String) {
        stream.acknowledgeRenderedAssistant(sessionId, messageId)
    }

    fun setSelectedLocalSession(ownerToken: Any, sessionId: String?) {
        stream.setSelectedLocalSession(ownerToken, sessionId)
    }

    val retryStates = stream.retryStates

    val requestQueueStates = stream.requestQueueStates

    val keySwitchStates = stream.keySwitchStates

    private val _runningCommandSessions = MutableStateFlow<Set<String>>(emptySet())
    val runningCommandSessions: StateFlow<Set<String>> = _runningCommandSessions.asStateFlow()

    /** UI 请求（切换会话/写草稿/删除会话）：运行器不持有 UI 状态，转发给聊天页处理。 */
    private val _uiRequests = MutableSharedFlow<AgentChatRequest>(extraBufferCapacity = 32)
    val uiRequests: SharedFlow<AgentChatRequest> = _uiRequests.asSharedFlow()

    // 准入和登记共用 sessionJobs 锁，回滚持有占用直到旧任务退出并提交截断。
    private fun isSessionBusy(sessionId: String): Boolean =
        sessionJobs[sessionId]?.isCompleted == false || sessionId in _runningCommandSessions.value ||
            sessionId in rewindingSessions.value

    private fun trackLocalJob(sessionId: String, job: Job) {
        localJobs.getOrPut(sessionId) { mutableSetOf() }.add(job)
        job.invokeOnCompletion {
            synchronized(sessionJobs) {
                localJobs[sessionId]?.let { jobs ->
                    jobs.remove(job)
                    if (jobs.isEmpty()) localJobs.remove(sessionId)
                }
            }
        }
    }

    private val chatRequestConsumerId = UUID.randomUUID().toString()

    private val goalCoordinator = GoalCoordinator(
        context = context,
        scope = scope,
        sessionUseCase = sessionUseCase,
        messagePersistenceUseCase = messagePersistenceUseCase,
        generalSettingsRepository = generalSettingsRepository,
        observationEvents = observationEvents,
        resolveRunContext = ::resolveGoalRunContext,
        rejectRun = ::rejectRun,
        enqueueGoalTurn = ::enqueueGoalTurn,
        hasQueuedRequests = { sessionId -> requestQueue.head(sessionId) != null }
    )

    private val subAgentEventCoordinator = SubAgentEventCoordinator(
        scope = scope,
        sessionUseCase = sessionUseCase,
        subAgentEventBus = subAgentEventBus,
        messageRepository = messageRepository,
        context = context,
        startRun = ::startSubAgentRun,
        deliverEvent = ::deliverSystemEvent,
        isSessionActive = ::isSessionRunning
    )
    val subAgentCards: StateFlow<Map<String, SubAgentCardState>> get() = subAgentEventCoordinator.subAgentCards

    private val compactionRunner = CompactionRunner(
        context = context,
        workflowRegistry = workflowRegistry,
        sessionUseCase = sessionUseCase,
        messagePersistenceUseCase = messagePersistenceUseCase,
        turnContextFactory = turnContextFactory,
        stream = stream
    )

    @Volatile
    private var started = false

    fun started(sessionId: String, workspaceRef: WorkspaceRef? = null) =
        agentRunStateStore.started(sessionId, workspaceRef)

    fun isSessionRunning(sessionId: String): Boolean = sessionJobs[sessionId]?.isActive == true

    fun hasActiveSessions(sessionIds: Collection<String>): Boolean =
        sessionIds.any { sessionJobs[it]?.isActive == true }

    fun activeSessionIds(): Set<String> = sessionJobs.filterValues { it.isActive }.keys

    private suspend fun resolveGoalRunContext(sessionId: String): RunContext? = runContextResolver.resolve(sessionId)

    /** 运行上下文不可用：显式报错并清空该会话的排队请求，避免表单在错误项目里继续执行。 */
    private fun rejectRun(sessionId: String): Job {
        stream.setState(sessionId, AgentUIState.Error(context.getString(R.string.chat_workspace_unavailable)))
        requestQueue.clear(sessionId)
        return Job().apply { complete() }
    }

    /** 进程启动时拉起订阅；重复调用幂等。 */
    fun start() {
        if (started) return
        started = true
        agentChatRequestBus.attach(chatRequestConsumerId)
        scope.launch {
            try {
                while (true) {
                    val request = agentChatRequestBus.receive()
                    try {
                        handleAgentChatRequest(request)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        FileLogger.w(TAG, "处理插件会话请求失败: $request", e)
                    }
                }
            } finally {
                agentChatRequestBus.detach(chatRequestConsumerId)
            }
        }

        scope.launch {
            terminalSessionProvider.tabFinishedEvents.collect { event ->
                handleBackgroundCommandFinished(event)
            }
        }

        runNotifier.start()
        runNotifier.observeRunningSessions(
            agentStates = stream.agentStates,
            runningTools = stream.runningTools,
            preparingTools = stream.preparingTools,
            compactingSessions = stream.compactingSessions
        )

        scope.launch {
            subAgentEventBus.events.collect { event ->
                when (event.type) {
                    SubAgentEventType.SPAWNED -> {
                        subAgentEventCoordinator.markSubAgentRunning(event.subSessionId)
                        subAgentEventCoordinator.spawnSubAgentWorkflow(event)
                    }
                    SubAgentEventType.STOPPED -> {
                        subAgentEventCoordinator.markSubAgentFinished(event.subSessionId, SubAgentCardStatus.STOPPED)
                        stopAgentSession(event.subSessionId)
                    }
                    SubAgentEventType.DELETED -> {
                        subAgentEventCoordinator.markSubAgentFinished(event.subSessionId, SubAgentCardStatus.STOPPED)
                        clearSessionRuntimeState(event.subSessionId)
                    }
                    SubAgentEventType.COMPLETED, SubAgentEventType.FAILED -> {
                        subAgentEventCoordinator.enqueueSubAgentNotification(event)
                    }
                    SubAgentEventType.MESSAGE_FROM_PARENT -> subAgentEventCoordinator.deliverMessageToSubAgent(event)
                    SubAgentEventType.MESSAGE_FROM_SUB -> subAgentEventCoordinator.deliverMessageToParent(event)
                }
            }
        }
    }

    fun enqueueAgentRequest(
        request: String,
        modelRequest: String = request,
        currentFile: String? = null,
        selectedCode: String? = null,
        projectRoot: String = "",
        inputImages: List<AgentImage> = emptyList(),
        inputAttachments: List<AgentAttachment> = emptyList(),
        isAutoTrigger: Boolean = false,
        persistUserMessage: Boolean = true,
        targetSessionId: String? = null,
        messageId: String? = null
    ) {
        val sid = targetSessionId ?: return
        val started = executeAgentRequestStream(
            request = request,
            modelRequest = modelRequest,
            currentFile = currentFile,
            selectedCode = selectedCode,
            projectRoot = projectRoot,
            inputImages = inputImages,
            inputAttachments = inputAttachments,
            targetSessionId = sid,
            isAutoTrigger = isAutoTrigger,
            persistUserMessage = persistUserMessage,
            messageId = messageId
        )
        if (started != null) return
        val req = QueuedRequest(
            id = messageId ?: UUID.randomUUID().toString(),
            request = request,
            modelRequest = modelRequest,
            currentFile = currentFile,
            selectedCode = selectedCode,
            projectRoot = projectRoot,
            inputImages = inputImages,
            inputAttachments = inputAttachments,
            isAutoTrigger = isAutoTrigger,
            persistUserMessage = persistUserMessage
        )
        requestQueue.add(sid, req)
        publishQueueChanged(sid)
        // 入队期间阻塞方可能刚好结束并已走完消费队列的步骤，这里复查一次避免请求滞留。
        processNextInQueue(sid)
    }

    fun removeQueuedRequest(sessionId: String, id: String) {
        requestQueue.remove(sessionId, id)
        publishQueueChanged(sessionId)
    }

    fun moveQueuedRequest(sessionId: String, fromIndex: Int, toIndex: Int) {
        requestQueue.move(sessionId, fromIndex, toIndex)
    }

    fun updateQueuedRequest(sessionId: String, id: String, newText: String) {
        requestQueue.updateText(sessionId, id, newText)
        publishQueueChanged(sessionId)
    }

    fun clearQueuedRequests(sessionId: String) {
        requestQueue.clear(sessionId)
        publishQueueChanged(sessionId)
    }

    private fun publishQueueChanged(sessionId: String) {
        observationEvents.queueChanged(sessionId, observationEvents.captureWorkspaceRef())
    }

    fun interjectQueuedRequest(sessionId: String, id: String) {
        val req = requestQueue.find(sessionId, id) ?: return
        requestQueue.remove(sessionId, id)
        deliverSystemEvent(
            sessionId,
            PendingNotification(
                kind = AgentNotificationKind.USER_MESSAGE,
                sourceId = sessionId,
                title = "",
                outcome = NotificationOutcome.COMPLETED,
                message = req.request,
                userMessageId = req.id
            )
        )
    }

    /**
     * 插件跨会话插话：目标会话空闲时按普通发送直接开一轮（保留排队语义）；
     * 忙碌时不进请求队列，改走用户插话通知——下一批工具结果搭车送达，本轮无工具调用则结束后开新一轮。
     */
    private fun interjectMessage(request: AgentChatRequest.Send) {
        if (!isSessionBusy(request.sessionId)) {
            enqueueAgentRequest(
                request = request.text,
                projectRoot = request.workspacePath,
                inputAttachments = request.attachments,
                targetSessionId = request.sessionId,
                messageId = request.messageId
            )
            return
        }
        deliverSystemEvent(
            request.sessionId,
            PendingNotification(
                kind = AgentNotificationKind.USER_MESSAGE,
                sourceId = request.sessionId,
                title = "",
                outcome = NotificationOutcome.COMPLETED,
                message = request.text,
                userMessageId = request.messageId
            )
        )
    }

    private fun processNextInQueue(sessionId: String) = synchronized(sessionJobs) {
        val next = requestQueue.head(sessionId) ?: return@synchronized
        // 先准入再出队：会话仍被占用时请求留在队列里，由占用方结束时的 finally/finishCommand 继续消费。
        executeAgentRequestStream(
            request = next.request,
            modelRequest = next.modelRequest,
            currentFile = next.currentFile,
            selectedCode = next.selectedCode,
            projectRoot = next.projectRoot,
            inputImages = next.inputImages,
            inputAttachments = next.inputAttachments,
            targetSessionId = sessionId,
            isAutoTrigger = next.isAutoTrigger,
            persistUserMessage = next.persistUserMessage,
            messageId = next.id
        ) ?: return@synchronized
        requestQueue.remove(sessionId, next.id)
        publishQueueChanged(sessionId)
    }

    /** 命令执行结束后的接续：清理命令占用并按需启动后续动作或消费队列。 */
    fun onCommandFinished(sessionId: String) {
        finishCommand(sessionId, cancelled = false, followUp = null)
    }

    private fun startCommand(sessionId: String, job: Job): Boolean = synchronized(sessionJobs) {
        if (isSessionBusy(sessionId)) {
            job.cancel()
            return@synchronized false
        }
        _runningCommandSessions.update { it + sessionId }
        _rewindContextUsages.update { it - sessionId }
        stream.setCommandRunning(sessionId, true)
        commandJobs[sessionId] = job
        trackLocalJob(sessionId, job)
        job.start()
        true
    }

    private fun finishCommand(sessionId: String, cancelled: Boolean, followUp: (() -> Unit)?, owner: Job? = null) {
        synchronized(sessionJobs) {
            if (owner != null && !commandJobs.remove(sessionId, owner)) return
            _runningCommandSessions.update { it - sessionId }
            stream.setCommandRunning(sessionId, false)
            if (cancelled || sessionId in rewindingSessions.value) return
            if (followUp != null) {
                followUp()
                return
            }
        }
        flushPendingNotifications(sessionId)
        processNextInQueue(sessionId)
    }

    suspend fun withSessionRewind(sessionId: String, rewind: suspend () -> Unit): Boolean {
        val runContext = runContextResolver.resolve(sessionId) ?: return false
        val jobs = synchronized(sessionJobs) {
            if (sessionId in rewindingSessions.value) return false
            rewindingSessions.update { it + sessionId }
            requestQueue.clear(sessionId)
            localJobs[sessionId].orEmpty().toList()
        }
        try {
            agentNotificationCenter.clear(sessionId)
            jobs.forEach { it.cancel() }
            withContext(NonCancellable) { jobs.forEach { it.join() } }
            synchronized(sessionJobs) {
                sessionJobs.remove(sessionId)
                commandJobs.remove(sessionId)
                _runningCommandSessions.update { it - sessionId }
                stream.resetForRewind(sessionId)
                _rewindContextUsages.update { it - sessionId }
            }
            currentCoroutineContext().ensureActive()
            return withContext(BackendExecutionContext.bind(runContext.backend, runContext.workspace)) {
                runContextResolver.checkActiveBackend()
                rewind()
                true
            }
        } finally {
            synchronized(sessionJobs) { rewindingSessions.update { it - sessionId } }
            flushPendingNotifications(sessionId)
            processNextInQueue(sessionId)
        }
    }

    internal fun estimateRewoundContext(sessionId: String): Job {
        val calculating = RewindContextUsage.Calculating()
        synchronized(sessionJobs) {
            _rewindContextUsages.update { it + (sessionId to calculating) }
        }
        val inherited = BackendExecutionContext.binding()
        val launchContext = if (inherited != null) {
            BackendExecutionContext.bind(inherited.backend, inherited.workspace)
        } else {
            BackendExecutionContext.bind(runContextResolver.currentBackend())
        }
        return scope.launch(launchContext) {
            try {
                val session = sessionUseCase.getSessionById(sessionId) ?: return@launch
                val history = messagePersistenceUseCase.buildHistory(sessionId, SessionUseCase.PENDING_TOOL_MARKER)
                val workspacePath = BackendExecutionContext.binding()?.workspace?.path ?: session.workspacePath
                val estimateContext = turnContextFactory.forEstimate(session, history, workspacePath)
                val estimate = workflowRegistry.resolve(session.workflowId).estimateContextUsage(
                    estimateContext.context, estimateContext.tools
                ) ?: return@launch
                runContextResolver.checkActiveBackend()
                synchronized(sessionJobs) {
                    if (_rewindContextUsages.value[sessionId] === calculating) {
                        val ready = RewindContextUsage.Ready(estimate, session.workspaceRef, workspacePath)
                        _rewindContextUsages.update { it + (sessionId to ready) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLogger.w(TAG, "回滚后估算上下文失败", e)
            } finally {
                synchronized(sessionJobs) {
                    if (_rewindContextUsages.value[sessionId] === calculating) {
                        _rewindContextUsages.update { it - sessionId }
                    }
                }
            }
        }
    }

    /** /compress：手动压缩当前会话上下文；结束后续跑队列。 */
    fun compactSession(sessionId: String) {
        scope.launch {
            val runContext = runContextResolver.resolve(sessionId)
            if (runContext == null) {
                rejectRun(sessionId)
                return@launch
            }
            val job = scope.launch(
                context = BackendExecutionContext.bind(runContext.backend, runContext.workspace),
                start = CoroutineStart.LAZY
            ) {
                var cancelled = false
                try {
                    compactionRunner.run(sessionId)
                } catch (e: CancellationException) {
                    cancelled = true
                    throw e
                } finally {
                    finishCommand(sessionId, cancelled, followUp = null, owner = requireNotNull(coroutineContext[Job]))
                }
            }
            startCommand(sessionId, job)
        }
    }

    /** /usage：输出今日与累计调用次数、token 用量与预估费用。 */
    fun showUsage(sessionId: String) {
        scope.launch { llmCallUsageStore.persistReport(sessionId) }
    }

    /** /goal：管理指定会话的持续目标。 */
    fun setSessionGoal(sessionId: String, rawArgs: String, workspacePath: String = "") {
        goalCoordinator.setSessionGoal(sessionId, rawArgs)
    }

    fun setGoalPaused(sessionId: String, paused: Boolean) {
        goalCoordinator.setGoalPaused(sessionId, paused)
    }

    fun clearGoal(sessionId: String) {
        goalCoordinator.clearGoal(sessionId)
    }

    private fun launchResolvedCommand(
        resolved: ResolvedCommand,
        input: String,
        sessionId: String
    ): Job? {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val owner = coroutineContext[Job]
            val runContext = runContextResolver.resolve(sessionId)
            if (runContext == null) {
                rejectRun(sessionId)
                finishCommand(sessionId, cancelled = false, followUp = null, owner = owner)
                return@launch
            }
            withContext(BackendExecutionContext.bind(runContext.backend, runContext.workspace)) {
            var cancelled = false
            var followUp: (() -> Unit)? = null
            var suspendAction: (suspend () -> Unit)? = null
            try {
                messagePersistenceUseCase.persist(sessionId, MessageRole.USER, input)
                sessionUseCase.touch(sessionId, messagePersistenceUseCase.nextTimestamp())
                val boundResolved = slashCommandRegistry.resolveInCurrentContext(resolved)
                if (boundResolved == null) {
                    messagePersistenceUseCase.persist(
                        sessionId,
                        MessageRole.ASSISTANT,
                        context.getString(R.string.chat_skill_unavailable_in_workspace, resolved.name),
                        isContextExcluded = true
                    )
                    return@withContext
                }
                val workspacePath = runContext.workspacePath
                val commandContext = object : SlashCommandContext {
                    override fun compactCurrentSession() {
                        suspendAction = { compactionRunner.run(sessionId) }
                    }

                    override fun showUsage() {
                        suspendAction = { llmCallUsageStore.persistReport(sessionId) }
                    }

                    override fun initProject(prompt: String) {
                        followUp = {
                            enqueueAgentRequest(
                                request = prompt,
                                projectRoot = workspacePath,
                                targetSessionId = sessionId,
                                isAutoTrigger = true
                            )
                        }
                    }

                    override fun runSkill(skill: Skill, args: String) {
                        followUp = {
                            enqueueAgentRequest(
                                request = SlashCommandRegistry.buildSkillPrompt(skill, args),
                                projectRoot = workspacePath,
                                targetSessionId = sessionId,
                                isAutoTrigger = true
                            )
                        }
                    }

                    override fun setSessionGoal(rawArgs: String) {
                        suspendAction = {
                            goalCoordinator.handleSetSessionGoal(sessionId, rawArgs, workspacePath) { goalPrompt, root ->
                                followUp = { enqueueGoalTurn(sessionId, root, goalPrompt) }
                            }
                        }
                    }
                }
                when (boundResolved) {
                    is ResolvedCommand.Action -> boundResolved.handler.execute(commandContext, boundResolved.args)
                    is ResolvedCommand.SkillCommand -> commandContext.runSkill(boundResolved.skill, boundResolved.args)
                }
                suspendAction?.invoke()
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } finally {
                finishCommand(sessionId, cancelled, followUp, owner = owner)
            }
            }
        }
        return job.takeIf { startCommand(sessionId, it) }
    }

    private suspend fun notifyParentSubAgent(sessionId: String, type: SubAgentEventType, detail: String?, errorCode: String? = null) {
        sessionUseCase.getSessionById(sessionId)?.parentId?.let { parentId ->
            subAgentEventBus.emit(
                SubAgentEvent(
                    subSessionId = sessionId,
                    parentSessionId = parentId,
                    type = type,
                    detail = detail.orEmpty(),
                    errorCode = errorCode
                )
            )
        }
    }

    fun stopAgentSession(sessionId: String) {
        if (sessionId in rewindingSessions.value) return
        val job = sessionJobs[sessionId] ?: return
        if (!job.isActive) return
        val isExternal = sessionId in externalSessionIds
        if (!isExternal && subAgentEventBus.release(sessionId)) {
            scope.launch {
                val sub = sessionUseCase.getSessionById(sessionId)
                val parentId = sub?.parentId
                if (parentId != null) {
                    subAgentEventCoordinator.notifyParentSubAgentStopped(
                        parentSessionId = parentId,
                        subSessionId = sessionId,
                        title = sub.title,
                        detail = context.getString(R.string.chat_subagent_stopped_detail)
                    )
                }
            }
        }
        val runningTools = stream.runningTools.value[sessionId]?.values?.toList() ?: emptyList()
        val pendingPermission = if (isExternal) null else toolPermissionManager.pendingChatForSession(sessionId)
        val stoppedText = context.getString(R.string.agent_stopped_by_user)
        val pendingNotifs = agentNotificationCenter.pendingCount(sessionId)
        FileLogger.d(
            TAG,
            "stopAgent: sid=$sessionId runningTools=${runningTools.size} pendingPerm=${pendingPermission?.id} " +
                "pendingNotifs=$pendingNotifs state=${stream.stateOf(sessionId)}"
        )
        val stoppedAssistant = stream.settlePartialAssistant(
            sessionId = sessionId,
            stoppedText = stoppedText,
            stoppedAt = System.currentTimeMillis(),
            hasRunningTools = runningTools.isNotEmpty()
        )
        stoppedAssistant?.reasoningStartMs?.let { start ->
            stoppedAssistant.reasoningEndMs?.minus(start)?.takeIf { it > 0 }?.let { duration ->
                stream.emitReasoningDuration(stoppedAssistant.messageId, duration)
            }
        }
        val settlement = if (isExternal) null else scope.launch(start = CoroutineStart.LAZY) {
            if (runningTools.isNotEmpty()) {
                runningTools.forEach { running ->
                    stoppedRunPersistence.persistInterruptedTool(
                        sessionId = sessionId,
                        running = running,
                        stoppedText = stoppedText,
                        toolArgs = stream.toolArgsFor(running.messageId)
                    )
                    stream.forgetToolArgs(running.messageId)
                }
            } else if (stoppedAssistant != null) {
                stoppedRunPersistence.persistStoppedAssistant(sessionId, stoppedAssistant)
                stream.markAssistantPersisted(
                    sessionId, stoppedAssistant.messageId, stoppedAssistant.content, stoppedAssistant.reasoning
                )
            }
            if (pendingPermission != null) {
                stoppedRunPersistence.persistInterruptedPermission(sessionId, pendingPermission, stoppedText)
            }
            stream.setCompacting(sessionId, false)
            stream.setRetryState(sessionId, null)
            processNextInQueue(sessionId)
        }
        synchronized(sessionJobs) {
            if (sessionId in rewindingSessions.value || sessionJobs[sessionId] !== job) {
                settlement?.cancel()
                return
            }
            if (settlement != null) trackLocalJob(sessionId, settlement)
            // 先登记「取消中」再取消 job：job 结束回调里会把它清掉，顺序反了会漏掉这段真空期。
            _cancellingSessions.update { it + sessionId }
            job.cancel()
            stream.setState(sessionId, AgentUIState.Idle)
            stream.resetStoppedTurn(sessionId)
            settlement?.start()
        }
    }

    fun resetGoalEmptyTurns(sessionId: String) {
        goalCoordinator.resetGoalEmptyTurns(sessionId)
    }

    fun clearContextUsage(sessionId: String) = synchronized(sessionJobs) {
        stream.clearUsage(sessionId)
        _rewindContextUsages.update { it - sessionId }
    }

    suspend fun stopAllAgentsAndJoin() {
        val jobs = (sessionJobs.values + commandJobs.values).distinct()
        stopAllAgents()
        jobs.forEach { it.join() }
        while (sessionJobs.isNotEmpty() || commandJobs.isNotEmpty()) {
            (sessionJobs.values + commandJobs.values).distinct().forEach { it.join() }
        }
    }

    fun stopAllAgents() {
        val jobs = sessionJobs.values.filter { it.isActive }
        agentNotificationCenter.clearAll()
        requestQueue.clearAll()
        goalCoordinator.clearGoalEmptyTurns()
        val activeSubIds = subAgentEventBus.activeSubSessionIds.value.toList()
        activeSubIds.forEach { subAgentEventBus.release(it) }
        activeSubIds.forEach { id ->
            if (subAgentCards.value.containsKey(id)) {
                subAgentEventCoordinator.markSubAgentFinished(id, SubAgentCardStatus.STOPPED)
            }
            subAgentEventCoordinator.forgetSubAgent(id)
        }
        jobs.forEach { it.cancel() }
        sessionJobs.clear()
        _cancellingSessions.value = emptySet()
        externalSessionIds.clear()
        commandJobs.values.forEach { it.cancel() }
        commandJobs.clear()
        _runningCommandSessions.value = emptySet()
        stream.resetAll()
        runKeepalive.release()
    }

    fun clearSessionRuntimeState(sessionId: String) {
        clearContextUsage(sessionId)
        stream.clearSession(sessionId)
        subAgentEventBus.release(sessionId)
        subAgentEventCoordinator.forgetSubAgent(sessionId)
        agentNotificationCenter.clear(sessionId)
        requestQueue.clear(sessionId)
        sessionJobs[sessionId]?.cancel()
        sessionJobs.remove(sessionId)
        externalSessionIds.remove(sessionId)
        commandJobs[sessionId]?.cancel()
        commandJobs.remove(sessionId)
        _runningCommandSessions.update { it - sessionId }
        _cancellingSessions.update { it - sessionId }
    }

    private suspend fun startSubAgentRun(parentSessionId: String, subSessionId: String, detail: String) {
        val workspacePath = sessionUseCase.getSessionById(parentSessionId)?.workspacePath ?: return
        executeAgentRequestStream(
            request = detail,
            projectRoot = workspacePath,
            targetSessionId = subSessionId,
            skipTitleUpdate = true
        )
    }

    suspend fun notifyParentSubAgentStopped(
        parentSessionId: String,
        subSessionId: String,
        title: String,
        detail: String
    ) {
        subAgentEventCoordinator.notifyParentSubAgentStopped(parentSessionId, subSessionId, title, detail)
    }

    private fun handleBackgroundCommandFinished(event: TabFinishedEvent) {
        val sessionId = event.sourceSessionId ?: return
        val jobActive = sessionJobs[sessionId]?.isActive == true
        FileLogger.d(
            TAG,
            "handleBgFinished: eventSid=$sessionId jobActive=$jobActive state=${stream.stateOf(sessionId)}"
        )
        deliverSystemEvent(sessionId, event.toPendingNotification())
    }

    private fun deliverSystemEvent(sessionId: String, item: PendingNotification) {
        agentNotificationCenter.enqueue(sessionId, item)
        flushPendingNotifications(sessionId)
    }

    private fun TabFinishedEvent.toPendingNotification() = PendingNotification(
        kind = AgentNotificationKind.BACKGROUND_TASK,
        sourceId = tabId,
        title = title,
        outcome = if (exitCode == 0) NotificationOutcome.COMPLETED else NotificationOutcome.FAILED,
        command = command,
        exitCode = exitCode,
        tailOutput = tailOutput
    )

    private fun flushPendingNotifications(sessionId: String) {
        if (isSessionBusy(sessionId)) return
        val items = agentNotificationCenter.peek(sessionId)
        if (items.isEmpty()) return
        FileLogger.d(
            TAG,
            "flushPendingNotifications: sid=$sessionId items=${items.size} state=${stream.stateOf(sessionId)}"
        )
        scope.launch {
            val workspacePath = sessionUseCase.getSessionById(sessionId)?.workspacePath.orEmpty()
            val userMessageId = items.singleOrNull()
                ?.takeIf { it.kind == AgentNotificationKind.USER_MESSAGE }
                ?.userMessageId
            executeAgentRequestStream(
                request = AgentNotificationFormatter.buildMessage(items),
                projectRoot = workspacePath,
                targetSessionId = sessionId,
                notificationSeqs = items.map { it.seq },
                messageId = userMessageId
            )
        }
    }

    private suspend fun handleAgentChatRequest(request: AgentChatRequest) {
        when (request) {
            is AgentChatRequest.Send -> {
                if (sessionUseCase.getSessionById(request.sessionId) == null) return
                if (request.interject) {
                    interjectMessage(request)
                } else {
                    enqueueAgentRequest(
                        request = request.text,
                        projectRoot = request.workspacePath,
                        inputAttachments = request.attachments,
                        targetSessionId = request.sessionId,
                        messageId = request.messageId
                    )
                }
            }
            is AgentChatRequest.Stop -> stopAgentSession(request.sessionId)
            is AgentChatRequest.Select,
            is AgentChatRequest.SetDraft,
            is AgentChatRequest.Delete -> _uiRequests.tryEmit(request)
        }
    }

    fun executeAgentRequestStream(
        request: String,
        modelRequest: String = request,
        currentFile: String? = null,
        selectedCode: String? = null,
        projectRoot: String = "",
        inputImages: List<AgentImage> = emptyList(),
        inputAttachments: List<AgentAttachment> = emptyList(),
        targetSessionId: String? = null,
        isAutoTrigger: Boolean = false,
        persistUserMessage: Boolean = true,
        skipTitleUpdate: Boolean = false,
        notificationSeqs: List<Long> = emptyList(),
        messageId: String? = null
    ): Job? {
        val sessionId = targetSessionId ?: return null
        // 会话忙时保持原有「入队」语义，等占用方结束后再解析固定的工作区上下文。
        if (isSessionBusy(sessionId)) return null
        val resolvedCommand = if (
            !isAutoTrigger && persistUserMessage && notificationSeqs.isEmpty() &&
            request.trimStart().startsWith("/")
        ) {
            slashCommandRegistry.resolve(request)
        } else {
            null
        }
        if (resolvedCommand != null) {
            return launchResolvedCommand(resolvedCommand, request, sessionId)
        }
        val runToken = Any()
        val job = scope.launch(start = CoroutineStart.LAZY) {
        val ownerJob = coroutineContext[Job]
        val runContext = runContextResolver.resolve(sessionId)
        if (runContext == null) {
            rejectRun(sessionId)
            return@launch
        }
        if (notificationSeqs.isNotEmpty() && agentNotificationCenter.peek(sessionId).none { it.seq in notificationSeqs }) {
            return@launch
        }
        withContext(BackendExecutionContext.bind(runContext.backend, runContext.workspace)) {
        val currentSession = roomTurnPreparer.bindDefaultModel(sessionId)

        FileLogger.d(TAG, "stream start: sid=$sessionId prevState=${stream.stateOf(sessionId)} isAutoTrigger=$isAutoTrigger")
        stream.setState(sessionId, AgentUIState.Streaming)
        runKeepalive.acquire { activeSessionIds().isNotEmpty() }

        val isSubSession = currentSession?.parentId != null
        var turnSucceeded = false
        var goalActiveAtTurn = false
        var pendingTitleRequest: (() -> Unit)? = null
        fun startPendingTitle() {
            val start = pendingTitleRequest ?: return
            pendingTitleRequest = null
            start()
        }
        val isGoalTurn = !persistUserMessage
        val tracker = TurnReasoningTracker(stream, sessionId)
        val collector = RoomTurnCollector(
            sessionId = sessionId,
            isSubSession = isSubSession,
            context = context,
            stream = stream,
            tracker = tracker,
            messagePersistenceUseCase = messagePersistenceUseCase,
            chatSessionRepository = chatSessionRepository,
            startPendingTitle = ::startPendingTitle,
            onSubAgentEvent = { type, detail, errorCode -> notifyParentSubAgent(sessionId, type, detail, errorCode) },
            onCompleted = { runNotifier.notifyCompletedInBackground(modelRequest) }
        )
        var runStatus = "success"
        var runError: String? = null
        val runWorkspaceRef = observationEvents.captureWorkspaceRef()
        try {
            agentRunStateStore.started(sessionId, runWorkspaceRef)
            val setup = roomTurnPreparer.prepare(
                scope = scope,
                sessionId = sessionId,
                runContext = runContext,
                runId = runToken.toString(),
                currentSession = currentSession,
                request = request,
                modelRequest = modelRequest,
                currentFile = currentFile,
                selectedCode = selectedCode,
                inputImages = inputImages,
                inputAttachments = inputAttachments,
                isAutoTrigger = isAutoTrigger,
                persistUserMessage = persistUserMessage,
                skipTitleUpdate = skipTitleUpdate,
                userMessageId = messageId,
                notificationSeqs = notificationSeqs
            )
            pendingTitleRequest = setup.pendingTitleRequest
            goalActiveAtTurn = setup.turn.goalActive
            workflowRegistry.resolve(setup.session?.workflowId).executeEvents(
                userRequest = modelRequest,
                context = setup.turn.context,
                tools = setup.turn.tools
            ).collect { event -> collector.onEvent(event) }
            turnSucceeded = true

            sessionUseCase.touch(sessionId, messagePersistenceUseCase.nextTimestamp())
            val finishedState = stream.stateOf(sessionId)
            if (!collector.failed && (finishedState is AgentUIState.Loading || finishedState is AgentUIState.Streaming)) {
                stream.setState(sessionId, AgentUIState.Result(WorkflowStatus.SUCCESS))
                stream.markCompleted(sessionId)
            }

        } catch (e: CancellationException) {
            val cancelledState = stream.stateOf(sessionId)
            val isOwnJob = sessionJobs[sessionId] == ownerJob
            FileLogger.d(TAG, "stream cancelled: sid=$sessionId isOwnJob=$isOwnJob state=$cancelledState")
            if (isOwnJob && (cancelledState is AgentUIState.Loading || cancelledState is AgentUIState.Streaming)) {
                stream.setState(sessionId, AgentUIState.Idle)
                stream.unmarkCompleted(sessionId)
            }
            if (goalActiveAtTurn) {
                runCancellationSafeTail {
                    runCatching { sessionUseCase.updateGoalStatus(sessionId, GoalStatus.PAUSED) }
                }
            }
            runStatus = "cancelled"
            throw e
        } catch (e: Exception) {
            FileLogger.e(TAG, "executeAgentRequestStream 失败: request=$request", e)
            runStatus = "error"
            runError = e.toUserMessage(context)
            stream.setState(sessionId, AgentUIState.Error(e.toUserMessage(context)))
            stream.unmarkCompleted(sessionId)
            if (isSubSession) {
                notifyParentSubAgent(sessionId, SubAgentEventType.FAILED, e.toUserMessage(context))
            }
        } finally {
            if (sessionId !in rewindingSessions.value) startPendingTitle()
            val canContinue = synchronized(sessionJobs) {
                val registered = sessionJobs[sessionId]
                if (registered !== ownerJob) {
                    if (registered == null && agentRunStateStore.snapshot(sessionId)?.running == true) {
                        agentRunStateStore.finished(sessionId, runStatus, runError, runWorkspaceRef)
                    }
                    return@synchronized false
                }
                if (isSubSession) subAgentEventBus.release(sessionId)
                stream.finishRun(sessionId, runToken, System.currentTimeMillis())
                stream.resetTurnState(sessionId)

                val finishState = stream.stateOf(sessionId)
                val finishStatus = when {
                    runStatus != "success" -> runStatus
                    finishState is AgentUIState.Error -> "error"
                    else -> "success"
                }
                val finishError = runError ?: (finishState as? AgentUIState.Error)?.message
                agentRunStateStore.finished(sessionId, finishStatus, finishError, runWorkspaceRef)
                val idle = finishState !is AgentUIState.Loading && finishState !is AgentUIState.Streaming
                if (idle && finishState !is AgentUIState.Error) stream.setState(sessionId, AgentUIState.Idle)
                sessionJobs.remove(sessionId)
                idle && sessionId !in rewindingSessions.value
            }
            if (canContinue) {
                if (notificationSeqs.isEmpty() || agentNotificationCenter.peek(sessionId).none { it.seq in notificationSeqs }) {
                    flushPendingNotifications(sessionId)
                }
                if (turnSucceeded) runCatching { goalCoordinator.maybeQueueGoalContinuation(sessionId, isGoalTurn, collector.turnHadActivity) }
                processNextInQueue(sessionId)
            }
            if (activeSessionIds().isEmpty()) {
                runKeepalive.release()
            }
        }
        }
    }
        // LAZY job 在 start() 前 isActive 为 false，登记与启动必须在同一把锁内完成，其他入口才不会在空档里误判空闲。
        synchronized(sessionJobs) {
            if (isSessionBusy(sessionId)) {
                job.cancel()
                return null
            }
            sessionJobs[sessionId] = job
            trackLocalJob(sessionId, job)
            _rewindContextUsages.update { it - sessionId }
            stream.startRun(sessionId, runToken)
            job.invokeOnCompletion {
                val removed = sessionJobs.remove(sessionId, job)
                _cancellingSessions.update { it - sessionId }
                stream.finishRun(sessionId, runToken)
                if (removed) processNextInQueue(sessionId)
            }
            job.start()
        }
        return job
    }

    /**
     * 外部会话单轮执行：复用保活、`sessionJobs` 互斥与取消、`agentStates`、流式内容、工具进度与
     * `AgentWorkflowRegistry` 路由，但不写入 Room 数据库（`chatSessionRepository` / `messageRepository` / `checkpointManager`）。
     */
    fun launchExternalTurn(
        externalSessionId: String,
        workflowId: String?,
        request: String,
        workspacePath: String,
        history: List<AgentMessage> = emptyList(),
        providerId: String? = null,
        model: String? = null,
        reasoningEffort: String? = null,
        mode: AgentMode = AgentMode.BUILD,
        workflowState: String? = null,
        sessionRef: SessionRef = SessionRef.External(owner = "plugin", opaqueId = externalSessionId),
        workspaceId: String? = null,
        backendId: String? = null,
        inputImages: List<AgentImage> = emptyList(),
        inputAttachments: List<AgentAttachment> = emptyList(),
        onCommittedEvent: suspend (AgentEvent) -> Unit = {},
        onFinished: suspend (succeeded: Boolean) -> Unit = {}
    ): Job {
        sessionJobs[externalSessionId]?.takeIf { it.isActive }?.let { return it }
        val runToken = Any()
        val runContext = runContextResolver.resolveExternal(workspacePath, workspaceId, backendId)
            ?: return rejectRun(externalSessionId)
        val job: Job = synchronized(sessionJobs) {
            sessionJobs[externalSessionId]?.takeIf { it.isActive }?.let { return it }
            externalSessionIds.add(externalSessionId)
            stream.startRun(externalSessionId, runToken)
            stream.setState(externalSessionId, AgentUIState.Streaming)
            runKeepalive.acquire { activeSessionIds().isNotEmpty() }
            scope.launch(
                context = BackendExecutionContext.bind(runContext.backend, runContext.workspace),
                start = CoroutineStart.LAZY
            ) {
                var turnSucceeded = false
                var runStatus = "success"
                var runError: String? = null
                val runWorkspaceRef = observationEvents.captureWorkspaceRef()
                try {
                    agentRunStateStore.started(externalSessionId, runWorkspaceRef)
                    val tracker = TurnReasoningTracker(stream, externalSessionId)
                    val collector = ExternalTurnCollector(
                        sessionId = externalSessionId,
                        stream = stream,
                        tracker = tracker,
                        onCommittedEvent = onCommittedEvent
                    )
                    val prepared = turnContextFactory.forExternalTurn(
                        sessionId = externalSessionId,
                        runId = runToken.toString(),
                        sessionRef = sessionRef,
                        request = request,
                        history = history,
                        inputImages = inputImages,
                        inputAttachments = inputAttachments,
                        providerId = providerId,
                        model = model,
                        reasoningEffort = reasoningEffort,
                        mode = mode,
                        workflowState = workflowState,
                        workspacePath = runContext.workspacePath,
                        browserToken = runContext.browserToken,
                        persistence = turnContextFactory.externalPersistence(onCommittedEvent)
                    )

                    workflowRegistry.resolve(workflowId).executeEvents(
                        userRequest = request,
                        context = prepared.context,
                        tools = prepared.tools
                    ).collect { event -> collector.onEvent(event) }
                    turnSucceeded = !collector.failed
                    val finishedState = stream.stateOf(externalSessionId)
                    if (!collector.failed && (finishedState is AgentUIState.Loading || finishedState is AgentUIState.Streaming)) {
                        stream.setState(externalSessionId, AgentUIState.Result(WorkflowStatus.SUCCESS))
                        stream.markCompleted(externalSessionId)
                    }
                } catch (e: CancellationException) {
                    turnSucceeded = false
                    val cancelledState = stream.stateOf(externalSessionId)
                    val isOwnJob = sessionJobs[externalSessionId] == coroutineContext[Job]
                    if (isOwnJob && (cancelledState is AgentUIState.Loading || cancelledState is AgentUIState.Streaming)) {
                        stream.setState(externalSessionId, AgentUIState.Idle)
                        stream.unmarkCompleted(externalSessionId)
                    }
                    runStatus = "cancelled"
                    throw e
                } catch (e: Exception) {
                    turnSucceeded = false
                    FileLogger.e(TAG, "launchExternalTurn 失败: sid=$externalSessionId request=$request", e)
                    runStatus = "error"
                    runError = e.toUserMessage(context)
                    stream.setState(externalSessionId, AgentUIState.Error(runError))
                    stream.unmarkCompleted(externalSessionId)
                } finally {
                    val isOwnJob = synchronized(sessionJobs) {
                        val own = sessionJobs[externalSessionId] == coroutineContext[Job]
                        if (own) {
                            sessionJobs.remove(externalSessionId)
                            externalSessionIds.remove(externalSessionId)
                        }
                        own
                    }
                    if (isOwnJob) {
                        stream.finishRun(externalSessionId, runToken, System.currentTimeMillis())
                    }
                    stream.resetTurnState(externalSessionId)

                    val finishState = stream.stateOf(externalSessionId)
                    val finishStatus = when {
                        runStatus != "success" -> runStatus
                        finishState is AgentUIState.Error -> "error"
                        else -> "success"
                    }
                    val finishError = runError ?: (finishState as? AgentUIState.Error)?.message
                    agentRunStateStore.finished(externalSessionId, finishStatus, finishError, runWorkspaceRef)

                    val currentState = stream.stateOf(externalSessionId)
                    if (currentState !is AgentUIState.Error &&
                        currentState !is AgentUIState.Loading &&
                        currentState !is AgentUIState.Streaming
                    ) {
                        stream.setState(externalSessionId, AgentUIState.Idle)
                    }
                    if (activeSessionIds().isEmpty()) {
                        runKeepalive.release()
                    }
                    runCancellationSafeTail {
                        runCatching { onFinished(turnSucceeded) }
                            .onFailure {
                                FileLogger.w(TAG, "launchExternalTurn onFinished 回调失败: sid=$externalSessionId", it)
                            }
                    }
                }
            }.also { created ->
                sessionJobs[externalSessionId] = created
                created.invokeOnCompletion { stream.finishRun(externalSessionId, runToken) }
            }
        }
        job.start()
        return job
    }

    private fun enqueueGoalTurn(sessionId: String, workspacePath: String, prompt: String) {
        enqueueAgentRequest(
            request = prompt,
            modelRequest = prompt,
            projectRoot = workspacePath,
            isAutoTrigger = true,
            persistUserMessage = false,
            targetSessionId = sessionId
        )
    }

    private companion object {
        const val TAG = "AgentRunManager"
    }
}
