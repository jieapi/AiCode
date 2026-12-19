package com.aicode.feature.plugin.runtime

import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginProviderFormats
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ProviderType
import com.aicode.feature.settings.domain.repository.AIProviderRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import com.aicode.feature.agent.domain.provider.PluginProviderIds

/** 插件运行时注册提供商时传入的声明。 */
data class PluginProviderSpec(
    val localId: String,
    val name: String,
    val format: String,
    val baseUrl: String,
    val useResponseApi: Boolean = false,
    val useResponseWebSocket: Boolean = false
)

/**
 * 把插件运行时注册的提供商落成普通提供商记录，插件停用或卸载时删除。
 *
 * 注册后的条目与用户自建提供商完全同权：可改名、改地址、改 Key、拉取与选择模型。
 * 插件在本机服务端口变化后再次注册同一局部 ID 时，只更新宿主路由字段（类型、地址与新端点开关），
 * 保留使用者改过的名称、模型、Key 与代理等配置。
 */
@Singleton
class PluginProviderRegistrar @Inject constructor(
    private val pluginManager: PluginManager,
    private val providerRepository: AIProviderRepository
) {

    /** 注册或更新本插件的一个提供商；返回落库前的最终配置。 */
    suspend fun register(pluginId: String, spec: PluginProviderSpec): AIProviderConfig {
        pluginManager.ensureLoaded()
        pluginManager.plugins.value.firstOrNull { it.id == pluginId && it.isActive }
            ?: throw PluginHostException("PLUGIN_INACTIVE", "plugin is not active: $pluginId")
        val id = PluginProviderIds.idOf(pluginId, spec.localId)
        val type = providerTypeOf(spec.format)
        val useResponseApi = spec.useResponseApi && type != ProviderType.ANTHROPIC
        val useResponseWebSocket = spec.useResponseWebSocket && type == ProviderType.OPENAI && useResponseApi
        val existing = providerRepository.getProviderById(id)
        val config = if (existing == null) {
            if (pluginProviderIds(pluginId).size >= MAX_PROVIDERS_PER_PLUGIN) {
                throw PluginHostException("PROVIDER_LIMIT", "plugin has too many providers")
            }
            AIProviderConfig(
                id = id,
                name = spec.name,
                type = type,
                apiKey = PLACEHOLDER_API_KEY,
                baseUrl = spec.baseUrl,
                defaultModel = "",
                useResponseApi = useResponseApi,
                useResponseWebSocket = useResponseWebSocket,
                customHeaders = mapOf(SESSION_HEADER_NAME to SESSION_HEADER_VALUE)
            )
        } else {
            existing.copy(
                type = type,
                baseUrl = spec.baseUrl,
                useResponseApi = useResponseApi,
                useResponseWebSocket = useResponseWebSocket
            )
        }
        providerRepository.saveProvider(config)
        return config
    }

    /** 插件停用或卸载：移除它注册的全部提供商记录。 */
    suspend fun removeAll(pluginId: String) {
        val ids = pluginProviderIds(pluginId)
        if (ids.isNotEmpty()) providerRepository.deleteProviders(ids)
    }

    private suspend fun pluginProviderIds(pluginId: String): List<String> =
        providerRepository.getAllProviders().first()
            .map { it.id }
            .filter { PluginProviderIds.pluginIdOf(it) == pluginId }

    private fun providerTypeOf(format: String): ProviderType = when (format) {
        PluginProviderFormats.ANTHROPIC -> ProviderType.ANTHROPIC
        PluginProviderFormats.GEMINI -> ProviderType.GEMINI
        else -> ProviderType.OPENAI
    }

    companion object {
        /** 插件服务自行处理上游凭据；占位值只用于通过宿主适配器的 Key 检查。 */
        const val PLACEHOLDER_API_KEY = "plugin"

        /** 插件本地网关据此识别宿主当前会话；值由 provider 适配器发请求前替换。 */
        const val SESSION_HEADER_NAME = "X-AiCode-Session-Id"
        const val SESSION_HEADER_VALUE = "{{SESSION_ID}}"

        const val MAX_PROVIDERS_PER_PLUGIN = 64
    }
}