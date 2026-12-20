package com.aicode.feature.agent.domain.provider

/**
 * 插件为某个执行后端（或其下单个工作区）声明的默认模型。宿主在插件工作区里新建本地会话、
 * 或会话尚未绑定模型时，先取这里的声明，再回退全局「新会话默认模型」。
 */
interface WorkspaceModelPreferences {

    /** 返回 (providerId, model)；先匹配工作区级声明，再匹配后端级声明，都没有返回 null。 */
    fun defaultModelFor(backendInstanceId: String, workspaceId: String): Pair<String, String>?
}
