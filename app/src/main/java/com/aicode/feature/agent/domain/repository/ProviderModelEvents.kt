package com.aicode.feature.agent.domain.repository

/**
 * 供应商模型列表被使用者改动后的通知端口；由插件运行时实现，只向提供该供应商的插件派发。
 */
interface ProviderModelEvents {

    /** [added] / [removed] 是本次保存相对保存前的增删；非插件供应商由实现方忽略。 */
    suspend fun modelsChanged(providerId: String, added: Collection<String>, removed: Collection<String>)
}
