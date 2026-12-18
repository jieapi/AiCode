package com.aicode.init

import com.aicode.AIEditorApp
import com.aicode.core.util.AILogger
import com.aicode.core.util.FileLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** 启动即加载持久化日志等级，并随设置页改动实时生效（唯一同步点）。 */
class LogSettingsInitStep(private val appScope: CoroutineScope) : AppInitStep {
    override fun execute(app: AIEditorApp) {
        appScope.launch {
            app.logSettings.levelFlow.collectLatest {
                FileLogger.setMinLevel(it)
                AILogger.setMinLevel(it)
            }
        }
    }
}
