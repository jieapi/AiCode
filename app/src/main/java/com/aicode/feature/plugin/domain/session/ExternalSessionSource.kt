package com.aicode.feature.plugin.domain.session

import com.aicode.feature.plugin.domain.PluginExternalSessionHandlersRef
import com.aicode.feature.plugin.domain.PluginRuntime

/** 已注册的插件外部会话源元信息与运行时绑定。 */
data class ExternalSessionSource(
    val key: String,
    val pluginId: String,
    val pluginVersion: String,
    val pluginName: String,
    val title: String,
    val handlers: PluginExternalSessionHandlersRef,
    val runtime: PluginRuntime
)
