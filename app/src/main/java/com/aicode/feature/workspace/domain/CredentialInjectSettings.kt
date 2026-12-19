package com.aicode.feature.workspace.domain

/** 「自动注入 Git 凭证到远程服务器」的服务器开关；由 credentials 侧实现并绑定。 */
interface CredentialInjectSettings {
    fun serverKey(host: String, port: Int): String

    fun isAutoInjectEnabled(serverKey: String): Boolean
}
