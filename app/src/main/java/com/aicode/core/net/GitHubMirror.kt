package com.aicode.core.net

import java.net.URI

/** 默认 GitHub 加速镜像：gh-proxy 的 v6 节点（同时有 IPv4 与原生 IPv6，实测最稳、首字节最低）。 */
const val DEFAULT_GITHUB_MIRROR = "https://v6.gh-proxy.org/"

/**
 * 允许套镜像前缀的 GitHub 主机。`api.github.com` 与 `github.com/login` 下的 OAuth 端点刻意不在其中：
 * 前者由 [GitHubApi] 直连并附带 token，后者是登录流程，二者都不能经第三方镜像。
 */
val MIRRORED_GITHUB_HOSTS = setOf(
    "github.com",
    "raw.githubusercontent.com",
    "objects.githubusercontent.com",
    "codeload.github.com"
)

/** `{url}` 是 URI 非法字符，校验前先换成合法地址再解析。 */
private const val MIRROR_PLACEHOLDER_PROBE = "https://github.com/placeholder"

/** 镜像地址是否合法：留空（直连）或 http(s) 且 host 非空、不含 userinfo。 */
fun isValidGitHubMirror(value: String): Boolean {
    val v = value.trim()
    if (v.isEmpty()) return true
    val uri = runCatching { URI(v.replace("{url}", MIRROR_PLACEHOLDER_PROBE)) }.getOrNull() ?: return false
    return (uri.scheme == "https" || uri.scheme == "http") && uri.host != null && uri.userInfo == null
}

/**
 * 把 GitHub 文件地址套上镜像。留空、非法或目标 host 不在 [MIRRORED_GITHUB_HOSTS] 时原样返回；
 * 镜像含 `{url}` 时按占位符替换，否则按 gh-proxy 系约定做前缀拼接：
 * `https://v6.gh-proxy.org/https://github.com/...`。
 */
fun applyGitHubMirror(url: String, mirror: String): String {
    val m = mirror.trim()
    if (m.isEmpty() || !isValidGitHubMirror(m)) return url
    val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return url
    if (host !in MIRRORED_GITHUB_HOSTS) return url
    return if (m.contains("{url}")) m.replace("{url}", url) else m.trimEnd('/') + "/" + url
}
