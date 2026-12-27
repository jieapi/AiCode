package com.aicode.feature.workspace.presentation

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicode.feature.execution.domain.ExecutionModeHolder
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import com.aicode.core.workspace.model.Workspace
import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.feature.workspace.domain.model.WorkspaceSidebarPreferences
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class WorkspaceViewModel @Inject constructor(
    private val repository: WorkspaceRepository,
    private val executionModeHolder: ExecutionModeHolder
) : ViewModel() {

    val workspaces: StateFlow<List<Workspace>> = repository.workspaces
    val current: StateFlow<Workspace?> = repository.current

    /** 当前后端实例的侧栏展示名、折叠状态与手动顺序。 */
    val sidebarPreferences: StateFlow<WorkspaceSidebarPreferences> = repository.sidebarPreferences

    private val _isInitializing = MutableStateFlow(!repository.isInitializedForActiveBackend())
    val isInitializing: StateFlow<Boolean> = _isInitializing.asStateFlow()

    /** 本地执行模式（非远程环境）：非远程后端下才可添加外部本地目录工作区。 */
    val isLocalMode: StateFlow<Boolean> = executionModeHolder.activeBackend
        .map { !it.capabilities.isRemoteEnvironment }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            !executionModeHolder.capabilities().isRemoteEnvironment
        )

    /** 远程工作区初始化失败提示（根路径/默认工作区创建失败）。 */
    val initError: StateFlow<String?> = repository.initError

    /** 创建工作树失败原因（git 输出或校验提示）；对话框展示前/后可调用 [consumeWorktreeError] 清空。 */
    val worktreeError: StateFlow<String?> = repository.worktreeError

    /** 添加外部本地工作区失败提示（目录不可写/无法解析等）。 */
    val addError: StateFlow<String?> = repository.addError
    val externalWarningDismissed: StateFlow<Boolean> = repository.externalWarningDismissed
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** 移除外部本地工作区时是否一并删除其聊天记录（用于删除确认文案）。 */
    val deleteExternalWorkspaceSessions: StateFlow<Boolean> = repository.deleteExternalWorkspaceSessionsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** 消费初始化错误提示，避免重复弹 Toast。 */
    fun consumeInitError() {
        repository.consumeInitError()
    }

    /** 消费添加外部工作区失败提示，避免重复弹 Toast。 */
    fun consumeAddError() {
        repository.consumeAddError()
    }

    /** 消费创建工作树的失败提示。 */
    fun consumeWorktreeError() {
        repository.consumeWorktreeError()
    }

    init {
        viewModelScope.launch {
            executionModeHolder.activeBackend.collectLatest {
                _isInitializing.value = !repository.isInitializedForActiveBackend()
                try {
                    repository.initialize()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                } finally {
                    _isInitializing.value = false
                }
            }
        }
    }

    fun selectWorkspace(ref: WorkspaceRef) = viewModelScope.launch {
        runCatching { repository.selectWorkspace(ref) }
    }

    fun createWorkspace(name: String, onResult: (Workspace?) -> Unit = {}) = viewModelScope.launch {
        val ws = runCatching { repository.createWorkspace(name) }.getOrNull()
        onResult(ws)
    }

    /** 在原工作区下创建 git 工作树；失败时回调 null，原因见 [worktreeError]。 */
    fun createWorktree(
        parentRef: WorkspaceRef,
        name: String,
        branch: String,
        onResult: (Workspace?) -> Unit = {}
    ) = viewModelScope.launch {
        val ws = runCatching { repository.createWorktree(parentRef, name, branch) }.getOrNull()
        onResult(ws)
    }

    /** 打开面板前刷新外部工作区可用性（存储卡拔插后列表与当前选中及时更新）。 */
    fun refreshAvailability() = viewModelScope.launch {
        runCatching { repository.refreshAvailability() }
    }

    fun setExternalWarningDismissed(dismissed: Boolean) = viewModelScope.launch {
        runCatching { repository.setExternalWarningDismissed(dismissed) }
    }

    /** 注册用户所选设备目录为外部本地工作区，不自动切换；切换由调用方走确认流程。 */
    fun addExternalWorkspace(uri: Uri, onResult: (Workspace?) -> Unit = {}) = viewModelScope.launch {
        val ws = runCatching { repository.addExternalWorkspace(uri) }.getOrNull()
        onResult(ws)
    }

    fun deleteWorkspace(ref: WorkspaceRef) = viewModelScope.launch {
        runCatching { repository.deleteWorkspace(ref) }
    }

    fun setWorkspacesCollapsed(refs: List<WorkspaceRef>, collapsed: Boolean) = viewModelScope.launch {
        runCatching { repository.setWorkspacesCollapsed(refs, collapsed) }
    }

    /** 保存拖拽释放后的侧栏顺序；repository 按 refs 所属实例持久化。 */
    fun setWorkspaceOrder(refs: List<WorkspaceRef>) = viewModelScope.launch {
        runCatching { repository.setWorkspaceOrder(refs) }
    }

    /** 修改本机展示名；失败（空名/撞名/未知 ref）时回调 false。 */
    fun renameWorkspace(ref: WorkspaceRef, name: String, onResult: (Boolean) -> Unit = {}) =
        viewModelScope.launch {
            val result = runCatching { repository.renameWorkspace(ref, name) }.getOrDefault(false)
            onResult(result)
        }
}
