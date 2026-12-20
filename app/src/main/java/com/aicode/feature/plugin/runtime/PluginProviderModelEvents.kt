package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.repository.ProviderModelEvents
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PluginProviderModelEvents @Inject constructor(
    private val hookDispatcher: PluginHookDispatcher
) : ProviderModelEvents {

    override suspend fun modelsChanged(providerId: String, added: Collection<String>, removed: Collection<String>) {
        if (added.isEmpty() && removed.isEmpty()) return
        hookDispatcher.dispatchProviderModelsChanged(providerId, added, removed)
    }
}
