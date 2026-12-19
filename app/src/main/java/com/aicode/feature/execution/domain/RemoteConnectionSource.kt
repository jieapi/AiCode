package com.aicode.feature.execution.domain

import kotlinx.coroutines.flow.Flow

/** 已保存的远程 SSH 连接（execution 自有视图，只含建连所需字段）。 */
data class SavedRemoteConnection(
    val id: String,
    val host: String,
    val port: Int,
    val username: String,
    /** `password` 或 `key`。 */
    val authType: String,
    /** 密码或私钥路径（Keystore 加密）。 */
    val authData: String,
    val passphrase: String?
)

/** 已保存远程连接的只读来源；由工作区模块实现。 */
interface RemoteConnectionSource {

    fun connections(): Flow<List<SavedRemoteConnection>>
}
