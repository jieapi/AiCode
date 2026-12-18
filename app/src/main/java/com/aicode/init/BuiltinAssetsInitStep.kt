package com.aicode.init

import com.aicode.AIEditorApp
import com.aicode.feature.agent.domain.container.ContainerInstaller
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 把内置文档、提示词、脚本与子代理定义释放到 ~/.aicode/。 */
class BuiltinAssetsInitStep(private val appScope: CoroutineScope) : AppInitStep {
    override fun execute(app: AIEditorApp) {
        // 启动即把最新的内置指南手册提取到私有配置目录
        appScope.launch {
            ContainerInstaller.extractDocs(app)
        }
        // 启动即把内置提示词全量释放到 ~/.aicode/prompts/（覆盖式，随 App 升级更新）；
        // 用户自定义覆盖放在 ~/.aicode/prompts.custom/，同名即覆盖，不被升级覆盖。
        appScope.launch {
            ContainerInstaller.extractPrompts(app)
        }
        // 启动即释放套餐余量示例脚本等内置脚本到 ~/.aicode/scripts/
        appScope.launch {
            ContainerInstaller.extractScripts(app)
        }
        // 启动即释放内置子代理定义（Explore）到 ~/.aicode/agents/；已存在不覆盖，用户改过或删掉都不会被升级拉回。
        appScope.launch {
            ContainerInstaller.extractAgents(app)
        }
    }
}
