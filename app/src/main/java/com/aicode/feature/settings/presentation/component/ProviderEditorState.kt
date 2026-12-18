package com.aicode.feature.settings.presentation.component

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.aicode.R
import com.aicode.feature.settings.data.local.ProviderPreset
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.DEFAULT_PROVIDER_MAX_CONCURRENT_REQUESTS
import com.aicode.feature.agent.domain.provider.model.KeyRotationStrategy
import com.aicode.feature.agent.domain.provider.model.ProviderKey
import com.aicode.feature.agent.domain.provider.model.ProviderType
import com.aicode.feature.settings.domain.model.ProxyType
import com.aicode.feature.agent.domain.provider.model.sanitized

/** 供应商编辑页的表单状态：字段值、列表项、配置组装与脏检查。 */
internal class ProviderEditorState(
    private val context: Context,
    private val initialProvider: AIProviderConfig?,
    presetPrefill: ProviderPreset?
) {
    var name by mutableStateOf(initialProvider?.name ?: presetPrefill?.name ?: "")
    var apiKey by mutableStateOf(initialProvider?.apiKey ?: "")
    var multiKeyEnabled by mutableStateOf(initialProvider?.multiKeyEnabled ?: false)
    val apiKeys = mutableStateListOf<ProviderKey>().apply { addAll(initialProvider?.apiKeys ?: emptyList()) }
    var keyRotationStrategy by mutableStateOf(initialProvider?.keyRotationStrategy ?: KeyRotationStrategy.SEQUENTIAL)
    var keyCooldownMinutes by mutableIntStateOf(initialProvider?.keyCooldownMinutes ?: 5)
    var keySwitchStatusCodes by mutableStateOf(
        initialProvider?.keySwitchStatusCodes?.joinToString(",") ?: ""
    )
    var maxConcurrentRequests by mutableStateOf(
        (initialProvider?.maxConcurrentRequests ?: DEFAULT_PROVIDER_MAX_CONCURRENT_REQUESTS).toString()
    )
    var baseUrl by mutableStateOf(initialProvider?.baseUrl ?: presetPrefill?.baseUrl ?: "")
    var useFullUrl by mutableStateOf(initialProvider?.useFullUrl ?: false)
    var useResponseApi by mutableStateOf(initialProvider?.useResponseApi ?: false)
    var useResponseWebSocket by mutableStateOf(initialProvider?.useResponseWebSocket ?: false)
    var anthropicCacheBreakpoints by mutableStateOf(initialProvider?.anthropicCacheBreakpoints ?: true)
    var openaiChatCacheKey by mutableStateOf(initialProvider?.openaiChatCacheKey ?: false)
    var dashboardScriptPath by mutableStateOf(initialProvider?.dashboardScriptPath ?: "")
    val scriptParams = mutableStateListOf<Pair<String, String>>().apply {
        addAll(initialProvider?.scriptParams?.toList() ?: emptyList())
    }
    val customHeaders = mutableStateListOf<Pair<String, String>>().apply {
        addAll(initialProvider?.customHeaders?.toList() ?: emptyList())
    }
    var proxyEnabled by mutableStateOf(initialProvider?.proxyEnabled ?: false)
    var proxyType by mutableStateOf(initialProvider?.proxyType ?: ProxyType.HTTP)
    var proxyHost by mutableStateOf(initialProvider?.proxyHost ?: "")
    var proxyPort by mutableIntStateOf(initialProvider?.proxyPort ?: 0)
    var proxyUsername by mutableStateOf(initialProvider?.proxyUsername ?: "")
    var proxyPassword by mutableStateOf(initialProvider?.proxyPassword ?: "")
    var isEnabled by mutableStateOf(initialProvider?.isEnabled ?: true)
    var type by mutableStateOf(
        initialProvider?.type
            ?: presetPrefill?.type?.let { runCatching { ProviderType.valueOf(it) }.getOrNull() }
            ?: ProviderType.OPENAI
    )
    val providerId: String = initialProvider?.id ?: System.currentTimeMillis().toString()
    val models = mutableStateListOf<String>().apply {
        addAll(initialProvider?.models ?: presetPrefill?.models ?: emptyList())
    }

    private var lastSubmittedConfig by mutableStateOf(if (initialProvider != null) currentConfig() else null)

    fun currentConfig() = AIProviderConfig(
        id = providerId,
        name = name.ifEmpty { context.getString(R.string.provider_new) },
        type = type,
        apiKey = apiKey,
        multiKeyEnabled = multiKeyEnabled,
        apiKeys = apiKeys.toList(),
        keyRotationStrategy = keyRotationStrategy,
        keyCooldownMinutes = keyCooldownMinutes,
        keySwitchStatusCodes = keySwitchStatusCodes.split(",").mapNotNull { it.trim().toIntOrNull() },
        maxConcurrentRequests = maxConcurrentRequests.toIntOrNull()
            ?.coerceAtLeast(0)
            ?: if (maxConcurrentRequests.isBlank()) DEFAULT_PROVIDER_MAX_CONCURRENT_REQUESTS else Int.MAX_VALUE,
        baseUrl = baseUrl.ifBlank { defaultProviderBaseUrl(type) },
        useFullUrl = useFullUrl,
        isEnabled = isEnabled,
        defaultModel = initialProvider?.defaultModel ?: "",
        models = models.toList(),
        selectedModel = initialProvider?.selectedModel ?: "",
        useResponseApi = useResponseApi,
        useResponseWebSocket = useResponseWebSocket,
        anthropicCacheBreakpoints = anthropicCacheBreakpoints,
        openaiChatCacheKey = openaiChatCacheKey,
        dashboardScriptPath = dashboardScriptPath,
        dashboardRefreshInterval = initialProvider?.dashboardRefreshInterval ?: 5,
        customHeaders = customHeaders.filter { it.first.isNotBlank() }.toMap(),
        sortOrder = initialProvider?.sortOrder ?: -1,
        proxyEnabled = proxyEnabled,
        proxyType = proxyType,
        proxyHost = proxyHost,
        proxyPort = proxyPort,
        proxyUsername = proxyUsername,
        proxyPassword = proxyPassword,
        scriptParams = scriptParams.filter { it.first.isNotBlank() }.toMap()
    ).sanitized()

    // 新建场景下判断用户是否填写了实质内容：名称、API Key、Base URL 任一非空白，或已添加模型 / DIY 脚本参数。
    // 全空白时退出编辑页（防止新建一个名为「默认供应商」的空记录）。
    fun hasSubstantiveInput(): Boolean =
        initialProvider != null ||
            name.isNotBlank() ||
            apiKey.isNotBlank() ||
            apiKeys.any { it.value.isNotBlank() } ||
            baseUrl.isNotBlank() ||
            dashboardScriptPath.isNotBlank() ||
            scriptParams.any { it.first.isNotBlank() } ||
            customHeaders.any { it.first.isNotBlank() } ||
            models.isNotEmpty()

    fun saveCurrent(onSave: (AIProviderConfig) -> Unit) {
        if (!hasSubstantiveInput()) return
        val config = currentConfig()
        if (config == lastSubmittedConfig) return
        onSave(config)
        lastSubmittedConfig = config
    }
}
