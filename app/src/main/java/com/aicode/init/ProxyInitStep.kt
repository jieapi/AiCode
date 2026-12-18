package com.aicode.init

import com.aicode.AIEditorApp
import com.aicode.core.net.AppProxy

/** 把提供商级代理注册表挂到 AppProxy。 */
class ProxyInitStep : AppInitStep {
    override fun execute(app: AIEditorApp) {
        // 把提供商级代理注册表挂到 AppProxy（applyGlobal 已在 attachBaseContext 完成），
        // 此后按目标 host 分派 provider 专属代理；无 provider 配置时回退全局代理。
        AppProxy.registerProviderProxyRegistry(app.providerProxyRegistry)
    }
}
