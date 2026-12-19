package com.aicode.feature.agent.domain.session.external

import com.aicode.feature.agent.domain.tool.question.PendingUserQuestion
import com.aicode.feature.agent.domain.tool.question.QuestionItem

/**
 * 待回答的外部会话结构化问题。[id] 是宿主生成的不透明本地 id；页面只应使用它提交答案，
 * 插件传入的 requestId 只用于进程侧的幂等判定。
 */
data class PendingExternalQuestion(
    val id: String,
    val pluginId: String,
    val pluginName: String,
    /** 外部会话 composite id：`sourceKey|sessionId`。 */
    val sessionId: String,
    val questions: List<QuestionItem>
) {
    fun toPendingUserQuestion(): PendingUserQuestion =
        PendingUserQuestion(id = id, questions = questions, sessionId = sessionId)
}
