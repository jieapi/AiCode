package com.aicode.init

import com.aicode.AIEditorApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 启动即常驻订阅权限规则，供 AI 评估随时读取最新规则。 */
class PermissionRulesInitStep(private val appScope: CoroutineScope) : AppInitStep {
    override fun execute(app: AIEditorApp) {
        // 权限规则由 App 启动即常驻订阅（AI 评估随时要读到最新规则）；MCP 配置与技能列表
        // 改由各自消费方（McpManager / 设置页）按需订阅，无需在这里拉起。
        appScope.launch { app.permissionRulesRepository.startWatching() }
    }
}
