package com.aicode.feature.editor.domain.lsp

import com.aicode.feature.execution.domain.ContainerProfile

/**
 * evaluateLocked 的「容器与前后台」阶段：容器未就绪、切后台或内存暂停时不得启动/复用 server。
 *
 * 只做判定并返回结果；停止客户端与状态 emit 由 [LspDocumentSessionImpl] 编排。
 */
internal class LspContainerPreparation(private val context: LspSessionContext) {

    sealed interface Outcome {
        /** 容器未就绪，需要用户准备。 */
        data object NeedsContainer : Outcome

        /** 切后台或内存压力暂停。 */
        data object Paused : Outcome

        /** 可以继续复用/启动 server。 */
        data object Ready : Outcome
    }

    fun evaluate(profile: ContainerProfile, foreground: Boolean, memoryPaused: Boolean): Outcome {
        if (!runCatching { context.runtime.isReady(profile) }.getOrDefault(false)) {
            return Outcome.NeedsContainer
        }
        if (!foreground) return Outcome.Paused
        if (memoryPaused) return Outcome.Paused
        return Outcome.Ready
    }
}
