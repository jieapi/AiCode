package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.provider.WorkspaceModelPreferences
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 插件通过 `host.workspaces.setDefaultModel` 声明的默认模型，按 `backendId` 与可选的
 * `workspaceId` 隔离；插件停用或卸载时随执行后端一起清理。
 */
@Singleton
class PluginWorkspaceModelRegistry @Inject constructor() : WorkspaceModelPreferences {

    private class Entry(val providerId: String, val model: String)

    private val lock = Any()
    private val byBackend = LinkedHashMap<String, LinkedHashMap<String, Entry>>()

    fun set(backendId: String, workspaceId: String?, providerId: String, model: String) {
        synchronized(lock) {
            byBackend.getOrPut(backendId) { LinkedHashMap() }[workspaceId.orEmpty()] = Entry(providerId, model)
        }
    }

    fun clearPlugin(pluginId: String) {
        synchronized(lock) {
            val prefix = "$pluginId:"
            byBackend.keys.removeAll { it == pluginId || it.startsWith(prefix) }
        }
    }

    override fun defaultModelFor(backendInstanceId: String, workspaceId: String): Pair<String, String>? =
        synchronized(lock) {
            val buckets = byBackend[backendInstanceId] ?: return null
            (buckets[workspaceId] ?: buckets[""])?.let { it.providerId to it.model }
        }
}
