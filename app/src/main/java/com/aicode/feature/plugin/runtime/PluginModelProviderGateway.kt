package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.provider.AIProvider
import com.aicode.feature.agent.domain.provider.ProviderInstanceFactory
import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.plugin.domain.PluginHostPaths
import com.aicode.feature.settings.data.remote.ModelMetadataService
import com.aicode.feature.settings.data.repository.DefaultModelSettingsRepository
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import com.aicode.feature.settings.domain.repository.AIProviderRepository
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.aicode.feature.agent.domain.provider.PluginProviderIds

/** 模型请求参数：思考强度、输出上限与温度。 */
internal data class ModelParams(
    val reasoningEffort: String? = null,
    val maxOutputTokens: Int? = null,
    val temperature: Float? = null
)

/**
 * provider 集成：解析供应商与模型、校验启用状态与凭据、读取模型元数据、
 * 创建 provider 实例，并负责请求参数的解析与按模型能力校验。
 */
internal class PluginModelProviderGateway(
    private val providerRepository: AIProviderRepository,
    private val providerFactory: ProviderInstanceFactory,
    private val modelMetadataService: ModelMetadataService,
    private val defaultModelSettingsRepository: DefaultModelSettingsRepository
) {

    /** 已配置的供应商；不返回 Key、地址、自定义头或代理配置。 */
    suspend fun listProviders(): JsonElement {
        val defaultProviderId = defaultModelSettingsRepository.getDefaultProviderId()
        val providers = providerRepository.getAllProviders().first()
        return buildJsonObject {
            put("providers", JsonArray(providers.map { config ->
                buildJsonObject {
                    put("id", config.id)
                    put("name", config.name)
                    put("type", config.type.name.lowercase(Locale.ROOT))
                    put("enabled", config.isEnabled)
                    put("hasKey", config.hasUsableApiKey)
                    put("isPlugin", PluginProviderIds.isPluginId(config.id))
                    put("isDefault", config.id == defaultProviderId)
                    put("defaultModel", config.defaultModel)
                    put("selectedModel", config.selectedModel)
                    put("modelCount", config.models.size)
                }
            }))
        }
    }

    /** 供应商已添加的模型及元数据；默认不联网，不写回供应商配置。 */
    suspend fun listModels(params: JsonObject): JsonElement {
        val providerId = PluginHostPaths.requireString(params, "providerId").trim()
        val config = requireProvider(providerId)
        val modelIds = configuredModels(config)
        val listed = modelIds.take(MAX_MODELS)
        val metadata = modelMetadataService.resolveAll(config.id, config.type, listed)
        return buildJsonObject {
            put("providerId", config.id)
            put("models", JsonArray(listed.map { id -> modelJson(metadata.getValue(id)) }))
            if (modelIds.size > listed.size) put("truncated", true)
        }
    }

    suspend fun requireProvider(providerId: String): AIProviderConfig =
        providerRepository.getProviderById(providerId)
            ?: throw PluginHostException("PROVIDER_NOT_FOUND", "provider not found: $providerId")

    fun ensureProviderUsable(config: AIProviderConfig) {
        if (!config.isEnabled) {
            throw PluginHostException("PROVIDER_DISABLED", "provider is disabled: ${config.id}")
        }
        if (!config.hasUsableApiKey) {
            throw PluginHostException("PROVIDER_NO_KEY", "provider has no usable key: ${config.id}")
        }
    }

    fun resolveModel(config: AIProviderConfig, requested: String?): String {
        val model = requested?.trim()?.takeIf { it.isNotEmpty() } ?: config.effectiveModel
        if (model.isBlank()) {
            throw PluginHostException("MODEL_NOT_AVAILABLE", "provider has no model: ${config.id}")
        }
        val available = configuredModels(config)
        if (model !in available) {
            throw PluginHostException(
                "MODEL_NOT_AVAILABLE",
                "model $model is not in provider ${config.id}"
            )
        }
        return model
    }

    private fun configuredModels(config: AIProviderConfig): List<String> =
        (config.models + listOf(config.defaultModel, config.selectedModel))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    fun ensureChatModel(metadata: ModelMetadata) {
        if (metadata.modelType != ModelMetadata.ModelType.CHAT) {
            throw PluginHostException("MODEL_UNSUPPORTED", "model is not a chat model: ${metadata.id}")
        }
    }

    suspend fun resolveMetadata(config: AIProviderConfig, model: String): ModelMetadata =
        modelMetadataService.resolve(config.id, config.type, model)

    suspend fun createProvider(config: AIProviderConfig, model: String, scopeId: String): AIProvider =
        try {
            providerFactory.create(config.copy(selectedModel = model, useResponseWebSocket = false), scopeId)
        } catch (e: IllegalStateException) {
            throw PluginHostException("PROVIDER_NO_KEY", e.message ?: "provider has no usable key")
        }

    /** 错误信息里需要抹掉的凭据明文。 */
    fun secretValues(config: AIProviderConfig): List<String> =
        config.effectiveApiKeys.map { it.value }

    fun parseParams(raw: JsonElement?): ModelParams {
        if (raw == null || raw is JsonNull) return ModelParams()
        val obj = raw as? JsonObject ?: throw paramInvalid("params must be an object")
        val reasoningEffort = optionalString(obj, "reasoningEffort")?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.also { if (it.length > MAX_REASONING_EFFORT_CHARS) throw paramInvalid("reasoningEffort too long") }
        val maxOutputTokens = optionalInt(obj, "maxOutputTokens")
        val temperature = optionalDouble(obj, "temperature")?.also {
            if (it < 0.0 || it > 2.0) throw paramInvalid("temperature must be in 0..2")
        }?.toFloat()
        return ModelParams(
            reasoningEffort = reasoningEffort,
            maxOutputTokens = maxOutputTokens,
            temperature = temperature
        )
    }

    fun mergeParams(base: ModelParams, overrideParams: ModelParams): ModelParams = ModelParams(
        reasoningEffort = overrideParams.reasoningEffort ?: base.reasoningEffort,
        maxOutputTokens = overrideParams.maxOutputTokens ?: base.maxOutputTokens,
        temperature = overrideParams.temperature ?: base.temperature
    )

    fun validateParams(params: ModelParams, metadata: ModelMetadata) {
        params.maxOutputTokens?.let {
            if (it <= 0 || it > MAX_OUTPUT_TOKENS) {
                throw paramInvalid("maxOutputTokens must be in 1..$MAX_OUTPUT_TOKENS")
            }
        }
        if (params.temperature != null && !metadata.supportsCustomTemperature) {
            throw PluginHostException(
                "PARAM_UNSUPPORTED",
                "model does not accept custom temperature: ${metadata.id}"
            )
        }
    }

    private fun modelJson(metadata: ModelMetadata): JsonObject = buildJsonObject {
        put("id", metadata.id)
        put("displayName", metadata.displayName)
        put("contextTokens", metadata.contextTokens)
        put("inputTokens", metadata.inputTokens)
        put("outputTokens", metadata.outputTokens)
        put("supportsTools", metadata.supportsTools)
        put("supportsVision", metadata.supportsVision)
        put("supportsReasoning", metadata.supportsReasoning)
        put("supportsCustomTemperature", metadata.supportsCustomTemperature)
        put("supportsImageOutput", metadata.supportsImageOutput)
        put("modelType", metadata.modelType.name.lowercase(Locale.ROOT))
        metadata.reasoningLevels?.takeIf { it.isNotEmpty() }?.let { levels ->
            put("reasoningLevels", JsonArray(levels.map { JsonPrimitive(it) }))
        }
        metadata.reasoningDefaultLevel?.let { put("reasoningDefaultLevel", it) }
        metadata.inputCostUsdPerM?.let { put("inputCostUsdPerM", it) }
        metadata.outputCostUsdPerM?.let { put("outputCostUsdPerM", it) }
        metadata.cacheReadCostUsdPerM?.let { put("cacheReadCostUsdPerM", it) }
        metadata.cacheWriteCostUsdPerM?.let { put("cacheWriteCostUsdPerM", it) }
        put("source", metadata.source.name.lowercase(Locale.ROOT))
    }

    private fun optionalString(params: JsonObject, key: String): String? {
        val raw = params[key] ?: return null
        if (raw is JsonNull) return null
        return (raw as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw paramInvalid("$key must be a string")
    }

    private fun optionalInt(params: JsonObject, key: String): Int? {
        val raw = params[key] ?: return null
        if (raw is JsonNull) return null
        val value = (raw as? JsonPrimitive)?.longOrNull
            ?: throw paramInvalid("$key must be a number")
        if (value < Int.MIN_VALUE || value > Int.MAX_VALUE) {
            throw paramInvalid("$key is out of range")
        }
        return value.toInt()
    }

    private fun optionalDouble(params: JsonObject, key: String): Double? {
        val raw = params[key] ?: return null
        if (raw is JsonNull) return null
        return (raw as? JsonPrimitive)?.doubleOrNull
            ?: throw paramInvalid("$key must be a number")
    }

    private fun paramInvalid(message: String): PluginHostException =
        PluginHostException("PARAM_INVALID", message)

    internal companion object {
        const val MAX_MODELS = 500
        const val MAX_REASONING_EFFORT_CHARS = 32
        const val MAX_OUTPUT_TOKENS = 65_536
    }
}
