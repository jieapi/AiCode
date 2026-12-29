package com.aicode.feature.agent.domain.workflow

import android.os.SystemClock
import android.util.Base64
import com.aicode.core.util.runCancellationSafeTail
import com.aicode.core.workspace.FileAccessProvider
import com.aicode.feature.agent.domain.hook.AgentHookDispatcher
import com.aicode.feature.agent.domain.hook.AgentObserveEvent
import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.model.id
import com.aicode.feature.agent.domain.provider.AIProvider
import com.aicode.feature.agent.domain.provider.AIResponse
import com.aicode.feature.agent.domain.provider.AgentHttpRequestContext
import com.aicode.feature.agent.domain.provider.StreamApiException
import com.aicode.feature.agent.domain.provider.ThinkingSignatureInvalidException
import com.aicode.feature.agent.domain.provider.clampedFrom
import com.aicode.feature.agent.domain.provider.model.ModelContextPolicy
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import com.aicode.feature.agent.domain.provider.reasoningPlanFor
import com.aicode.feature.agent.domain.provider.wireSummary
import com.aicode.feature.agent.domain.session.MessagePersistenceUseCase
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.tool.ToolCall
import com.aicode.feature.agent.domain.model.AgentAttachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 单次模型请求的流水线：请求前压缩与输入预算判定、派发请求级 hook、流式调用与用量结算、
 * 签名失效 / 上下文超限的恢复重发、失败时的部分输出落库，以及调用统计记录与模型直出图片落盘。
 */
@Singleton
class LlmRequestPipeline @Inject constructor(
    private val runCompactor: RunCompactor,
    private val modelResolver: WorkflowModelResolver,
    private val pluginHookDispatcher: AgentHookDispatcher,
    private val messagePersistenceUseCase: MessagePersistenceUseCase,
    private val fileAccess: FileAccessProvider,
    private val callRecorder: LlmCallRecorder
) {
    private companion object {
        /** 模型直出图片落盘目录（与 GenerateImageTool 保持一致）。 */
        const val GENERATED_IMAGE_DIR = "~/.aicode/generated-images"
        const val MAX_GENERATED_IMAGE_BYTES = 20L * 1024 * 1024
    }

    suspend fun call(
        state: AgentSessionState,
        context: AgentContext,
        tools: List<AgentTool>,
        provider: AIProvider,
        systemPrompt: String,
        modelMetadata: ModelMetadata,
        baselineEstimate: Int,
        baselineUsage: Int,
        compactionAttemptFailed: Boolean,
        overflowRecoveryAttempted: Boolean,
        hook: RunHookContext,
        sendEvent: suspend (AgentEvent) -> Unit
    ): LlmCallResult {
        val compactionProvider = modelResolver.compactionProvider(context.sessionId) ?: provider
        val roomSessionId = when (val turn = context.turn) {
            null -> context.sessionId
            else -> (turn.sessionRef as? SessionRef.Room)?.opaqueId
        }
        val preparation = prepareRequest(
            state = state,
            context = context,
            tools = tools,
            provider = provider,
            compactionProvider = compactionProvider,
            systemPrompt = systemPrompt,
            baselineEstimate = baselineEstimate,
            baselineUsage = baselineUsage,
            compactionAttemptFailed = compactionAttemptFailed,
            roomSessionId = roomSessionId,
            hook = hook,
            sendEvent = sendEvent
        )
        val inputBudget = ModelContextPolicy.effectiveInputBudget(modelMetadata)
        sendEvent(AgentEvent.ContextUsage(preparation.predictedInput, inputBudget, true))
        if (preparation.predictedInput >= inputBudget) {
            return LlmCallResult(
                preparation.state,
                preparation.baselineEstimate,
                preparation.baselineUsage,
                preparation.compactionAttemptFailed,
                overflowRecoveryAttempted,
                0,
                AgentAction.LlmError("", "input_budget_exceeded")
            )
        }

        val requestId = UUID.randomUUID().toString()
        hook.sessionId?.let { sessionId ->
            pluginHookDispatcher.dispatch(
                AgentObserveEvent.RequestStarted(
                    runId = hook.runId,
                    sessionId = sessionId,
                    mode = context.mode.name,
                    scope = hook.scope,
                    agentName = hook.agentName,
                    requestId = requestId,
                    messageCount = preparation.messages.size,
                    toolCount = tools.size,
                    estimatedInputTokens = preparation.predictedInput
                )
            )
        }
        // 没有可信会话上下文时不创建请求身份，HTTP hook 中相关字段保持 null。
        val httpContext = hook.sessionId?.let { sessionId ->
            AgentHttpRequestContext(
                runId = hook.runId,
                sessionId = sessionId,
                scope = hook.scope,
                agentName = hook.agentName,
                mode = context.mode.name,
                requestId = requestId
            )
        }

        val callStartElapsed = SystemClock.elapsedRealtime()
        val callStartWall = System.currentTimeMillis()
        val responseMessageId = UUID.randomUUID().toString()
        val stream = StreamAccumulator(callStartElapsed, responseMessageId, emit = sendEvent)
        return CallExecution(
            preparation = preparation,
            context = context,
            tools = tools,
            provider = provider,
            compactionProvider = compactionProvider,
            systemPrompt = systemPrompt,
            modelMetadata = modelMetadata,
            hook = hook,
            sendEvent = sendEvent,
            roomSessionId = roomSessionId,
            httpContext = httpContext,
            requestId = requestId,
            responseMessageId = responseMessageId,
            inputBudget = inputBudget,
            stream = stream,
            callStartElapsed = callStartElapsed,
            callStartWall = callStartWall,
            overflowRecoveryAttempted = overflowRecoveryAttempted
        ).run()
    }

    private class RequestPreparation(
        val state: AgentSessionState,
        val baselineEstimate: Int,
        val baselineUsage: Int,
        val compactionAttemptFailed: Boolean,
        val messages: List<AgentMessage>,
        val requestEstimate: Int,
        val predictedInput: Int
    )

    private class StreamAttempt(
        val response: AIResponse,
        val persistedImages: List<AgentImage>,
        val attachments: List<AgentAttachment>
    )

    private suspend fun prepareRequest(
        state: AgentSessionState,
        context: AgentContext,
        tools: List<AgentTool>,
        provider: AIProvider,
        compactionProvider: AIProvider,
        systemPrompt: String,
        baselineEstimate: Int,
        baselineUsage: Int,
        compactionAttemptFailed: Boolean,
        roomSessionId: String?,
        hook: RunHookContext,
        sendEvent: suspend (AgentEvent) -> Unit
    ): RequestPreparation {
        var currentState = state
        var currentBaselineEstimate = baselineEstimate
        var currentBaselineUsage = baselineUsage
        var didCompactionAttemptFail = compactionAttemptFailed
        var compactedMessages = currentState.messages

        if (!didCompactionAttemptFail) {
            val estimate = estimateInputTokens(systemPrompt, currentState.messages, tools)
            val predictedInput = ContextTokenEstimator.calibrated(
                estimate,
                currentBaselineEstimate,
                currentBaselineUsage
            )
            val compaction = runCompactor.compactBeforeRequest(
                currentState.messages,
                context,
                compactionProvider,
                provider,
                systemPrompt,
                tools,
                predictedInput,
                roomSessionId,
                hook
            ) { event ->
                if (event is AgentEvent.CompactionFailed) didCompactionAttemptFail = true
                sendEvent(event)
            }
            compactedMessages = compaction.messages
            if (compaction.compacted) {
                currentState = currentState.copy(messages = compaction.messages)
                currentBaselineUsage = 0
                currentBaselineEstimate = 0
            }
        }

        val requestEstimate = estimateInputTokens(systemPrompt, compactedMessages, tools)
        return RequestPreparation(
            state = currentState,
            baselineEstimate = currentBaselineEstimate,
            baselineUsage = currentBaselineUsage,
            compactionAttemptFailed = didCompactionAttemptFail,
            messages = compactedMessages,
            requestEstimate = requestEstimate,
            predictedInput = ContextTokenEstimator.calibrated(
                requestEstimate,
                currentBaselineEstimate,
                currentBaselineUsage
            )
        )
    }

    private suspend fun estimateInputTokens(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>
    ): Int = withContext(Dispatchers.Default) {
        ContextTokenEstimator.estimate(systemPrompt, messages, tools)
    }

    /**
     * 单次请求执行期的可变状态。状态放在对象字段上，各阶段拆成独立的挂起函数，
     * 避免整条流水线被编成一个超大协程状态机——debug 包下 ART 解释执行大状态机时，
     * 挂起点恢复阶段的取消异常处理会触发原生崩溃。
     */
    private inner class CallExecution(
        private val preparation: RequestPreparation,
        private val context: AgentContext,
        private val tools: List<AgentTool>,
        private val provider: AIProvider,
        private val compactionProvider: AIProvider,
        private val systemPrompt: String,
        private val modelMetadata: ModelMetadata,
        private val hook: RunHookContext,
        private val sendEvent: suspend (AgentEvent) -> Unit,
        private val roomSessionId: String?,
        private val httpContext: AgentHttpRequestContext?,
        private val requestId: String,
        private val responseMessageId: String,
        private val inputBudget: Int,
        private val stream: StreamAccumulator,
        private val callStartElapsed: Long,
        private val callStartWall: Long,
        overflowRecoveryAttempted: Boolean
    ) {
        private var currentState = preparation.state
        private var currentBaselineEstimate = preparation.baselineEstimate
        private var currentBaselineUsage = preparation.baselineUsage
        private var didAttemptOverflowRecovery = overflowRecoveryAttempted
        private var nextAction: AgentAction? = null
        private var callError: String? = null
        private var callCompleted = false
        private var hookToolCalls = 0
        private var callDurationMillis: Int? = null
        private var messageUsageForEvent: ContextTokenEstimator.TokenUsageResolution? = null
        private var messageUsageStatus: String? = null

        suspend fun run(): LlmCallResult {
            try {
                finishSuccessfulResponse(performModelCall())
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                handleFailure(error)
            } finally {
                recordRequestFinished()
            }
            return LlmCallResult(
                currentState,
                currentBaselineEstimate,
                currentBaselineUsage,
                preparation.compactionAttemptFailed,
                didAttemptOverflowRecovery,
                hookToolCalls,
                checkNotNull(nextAction)
            )
        }

        private suspend fun performModelCall(): StreamAttempt {
            val supportsVision = modelResolver.supportsVision(context)
            val messagesToSend = sanitizeImagesForModel(preparation.messages, supportsVision)
            // 部分 Messages 端点会在生成前校验输入与 max_tokens 的总和：按本轮预测输入临时收紧输出上限。
            val contextWindow = modelMetadata.contextTokens.takeIf { it > 0 } ?: ModelContextPolicy.DEFAULT_CONTEXT_TOKENS
            val outputLimit = provider.maxOutputTokens?.takeIf { it > 0 } ?: ModelContextPolicy.outputReserveTokens(modelMetadata)
            provider.clampOutputTokensForInput(preparation.predictedInput, contextWindow, outputLimit)
            try {
                provider.completeStream(
                    systemPrompt = systemPrompt,
                    messages = messagesToSend,
                    tools = tools,
                    reasoningEffort = context.reasoningEffort,
                    fastMode = context.fastMode,
                    httpContext = httpContext
                ).collect { stream.onChunk(it) }
            } finally {
                provider.restoreOutputTokens()
            }
            callDurationMillis = stream.durationElapsed?.toInt()
                ?: (SystemClock.elapsedRealtime() - callStartElapsed).toInt()
            stream.flush()
            val aiResponse = stream.finalResponse ?: AIResponse(content = stream.text.toString())
            hookToolCalls = aiResponse.toolCalls.size
            val (persistedImages, attachments) = if (aiResponse.images.isNotEmpty()) {
                persistModelImages(aiResponse.images)
            } else {
                emptyList<AgentImage>() to emptyList()
            }
            callCompleted = true
            return StreamAttempt(aiResponse, persistedImages, attachments)
        }

        private suspend fun finishSuccessfulResponse(attempt: StreamAttempt) {
            val aiResponse = attempt.response
            if (aiResponse.stopReason == "model_context_window_exceeded" && !didAttemptOverflowRecovery) {
                didAttemptOverflowRecovery = true
                val recovery = runCompactor.recoverFromOverflow(
                    currentState.messages,
                    context,
                    compactionProvider,
                    provider,
                    systemPrompt,
                    tools,
                    preparation.predictedInput,
                    roomSessionId,
                    sendEvent
                )
                if (recovery.compacted) {
                    currentState = currentState.copy(messages = recovery.messages)
                    currentBaselineUsage = 0
                    currentBaselineEstimate = 0
                    nextAction = AgentAction.InitRequest(recovery.messages)
                }
            }

            if (nextAction != null) return
            val messageUsage = resolveUsageForMessage(
                reported = aiResponse,
                status = "success",
                content = aiResponse.content,
                reasoning = stream.reasoning.toString(),
                toolCalls = aiResponse.toolCalls,
                systemPrompt = systemPrompt,
                messages = preparation.messages,
                tools = tools,
                provider = provider
            )
            messageUsageForEvent = messageUsage
            messageUsageStatus = "success"
            currentBaselineEstimate = preparation.requestEstimate
            currentBaselineUsage = aiResponse.inputTokens
            sendEvent(
                AgentEvent.ContextUsage(
                    if (currentBaselineUsage > 0) currentBaselineUsage else messageUsage.inputTokens,
                    inputBudget,
                    currentBaselineUsage <= 0
                )
            )
            val responseWithReasoning = if (stream.reasoning.isNotEmpty()) {
                aiResponse.copy(reasoning = stream.reasoning.toString())
            } else {
                aiResponse
            }

            if (aiResponse.content.isNotBlank() || aiResponse.toolCalls.isNotEmpty() || attempt.attachments.isNotEmpty()) {
                val persisted = CompletableDeferred<Unit>()
                sendEvent(
                    AgentEvent.AssistantText(
                        aiResponse.content,
                        aiResponse.toolCalls,
                        stream.reasoning.toString(),
                        aiResponse.signature ?: "",
                        messageUsage.inputTokens,
                        messageUsage.outputTokens,
                        aiResponse.cachedInputTokens,
                        aiResponse.thinkingBlocksJson ?: "",
                        attachments = attempt.attachments,
                        messageId = responseMessageId,
                        persisted = persisted,
                        ttfbMillis = stream.ttfbElapsed?.toInt(),
                        generationWindowMillis = stream.generationWindowMillis(callDurationMillis)
                    )
                )
                persisted.await()
            }
            nextAction = AgentAction.LlmResponse(
                if (attempt.persistedImages.isNotEmpty()) responseWithReasoning.copy(images = attempt.persistedImages)
                else responseWithReasoning,
                messageId = responseMessageId
            )
        }

        private suspend fun handleFailure(error: Exception) {
            callDurationMillis = (SystemClock.elapsedRealtime() - callStartElapsed).toInt()
            // 签名校验失败：按官方恢复步骤清掉报错位置及其后的 thinking 快照、落库，再重发一次。
            if (error is ThinkingSignatureInvalidException && stream.text.isEmpty() && stream.reasoning.isEmpty()) {
                val (stripped, changedIds) = stripThinkingSnapshots(currentState.messages, error.fromMessageId)
                if (changedIds.isNotEmpty()) {
                    currentState = currentState.copy(messages = stripped)
                    context.sessionId?.let { sessionId ->
                        runCatching { messagePersistenceUseCase.clearThinkingSnapshots(sessionId, changedIds) }
                    }
                    callError = error.message
                    nextAction = AgentAction.InitRequest(stripped)
                }
            }
            if (!didAttemptOverflowRecovery && stream.text.isEmpty() && stream.reasoning.isEmpty() && isContextOverflow(error)) {
                didAttemptOverflowRecovery = true
                val recovery = runCompactor.recoverFromOverflow(
                    currentState.messages,
                    context,
                    compactionProvider,
                    provider,
                    systemPrompt,
                    tools,
                    preparation.predictedInput,
                    roomSessionId,
                    sendEvent
                )
                if (recovery.compacted) {
                    currentState = currentState.copy(messages = recovery.messages)
                    currentBaselineUsage = 0
                    currentBaselineEstimate = 0
                    callError = error.message
                    nextAction = AgentAction.InitRequest(recovery.messages)
                }
            }
            if (nextAction == null) {
                val partial = stream.text.toString()
                val reasoning = stream.reasoning.toString()
                if (partial.isNotEmpty() || reasoning.isNotBlank()) {
                    val messageUsage = resolveUsageForMessage(
                        reported = stream.finalResponse,
                        status = "error",
                        content = partial,
                        reasoning = reasoning,
                        toolCalls = emptyList(),
                        systemPrompt = systemPrompt,
                        messages = preparation.messages,
                        tools = tools,
                        provider = provider
                    )
                    messageUsageForEvent = messageUsage
                    messageUsageStatus = "error"
                    sendEvent(AgentEvent.AssistantText(
                        partial,
                        emptyList(),
                        reasoning,
                        inputTokens = messageUsage.inputTokens,
                        outputTokens = messageUsage.outputTokens,
                        messageId = responseMessageId
                    ))
                }
                nextAction = AgentAction.LlmError("LLM 调用失败: ${error.message}")
                callError = error.message ?: error.javaClass.simpleName
            }
        }

        private suspend fun recordRequestFinished() {
            val durationMillis = callDurationMillis
                ?: (SystemClock.elapsedRealtime() - callStartElapsed).toInt()
            val usage = stream.finalResponse
            val outputContent = usage?.content?.takeIf { it.isNotEmpty() } ?: stream.text.toString()
            val outputReasoning = usage?.reasoning?.takeIf { it.isNotEmpty() } ?: stream.reasoning.toString()
            val outputToolCalls = usage?.toolCalls.orEmpty()
            val status = when {
                callCompleted -> "success"
                callError != null -> "error"
                else -> "cancelled"
            }
            val resolvedUsage = messageUsageForEvent?.takeIf { messageUsageStatus == status }
                ?: resolveUsageForMessage(
                    reported = usage,
                    status = status,
                    content = outputContent,
                    reasoning = outputReasoning,
                    toolCalls = outputToolCalls,
                    systemPrompt = systemPrompt,
                    messages = preparation.messages,
                    tools = tools,
                    provider = provider
                )
            val sessionId = hook.sessionId ?: return
            pluginHookDispatcher.dispatch(
                AgentObserveEvent.RequestFinished(
                    runId = hook.runId,
                    sessionId = sessionId,
                    mode = context.mode.name,
                    scope = hook.scope,
                    agentName = hook.agentName,
                    requestId = requestId,
                    status = status,
                    inputTokens = usage?.inputTokens ?: 0,
                    outputTokens = usage?.outputTokens ?: 0,
                    toolCalls = usage?.toolCalls?.size ?: 0,
                    durationMs = durationMillis,
                    stopReason = usage?.stopReason,
                    errorCode = callError
                )
            )
            runCancellationSafeTail {
                runCatching {
                    val reasoningPlan = reasoningPlanFor(provider, context.reasoningEffort)
                    callRecorder.record(
                        context,
                        LlmCallStats(
                            providerId = provider.providerId.ifBlank { null },
                            model = provider.model,
                            kind = "chat",
                            inputTokens = resolvedUsage.inputTokens,
                            outputTokens = resolvedUsage.outputTokens,
                            cachedInputTokens = usage?.cachedInputTokens ?: 0,
                            durationMillis = durationMillis,
                            status = status,
                            errorMessage = callError,
                            stopReason = usage?.stopReason,
                            createdAt = callStartWall,
                            cacheCreationTokens = usage?.cacheCreationTokens ?: 0,
                            reasoningEffort = context.reasoningEffort,
                            reasoningWire = reasoningPlan.wireSummary(),
                            reasoningClampedFrom = reasoningPlan.clampedFrom(context.reasoningEffort),
                            ttfbMillis = stream.ttfbElapsed?.toInt(),
                            retryCount = stream.retryAttempts,
                            tokensEstimated = resolvedUsage.estimated
                        )
                    )
                }
            }
        }
    }

    private fun resolveUsageForMessage(
        reported: AIResponse?,
        status: String,
        content: String,
        reasoning: String,
        toolCalls: List<ToolCall>,
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        provider: AIProvider
    ): ContextTokenEstimator.TokenUsageResolution = ContextTokenEstimator.resolveUsage(
        reported = reported,
        status = status,
        hasOutputContent = content.isNotEmpty() || reasoning.isNotEmpty() || toolCalls.isNotEmpty(),
        estimateInput = {
            ContextTokenEstimator.estimateRequest(systemPrompt, messages, tools, provider.model)
        },
        estimateOutput = {
            ContextTokenEstimator.estimateAssistantOutput(content, reasoning, toolCalls, provider.model)
        }
    )

    private fun isContextOverflow(error: Throwable): Boolean {
        if (error is StreamApiException && error.code == "context_window_exceeded") return true
        val text = error.message.orEmpty().lowercase()
        return listOf("context_length_exceeded", "context_window_exceeded", "maximum context length",
            "prompt is too long", "input token limit").any { it in text }
    }

    /**
     * 清掉 [fromMessageId] 及其后所有 assistant 消息的 thinking 快照。
     * 定位失败时清理全部（官方允许的变体）；thinking 文本本身保留，只去掉回传用的签名与快照。
     */
    private fun stripThinkingSnapshots(
        messages: List<AgentMessage>,
        fromMessageId: String?
    ): Pair<List<AgentMessage>, List<String>> {
        val start = fromMessageId
            ?.let { id -> messages.indexOfFirst { it.id == id } }
            ?.takeIf { it >= 0 }
            ?: 0
        val changedIds = mutableListOf<String>()
        val stripped = messages.mapIndexed { index, message ->
            if (
                index >= start &&
                message is AgentMessage.AssistantMessage &&
                (message.signature.isNotEmpty() || message.thinkingBlocksJson.isNotEmpty())
            ) {
                changedIds.add(message.id)
                message.copy(signature = "", thinkingBlocksJson = "")
            } else {
                message
            }
        }
        return stripped to changedIds
    }

    /**
     * 发送前按模型视觉能力处理消息中的图片：
     * - 支持 vision：原样返回。
     * - 不支持：剥离所有图片（仅影响本次发送，不动持久化数据），历史/输入中的图片不会原样发给
     *   非多模态模型导致请求失败；切回多模态模型后图片上下文仍可正常使用。
     */
    private fun sanitizeImagesForModel(
        messages: List<AgentMessage>,
        supportsVision: Boolean
    ): List<AgentMessage> {
        if (supportsVision) return messages
        return messages.map { msg ->
            when (msg) {
                is AgentMessage.UserMessage ->
                    if (msg.images.isEmpty()) msg
                    else msg.copy(images = emptyList(), content = msg.content.ifBlank { "（图片已省略：当前模型不支持图片输入）" })
                is AgentMessage.ToolResultMessage ->
                    if (msg.images.isEmpty()) msg else msg.copy(images = emptyList())
                is AgentMessage.AssistantMessage -> msg
            }
        }
    }

    /**
     * 把模型直出的图片（base64）落盘到 `~/.aicode/generated-images/`，返回带容器路径的 images
     * 与一一对应的 UI 附件（附件只带路径不含 base64，落库不撑爆数据库行）。
     */
    private suspend fun persistModelImages(images: List<AgentImage>): Pair<List<AgentImage>, List<AgentAttachment>> =
        withContext(Dispatchers.IO) {
            val persisted = mutableListOf<AgentImage>()
            val attachments = mutableListOf<AgentAttachment>()
            images.forEach { image ->
                runCatching {
                    val estimatedBytes = image.base64Data.length.toLong() * 3 / 4
                    if (estimatedBytes > MAX_GENERATED_IMAGE_BYTES) return@runCatching
                    val bytes = Base64.decode(image.base64Data, Base64.DEFAULT)
                    if (bytes.isEmpty() || bytes.size > MAX_GENERATED_IMAGE_BYTES) return@runCatching
                    val unique = "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
                    val targetPath = "$GENERATED_IMAGE_DIR/gen_$unique.${extForMime(image.mimeType)}"
                    fileAccess.writeBytes(targetPath, bytes, overwrite = false)
                    val displayPath = fileAccess.toDisplayPath(targetPath)
                    val localFile = fileAccess.copyToLocal(targetPath)
                    persisted.add(image.copy(path = displayPath))
                    attachments.add(
                        AgentAttachment(
                            fileName = targetPath.substringAfterLast('/'),
                            containerPath = displayPath,
                            localPath = localFile.absolutePath,
                            mimeType = image.mimeType,
                            sizeBytes = bytes.size.toLong(),
                            isImage = true
                        )
                    )
                }
            }
            persisted to attachments
        }

    private fun extForMime(mime: String): String = when (mime.lowercase()) {
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        else -> "png"
    }
}
