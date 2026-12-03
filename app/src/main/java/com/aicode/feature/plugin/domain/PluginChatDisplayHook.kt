package com.aicode.feature.plugin.domain

/**
 * 聊天消息显示转换的公开 hook 契约。
 *
 * 该 hook 只消费本机原生聊天里已经完成、可读的助手消息，返回值只用于聊天界面的显示投影：
 * 不改写 AgentEvent、Room、上下文、消息 API、日志、导出、剪贴板等 canonical 数据。
 * 只允许 `transform` 模式；每个使用者单独授权，多个插件可以在同一份原始正文上各自还原自己的
 * `{{AICODE_REDACT:<pluginId>:<opaqueId>}}` 占位符，插件之间不会看到他人的输出。
 */
object PluginChatDisplayHook {
    const val EVENT = "chat.message.display"
}

/** 插件是否声明了聊天显示转化；只认 transform 模式，observe/review 不算。 */
fun InstalledPlugin.declaresChatDisplayTransform(): Boolean =
    content.hooks.any { hook ->
        hook.event == PluginChatDisplayHook.EVENT && hook.mode == PluginHookModes.TRANSFORM
    }