package com.aicode.init

import com.aicode.AIEditorApp

/** 应用启动初始化步骤：在 [AIEditorApp.onCreate] 中按固定顺序执行。 */
interface AppInitStep {
    fun execute(app: AIEditorApp)
}
