package com.aicode.feature.agent.presentation

import androidx.lifecycle.ViewModel
import com.aicode.feature.agent.domain.model.ChatDisplayText
import com.aicode.feature.agent.domain.session.ChatDisplayPort
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/**
 * 聊天显示转化的 UI 投影入口。
 *
 * 独立于 [AIAgentViewModel]：只把 [ChatDisplayPort] 提供的纯文本投影暴露给聊天列表，不写回
 * `AgentUIMessage.content`、Markdown 缓存或任何消息操作。会话切换在这里转给端口，
 * 由实现方清空缓存与在途任务。
 */
@HiltViewModel
class ChatDisplayViewModel @Inject constructor(
    private val service: ChatDisplayPort
) : ViewModel() {

    /** 当前会话的 messageId → 纯文本投影。调用方需先用 `sourceText` 精确比对原文。 */
    val displays: StateFlow<Map<String, ChatDisplayText>> = service.displays

    /** 当前是否存在仍生效的显示转化授权；用于避免无授权时发起请求。 */
    val active: StateFlow<Boolean> = service.active

    /** 授权、插件或会话变化时递增；聊天列表据此重试当前可见消息。 */
    val revision: StateFlow<Long> = service.revision

    fun setSession(sessionId: String?) {
        service.setSession(sessionId)
    }

    fun request(sessionId: String?, messageId: String, text: String) {
        service.request(sessionId, messageId, text)
    }
}