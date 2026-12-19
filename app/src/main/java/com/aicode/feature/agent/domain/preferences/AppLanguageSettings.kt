package com.aicode.feature.agent.domain.preferences

import kotlinx.coroutines.flow.Flow

/** 应用语言设置；外部会话的附件占位文案按它投影，不依赖 Application 资源何时刷新。由 settings 侧实现并绑定。 */
interface AppLanguageSettings {

    /** 已选语言的 BCP 47 tag；null 表示跟随系统。 */
    val languageFlow: Flow<String?>

    /** 同步读取已保存的语言 tag；仅用于收到 languageFlow 首帧前的兜底。 */
    fun getLanguageSync(): String?
}
