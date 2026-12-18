package com.aicode.core.net

/** 提供商级代理查表：AppProxy 据此按目标 URL 或代理服务器地址取 provider 专属代理，不依赖具体注册表实现。 */
interface ProviderProxyLookup {
    fun findByUrl(host: String, path: String?): ProviderProxyEntry?
    fun findByProxyHost(proxyHost: String): ProviderProxyEntry?
}
