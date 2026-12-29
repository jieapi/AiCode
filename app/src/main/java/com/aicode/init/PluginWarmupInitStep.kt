package com.aicode.init

import com.aicode.AIEditorApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 预热 MCP、插件 AI 工具与插件启动 hook。 */
class PluginWarmupInitStep(private val appScope: CoroutineScope) : AppInitStep {
    override fun execute(app: AIEditorApp) {
        // 连接已配置的 MCP server，把其工具注册进 ToolRegistry（内部自有 scope，失败不影响启动）。
        app.mcpManager.start()
        // 插件 AI 工具：设备支持 JS 运行时后，把生效插件声明的工具注册进同一个 ToolRegistry。
        app.pluginToolManager.start(appScope)
        // 开发者侧载调试桥：侧载开启时在 loopback 暴露 status/invoke/logs/reload 与页面调试接口。
        app.pluginDevDebugServer.startObserving(appScope)
        app.pluginHookDispatcher.startObserving(appScope, app.pluginObservations, app.workspaceRepository, app.sessionUseCase)
        // 插件启动事件：声明 app.started 的插件在此拉起进程；runtime.resident 的进程不参与空闲回收。
        appScope.launch {
            val appVersion = runCatching {
                app.packageManager.getPackageInfo(app.packageName, 0).versionName
            }.getOrNull().orEmpty()
            app.pluginHookDispatcher.dispatchAppStarted(appVersion)
        }
    }
}
