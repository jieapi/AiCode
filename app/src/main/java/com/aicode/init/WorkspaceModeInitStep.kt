package com.aicode.init

import com.aicode.AIEditorApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 持续把当前执行后端 ID 同步到崩溃报告携带的工作区模式缓存。 */
class WorkspaceModeInitStep(private val appScope: CoroutineScope) : AppInitStep {
    override fun execute(app: AIEditorApp) {
        // 持续同步工作区后端缓存，崩溃时随报告带出
        appScope.launch {
            app.executionBackendRegistry.activeBackend.collect { backend ->
                AIEditorApp.currentWorkspaceMode = backend.id
            }
        }
    }
}
