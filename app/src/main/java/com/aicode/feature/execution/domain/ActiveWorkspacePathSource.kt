package com.aicode.feature.execution.domain

/** 当前前台工作区的宿主真实路径；由 workspace 实现，execution 的路径工具据此映射容器路径。 */
interface ActiveWorkspacePathSource {
    fun currentPath(): String
}
