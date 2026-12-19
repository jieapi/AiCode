package com.aicode.feature.terminal.domain

import com.aicode.feature.execution.domain.RunState
import com.aicode.feature.workspace.domain.model.WorkspaceRef
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView

/**
 * 一个终端标签：会话 + 渲染视图 + 元数据。
 *
 * [view] 由 Compose 在创建 [TerminalView] 后回填；切换标签时复用同一会话、重新挂载视图。
 * [client] 的 viewProvider 始终读 [view]，故无论视图如何重建都能把输出刷到当前挂载的视图。
 *
 * 本地与远程终端模式共用此类型——区别仅在 [session] 背后的 [com.termux.terminal.SessionBackend]
 * （本地 SubprocessBackend fork 进程，远程 SSH shell 流）。
 */
class TerminalTab(
    val id: String,
    title: String,
    val session: TerminalSession,
    val isBackground: Boolean,
    val command: String?,
    val notifyOnExit: Boolean = false,
    /** 发起该后台命令的会话 id；交互标签为 null。回调据此路由回原会话。 */
    val sourceSessionId: String? = null,
    /** 创建标签时固定的工作区；同一后端实例下按它隔离标签与 active 状态。 */
    val workspaceRef: WorkspaceRef? = null,
    /** 创建标签时固定的工作区真实路径，PRoot 挂载与 SSH cd 都使用该快照。 */
    val workspacePath: String = "",
    /** 创建该标签的插件；用户交互标签与 AI 后台命令为 null。 */
    val ownerPluginId: String? = null,
    val client: com.termux.terminal.TerminalSessionClient? = null,
    runState: RunState
) {
    var title: String = title
        internal set

    @Volatile
    var view: TerminalView? = null

    var runState: RunState = runState
        internal set

    /**
     * 是否已向 AI 发出过完成事件。兜底监控与 onFinished 都可能触发完成，
     * 用此标记保证同一命令只回调一次，避免进程迟退时重复通知。
     */
    @Volatile
    var finishedNotified: Boolean = false
}

