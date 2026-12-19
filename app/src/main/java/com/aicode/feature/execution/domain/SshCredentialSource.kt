package com.aicode.feature.execution.domain

/** 要注入远程服务器的 Git 凭据（store 格式所需字段，每 host 一条）。 */
data class SshGitCredential(
    val host: String,
    val username: String,
    val token: String
)

/** 远程 Git 凭据注入时的凭据来源；由凭据模块实现。 */
interface SshCredentialSource {

    suspend fun gitCredentials(): List<SshGitCredential>
}
