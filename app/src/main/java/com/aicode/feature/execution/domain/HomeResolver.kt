package com.aicode.feature.execution.domain

/**
 * 容器内 `$HOME` 的缓存入口：引擎在容器就绪后查到真实 home 写入，供各工具展开 `~`。
 */
interface HomeResolver {

    /** 本地容器内真实 home；容器未就绪为 null。 */
    var containerHome: String?
}
