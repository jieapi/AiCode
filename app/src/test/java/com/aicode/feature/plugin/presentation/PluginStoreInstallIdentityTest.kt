package com.aicode.feature.plugin.presentation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginStoreInstallIdentityTest {

    @Test
    fun cancelledJobCannotMatchAnImmediateReinstallOfTheSameItem() {
        val cancelled = PluginStoreInstallJobIdentity(generation = 1L, itemKey = "official:demo.plugin")
        val replacement = PluginStoreInstallJobIdentity(generation = 2L, itemKey = "official:demo.plugin")

        assertFalse(isCurrentPluginStoreInstallJob(cancelled, replacement))
        assertTrue(isCurrentPluginStoreInstallJob(replacement, replacement))
    }

    @Test
    fun matchingItemAndGenerationStillRequireTheSameJobIdentity() {
        val original = PluginStoreInstallJobIdentity(generation = 3L, itemKey = "official:demo.plugin")
        val differentJob = PluginStoreInstallJobIdentity(generation = 3L, itemKey = "official:demo.plugin")

        assertFalse(isCurrentPluginStoreInstallJob(original, differentJob))
    }
}
