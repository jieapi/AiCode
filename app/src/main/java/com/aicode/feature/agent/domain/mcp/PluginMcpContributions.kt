package com.aicode.feature.agent.domain.mcp

import kotlinx.coroutines.flow.Flow

/** 插件贡献的 MCP server 配置；配置名已带插件命名空间，与用户配置同名时用户配置优先。 */
interface PluginMcpContributions {

    /** 当前生效插件贡献的 server 配置。 */
    fun activeServerConfigs(): List<McpServerConfig>

    /** 生效配置快照的变化流：收集时先给出当前快照，之后生效集合每次变化再发出。 */
    val activeServerConfigChanges: Flow<List<McpServerConfig>>
}
