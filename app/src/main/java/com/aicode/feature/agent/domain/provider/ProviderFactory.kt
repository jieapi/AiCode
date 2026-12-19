package com.aicode.feature.agent.domain.provider

import com.aicode.feature.agent.domain.provider.model.AIProviderConfig

/** 按提供商配置装配一个独立的 [AIProvider] 实例；实现在 data 层，主对话 / 压缩轮 / 视觉工具 / 插件模型句柄都经此端口。 */
interface ProviderFactory {
    suspend fun create(config: AIProviderConfig, scopeId: String?): AIProvider
}
