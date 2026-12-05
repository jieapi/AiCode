package com.aicode.feature.agent.presentation.component

import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceDragLayoutTest {
    private val pressed = "workspace:target"

    @Test
    fun expandedSessionRowsPreventStartingDrag() {
        assertFalse(layout(7, pressed).hasCollapsedWorkspaceLayout(pressed, 3))
    }

    @Test
    fun collapsedLayoutWithPressedHeaderAllowsDragging() {
        assertTrue(layout(3, "external:plugin", pressed).hasCollapsedWorkspaceLayout(pressed, 3))
    }

    @Test
    fun collapsedLayoutWithoutPressedHeaderCannotStartDragging() {
        assertFalse(layout(3, "workspace:other").hasCollapsedWorkspaceLayout(pressed, 3))
    }

    private fun layout(count: Int, vararg visibleKeys: String): LazyListLayoutInfo {
        val items = visibleKeys.map { value -> mockk<LazyListItemInfo> { every { key } returns value } }
        return mockk {
            every { totalItemsCount } returns count
            every { visibleItemsInfo } returns items
        }
    }
}
