package com.aicode.feature.plugin.runtime

import com.aicode.feature.plugin.domain.PluginHookEvents
import io.mockk.coVerify
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class PluginProviderModelEventsTest : PluginHookDispatcherTestBase() {

    @Test
    fun modelChangesOnlyReachThePluginOwningTheProvider() = runBlocking {
        val added = hook("on-model-added", PluginHookEvents.PROVIDER_MODEL_ADDED)
        val removed = hook("on-model-removed", PluginHookEvents.PROVIDER_MODEL_REMOVED)
        stubPlugin(listOf(plugin(hooks = listOf(added, removed))), listOf(added, removed))
        val providerId = "plugin:$PLUGIN_ID:codex"

        dispatcher.dispatchProviderModelsChanged(providerId, listOf("gpt-5"), listOf("o3"))
        dispatcher.dispatchProviderModelsChanged("openai", listOf("gpt-4"), emptyList())

        coVerify(timeout = 2_000) {
            runtime.invoke(
                pluginId = PLUGIN_ID,
                version = "1.0.0",
                runtime = runtimeRef,
                handler = "hooks.on-model-added",
                args = match {
                    it["providerId"]?.jsonPrimitive?.content == providerId &&
                        it["model"]?.jsonPrimitive?.content == "gpt-5" &&
                        it["source"]?.jsonPrimitive?.content == "user"
                },
                method = "hook.invoke",
                timeoutMs = any()
            )
            runtime.invoke(
                pluginId = PLUGIN_ID,
                version = "1.0.0",
                runtime = runtimeRef,
                handler = "hooks.on-model-removed",
                args = match { it["model"]?.jsonPrimitive?.content == "o3" },
                method = "hook.invoke",
                timeoutMs = any()
            )
        }
        coVerify(exactly = 2) { runtime.invoke(any(), any(), any(), any(), any(), any(), any()) }
    }
}
