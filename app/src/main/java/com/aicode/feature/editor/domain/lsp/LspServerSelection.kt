package com.aicode.feature.editor.domain.lsp

import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.execution.domain.ContainerProfile
import kotlinx.coroutines.flow.first

/**
 * evaluateLocked 的「选服务器」阶段：从插件候选里按持久化选择解析出本轮要用的 server。
 *
 * 只做判定并返回结果，不修改会话状态、不停止客户端；状态迁移与 emit 由 [LspDocumentSessionImpl] 编排。
 */
internal class LspServerSelection(private val context: LspSessionContext) {

    sealed interface Outcome {
        /** 没有可用候选（或文档过大且无候选）。 */
        data object Unavailable : Outcome

        /** 文档过大；候选仍随 [Result.candidates] 交回，供 UI 判断是否展示 TOO_LARGE。 */
        data object TooLarge : Outcome

        /** 首次使用、插件升级/卸载或尚未确认：交给用户重新确认。 */
        data class ChooseServer(val candidates: List<LspServerSpec>, val canPrepare: Boolean) : Outcome

        /** 选中的 server 没有可执行命令。 */
        data class MissingCommand(
            val spec: LspServerSpec,
            val candidates: List<LspServerSpec>,
            val canPrepare: Boolean,
            val canInstall: Boolean
        ) : Outcome

        /** 选出可用 server。 */
        data class Selected(val spec: LspServerSpec) : Outcome
    }

    /** [candidates] 是过滤后的插件候选，各分支都要用它更新会话的候选缓存。 */
    data class Result(val candidates: List<LspServerSpec>, val outcome: Outcome)

    suspend fun select(
        doc: LspWorkspaceUris.LocalDocument,
        workspace: Workspace,
        profile: ContainerProfile,
        fallbackServers: List<LspServerSpec>,
        textTooLarge: Boolean
    ): Result {
        val candidates = runCatching { context.plugins.servers.first() }.getOrDefault(fallbackServers)
            .filter { candidate ->
                candidate.matches(doc.relativePath) &&
                    runCatching { context.plugins.isCurrent(candidate) }.getOrDefault(false)
            }
            .distinctBy { it.id }
        if (textTooLarge) return Result(candidates, Outcome.TooLarge)
        if (candidates.isEmpty()) return Result(candidates, Outcome.Unavailable)

        val storedChoices = candidates.map { it.languageId }.distinct().mapNotNull { languageId ->
            runCatching { context.choices.choiceFor(workspace.ref, languageId) }.getOrNull()
        }
        val validChoice = storedChoices
            .firstOrNull { choice -> candidates.any { choice.matches(it) } }
            ?.let { choice -> candidates.first { choice.matches(it) } }

        if (validChoice == null) {
            // 首次使用、插件升级/卸载或尚未确认：不自动沿用任何候选，交给用户重新确认。
            return Result(candidates, Outcome.ChooseServer(candidates, canPrepare(profile)))
        }
        if (!selectionStillValid(validChoice, doc)) {
            return Result(candidates, Outcome.ChooseServer(candidates, canPrepare(profile)))
        }
        if (validChoice.command.isEmpty() || validChoice.command.firstOrNull().isNullOrBlank()) {
            return Result(
                candidates,
                Outcome.MissingCommand(
                    spec = validChoice,
                    candidates = candidates,
                    canPrepare = canPrepare(profile),
                    canInstall = validChoice.install != null
                )
            )
        }
        return Result(candidates, Outcome.Selected(validChoice))
    }

    private fun selectionStillValid(spec: LspServerSpec, doc: LspWorkspaceUris.LocalDocument): Boolean {
        if (!spec.matches(doc.relativePath)) return false
        return runCatching { context.plugins.isCurrent(spec) }.getOrDefault(false)
    }

    private fun canPrepare(profile: ContainerProfile): Boolean =
        runCatching { context.runtime.canPrepare(profile) }.getOrDefault(false)
}
