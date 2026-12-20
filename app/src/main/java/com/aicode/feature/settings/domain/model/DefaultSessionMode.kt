package com.aicode.feature.settings.domain.model

import com.aicode.feature.agent.domain.model.AgentMode

/** 新会话的初始模式偏好。 */
enum class DefaultSessionMode {
    /** 记住上次选择：沿用用户上次在工具栏手动切到的 BUILD / AUTO；PLAN 只对当次会话生效。 */
    REMEMBER_LAST,

    /** 每个新会话都从 BUILD 开始。 */
    BUILD,

    /** 每个新会话都从 PLAN 开始：只读，先讨论方案再手动切换。 */
    PLAN,

    /** 每个新会话都从 AUTO 开始：普通权限直接放行。 */
    AUTO
}

/** 偏好里显式固定的模式；[DefaultSessionMode.REMEMBER_LAST] 时为 null。 */
fun DefaultSessionMode.explicitMode(): AgentMode? = when (this) {
    DefaultSessionMode.REMEMBER_LAST -> null
    DefaultSessionMode.BUILD -> AgentMode.BUILD
    DefaultSessionMode.PLAN -> AgentMode.PLAN
    DefaultSessionMode.AUTO -> AgentMode.AUTO
}

/**
 * 新会话实际使用的模式：显式设置优先；「记住上次」取用户上次手动选的模式。
 * PLAN 视为针对当次任务的选择，不跨会话沿用，回落到 BUILD。
 */
fun resolveNewSessionMode(setting: DefaultSessionMode, lastUserMode: AgentMode?): AgentMode =
    setting.explicitMode() ?: if (lastUserMode == AgentMode.AUTO) AgentMode.AUTO else AgentMode.BUILD
