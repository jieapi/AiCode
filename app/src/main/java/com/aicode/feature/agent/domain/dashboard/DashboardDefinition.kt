package com.aicode.feature.agent.domain.dashboard

import com.aicode.core.plugin.LocalizedText
import com.aicode.core.plugin.pluginContributionName

/** 自定义面板可订阅的刷新时机；[id] 与面板脚本收到的 `AICODE_REFRESH_REASON` 取值一致。 */
enum class DashboardRefreshReason(val id: String) {
    SESSION("session"),
    LLM("llm"),
    DONE("done"),
    MANUAL("manual"),
    BUTTON("button");

    companion object {
        /** 未声明 refreshOn 时的默认时机：不跟随每次 LLM 请求，避免频繁唤醒插件进程。 */
        val DEFAULT: Set<DashboardRefreshReason> = setOf(SESSION, DONE, MANUAL, BUTTON)

        fun fromId(id: String): DashboardRefreshReason? = entries.firstOrNull { it.id == id }
    }
}

/** 一个自定义面板的声明；内容由 [DashboardSource] 按需渲染。 */
data class DashboardDefinition(
    val pluginId: String,
    val localId: String,
    val title: LocalizedText,
    val refreshOn: Set<DashboardRefreshReason> = DashboardRefreshReason.DEFAULT
) {
    val key: String get() = pluginContributionName(pluginId, localId)

    fun refreshesOn(reason: DashboardRefreshReason): Boolean = reason in refreshOn
}
