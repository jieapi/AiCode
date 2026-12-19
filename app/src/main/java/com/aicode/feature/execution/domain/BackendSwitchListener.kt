package com.aicode.feature.execution.domain

import com.aicode.core.workspace.model.WorkspaceRef

/**
 * 后端切换监听端口：注册表在激活后端变化时经 [onBackendSwitch] 通知监听者，
 * 并与其共用 [lock]，使「前台工作区是否仍有效」的判断与后端切换原子。
 */
interface BackendSwitchListener {

    /** 与监听者共用的锁：注册表的全部状态变更都在此锁内。 */
    val lock: Any

    /** 前台工作区是否仍是 [ref]；插件后端据此判断后台任务能否继续安全调用。 */
    fun isWorkspaceCurrent(ref: WorkspaceRef?): Boolean

    /** 激活后端已变化：监听者作废基于旧后端的状态后，在锁内执行 [publish] 发布新后端。 */
    fun onBackendSwitch(publish: () -> Unit)

    companion object {
        /** 没有监听者时的实现：切换直接发布，只有未绑定工作区的请求视为当前。 */
        val NONE: BackendSwitchListener = object : BackendSwitchListener {
            private val ownLock = Any()

            override val lock: Any get() = ownLock

            override fun isWorkspaceCurrent(ref: WorkspaceRef?): Boolean = ref == null

            override fun onBackendSwitch(publish: () -> Unit) = publish()
        }
    }
}
