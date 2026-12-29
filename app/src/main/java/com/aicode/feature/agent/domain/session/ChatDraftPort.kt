package com.aicode.feature.agent.domain.session

/** 输入框文本草稿读取端口，供插件宿主等非 presentation 模块读取未发送草稿。 */
interface ChatDraftPort {
    fun getText(sessionId: String): String
}
