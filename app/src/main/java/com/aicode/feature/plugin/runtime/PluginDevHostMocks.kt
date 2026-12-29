package com.aicode.feature.plugin.runtime

import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.JsonElement

/**
 * 本地调试桥使用的 host.* 方法临时覆盖表。
 *
 * 只在开发者侧载调试期间由调试桥写入，key 是插件 ID，value 是「方法名 -> 返回值」。
 * 返回对象形如 `{"error":{"code","message"}}` 时按错误响应处理，形如 `{"result": ...}` 时取 `result`，
 * 其余直接作为成功结果返回。调试桥调用结束后清空，不影响后续真实调用。
 */
internal object PluginDevHostMocks {
    private val mocks = ConcurrentHashMap<String, Map<String, JsonElement>>()

    fun set(pluginId: String, values: Map<String, JsonElement>) {
        mocks[pluginId] = values
    }

    fun clear(pluginId: String) {
        mocks.remove(pluginId)
    }

    fun find(pluginId: String, method: String): JsonElement? = mocks[pluginId]?.get(method)
}
