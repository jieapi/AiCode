package com.aicode.feature.agent.domain.workflow

import android.os.SystemClock
import com.aicode.feature.agent.domain.provider.AIResponse
import com.aicode.feature.agent.domain.provider.AIStreamChunk

/**
 * 流式响应累计器：把 [AIProvider.completeStream] 的增量按时间窗口节流后推送，并保留最终响应与调用统计。
 *
 * 独立成类是为了不让 [executeEvents] 的协程状态机为每个增量都插入挂起点——那个 `channelFlow` 主体
 * 是本工程最大的协程方法，规模过大会被 ART 长期交给解释器执行。
 *
 * 节流：上游每个 chunk 都携带完整累积文本，逐条推送会让 ViewModel 端每秒重建几十次状态、
 * UI 端反复重启打字机协程。按时间窗口合并，窗口内只保留最新累积文本，到窗口边界才发送，
 * 把下游事件频率压到 ~16/s；打字机渲染本身有 100ms 节流，少发中间态无感知。
 */
internal class StreamAccumulator(
    private val callStartElapsed: Long,
    private val responseMessageId: String,
    private val materialize: (StringBuilder) -> String = { it.toString() },
    private val emit: suspend (AgentEvent) -> Unit
) {
    private companion object {
        const val DELTA_THROTTLE_MS = 60L
    }

    /** 累积正文（节流推送与最终落库都用它）。 */
    val text = StringBuilder()

    /** 累积思考内容。 */
    val reasoning = StringBuilder()

    var finalResponse: AIResponse? = null
    var ttfbElapsed: Long? = null
    var durationElapsed: Long? = null
    private var requestStartElapsed = callStartElapsed
    var retryAttempts = 0

    private var textDirty = false
    private var reasoningDirty = false
    private var lastTextSentAt = 0L
    private var lastReasoningSentAt = 0L

    suspend fun onChunk(chunk: AIStreamChunk) {
        when (chunk) {
            is AIStreamChunk.RequestQueued -> emit(AgentEvent.RequestQueued(chunk.requestsAhead))
            AIStreamChunk.RequestStarted -> {
                requestStartElapsed = SystemClock.elapsedRealtime()
                emit(AgentEvent.RequestStarted)
            }
            is AIStreamChunk.TextDelta -> {
                markTtfb()
                text.append(chunk.text)
                textDirty = true
                val now = SystemClock.elapsedRealtime()
                if (now - lastTextSentAt >= DELTA_THROTTLE_MS) {
                    flushText()
                    lastTextSentAt = now
                }
            }
            is AIStreamChunk.ReasoningDelta -> {
                // 思考内容也算首字（推理模型先吐思考再吐正文）
                markTtfb()
                reasoning.append(chunk.text)
                reasoningDirty = true
                val now = SystemClock.elapsedRealtime()
                if (now - lastReasoningSentAt >= DELTA_THROTTLE_MS) {
                    flushReasoning()
                    lastReasoningSentAt = now
                }
            }
            is AIStreamChunk.Retrying -> {
                retryAttempts = maxOf(retryAttempts, chunk.attempt)
                reset()
                emit(AgentEvent.Retrying(chunk.attempt, chunk.maxRetries, chunk.error))
            }
            is AIStreamChunk.KeySwitched -> {
                reset()
                emit(AgentEvent.KeySwitched(chunk.newIndex, chunk.total))
            }
            is AIStreamChunk.Final -> {
                // 纯工具调用轮没有文本/思考增量，Final 是首个内容事件，兜底记为 TTFB
                markTtfb()
                durationElapsed = SystemClock.elapsedRealtime() - requestStartElapsed
                finalResponse = chunk.response
            }
            is AIStreamChunk.ToolCallDeclared -> {
                // 工具名先于参数到达：立刻告诉 UI「模型准备调什么」，
                // 免得长参数流式期间一直停在「正在思考」。
                markTtfb()
                emit(AgentEvent.ToolCallPreparing(chunk.name))
            }
        }
    }

    /** 补发窗口内压着的最后一段文本（流结束时调用）。 */
    suspend fun flush() {
        flushText()
        flushReasoning()
    }

    fun generationWindowMillis(totalDurationMillis: Int?): Int? {
        val ttfb = ttfbElapsed ?: return null
        val duration = totalDurationMillis ?: return null
        return (duration - ttfb.toInt()).takeIf { it > 0 }
    }

    private fun markTtfb() {
        if (ttfbElapsed == null) {
            ttfbElapsed = SystemClock.elapsedRealtime() - requestStartElapsed
        }
    }

    /** 重试/换 Key 后重放：丢弃已推送内容，避免新旧文本拼接。 */
    private fun reset() {
        text.setLength(0)
        reasoning.setLength(0)
        textDirty = false
        reasoningDirty = false
        ttfbElapsed = null
        durationElapsed = null
        lastTextSentAt = 0L
        lastReasoningSentAt = 0L
    }

    private suspend fun flushText() {
        if (!textDirty) return
        textDirty = false
        emit(AgentEvent.AssistantDelta(materialize(text), responseMessageId))
    }

    private suspend fun flushReasoning() {
        if (!reasoningDirty) return
        reasoningDirty = false
        emit(AgentEvent.ReasoningDelta(materialize(reasoning), responseMessageId))
    }
}
