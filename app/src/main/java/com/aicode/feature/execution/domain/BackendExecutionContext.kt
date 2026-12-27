package com.aicode.feature.execution.domain
import com.aicode.core.workspace.FileAccessProvider
import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.execution.domain.TerminalSessionProvider
import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.asContextElement

/**
 * 一次后台运行固定下来的执行上下文：后端实例 + 工作区。
 *
 * 绑定后不再跟随 UI 的工作区选择；但执行后端仍必须是当前激活的同一实例。
 * 后端切换、同实例 refresh 或运行环境变化都会让绑定失效，FileAccess/Editor 依赖该语义。
 */
class BackendExecutionBinding(
    val backend: ExecutionBackend,
    val workspace: Workspace? = null,
    /** 插件显式选择的非当前后端操作；不改变全局激活后端，但允许该调用固定到注册后端。 */
    val allowInactiveBackend: Boolean = false
) {
    val instanceId: String = backend.instanceId
    val backendId: String = backend.id
    val environmentCacheKey: String = backend.environmentCacheKey()
    val commandEngine: CommandEngine = backend.commandEngine
    val fileAccess: FileAccessProvider = backend.fileAccess
    val terminalSessionProvider: TerminalSessionProvider? = backend.terminalSessionProvider

    /** 后端仍激活且实例/环境未变化。工作区必须属于同一后端实例。 */
    fun isAvailable(registry: ExecutionBackendRegistry): Boolean {
        if (workspace != null && workspace.instanceId != instanceId) return false
        val current = registry.currentBackend()
        // 同一 ID/实例/environmentKey 的插件 delegate 也可能是重新注册的不同对象，必须按对象身份校验。
        if (!allowInactiveBackend && current !== backend) return false
        if (allowInactiveBackend && registry.find(backendId) !== backend) return false
        if (current.id != backendId && !allowInactiveBackend) return false
        if (backend.id != backendId || backend.instanceId != instanceId ||
            backend.environmentCacheKey() != environmentCacheKey
        ) return false
        // 插件后端把选中工作区保存在适配器内部，不支持同一后端的并发工作区；
        // UI 切走后必须 fail closed，避免把 A 的调用落到 B。内置后端不依赖该状态。
        if (workspace != null && backendId !in BUILTIN_BACKEND_IDS) {
            return registry.isWorkspaceCurrent(workspace.ref)
        }
        return true
    }

    private companion object {
        val BUILTIN_BACKEND_IDS = setOf(
            ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID,
            ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID
        )
    }

    fun checkActive(registry: ExecutionBackendRegistry) {
        check(isAvailable(registry)) { "Execution backend is no longer available" }
    }

    /** 严格校验传入后端就是绑定后端（用于仍以当前后端为入口的委托层）。 */
    fun checkActive(current: ExecutionBackend) {
        check(current === backend && current.instanceId == instanceId && current.environmentCacheKey() == environmentCacheKey) {
            "Execution backend changed during the operation"
        }
    }
}

object BackendExecutionContext {
    private val current = ThreadLocal<BackendExecutionBinding?>()

    fun binding(): BackendExecutionBinding? = current.get()

    fun bind(
        backend: ExecutionBackend,
        workspace: Workspace? = null,
        allowInactiveBackend: Boolean = false
    ): ThreadContextElement<BackendExecutionBinding?> =
        current.asContextElement(BackendExecutionBinding(backend, workspace, allowInactiveBackend))

    /**
     * 把当前线程已有的绑定快照带进 runBlocking / 新线程；不重新创建绑定，也不在此处校验环境。
     * 用于同步文件工具这类会跨线程切换、但必须先保持同一运行上下文的入口。
     */
    fun inherit(): ThreadContextElement<BackendExecutionBinding?> =
        current.asContextElement(current.get())
}