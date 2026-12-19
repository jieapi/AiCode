package com.aicode.feature.agent.domain.session.external

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonElement

/** 被动订阅与断流重连策略；订阅块解析、协议帧与退避实现由插件侧适配器持有。 */
interface ExternalSessionWatch {
    /** 无进展时最多重试次数，超过后调用方停止重连。 */
    val maxFailuresWithoutProgress: Int

    fun watchMessages(
        sourceKey: String,
        sessionId: String,
        afterCursor: JsonElement? = null
    ): Flow<ExternalSessionWatchEvent>

    /** 仅在调用方确认来源、会话与 epoch 仍有效后调用，避免过期事件覆盖当前附件授权索引。 */
    fun registerWatchAttachments(sourceKey: String, sessionId: String, messages: List<ExternalSessionMessage>)

    /** 该错误是否表示订阅在当前插件上不可用，应直接退回历史分页而不进入重试循环。 */
    fun shouldFallBackToHistory(error: Throwable): Boolean

    /** 断流重连的有界退避；有进展时从头计数。 */
    fun backoffMs(failures: Int): Long
}
