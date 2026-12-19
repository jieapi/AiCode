package com.aicode.feature.execution.domain

/**
 * 内置后端各自的终端会话提供方：[local] 走本地 Termux PTY，[remote] 走远程 SSH shell channel。
 *
 * 由 terminal 模块提供惰性实现；后端经 `Lazy` 持有并在首次访问时才取用，
 * 避开后端构造时触发 `ExecutionModeHolder` / `WorkspaceRepository` 单例链形成的 Hilt 环。
 */
interface BackendTerminalSessions {

    val local: TerminalSessionProvider

    val remote: TerminalSessionProvider

    companion object {
        /** 只接通 [local] 的固定实现，供不经 Hilt 的手工构造使用。 */
        fun localOnly(provider: TerminalSessionProvider): BackendTerminalSessions =
            object : BackendTerminalSessions {
                override val local: TerminalSessionProvider = provider
                override val remote: TerminalSessionProvider get() = error("本地后端没有远程终端会话")
            }

        /** 只接通 [remote] 的固定实现，供不经 Hilt 的手工构造使用。 */
        fun remoteOnly(provider: TerminalSessionProvider): BackendTerminalSessions =
            object : BackendTerminalSessions {
                override val local: TerminalSessionProvider get() = error("远程后端没有本地终端会话")
                override val remote: TerminalSessionProvider = provider
            }
    }
}
