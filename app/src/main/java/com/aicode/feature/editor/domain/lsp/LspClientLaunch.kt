package com.aicode.feature.editor.domain.lsp

import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.execution.domain.ContainerProfile
import com.aicode.feature.editor.data.lsp.LspRuntimeException
import com.aicode.feature.editor.data.lsp.LspRuntimeFailure
import kotlinx.coroutines.CancellationException

/**
 * evaluateLocked 的「启动/复用 server」阶段：进程 key、复用判定、启动与启动后的前置条件复核。
 *
 * 协作类只接收锁外快照并返回结果；客户端句柄、打开文档与状态 emit 仍由 [LspDocumentSessionImpl] 编排，
 * 以保证 lifecycle / syncMutex 的获取顺序与不变量不变。
 */
internal class LspClientLaunch(private val context: LspSessionContext) {

    sealed interface StartResult {
        data class Started(val client: LspClient) : StartResult
        data class Failed(val status: LspStatus, val canInstall: Boolean, val errorName: String) : StartResult
    }

    /** 启动完成、显示 READY 前的复核结果。 */
    sealed interface PostStartCheck {
        data object Ok : PostStartCheck
        data object Unavailable : PostStartCheck
        data object Disabled : PostStartCheck
        data class Paused(val maintenance: Boolean) : PostStartCheck
        data object ChooseServer : PostStartCheck
    }

    /** server/profile/工作区/维护代数共同决定进程身份；任一变化都必须重启而不是复用。 */
    /** 打开文档前后的前置条件复核；不含 closed（调用方已在外层复核）。 */
    sealed interface OpenCheck {
        data object Ok : OpenCheck
        data object TooLarge : OpenCheck
        data object Unavailable : OpenCheck
        data object Disabled : OpenCheck
    }

    /** 打开文档后与最新快照的同步结果。 */
    sealed interface SyncResult {
        data object UpToDate : SyncResult
        data class Changed(val version: Int) : SyncResult
        data object ChooseServer : SyncResult
    }

    fun checkBeforeOpen(textTooLarge: Boolean, settingsEnabled: Boolean): OpenCheck {
        if (textTooLarge) return OpenCheck.TooLarge
        if (!context.bindingAvailable() || !context.workspaceCurrent()) return OpenCheck.Unavailable
        if (!settingsEnabled) return OpenCheck.Disabled
        return OpenCheck.Ok
    }

    suspend fun openDocument(
        ownerId: Long,
        doc: LspWorkspaceUris.LocalDocument,
        spec: LspServerSpec,
        text: String
    ): Int = context.processHost.openOrChange(ownerId, doc.serverUri, spec.languageId, text).version

    suspend fun syncAfterOpen(
        ownerId: Long,
        doc: LspWorkspaceUris.LocalDocument,
        openedText: String,
        openedRevision: Long,
        afterText: String,
        afterRevision: Long,
        selectionValid: () -> Boolean
    ): SyncResult {
        if (afterText == openedText && afterRevision == openedRevision) return SyncResult.UpToDate
        if (!selectionValid()) return SyncResult.ChooseServer
        return SyncResult.Changed(context.processHost.change(ownerId, doc.serverUri, afterText))
    }

    fun processKey(workspace: Workspace, profile: ContainerProfile, spec: LspServerSpec): LspProcessKey =
        LspProcessKey(
            backendInstanceId = context.binding.instanceId,
            backendEnvironmentKey = context.binding.environmentCacheKey,
            workspaceRef = workspace.ref.stableKey,
            workspacePath = workspace.path,
            profileIdentity = profile.id,
            maintenanceGeneration = context.runtime.maintenanceGeneration.value,
            serverId = spec.id,
            pluginRevision = spec.pluginRevision,
            command = spec.command.joinToString("\u0000")
        )

    /** 现有 client 仍是同一进程且未终止时返回它，否则 null。 */
    suspend fun reusableClient(
        ownerId: Long,
        currentClient: LspClient?,
        currentKey: LspProcessKey?,
        key: LspProcessKey
    ): LspClient? {
        val existing = context.processHost.currentClient(ownerId) ?: return null
        return existing.takeIf {
            it === currentClient && currentKey == key && !it.terminated.isCompleted
        }
    }

    suspend fun start(
        ownerId: Long,
        spec: LspServerSpec,
        profile: ContainerProfile,
        workspacePath: String,
        key: LspProcessKey
    ): StartResult = try {
        StartResult.Started(
            context.processHost.acquire(ownerId, key) {
                context.startClient(spec, profile, workspacePath)
            }
        )
    } catch (t: Throwable) {
        if (t is CancellationException) throw t
        val failure = classifyStartFailure(t, spec)
        StartResult.Failed(
            status = failure,
            canInstall = failure == LspStatus.MISSING_COMMAND && spec.install != null,
            errorName = t.javaClass.simpleName
        )
    }

    fun checkAfterStart(
        closed: Boolean,
        key: LspProcessKey,
        settingsEnabled: Boolean,
        foreground: Boolean,
        memoryPaused: Boolean,
        maintenancePaused: Boolean,
        selectionValid: Boolean
    ): PostStartCheck {
        if (closed || !context.bindingAvailable() || !context.workspaceCurrent()) {
            return PostStartCheck.Unavailable
        }
        if (!settingsEnabled) return PostStartCheck.Disabled
        if (context.runtime.maintenanceGeneration.value != key.maintenanceGeneration) {
            return PostStartCheck.Paused(maintenance = true)
        }
        if (!foreground || memoryPaused || maintenancePaused) {
            return PostStartCheck.Paused(maintenance = false)
        }
        if (!selectionValid) return PostStartCheck.ChooseServer
        return PostStartCheck.Ok
    }

    private fun classifyStartFailure(t: Throwable, spec: LspServerSpec): LspStatus {
        if (spec.command.isEmpty() || spec.command.firstOrNull().isNullOrBlank()) return LspStatus.MISSING_COMMAND
        val runtimeFailure = generateSequence(t) { it.cause }
            .filterIsInstance<LspRuntimeException>()
            .firstOrNull()
            ?.reason
        if (runtimeFailure != null) return statusForRuntimeFailure(runtimeFailure)
        val messages = generateSequence(t) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" ")
            .lowercase()
        return when {
            "unsupported" in messages -> LspStatus.UNAVAILABLE
            "no such file" in messages ||
                "not found" in messages ||
                "command not found" in messages ||
                "not installed" in messages ||
                "missing" in messages -> LspStatus.MISSING_COMMAND
            "container" in messages ||
                "not ready" in messages ||
                "not initialized" in messages -> LspStatus.NEEDS_CONTAINER
            else -> LspStatus.FAILED
        }
    }

    private fun statusForRuntimeFailure(reason: LspRuntimeFailure): LspStatus = when (reason) {
        LspRuntimeFailure.UNSUPPORTED -> LspStatus.UNAVAILABLE
        LspRuntimeFailure.NEEDS_CONTAINER -> LspStatus.NEEDS_CONTAINER
        LspRuntimeFailure.MISSING_COMMAND -> LspStatus.MISSING_COMMAND
        LspRuntimeFailure.FAILED -> LspStatus.FAILED
    }
}
