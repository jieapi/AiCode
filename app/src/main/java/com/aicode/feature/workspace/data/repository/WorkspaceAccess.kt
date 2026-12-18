package com.aicode.feature.workspace.data.repository

import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.container.ExecutionBackend
import com.aicode.feature.workspace.domain.model.Workspace
import kotlinx.coroutines.CancellationException

/** 工作区仓库相关日志标签。 */
internal const val WORKSPACE_TAG = "WorkspaceRepository"

/**
 * 工作区访问策略：封装各执行后端的工作区发现、创建与删除。
 *
 * 只负责后端 I/O；工作区选择、DataStore 元数据、会话清理与错误提示仍由 [WorkspaceRepository] 管理。
 */
internal interface WorkspaceAccess {
    /** 列出该后端的工作区；后端不可用时返回空列表。 */
    suspend fun listWorkspaces(backend: ExecutionBackend): List<Workspace>

    /**
     * 创建工作区目录。
     *
     * @param existingNames 当前已知的工作区名称，供本地后端做重名校验。
     * @param checkCurrent 在可能耗时的后端调用之间校验当前操作仍然有效。
     * @return 创建成功的工作区；名称非法、已存在或后端不可用时返回 null。
     */
    suspend fun createWorkspace(
        backend: ExecutionBackend,
        name: String,
        existingNames: Set<String>,
        checkCurrent: suspend () -> Unit
    ): Workspace?

    /**
     * 物理删除工作区（本地目录 / 远程目录 / 插件侧记录）。
     *
     * @param checkCurrent 在删除前校验当前操作仍然有效。
     */
    suspend fun deleteWorkspace(
        backend: ExecutionBackend,
        target: Workspace,
        checkCurrent: suspend () -> Unit
    ): Boolean

    /** 未选中工作区时该后端的默认路径；无默认路径返回 null。 */
    fun fallbackPath(): String?
}

/** 后端调用统一兜底：取消异常原样抛出，其余异常记录日志并返回 null。 */
internal suspend fun <T> backendCall(block: suspend () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    FileLogger.w(WORKSPACE_TAG, "Workspace backend operation failed", e)
    null
}
