package com.aicode.feature.plugin.runtime

import com.aicode.core.plugin.toFormValuesJson
import com.aicode.feature.agent.domain.dashboard.DashboardDefinition
import com.aicode.feature.agent.domain.dashboard.DashboardRefreshReason
import com.aicode.feature.agent.domain.dashboard.DashboardSource
import com.aicode.feature.agent.domain.provider.model.DashboardContext
import com.aicode.feature.agent.domain.provider.model.ProviderDashboardResult
import com.aicode.feature.plugin.domain.PluginDashboard
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.settings.domain.parser.AdaptiveCardParser
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 插件自定义面板的端口实现：聚合启用插件声明的面板，卡片经 `dashboard.invoke` 交给插件进程渲染。
 *
 * handler 收到 `{kind: "render" | "action", id, context, action?, formValues?}`，返回 Adaptive Card 对象
 * （或 JSON 文本）；同一 handler 同时负责渲染与按钮回调，插件可借此在进程内保持状态。
 */
@Singleton
class PluginDashboardSource @Inject constructor(
    private val manager: PluginManager,
    private val runtimeManager: PluginRuntimeManager
) : DashboardSource {

    override val definitions: Flow<List<DashboardDefinition>> = manager.plugins.map { plugins ->
        plugins.filter { it.isActive }.flatMap { plugin -> plugin.content.dashboards.map { it.toDefinition() } }
    }

    override suspend fun render(definition: DashboardDefinition, context: DashboardContext): ProviderDashboardResult {
        val args = buildJsonObject {
            put("kind", "render")
            put("id", definition.localId)
            put("context", context.toJson())
        }
        return invoke(definition, args, RENDER_TIMEOUT_MS)
    }

    override suspend fun action(
        definition: DashboardDefinition,
        actionId: String,
        formValues: Map<String, Any>,
        context: DashboardContext
    ): ProviderDashboardResult {
        val formJson = formValues.toFormValuesJson()
        if (formJson.toString().length > MAX_FORM_BYTES) {
            throw IllegalStateException(DASHBOARD_FORM_TOO_LARGE)
        }
        val args = buildJsonObject {
            put("kind", "action")
            put("id", definition.localId)
            put("context", context.toJson())
            put("action", buildJsonObject { put("id", actionId) })
            put("formValues", formJson)
        }
        return invoke(definition, args, ACTION_TIMEOUT_MS)
    }

    private suspend fun invoke(definition: DashboardDefinition, args: JsonObject, timeoutMs: Long): ProviderDashboardResult {
        val plugin = manager.plugins.value.firstOrNull { it.id == definition.pluginId && it.isActive }
            ?: throw IllegalStateException(DASHBOARD_UNAVAILABLE)
        val dashboard: PluginDashboard = plugin.content.dashboards.firstOrNull { it.localId == definition.localId }
            ?: throw IllegalStateException(DASHBOARD_UNAVAILABLE)
        val runtime = plugin.content.runtime ?: dashboard.runtime
        val raw = runtimeManager.invoke(
            pluginId = plugin.id,
            version = plugin.record.version,
            runtime = runtime,
            handler = dashboard.handler,
            args = args,
            method = METHOD,
            timeoutMs = timeoutMs
        )
        return parseCard(raw)
    }

    private fun PluginDashboard.toDefinition() = DashboardDefinition(
        pluginId = pluginId,
        localId = localId,
        title = title,
        refreshOn = refreshOn.ifEmpty { DashboardRefreshReason.DEFAULT }
    )

    private fun parseCard(raw: JsonElement): ProviderDashboardResult {
        val text = (raw as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: Json.encodeToString(JsonElement.serializer(), raw)
        if (text.length > MAX_CARD_BYTES) throw IllegalStateException(DASHBOARD_CARD_TOO_LARGE)
        val card = AdaptiveCardParser.parseAdaptiveCard(text)
        if (card.body.isEmpty() && card.compact == null) throw IllegalStateException(DASHBOARD_CARD_EMPTY)
        return ProviderDashboardResult(card = card, rawOutput = text)
    }

    /** 与面板脚本的环境变量同构，键名改为 camelCase。 */
    private fun DashboardContext.toJson(): JsonObject = buildJsonObject {
        put("model", model)
        put("workspacePath", workspacePath)
        put("workspaceName", workspaceName)
        put("sessionId", sessionId)
        put("lastInputTokens", lastInputTokens)
        put("lastOutputTokens", lastOutputTokens)
        put("lastCachedTokens", lastCachedTokens)
        put("totalInputTokens", totalInputTokens)
        put("totalOutputTokens", totalOutputTokens)
        put("totalCachedTokens", totalCachedTokens)
        put("callCount", callCount)
        put("modelDurationMillis", modelDurationMillis)
        put("avgTtfbMillis", avgTtfbMillis)
        put("outputTokensPerSecond", outputTokensPerSecond)
        put("contextUsedTokens", contextUsedTokens)
        put("contextLimitTokens", contextLimitTokens)
        put("userTurnCount", userTurnCount)
        put("modelContextTokens", modelContextTokens)
        put("modelMaxInputTokens", modelMaxInputTokens)
        put("modelMaxOutputTokens", modelMaxOutputTokens)
        put("modelInputCostUsdPerM", modelInputCostUsdPerM)
        put("modelOutputCostUsdPerM", modelOutputCostUsdPerM)
        put("modelCacheReadCostUsdPerM", modelCacheReadCostUsdPerM)
        put("modelSupportsTools", modelSupportsTools)
        put("modelSupportsVision", modelSupportsVision)
        put("modelSupportsReasoning", modelSupportsReasoning)
        put("messageCount", messageCount)
        put("agentState", agentState)
        put("sessionMode", sessionMode)
        put("reasoningEffort", reasoningEffort)
        put("refreshReason", refreshReason)
    }

    private companion object {
        const val METHOD = "dashboard.invoke"
        const val RENDER_TIMEOUT_MS = 15_000L
        const val ACTION_TIMEOUT_MS = 30_000L
        const val MAX_CARD_BYTES = 1024 * 1024
        const val MAX_FORM_BYTES = 256 * 1024
        const val DASHBOARD_UNAVAILABLE = "DASHBOARD_UNAVAILABLE"
        const val DASHBOARD_CARD_EMPTY = "DASHBOARD_CARD_EMPTY"
        const val DASHBOARD_CARD_TOO_LARGE = "DASHBOARD_CARD_TOO_LARGE"
        const val DASHBOARD_FORM_TOO_LARGE = "DASHBOARD_FORM_TOO_LARGE"
    }
}
