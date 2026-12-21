package com.aicode.feature.plugin.domain

import com.aicode.feature.agent.domain.skill.Skill
import com.aicode.feature.agent.domain.subagent.AgentDefinition

/** 当前生效的插件技能：插件启用即可用。 */
internal fun PluginManager.collectActiveSkills(): List<Skill> {
    ensureLoaded()
    return _plugins.value
        .filter { it.isActive }
        .flatMap { plugin -> plugin.content.skills.map { it.skill } }
}

/** 全部已读出的插件技能，不论插件是否启用。供设置页全量展示使用。 */
internal fun PluginManager.collectAllSkills(): List<Skill> {
    ensureLoaded()
    return _plugins.value.flatMap { plugin -> plugin.content.skills.map { it.skill } }
}

/** 当前生效的插件子代理定义，条件同 [activeSkills]。 */
internal fun PluginManager.collectActiveAgents(): List<AgentDefinition> {
    ensureLoaded()
    return _plugins.value
        .filter { it.isActive }
        .flatMap { plugin -> plugin.content.agents.map { it.definition } }
}

/**
 * 全部已读出的插件子代理定义，不论插件是否启用。已经派出去的子会话要靠它还原自己的提示词与工具集，
 * 停用只该拦住新的派发。
 */
internal fun PluginManager.collectAllAgents(): List<AgentDefinition> {
    ensureLoaded()
    return _plugins.value.flatMap { plugin -> plugin.content.agents.map { it.definition } }
}

/** 当前生效的插件语言包；编辑器注册 TextMate 语法时使用。 */
internal fun PluginManager.collectActiveLanguages(): List<PluginLanguage> {
    ensureLoaded()
    return _plugins.value
        .filter { it.isActive }
        .flatMap { it.content.languages }
}

/** 当前生效的插件补全词表；编辑器打开文件时按扩展名 / 文件名筛选。 */
internal fun PluginManager.collectActiveCompletions(): List<PluginCompletion> {
    ensureLoaded()
    return _plugins.value
        .filter { it.isActive }
        .flatMap { it.content.completions }
}

/** 当前生效的插件工作区工具：插件启用即可用。 */
internal fun PluginManager.collectActiveWorkspaceTools(): List<PluginWorkspaceTool> {
    ensureLoaded()
    return _plugins.value
        .filter { it.isActive }
        .flatMap { it.content.workspaceTools }
}

/** 全部插件声明的工作区工具，供全部工具库展示添加。 */
internal fun PluginManager.collectAllWorkspaceTools(): List<PluginWorkspaceTool> {
    ensureLoaded()
    return _plugins.value.flatMap { it.content.workspaceTools }
}

/** 当前生效的自定义面板：插件启用即可用，顺序按插件加载顺序与清单声明顺序。 */
internal fun PluginManager.collectActiveDashboards(): List<PluginDashboard> {
    ensureLoaded()
    return _plugins.value
        .filter { it.isActive }
        .flatMap { it.content.dashboards }
}

/** 当前生效的插件 AI 工具：插件启用即可用。 */
internal fun PluginManager.collectActiveTools(): List<PluginTool> {
    ensureLoaded()
    return _plugins.value
        .filter { it.isActive }
        .flatMap { it.content.tools }
}

/** 全部插件声明的 AI 工具，不论插件是否启用；供设置页与调试展示。 */
internal fun PluginManager.collectAllTools(): List<PluginTool> {
    ensureLoaded()
    return _plugins.value.flatMap { it.content.tools }
}

/** 当前生效的插件生命周期 hook：插件启用即可用。 */
internal fun PluginManager.collectActiveHooks(): List<PluginHook> {
    ensureLoaded()
    return _plugins.value
        .filter { it.isActive }
        .flatMap { it.content.hooks }
}

/** 全部插件声明的生命周期 hook，不论插件是否启用或已授权；供设置页与调试展示。 */
internal fun PluginManager.collectAllHooks(): List<PluginHook> {
    ensureLoaded()
    return _plugins.value.flatMap { it.content.hooks }
}

/** 当前生效的插件 MCP server：插件启用即可用。 */
internal fun PluginManager.collectActiveMcpServers(): List<PluginMcpServer> {
    ensureLoaded()
    return _plugins.value
        .filter { it.isActive }
        .flatMap { it.content.mcp }
}

/** 全部插件声明的 MCP server，不论插件是否启用；供设置页展示。 */
internal fun PluginManager.collectAllMcpServers(): List<PluginMcpServer> {
    ensureLoaded()
    return _plugins.value.flatMap { it.content.mcp }
}
