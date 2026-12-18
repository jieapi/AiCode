package com.aicode.core.net

/** 默认不走代理的主机/网段列表（含内网 CIDR）。顶层常量：ProxyConfig 主构造函数默认值不能引用 companion 成员。 */
const val DEFAULT_NO_PROXY = "localhost,127.0.0.1,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,::1"

/** 全局 HTTP/SOCKS5 代理配置快照。 */
data class ProxyConfig(
    val enabled: Boolean = false,
    val type: ProxyType = ProxyType.HTTP,
    val host: String = "",
    val port: Int = 0,
    val username: String = "",
    val password: String = "",
    /** 不走代理的主机列表（逗号分隔，精确匹配 host）。 */
    val noProxy: String = DEFAULT_NO_PROXY
) {
    /** 配置是否完整可用：仅当开启且 host 非空、port 合法时才会真正走代理。 */
    val valid: Boolean
        get() = host.isNotBlank() && port in 1..65535
}
