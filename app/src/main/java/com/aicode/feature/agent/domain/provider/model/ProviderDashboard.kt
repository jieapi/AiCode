package com.aicode.feature.agent.domain.provider.model
/**
 * 自定义面板查询结果。
 */
data class ProviderDashboardResult(
    val card: AdaptiveCardRoot = AdaptiveCardRoot(),
    val rawOutput: String = ""
)

/**
 * 自定义面板状态。
 */
sealed interface ProviderDashboardState {
    data object Idle : ProviderDashboardState
    data object Loading : ProviderDashboardState
    data class Success(val result: ProviderDashboardResult) : ProviderDashboardState
    data class Error(val message: String, val rawOutput: String = "") : ProviderDashboardState
    /** 提供方本次不展示面板：不渲染、不占位，仍参与后续刷新。 */
    data object Hidden : ProviderDashboardState
}
