package com.aicode.init

import com.aicode.AIEditorApp

/** 启动凭据请求监听桥。 */
class CredentialBridgeInitStep : AppInitStep {
    override fun execute(app: AIEditorApp) {
        // 启动凭据请求监听：容器内 credential helper 写来的 cred-req-* → 全局弹窗回填 → 回喂 git 续跑。
        app.credentialRequestBridge.start()
    }
}
