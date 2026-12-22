package com.aicode.feature.agent.domain.dashboard

import com.aicode.feature.agent.domain.provider.model.DashboardContext
import com.aicode.feature.agent.domain.provider.model.ProviderDashboardResult
import kotlinx.coroutines.flow.Flow

/** 自定义面板的提供方端口：宿主只认这个接口，插件系统经 Hilt 绑定实现。 */
interface DashboardSource {
    /** 当前生效的面板声明，按展示顺序排列；为空表示没有面板可渲染。 */
    val definitions: Flow<List<DashboardDefinition>>

    /** 渲染面板卡片；返回 null 表示本次不展示该面板（不占位，之后按刷新时机再问）；失败抛异常，由调用方映射为错误态。 */
    suspend fun render(definition: DashboardDefinition, context: DashboardContext): ProviderDashboardResult?

    /** 用户点击 submit 按钮后，把表单值交给面板并返回新卡片；返回 null 表示提交后收起面板。 */
    suspend fun action(
        definition: DashboardDefinition,
        actionId: String,
        formValues: Map<String, Any>,
        context: DashboardContext
    ): ProviderDashboardResult?
}
