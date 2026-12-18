package com.aicode.init

import com.aicode.AIEditorApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 主进程健康启动 10 秒后清零连续崩溃计数与错误页显示标志。 */
class CrashStateResetStep(private val appScope: CoroutineScope) : AppInitStep {
    override fun execute(app: AIEditorApp) {
        appScope.launch {
            kotlinx.coroutines.delay(10_000)
            AIEditorApp.resetCrashState(app)
        }
    }
}
