package com.aicode.feature.workspace.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.aicode.core.workspace.model.WorkspaceRef

class WorkspaceSidebarPreferencesTest {

    private val first = WorkspaceRef("instance-a", "first")
    private val second = WorkspaceRef("instance-a", "second")
    private val third = WorkspaceRef("instance-a", "third")

    @Test
    fun aliasAndCollapsedAreScopedToOwningInstance() {
        val preferences = WorkspaceSidebarPreferences(
            backendInstanceId = "instance-a",
            collapsed = setOf("first"),
            names = mapOf("first" to "Alias")
        )

        assertEquals("Alias", preferences.alias(first))
        assertTrue(preferences.isCollapsed(first))
        assertNull(preferences.alias(first.copy(backendInstanceId = "instance-b")))
        assertFalse(preferences.isCollapsed(first.copy(backendInstanceId = "instance-b")))
        assertNull(preferences.alias(WorkspaceRef("instance-a", "missing")))
        assertFalse(preferences.isCollapsed(WorkspaceRef("instance-a", "missing")))
    }

    @Test
    fun orderedRefsUsesManualOrderThenIncomingOrder() {
        val preferences = WorkspaceSidebarPreferences(
            backendInstanceId = "instance-a",
            order = listOf("third", "first")
        )
        val fourth = WorkspaceRef("instance-a", "fourth")

        assertEquals(
            listOf(third, first, second),
            preferences.orderedRefs(listOf(first, second, third))
        )
        assertEquals(
            listOf(third, first, second, fourth),
            preferences.orderedRefs(listOf(first, second, third, fourth))
        )
    }

    @Test
    fun orderedRefsLeavesOtherInstancesInPlace() {
        val other = WorkspaceRef("instance-b", "third")
        val preferences = WorkspaceSidebarPreferences(
            backendInstanceId = "instance-a",
            order = listOf("third", "first")
        )

        assertEquals(
            listOf(third, other, first),
            preferences.orderedRefs(listOf(first, other, third))
        )
    }
}
