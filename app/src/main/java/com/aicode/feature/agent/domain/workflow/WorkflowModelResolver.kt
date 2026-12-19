package com.aicode.feature.agent.domain.workflow

import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.provider.AIProvider
import com.aicode.feature.agent.domain.provider.ModelMetadataSource
import com.aicode.feature.agent.domain.provider.PluginProviderIds
import com.aicode.feature.agent.domain.provider.ProviderFactory
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.data.repository.CompactionModelSettingsRepository
import com.aicode.feature.agent.data.repository.DefaultModelSettingsRepository
import com.aicode.feature.agent.data.repository.TitleModelSettingsRepository
import com.aicode.feature.agent.domain.repository.AIProviderRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 会话绑定 provider 的解析规则（纯函数，UI 与 [WorkflowModelResolver] 共用）：
 * provider 须启用且已填 apiKey；[boundModel] 为空时沿用 provider 自己的模型，
 * 不在模型列表中时视为绑定失效返回 null。
 */
internal fun boundProviderConfig(config: AIProviderConfig?, boundModel: String?): AIProviderConfig? {
    val provider = config?.takeIf { it.isEnabled && it.hasUsableApiKey } ?: return null
    if (boundModel.isNullOrBlank()) return provider
    return provider.models.takeIf { boundModel in it }?.let { provider.copy(selectedModel = boundModel) }
}

/**
 * 全局默认 provider 的展示回退（纯函数，UI 使用）：provider 须启用且已填 apiKey；
 * 默认模型在其列表中时绑定该模型，否则沿用 provider 自己的模型。
 */
internal fun defaultProviderFallback(config: AIProviderConfig?, defaultModel: String): AIProviderConfig? {
    val provider = config?.takeIf { it.isEnabled && it.hasUsableApiKey } ?: return null
    return if (defaultModel.isNotBlank() && defaultModel in provider.models) {
        provider.copy(selectedModel = defaultModel)
    } else {
        provider
    }
}

/**
 * 工作流的模型解析：按「本轮指定 → 会话绑定 → 全局默认」的优先级找出当前生效的 provider 配置，
 * 为聊天、压缩、标题生成各自创建独立的 [AIProvider] 实例，并提供模型能力元数据（上下文窗口、视觉支持等）。
 */
@Singleton
class WorkflowModelResolver @Inject constructor(
    private val aiProviderRepository: AIProviderRepository,
    private val providerFactory: ProviderFactory,
    private val sessionUseCase: SessionUseCase,
    private val defaultModelSettingsRepository: DefaultModelSettingsRepository,
    private val compactionModelSettingsRepository: CompactionModelSettingsRepository,
    private val titleModelSettingsRepository: TitleModelSettingsRepository,
    private val modelMetadataService: ModelMetadataSource
) {
    /** 当前生效的聊天模型 provider；配置缺失、无 Key 或未选模型时抛出面向用户的提示。 */
    suspend fun effectiveProvider(sessionId: String?): AIProvider {
        val config = providerConfig(sessionId)
            ?: throw IllegalStateException("当前会话未配置模型，请先选择一个模型")
        if (!config.hasUsableApiKey) throw IllegalStateException("「${config.name}」未填写 API Key")
        if (config.effectiveModel.isBlank()) throw IllegalStateException("「${config.name}」未选择模型")
        return standaloneProvider(config, sessionId)
    }

    suspend fun effectiveProvider(context: AgentContext): AIProvider =
        standaloneProvider(providerConfig(context), context.sessionId)

    /** 本轮显式指定的 provider/model 优先；缺失、禁用或无 Key 时回退会话绑定与全局默认。 */
    suspend fun providerConfig(context: AgentContext): AIProviderConfig {
        val turn = context.turn
        val config = if (turn?.providerId.isNullOrBlank()) {
            providerConfig(context.sessionId)
        } else {
            val selected = findProviderConfig(turn.providerId!!)
            selected?.takeIf { it.isEnabled && it.hasUsableApiKey }
                ?.copy(selectedModel = turn.model?.takeIf { it.isNotBlank() } ?: selected.effectiveModel)
        } ?: throw IllegalStateException("当前会话未配置模型，请先选择一个模型")
        if (config.effectiveModel.isBlank()) throw IllegalStateException("「${config.name}」未选择模型")
        return config
    }

    /**
     * 解析当前生效的 provider 配置：优先用 session 绑定的 providerId/model，回退全局 active provider。
     * session 绑定的 provider 不存在或已禁用时回退全局，保证老会话与异常数据不中断。
     */
    suspend fun providerConfig(sessionId: String?): AIProviderConfig? {
        if (sessionId != null) {
            val session = sessionUseCase.getSessionById(sessionId)
            val boundProviderId = session?.providerId
            val boundModel = session?.model
            if (!boundProviderId.isNullOrBlank()) {
                val config = findProviderConfig(boundProviderId)
                if (config == null && PluginProviderIds.isPluginId(boundProviderId)) {
                    throw IllegalStateException("插件提供商已被删除，或提供它的插件已停用/卸载，请重新选择模型")
                }
                boundProviderConfig(config, boundModel)?.let { return it }
            }
        }
        // 回退：新会话默认模型（主页空会话中选择后记忆）；未设置则返回 null，由调用方报错引导。
        val defaultProviderId = defaultModelSettingsRepository.getDefaultProviderId()
        val defaultModel = defaultModelSettingsRepository.getDefaultModel()
        if (defaultProviderId.isNotBlank() && defaultModel.isNotBlank()) {
            val config = findProviderConfig(defaultProviderId)
            if (config == null && PluginProviderIds.isPluginId(defaultProviderId)) {
                throw IllegalStateException("默认插件提供商已被删除，或提供它的插件已停用/卸载，请重新选择模型")
            }
            val fallback = defaultProviderFallback(config, defaultModel)
            if (fallback != null && defaultModel in fallback.models) {
                return fallback
            }
        }
        return null
    }

    suspend fun metadataFor(config: AIProviderConfig): ModelMetadata =
        modelMetadataService.resolve(config.id, config.type, config.effectiveModel)

    suspend fun metadataFor(provider: AIProvider): ModelMetadata =
        modelMetadataService.resolve(provider.providerId, provider.providerType, provider.model)

    /**
     * 压缩轮专用 provider 解析。若用户配置了压缩专用模型且 provider 存在、已启用、有 apiKey，
     * 则返回全新的独立 AIProvider 实例；否则返回 null（沿用当前聊天模型）。
     */
    suspend fun compactionProvider(sessionId: String? = null): AIProvider? {
        val providerId = compactionModelSettingsRepository.getCompactionProviderId().trim()
        if (providerId.isEmpty()) return null
        val model = compactionModelSettingsRepository.getCompactionModel().trim()
        if (model.isEmpty()) return null
        val config = aiProviderRepository.getProviderById(providerId) ?: return null
        if (!config.isEnabled || !config.hasUsableApiKey) return null
        return standaloneProvider(config.copy(selectedModel = model), sessionId)
    }

    /**
     * 标题生成专用 provider 解析。若用户配置了标题总结专用模型且 provider 存在、已启用、有 apiKey，
     * 则返回全新的独立 AIProvider 实例；否则返回 null（沿用当前聊天模型）。
     */
    suspend fun titleProvider(sessionId: String?): AIProvider? {
        val providerId = titleModelSettingsRepository.getTitleProviderId().trim()
        if (providerId.isEmpty()) return null
        val model = titleModelSettingsRepository.getTitleModel().trim()
        if (model.isEmpty()) return null
        val config = aiProviderRepository.getProviderById(providerId) ?: return null
        if (!config.isEnabled || !config.hasUsableApiKey) return null
        return standaloneProvider(config.copy(selectedModel = model), sessionId)
    }

    /** 本轮实际使用的模型是否支持图片输入；取不到配置时按不支持处理。 */
    suspend fun supportsVision(context: AgentContext): Boolean {
        val turn = context.turn
        val config = if (turn?.providerId.isNullOrBlank()) {
            providerConfig(context.sessionId)
        } else {
            findProviderConfig(turn.providerId!!)?.copy(
                selectedModel = turn.model?.takeIf { it.isNotBlank() } ?: turn.model.orEmpty()
            )
        } ?: return false
        val metadata = metadataFor(config)
        return metadata.supportsVision
    }

    /** 插件提供商注册后就是普通提供商记录，直接查仓库即可。 */
    private suspend fun findProviderConfig(id: String): AIProviderConfig? =
        aiProviderRepository.getProviderById(id)

    /**
     * 根据 [config] 创建一个全新的、独立的 [AIProvider] 实例。
     * [scopeId] 用于 Key 粘性与 AI 日志：主会话传会话 id，压缩等旁路请求沿用调用方作用域。
     */
    private suspend fun standaloneProvider(config: AIProviderConfig, scopeId: String?): AIProvider =
        providerFactory.create(config, scopeId)
}
