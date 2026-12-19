package com.aicode.feature.agent.domain.subagent

/**
 * 插件等外部贡献的子代理定义来源：生效定义照常可派发，全部定义（含未生效）供设置页与在途子会话还原。
 */
interface AgentDefinitionContributionSource : AgentDefinitionSource {

    /** 该来源提供的全部定义，不论是否生效；已经派出去的子会话要靠它还原自己的提示词与工具集。 */
    fun listAllDefinitions(): List<AgentDefinition>

    /** 贡献集合的变更序号，并入子代理清单的缓存版本。 */
    val revision: Long
}
