package com.aicode.feature.agent.domain.session

import com.aicode.feature.agent.domain.model.ChatDisplayText
import kotlinx.coroutines.flow.StateFlow

/** 聊天显示转化的 UI 投影入口：agent 只依赖该端口，具体实现由插件侧提供并通过 DI 绑定。 */
interface ChatDisplayPort {
    val displays: StateFlow<Map<String, ChatDisplayText>>
    val active: StateFlow<Boolean>
    val revision: StateFlow<Long>
    fun setSession(sessionId: String?)
    fun request(sessionId: String?, messageId: String, text: String)
}
