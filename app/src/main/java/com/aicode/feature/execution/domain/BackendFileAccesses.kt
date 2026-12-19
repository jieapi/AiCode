package com.aicode.feature.execution.domain

import com.aicode.core.workspace.FileAccessProvider

/**
 * 内置后端各自的文件访问提供方：[local] 走 PRoot 容器内文件，[remote] 走远程 SFTP。
 *
 * 由 workspace 模块提供惰性实现；后端经 `Lazy` 持有并在首次访问时才取用，
 * 避开后端构造时触发 `WorkspaceRepository` 等单例链形成的 Hilt 环。
 */
interface BackendFileAccesses {

    val local: FileAccessProvider

    val remote: FileAccessProvider

    companion object {
        /** 只接通 [local] 的固定实现，供不经 Hilt 的手工构造使用。 */
        fun localOnly(fileAccess: FileAccessProvider): BackendFileAccesses =
            object : BackendFileAccesses {
                override val local: FileAccessProvider = fileAccess
                override val remote: FileAccessProvider get() = error("本地后端没有远程文件访问")
            }

        /** 只接通 [remote] 的固定实现，供不经 Hilt 的手工构造使用。 */
        fun remoteOnly(fileAccess: FileAccessProvider): BackendFileAccesses =
            object : BackendFileAccesses {
                override val local: FileAccessProvider get() = error("远程后端没有本地文件访问")
                override val remote: FileAccessProvider = fileAccess
            }
    }
}
