package com.aicode.feature.agent.domain.session.external

/**
 * 外部会话端口统一抛出的错误；[code] 沿用插件运行时的错误码（如 `SESSION_SOURCE_NOT_FOUND`），
 * 供调用方做日志与降级判断，插件侧的具体异常类型不透出到 agent。
 */
class ExternalSessionException(
    val code: String,
    override val message: String,
    cause: Throwable? = null
) : Exception(message, cause)
