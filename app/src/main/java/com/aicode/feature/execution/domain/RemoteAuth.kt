package com.aicode.feature.execution.domain

/** 远程连接的认证方式：密码，或私钥文件（可带口令）。 */
sealed class RemoteAuth {
    data class Password(val password: String): RemoteAuth()
    data class PrivateKey(val privateKeyPath: String, val passphrase: String? = null): RemoteAuth()
}
