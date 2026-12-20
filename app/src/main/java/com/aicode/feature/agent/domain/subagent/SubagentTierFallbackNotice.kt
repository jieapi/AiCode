package com.aicode.feature.agent.domain.subagent

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 按父会话记住已经提示过的档位降级：同一会话反复用同一档位派发时，第二次起不再重复解释，
 * 首次说明已留在主代理上下文里。进程内状态，重启后重新提示一次。
 */
@Singleton
class SubagentTierFallbackNotice @Inject constructor() {

    private val shown = ConcurrentHashMap.newKeySet<String>()

    /** 首次遇到这种降级返回 true 并记录，之后同一会话返回 false。 */
    fun firstTime(
        parentSessionId: String,
        requestedTier: SubagentModelTier,
        fallback: SubagentModelFallback,
        appliedTier: SubagentModelTier?
    ): Boolean = shown.add("$parentSessionId|$requestedTier|$fallback|$appliedTier")
}
