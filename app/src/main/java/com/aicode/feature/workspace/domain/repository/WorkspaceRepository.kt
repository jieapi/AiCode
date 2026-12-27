package com.aicode.feature.workspace.domain.repository

import android.net.Uri
import com.aicode.core.workspace.model.BrowserWorkspaceToken
import com.aicode.core.workspace.model.Workspace
import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.feature.execution.domain.ActiveWorkspacePathSource
import com.aicode.feature.workspace.domain.model.WorkspaceSidebarPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * 工作区注册表的对外契约：列表发现、切换、新建、外部工作区、删除、侧栏偏好与路径解析。
 * 实现在 data 层（DataStore + 各后端的 [com.aicode.feature.workspace.data.repository.WorkspaceAccess]），
 * 其他 feature 只依赖本接口。
 */
interface WorkspaceRepository : ActiveWorkspacePathSource {

    /** 浏览器工具绑定当前工作区：传入期望的 ref 校验一致性，返回带校验结果的令牌。 */
    fun bindBrowserWorkspace(expectedRef: WorkspaceRef?): BrowserWorkspaceToken?

    /** 浏览器工具当前绑定的工作区令牌；切换工作区后旧令牌失效，观察方据此刷新。 */
    val browserWorkspaceToken: StateFlow<BrowserWorkspaceToken?>

    /** 当前后端是否已完成一次初始化（可据此判断能否安全访问工作区列表）。 */
    fun isInitializedForActiveBackend(): Boolean

    /** 最近一次新建 / 添加外部工作区的错误文案；消费后清空。 */
    val addError: StateFlow<String?>

    fun consumeAddError()

    /** 「外部工作区路径不可达」警告是否已被用户关闭。 */
    val externalWarningDismissed: Flow<Boolean>

    suspend fun setExternalWarningDismissed(dismissed: Boolean)

    /** 当前后端的工作区列表（含内置与外部）。 */
    val workspaces: StateFlow<List<Workspace>>

    /** 转发「移除外部工作区时是否一并删除其聊天记录」偏好，供删除确认文案使用。 */
    val deleteExternalWorkspaceSessionsFlow: Flow<Boolean>

    /** 当前选中的工作区；后端切换期间短暂为 null。 */
    val current: StateFlow<Workspace?>

    /** 已提交生效的选择（与 [current] 在切换过渡期可能不同步）。 */
    val committedSelection: StateFlow<Workspace?>

    /** 最近一次初始化错误；消费后清空。 */
    val initError: StateFlow<String?>

    fun consumeInitError()

    /** 侧栏折叠与排序偏好（按后端实例持久化）。 */
    val sidebarPreferences: StateFlow<WorkspaceSidebarPreferences>

    /** 启动时恢复上次选择；列表为空时创建默认工作区。 */
    suspend fun initialize()

    /** 重新扫描当前后端的工作区列表。 */
    suspend fun refreshAvailability()

    suspend fun selectWorkspace(id: String)

    suspend fun selectWorkspace(ref: WorkspaceRef)

    suspend fun createWorkspace(rawName: String): Workspace?

    /** 最近一次创建工作树失败的原因（git 输出或校验提示）；消费后清空。 */
    val worktreeError: StateFlow<String?>

    fun consumeWorktreeError()

    /** 在指定工作区下创建 git 工作树（目录固定为 `<原工作区>/.worktrees/<name>`，基于新分支）。 */
    suspend fun createWorktree(parentRef: WorkspaceRef, name: String, branch: String): Workspace?

    /** 添加外部（SAF）工作区，持久化 Uri 授权。 */
    suspend fun addExternalWorkspace(uri: Uri): Workspace?

    suspend fun deleteWorkspace(id: String)

    suspend fun deleteWorkspace(ref: WorkspaceRef)

    /** 当前前台工作区（与当前后端实例一致时才非 null）。 */
    fun activeWorkspace(): Workspace?

    /**
     * 解析指定执行后端的一份工作区快照，不改变前台后端或工作区选择。
     * 插件显式选择本地/远程通道时用它建立固定的执行上下文。
     */
    suspend fun workspaceForBackend(backendId: String): Workspace?

    suspend fun setWorkspacesCollapsed(refs: List<WorkspaceRef>, collapsed: Boolean)

    suspend fun setWorkspaceOrder(refs: List<WorkspaceRef>)

    suspend fun renameWorkspace(ref: WorkspaceRef, name: String): Boolean

    /** 按 ref 在当前后端实例内解析工作区；不在列表中时按插件注册表回退。 */
    fun resolveWorkspace(ref: WorkspaceRef): Workspace?

    /** 旧版仅按路径定位的工作区。 */
    fun resolveLegacyWorkspace(path: String): Workspace?

    /** 运行态用的旧路径解析：本地宿主目录可映射到内置工作区，远程路径按当前连接解析。 */
    suspend fun resolveLegacyRunWorkspace(path: String): Workspace?
}
