package com.aicode.init

import com.aicode.AIEditorApp

/** 启动进程级 AI 执行器：接管运行态与订阅，Activity 被回收后任务继续。 */
class AgentRuntimeInitStep : AppInitStep {
    override fun execute(app: AIEditorApp) {
        app.agentRunManager.start()
    }
}
