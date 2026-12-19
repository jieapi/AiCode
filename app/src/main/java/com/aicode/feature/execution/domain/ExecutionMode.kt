package com.aicode.feature.execution.domain

/** 执行环境模式。 */
enum class ExecutionMode {
    /** 本地 PRoot 容器（原有行为）。 */
    LOCAL_PROOT,
    /** 远程 SSH 服务器。 */
    REMOTE_SSH
}
