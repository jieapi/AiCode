package com.aicode.feature.plugin.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PluginWorkspaceModelRegistryTest {

    @Test
    fun workspaceScopeOverridesBackendScopeAndClearPluginRemovesAll() {
        val registry = PluginWorkspaceModelRegistry()
        registry.set("demo.cloud:sandbox", null, "p", "backend-model")
        registry.set("demo.cloud:sandbox", "ws-1", "p", "ws-model")
        registry.set("demo.cloud:other", null, "p", "other")

        assertEquals("p" to "ws-model", registry.defaultModelFor("demo.cloud:sandbox", "ws-1"))
        assertEquals("p" to "backend-model", registry.defaultModelFor("demo.cloud:sandbox", "ws-2"))
        assertEquals("p" to "other", registry.defaultModelFor("demo.cloud:other", "x"))
        assertNull(registry.defaultModelFor("builtin:local", "x"))

        registry.clearPlugin("demo.cloud")

        assertNull(registry.defaultModelFor("demo.cloud:sandbox", "ws-1"))
        assertNull(registry.defaultModelFor("demo.cloud:other", "x"))
    }
}
