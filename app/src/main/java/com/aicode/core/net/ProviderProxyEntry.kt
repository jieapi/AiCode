package com.aicode.core.net

/** 提供商级代理条目：由 [ProviderProxyLookup] 按目标 URL 查表得到。 */
data class ProviderProxyEntry(
    val providerId: String,
    val type: ProxyType,
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
    /** baseUrl 的路径前缀（已归一化：去尾斜杠；根路径为空串，匹配该主机全部请求）。 */
    val basePath: String = ""
) {
    val valid: Boolean get() = host.isNotBlank() && port in 1..65535
}
