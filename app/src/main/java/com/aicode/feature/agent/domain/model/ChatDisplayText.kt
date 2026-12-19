package com.aicode.feature.agent.domain.model

/** 一条助手消息的纯文本显示投影；[sessionId]/[sourceText] 用于精确匹配当前会话与原文。 */
data class ChatDisplayText(
    val sessionId: String,
    val sourceText: String,
    val text: String
)
