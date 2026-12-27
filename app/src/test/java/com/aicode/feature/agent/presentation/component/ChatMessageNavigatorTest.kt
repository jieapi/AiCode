package com.aicode.feature.agent.presentation.component

import androidx.compose.ui.geometry.Offset
import com.aicode.feature.agent.domain.model.AgentUIMessage
import com.aicode.feature.agent.domain.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 右侧消息导航条：轮盘预览文案与刻度/触控几何映射。 */
class ChatMessageNavigatorTest {

    @Test
    fun previewFlattensNewlinesAndTruncates() {
        val preview = navigationMarkerPreview("第一行\n第二行" + "补".repeat(30))
        assertFalse(preview.contains('\n'))
        assertTrue(preview.startsWith("第一行 第二行"))
        assertEquals(19, preview.length)
    }

    @Test
    fun shortPreviewIsKeptAsIs() {
        assertEquals("改一下颜色", navigationMarkerPreview("  改一下颜色 \n"))
    }

    @Test
    fun wheelAngleSweepsSymmetricallyFromTopLeftToBottomLeft() {
        val topRad = wheelAngleRadians(0f, 5)
        val midRad = wheelAngleRadians(2f, 5)
        val bottomRad = wheelAngleRadians(4f, 5)

        assertEquals(PI.toFloat(), midRad, 1e-4f)
        assertTrue(cos(topRad) < 0f && sin(topRad) < 0f)
        assertTrue(cos(bottomRad) < 0f && sin(bottomRad) > 0f)
        assertEquals(cos(topRad), cos(bottomRad), 1e-4f)
        assertEquals(-sin(topRad), sin(bottomRad), 1e-4f)
    }

    @Test
    fun wheelSlotAtMapsHubToNullAndArcEndsToFirstAndLast() {
        val cx = 200f
        val cy = 200f
        val hub = 30f
        assertNull(wheelSlotAt(Offset(cx - 10f, cy), cx, cy, hub, 10))

        assertEquals(0, wheelSlotAt(Offset(cx - 5f, cy - 90f), cx, cy, hub, 10))
        assertEquals(9, wheelSlotAt(Offset(cx - 5f, cy + 90f), cx, cy, hub, 10))

        val midSlot = wheelSlotAt(Offset(cx - 80f, cy), cx, cy, hub, 11)
        assertEquals(5, midSlot)
    }

    private fun userItem(id: String) = ChatRenderItem(
        message = AgentUIMessage(id = id, role = MessageRole.USER, content = id),
        key = id,
        contentType = MessageRole.USER.name,
    )

    @Test
    fun currentMarkerSkipsUserRoleItemsThatAreNotNavigationMarkers() {
        val items = listOf(
            userItem("u1"),
            ChatRenderItem(
                message = AgentUIMessage(id = "n1", role = MessageRole.USER, content = "系统通知"),
                key = "n1",
                contentType = MessageRole.USER.name,
            ),
            ChatRenderItem(
                message = AgentUIMessage(id = "a1", role = MessageRole.ASSISTANT, content = "回复"),
                key = "a1",
                contentType = MessageRole.ASSISTANT.name,
            ),
        )
        val markerIndexById = mapOf("u1" to 0, "u2" to 1)

        assertEquals(0, currentNavigationMarkerIndex(items, markerIndexById, firstVisibleItemIndex = 2))
        assertEquals(0, currentNavigationMarkerIndex(items, markerIndexById, firstVisibleItemIndex = 0))
        assertEquals(0, currentNavigationMarkerIndex(emptyList(), markerIndexById, firstVisibleItemIndex = 0))
    }

    @Test
    fun currentMarkerReturnsNearestMarkerBeforeFirstVisibleItem() {
        val items = listOf(
            userItem("u1"),
            ChatRenderItem(
                message = AgentUIMessage(id = "a1", role = MessageRole.ASSISTANT, content = "回复"),
                key = "a1",
                contentType = MessageRole.ASSISTANT.name,
            ),
            userItem("u2"),
            userItem("u3"),
        )
        val markerIndexById = mapOf("u1" to 0, "u2" to 1, "u3" to 2)

        assertEquals(1, currentNavigationMarkerIndex(items, markerIndexById, firstVisibleItemIndex = 2))
        assertEquals(2, currentNavigationMarkerIndex(items, markerIndexById, firstVisibleItemIndex = 99))
    }
}
