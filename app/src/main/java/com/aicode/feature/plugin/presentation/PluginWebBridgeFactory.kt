package com.aicode.feature.plugin.presentation

import android.content.Context
import com.aicode.core.plugin.PluginEntryContext
import com.aicode.core.plugin.PluginPage
import com.aicode.core.workspace.FileAccessProvider
import com.aicode.feature.agent.domain.session.AgentRunStateStore
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.runtime.PluginEventBus
import com.aicode.feature.plugin.runtime.PluginHostApiDispatcher
import com.aicode.feature.plugin.runtime.PluginModelService
import com.aicode.feature.plugin.runtime.PluginObservationEvents
import com.aicode.feature.plugin.runtime.PluginRuntimeManager
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import com.aicode.feature.execution.domain.PathHomeResolver
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * 插件页宿主桥工厂：为插件设置页、槽位页面与预热页构造 [PluginWebBridge]，
 * 把工作区路径、运行时与页面环境等宿主能力接进桥；桥与 WebView 一起缓存，由 [PluginWebViewCache] 统一释放。
 */
class PluginWebBridgeFactory @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val manager: PluginManager,
    private val pluginRuntimeManager: PluginRuntimeManager,
    private val fileAccess: FileAccessProvider,
    private val pathHomeResolver: PathHomeResolver,
    private val workspaceRepository: WorkspaceRepository,
    private val eventBus: PluginEventBus,
    private val modelService: PluginModelService,
    private val agentRunStateStore: AgentRunStateStore,
    private val pluginObservations: PluginObservationEvents,
    private val hostApiDispatcher: PluginHostApiDispatcher,
    private val pageEnvironment: PluginPageEnvironment
) {
    fun create(
        page: PluginPage,
        pluginVersion: String,
        languageTag: String,
        theme: () -> String,
        onClosePage: () -> Unit,
        post: (String) -> Unit,
        pageContext: () -> PluginEntryContext = { PluginEntryContext() }
    ): PluginWebBridge {
        return PluginWebBridge(
            context = context,
            page = page,
            pluginVersion = pluginVersion,
            languageTag = languageTag,
            fileAccess = fileAccess,
            homeResolver = pathHomeResolver,
            workspacePath = { workspaceRepository.currentPath() },
            eventBus = eventBus,
            pluginManager = manager,
            pluginRuntimeManager = pluginRuntimeManager,
            modelService = modelService,
            agentRunStateStore = agentRunStateStore,
            pluginObservations = pluginObservations,
            hostApiDispatcher = hostApiDispatcher,
            environment = pageEnvironment,
            theme = theme,
            onClosePage = onClosePage,
            post = post,
            pageContext = pageContext
        )
    }
}
