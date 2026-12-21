package com.aicode.feature.agent.domain.workflow

import android.os.SystemClock
import com.aicode.feature.agent.domain.checkpoint.CheckpointManager
import com.aicode.feature.agent.domain.hook.AgentHookDispatcher
import com.aicode.feature.agent.domain.hook.AgentObserveEvent
import com.aicode.feature.agent.domain.hook.PermissionReviewDecision
import com.aicode.feature.agent.domain.hook.ToolDelegation
import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.notification.AgentEventInjector
import com.aicode.feature.agent.domain.notification.AgentNotificationCenter
import com.aicode.feature.agent.domain.notification.AgentNotificationKind
import com.aicode.feature.agent.domain.permission.PermissionChoice
import com.aicode.feature.agent.domain.permission.PermissionScope
import com.aicode.feature.agent.domain.permission.ToolPermissionPolicyEngine
import com.aicode.feature.agent.domain.session.ChatObservationEvents
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.tool.StreamingAgentTool
import com.aicode.feature.agent.domain.tool.ToolCall
import com.aicode.feature.agent.domain.tool.ToolPermissionManager
import com.aicode.feature.agent.domain.tool.ToolPermissionPolicy
import com.aicode.feature.agent.domain.tool.ToolRegistry
import com.aicode.feature.agent.domain.tool.ToolResult
import com.aicode.feature.agent.domain.tool.ToolOutputStore
import com.aicode.feature.agent.domain.tool.ToolStreamEvent
import com.aicode.feature.agent.domain.tool.mode.PlanApprovalChoice
import com.aicode.feature.agent.domain.tool.mode.PlanApprovalManager
import com.aicode.feature.agent.domain.tool.toTransportString
import com.aicode.feature.agent.domain.model.AgentAttachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具调用流水线：执行前的 hook 改写与权限判定（策略引擎 → 插件代审核 → 用户确认）、
 * 一批已批准调用的并行执行（本地 / 流式 / 插件委托，同路径串行）、模式切换与通知搭车、
 * 工具级 hook 与完成事件，以及编辑前检查点。
 */
@Singleton
class ToolCallPipeline @Inject constructor(
    private val toolRegistry: ToolRegistry,
    private val permissionManager: ToolPermissionManager,
    private val policyEngine: ToolPermissionPolicyEngine,
    private val pluginHookDispatcher: AgentHookDispatcher,
    private val planApprovalManager: PlanApprovalManager,
    private val toolOutputStore: ToolOutputStore,
    private val checkpointManager: CheckpointManager,
    private val agentNotificationCenter: AgentNotificationCenter,
    private val eventInjector: AgentEventInjector,
    private val observationEvents: ChatObservationEvents,
    private val modeTransitions: AgentModeTransitions
) {
    private companion object {
        const val LIVE_TAIL_CHARS = 4_000
        const val PROGRESS_INTERVAL_MS = 250L
        const val PLUGIN_HOOK_DENIED = "PLUGIN_HOOK_DENIED"
        const val PLUGIN_REVIEW_DENIED = "PLUGIN_REVIEW_DENIED"
        const val TOOL_NOT_AVAILABLE = "TOOL_NOT_AVAILABLE"
    }

    /**
     * 工具执行前的放行判定：本轮未下发的工具直接拒绝；其余先跑 `agent.tool.before` hook（可拒绝、改写参数或委托执行），
     * 再按最终参数走完整权限判断；批准的委托登记进 [delegations] 供执行阶段取用。
     * 补发 ToolCallStarted / ToolCallFinished 事件，并返回给状态机的 PermissionEvaluated。
     *
     * [availableToolNames] 是本轮真正下发给模型的工具名。注册表里仍有但未下发的工具（用户关闭、按会话角色隐藏）
     * 若被模型幻觉调用，不得走 hook 与权限链放行，否则 AUTO 模式与自动批准工具会让「关闭」形同虚设。
     */
    suspend fun authorize(
        toolCall: ToolCall,
        context: AgentContext,
        hook: RunHookContext,
        delegations: MutableMap<String, ToolDelegation>,
        availableToolNames: Set<String>,
        sendEvent: suspend (AgentEvent) -> Unit
    ): AgentAction.PermissionEvaluated {
        val tool = toolRegistry.getTool(toolCall.name)
        var finalCall = toolCall
        val unavailable = toolCall.name !in availableToolNames
        val hookDecision = if (tool != null && hook.sessionId != null && !unavailable) {
            pluginHookDispatcher.beforeToolCall(
                sessionId = hook.sessionId,
                runId = hook.runId,
                callId = finalCall.id,
                toolName = finalCall.name,
                mode = context.mode.name,
                scope = hook.scope,
                agentName = hook.agentName,
                arguments = JsonObject(finalCall.arguments)
            )
        } else {
            null
        }
        if (hookDecision != null) {
            finalCall = finalCall.copy(
                arguments = hookDecision.arguments ?: JsonObject(finalCall.arguments)
            )
        }
        val argsPreview = JsonObject(finalCall.arguments).toString().take(500)
        // 参数可能已被插件改写：必须按最终参数重新走完整权限判断，原批准不沿用。
        val checkResult = when {
            unavailable -> PermissionCheckResult(
                approved = false,
                denyReason = "工具 ${finalCall.name} 未启用，本轮不可调用",
                errorCode = TOOL_NOT_AVAILABLE
            )
            hookDecision?.denied == true -> PermissionCheckResult(
                approved = false,
                denyReason = hookDecision.denyReason ?: "插件阻止了该工具调用",
                errorCode = PLUGIN_HOOK_DENIED
            )
            else -> requestPermissionIfNeeded(
                tool = tool,
                callId = finalCall.id,
                arguments = finalCall.arguments,
                argsPreview = argsPreview,
                mode = context.permissionMode,
                sessionId = context.sessionId,
                hook = hook,
                excludedPluginId = hookDecision?.delegation?.pluginId
            )
        }

        delegations.remove(finalCall.id)
        if (checkResult.approved) {
            hookDecision?.delegation?.let { delegations[finalCall.id] = it }
        }
        if (!checkResult.approved) {
            val rawResult = ToolResult.Error(checkResult.denyReason, checkResult.errorCode).toTransportString()
            sendEvent(AgentEvent.ToolCallFinished(finalCall.id, finalCall.name, rawResult, true, argsPreview))
        } else {
            sendEvent(AgentEvent.ToolCallStarted(finalCall.id, finalCall.name, argsPreview))
        }
        return AgentAction.PermissionEvaluated(
            finalCall,
            checkResult.approved,
            argsPreview,
            checkResult.denyReason,
            checkResult.errorCode
        )
    }

    // Keep batch orchestration outside channelFlow so its suspend state machine stays bounded.
    suspend fun executeBatch(
        toolCalls: List<ToolCall>,
        context: AgentContext,
        delegations: MutableMap<String, ToolDelegation>,
        hook: RunHookContext,
        sendEvent: suspend (AgentEvent) -> Unit
    ): Pair<AgentContext, List<ToolBatchResult>> {
        var currentContext = context
        val toolStartedAt = ConcurrentHashMap<String, Long>()
        toolCalls.forEach { toolCall ->
            if (toolCall.id !in delegations && (toolCall.name == "editFile" || toolCall.name == "writeFile")) {
                (toolCall.arguments["path"] as? JsonPrimitive)?.contentOrNull?.let { path ->
                    currentContext.sessionId?.let { sessionId ->
                        if (currentContext.turn == null || currentContext.turn.sessionRef is SessionRef.Room) {
                            checkpointManager.beforeFileModified(sessionId, path)
                        }
                    }
                }
            }
        }

        val runResults = if (toolCalls.isEmpty()) {
            emptyList()
        } else {
            coroutineScope {
                val pathLocks = ConcurrentHashMap<String, Mutex>()
                toolCalls.map { toolCall ->
                    async {
                        toolStartedAt[toolCall.id] = SystemClock.elapsedRealtime()
                        hook.sessionId?.let { sessionId ->
                            pluginHookDispatcher.dispatch(
                                AgentObserveEvent.ToolStarted(
                                    runId = hook.runId,
                                    sessionId = sessionId,
                                    mode = currentContext.mode.name,
                                    scope = hook.scope,
                                    agentName = hook.agentName,
                                    callId = toolCall.id,
                                    toolName = toolCall.name
                                )
                            )
                        }
                        val run: suspend () -> ToolRunResult = {
                            val delegation = delegations[toolCall.id]
                            val tool = toolRegistry.getTool(toolCall.name)
                            if (delegation != null) {
                                runToolDelegate(delegation, hook.runId, toolCall, sendEvent)
                            } else if (tool is StreamingAgentTool) {
                                runToolStream(tool, toolCall, currentContext, sendEvent)
                            } else {
                                runToolSync(tool, toolCall, currentContext)
                            }
                        }
                        // Same-path calls must remain serial; calls for different paths can still run concurrently.
                        val path = (toolCall.arguments["path"] as? JsonPrimitive)?.contentOrNull
                        if (path.isNullOrBlank()) run()
                        else pathLocks.computeIfAbsent(path) { Mutex() }.withLock { run() }
                    }
                }.awaitAll()
            }
        }

        val batchResults = mutableListOf<ToolBatchResult>()
        toolCalls.forEachIndexed { index, toolCall ->
            delegations.remove(toolCall.id)
            val runResult = runResults.getOrNull(index)
                ?: ToolRunResult(ToolResult.Error("工具未执行", "TOOL_NOT_EXECUTED").toTransportString(), true)
            var rawResult = runResult.raw
            var isError = runResult.isError
            val (newContext, updated) = modeTransitions.checkAndUpdateMode(toolCall, isError, currentContext)
            if (updated) {
                val previousMode = currentContext.mode
                val workspaceRef = observationEvents.captureWorkspaceRef()
                val reason = (toolCall.arguments["reason"] as? JsonPrimitive)?.content?.trim()
                    ?: toolCall.arguments["reason"]?.toString()?.replace("\"", "")?.trim()
                    ?: ""
                sendEvent(AgentEvent.ModeChanged(newContext.mode, reason))

                if (currentContext.mode == AgentMode.PLAN && newContext.mode != AgentMode.PLAN) {
                    val choice = planApprovalManager.awaitApproval(reason, currentContext.sessionId)
                    if (choice == PlanApprovalChoice.APPROVE) {
                        currentContext = newContext
                        rawResult = appendPlanModeNotice(rawResult, modeTransitions.buildModeSwitchNotice(newContext.mode))
                    } else {
                        currentContext = currentContext.withMode(AgentMode.PLAN)
                        rawResult = ToolResult.Error(
                            modeTransitions.planRefinementRequestedMessage(),
                            "MODE_SWITCH_REJECTED"
                        ).toTransportString()
                        isError = true
                    }
                } else {
                    currentContext = newContext
                    rawResult = appendPlanModeNotice(rawResult, modeTransitions.buildModeSwitchNotice(newContext.mode))
                }
                if (!isError && hook.sessionId != null) {
                    observationEvents.modeChanged(
                        hook.sessionId, previousMode.name, currentContext.mode.name, source = "agent", workspaceRef = workspaceRef
                    )
                }
            }
            if (!isError && hook.sessionId != null) {
                val transform = pluginHookDispatcher.afterToolCall(
                    sessionId = hook.sessionId,
                    runId = hook.runId,
                    callId = toolCall.id,
                    toolName = toolCall.name,
                    mode = currentContext.mode.name,
                    scope = hook.scope,
                    agentName = hook.agentName,
                    data = { toolResultSuccessData(rawResult) }
                )
                transform.data?.let { rawResult = replaceToolResultData(rawResult, it) }
            }
            batchResults.add(ToolBatchResult(toolCall.id, toolCall.name, rawResult, isError, runResult.attachments, runResult.images))
        }

        batchResults.forEach { result ->
            val startedAt = toolStartedAt.remove(result.id)
            val sessionId = hook.sessionId ?: return@forEach
            val duration = startedAt?.let { (SystemClock.elapsedRealtime() - it).toInt() } ?: 0
            pluginHookDispatcher.dispatch(
                AgentObserveEvent.ToolFinished(
                    runId = hook.runId,
                    sessionId = sessionId,
                    mode = currentContext.mode.name,
                    scope = hook.scope,
                    agentName = hook.agentName,
                    callId = result.id,
                    toolName = result.toolName,
                    status = if (result.isError) "error" else "success",
                    durationMs = duration
                )
            )
        }

        val notifySessionId = currentContext.sessionId
        val notifications = if (notifySessionId != null && batchResults.isNotEmpty()) {
            agentNotificationCenter.peek(notifySessionId)
        } else {
            emptyList()
        }
        if (notifications.isNotEmpty()) {
            val modeChange = notifications.lastOrNull { it.kind == AgentNotificationKind.MODE_CHANGE }
            val newMode = modeChange?.newMode
            if (newMode != null) {
                currentContext = modeTransitions.applyExternalModeChange(currentContext, newMode)
            }
            val last = batchResults.last()
            val outgoingNotifications = if (newMode != null) {
                notifications.map { item ->
                    if (item === modeChange) {
                        item.copy(detail = listOfNotNull(
                            item.detail?.takeIf { it.isNotBlank() },
                            modeTransitions.buildExternalModeSwitchNotice(newMode).trim()
                        ).joinToString("\n\n"))
                    } else item
                }
            } else notifications
            batchResults[batchResults.lastIndex] = last.copy(
                result = eventInjector.inject(last.result, outgoingNotifications)
            )
        }

        batchResults.forEach { result ->
            val persisted = CompletableDeferred<Unit>()
            sendEvent(
                AgentEvent.ToolCallFinished(
                    result.id,
                    result.toolName,
                    result.result,
                    result.isError,
                    attachments = result.attachments,
                    persisted = persisted
                )
            )
            persisted.await()
        }
        if (notifySessionId != null && notifications.isNotEmpty()) {
            agentNotificationCenter.ack(notifySessionId, notifications.map { it.seq })
        }
        return currentContext to batchResults
    }

    private suspend fun runToolSync(tool: AgentTool?, toolCall: ToolCall, context: AgentContext): ToolRunResult {
        val name = toolCall.name
        if (tool == null) {
            return ToolRunResult(ToolResult.Error("工具 $name 不存在", "TOOL_NOT_FOUND").toTransportString(), true)
        }
        return try {
            // 工具实现在此被调用；工作流本身在主线程收集，故统一切到 IO——避免远程模式下工具里的
            // 同步文件/网络 IO 阻塞主线程。依赖主线程的工具（浏览器）在自身实现内已切回 Main。
            withContext(Dispatchers.IO) {
                val result = tool.executeWithContext(toolCall.arguments, context)
                val attachments = if (name == "sendFile" || name == "generateImage") extractAttachments(result) else emptyList()
                val images = if (result is ToolResult.Success) result.images else emptyList()
                val transportResult = if (attachments.isNotEmpty()) stripAttachments(result) else result
                val processed = toolOutputStore.process(name, toolCall.id, transportResult)
                ToolRunResult(processed.toTransportString(), processed is ToolResult.Error, attachments, images)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolRunResult(ToolResult.Error("工具执行失败: ${e.message}", "TOOL_EXECUTION_FAILED").toTransportString(), true)
        }
    }

    private suspend fun runToolDelegate(
        delegation: ToolDelegation,
        runId: String,
        toolCall: ToolCall,
        onEvent: suspend (AgentEvent) -> Unit
    ): ToolRunResult = withContext(Dispatchers.IO) {
        val live = StringBuilder()
        var lastEmitMs = 0L
        val result = pluginHookDispatcher.executeDelegatedTool(
            delegation, runId, toolCall.id, toolCall.name, JsonObject(toolCall.arguments)
        ) { chunk ->
            live.append(chunk).append('\n')
            if (live.length > LIVE_TAIL_CHARS) live.delete(0, live.length - LIVE_TAIL_CHARS)
            val now = System.currentTimeMillis()
            if (now - lastEmitMs >= PROGRESS_INTERVAL_MS) {
                lastEmitMs = now
                onEvent(AgentEvent.ToolCallProgress(toolCall.id, toolCall.name, live.toString()))
            }
        }
        val processed = toolOutputStore.process(toolCall.name, toolCall.id, result)
        ToolRunResult(processed.toTransportString(), processed is ToolResult.Error)
    }

    private suspend fun runToolStream(
        tool: StreamingAgentTool,
        toolCall: ToolCall,
        context: AgentContext,
        onEvent: suspend (AgentEvent) -> Unit
    ): ToolRunResult {
        return try {
            // 同 runToolSync：流式工具也可能在主线程收集上下文里被驱动，统一切 IO。
            withContext(Dispatchers.IO) {
                val live = StringBuilder()
                var lastEmitMs = 0L
                var finalResult: ToolResult? = null
                tool.executeStream(toolCall.arguments, context).collect { ev ->
                    when (ev) {
                        is ToolStreamEvent.Progress -> {
                            live.append(ev.chunk).append('\n')
                            if (live.length > LIVE_TAIL_CHARS) {
                                live.delete(0, live.length - LIVE_TAIL_CHARS)
                            }
                            val now = System.currentTimeMillis()
                            if (now - lastEmitMs >= PROGRESS_INTERVAL_MS) {
                                lastEmitMs = now
                                onEvent(AgentEvent.ToolCallProgress(toolCall.id, toolCall.name, live.toString()))
                            }
                        }
                        is ToolStreamEvent.Completed -> finalResult = ev.result
                    }
                }
                val result = finalResult ?: ToolResult.Error("流式工具未返回结果", "MISSING_STREAM_RESULT")
                val processed = toolOutputStore.process(toolCall.name, toolCall.id, result)
                val images = if (result is ToolResult.Success) result.images else emptyList()
                ToolRunResult(processed.toTransportString(), processed is ToolResult.Error, images = images)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolRunResult(ToolResult.Error("工具执行失败: ${e.message}", "TOOL_EXECUTION_FAILED").toTransportString(), true)
        }
    }

    /**
     * 从 sendFile 工具结果的 `files` 数组提取文件卡片元数据（含宿主本地路径，供 UI 打开文件用）。
     * 任一文件缺关键字段则整体返回空（与 sendFile 的原子语义一致）。
     */
    private fun extractAttachments(result: ToolResult): List<AgentAttachment> {
        val data = (result as? ToolResult.Success)?.data as? JsonObject ?: return emptyList()
        val files = data["files"] as? JsonArray ?: return emptyList()
        val attachments = files.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val path = obj["path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val localPath = obj["local_path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: path.substringAfterLast('/')
            val mimeType = obj["mime_type"]?.jsonPrimitive?.contentOrNull ?: "application/octet-stream"
            AgentAttachment(
                fileName = name,
                containerPath = path,
                localPath = localPath,
                mimeType = mimeType,
                sizeBytes = obj["size_bytes"]?.jsonPrimitive?.longOrNull ?: 0L,
                isImage = obj["is_image"]?.jsonPrimitive?.booleanOrNull ?: mimeType.startsWith("image/")
            )
        }
        return if (attachments.size == files.size) attachments else emptyList()
    }

    /** 从回传给模型的 sendFile 结果中剥离宿主本地路径（模型只应看到容器路径）。 */
    private fun toolResultSuccessData(raw: String): JsonElement? {
        val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        if ((obj["status"] as? JsonPrimitive)?.contentOrNull != "success") return null
        return obj["data"]
    }

    private fun replaceToolResultData(raw: String, data: JsonElement): String {
        val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return raw
        return JsonObject(obj.toMutableMap().apply { this["data"] = data }).toString()
    }

    private fun stripAttachments(result: ToolResult): ToolResult {
        val success = result as? ToolResult.Success ?: return result
        val data = success.data as? JsonObject ?: return result
        val strippedFiles = (data["files"] as? JsonArray)?.map { elem ->
            val obj = elem as? JsonObject ?: return@map elem
            JsonObject(obj.toMutableMap().apply { remove("local_path") })
        } ?: return result
        val strippedData = data.toMutableMap().apply {
            this["files"] = JsonArray(strippedFiles)
            this["files_attached"] = JsonPrimitive(true)
        }
        return ToolResult.Success(JsonObject(strippedData))
    }

    private suspend fun requestPermissionIfNeeded(
        tool: AgentTool?,
        callId: String,
        arguments: Map<String, JsonElement>,
        argsPreview: String,
        mode: AgentMode,
        sessionId: String?,
        hook: RunHookContext,
        excludedPluginId: String? = null
    ): PermissionCheckResult {
        if (tool == null) {
            return PermissionCheckResult(true)
        }

        // planMode 退出 PLAN 时，后续会有计划审查面板兜底用户决策，
        // 此处权限弹窗冗余，直接放行；进入 PLAN 的方向无后续审查面板，仍走权限弹窗。
        if (tool.name == "planMode" && mode == AgentMode.PLAN) {
            val action = (arguments["action"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
            if (action == "exit") {
                return PermissionCheckResult(true)
            }
        }

        val eval = policyEngine.evaluate(tool, tool.name, arguments, mode)
        if (eval.verdict == ToolPermissionPolicyEngine.Verdict.DENY) {
            val reason = eval.denyReason ?: "该工具被项目安全规则策略禁止执行"
            val code = if (mode == AgentMode.PLAN) "PLAN_MODE_REJECTED" else "SYSTEM_DENIED"
            return PermissionCheckResult(false, reason, code)
        }

        if (tool.permissionPolicy == ToolPermissionPolicy.AUTO_APPROVE) {
            return PermissionCheckResult(true)
        }

        return when (eval.verdict) {
            ToolPermissionPolicyEngine.Verdict.ALLOW -> PermissionCheckResult(true)
            ToolPermissionPolicyEngine.Verdict.DENY -> PermissionCheckResult(false)
            ToolPermissionPolicyEngine.Verdict.ASK -> {
                // 模式切换仍由本人确认；高危 ASK（Shizuku、elevate、配置修改、
                // 删除子代理、危险 rm）同样进入代审核链。
                if (tool.name != "planMode") {
                    val review = pluginHookDispatcher.reviewPermission(
                        runId = hook.runId,
                        sessionId = sessionId,
                        mode = mode.name,
                        scope = hook.scope,
                        agentName = hook.agentName,
                        callId = callId,
                        toolName = tool.name,
                        arguments = JsonObject(arguments),
                        excludedPluginId = excludedPluginId
                    )
                    when (review.decision) {
                        PermissionReviewDecision.ALLOW -> return PermissionCheckResult(true)
                        PermissionReviewDecision.DENY -> return PermissionCheckResult(
                            approved = false,
                            denyReason = review.reason ?: "插件代审核拒绝了该工具调用",
                            errorCode = PLUGIN_REVIEW_DENIED
                        )
                        PermissionReviewDecision.PASS -> Unit
                    }
                }
                val base = tool.buildPermissionRequest(callId, arguments, argsPreview)
                val request = base.copy(
                    title = eval.askTitle ?: base.title,
                    rememberablePatterns = eval.rememberablePatterns,
                    rememberDisabledReason = eval.rememberDisabledReason,
                    sessionId = sessionId.orEmpty()
                )
                when (permissionManager.awaitApproval(request)) {
                    PermissionChoice.REJECT -> PermissionCheckResult(false, "用户拒绝执行该工具", "USER_REJECTED")
                    PermissionChoice.ONCE -> PermissionCheckResult(true)
                    PermissionChoice.ALWAYS -> {
                        if (eval.rememberablePatterns.isNotEmpty()) {
                            policyEngine.remember(tool.name, eval.rememberablePatterns, PermissionScope.PROJECT)
                        }
                        PermissionCheckResult(true)
                    }
                }
            }
        }
    }
}

internal fun appendPlanModeNotice(rawToolResult: String, notice: String): String {
    val result = Json.parseToJsonElement(rawToolResult).jsonObject
    val data = result.getValue("data").jsonPrimitive.content
    return JsonObject(result + ("data" to JsonPrimitive("$data\n\n${notice.trim()}"))).toString()
}
