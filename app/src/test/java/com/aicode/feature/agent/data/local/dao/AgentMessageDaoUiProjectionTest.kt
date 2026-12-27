package com.aicode.feature.agent.data.local.dao

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.aicode.feature.agent.data.local.database.AgentDatabase
import com.aicode.feature.agent.data.local.entity.AgentMessageEntity
import com.aicode.feature.agent.domain.model.BACKGROUND_NOTIFICATION_PREFIX
import com.aicode.feature.agent.domain.model.MessageRole
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 聊天页分页与导航条两条查询的列投影：只读 UI 需要的列，正文只取预览长度。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class AgentMessageDaoUiProjectionTest {

    private lateinit var db: AgentDatabase
    private lateinit var dao: AgentMessageDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AgentDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = db.agentMessageDao()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun pagedQuery_mapsUiColumnsWithoutReplayOnlyFields() = runTest {
        dao.insert(
            AgentMessageEntity(
                id = "a1", sessionId = "s", role = "ASSISTANT", content = "reply", timestamp = 1,
                reasoning = "thinking",
                toolCallsJson = """[{"id":"c1","name":"bash","arguments":"{\"command\":\"ls\"}"}]"""
            )
        )
        dao.insert(
            AgentMessageEntity(
                id = "t1", sessionId = "s", role = "TOOL", content = "out", timestamp = 2,
                toolCallId = "c1", toolName = "bash", toolArgs = """{"command":"ls"}""", isError = true
            )
        )

        val rows = dao.getMessagesBySessionPaged("s", 30).first()

        assertEquals(listOf("a1", "t1"), rows.map { it.id })
        assertEquals("thinking", rows[0].reasoning)
        assertEquals("bash", rows[1].toolName)
        assertEquals("""{"command":"ls"}""", rows[1].toolArgs)
        assertEquals(true, rows[1].isError)
        assertEquals(MessageRole.TOOL, rows[1].toUIMessage().role)
        assertEquals(true, rows[1].toUIMessage().isError)
    }

    @Test
    fun anchors_returnOnlyContentPreview() = runTest {
        dao.insert(
            AgentMessageEntity(
                id = "u1", sessionId = "s", role = "USER", content = "x".repeat(500), timestamp = 1
            )
        )
        dao.insert(
            AgentMessageEntity(id = "u2", sessionId = "s", role = "USER", content = "short", timestamp = 2)
        )

        val anchors = dao.getUserMessageAnchors("s", BACKGROUND_NOTIFICATION_PREFIX).first()

        assertEquals(listOf("u1", "u2"), anchors.map { it.id })
        assertEquals(120, anchors[0].content.length)
        assertEquals("short", anchors[1].content)
        assertTrue(dao.getMessagesBySessionPaged("other", 30).first().isEmpty())
    }

    @Test
    fun anchors_excludeBackgroundNotificationMessages() = runTest {
        dao.insert(
            AgentMessageEntity(id = "u1", sessionId = "s", role = "USER", content = "先查一下日志", timestamp = 1)
        )
        dao.insert(
            AgentMessageEntity(
                id = "n1", sessionId = "s", role = "USER",
                content = "$BACKGROUND_NOTIFICATION_PREFIX\n[来源：AiCode] [类型：系统事件]\n<task-notification>…",
                timestamp = 2
            )
        )
        dao.insert(
            AgentMessageEntity(
                id = "u2", sessionId = "s", role = "USER",
                content = "用户正文里提到 $BACKGROUND_NOTIFICATION_PREFIX 不算后台通知", timestamp = 3
            )
        )

        val anchors = dao.getUserMessageAnchors("s", BACKGROUND_NOTIFICATION_PREFIX).first()

        assertEquals(listOf("u1", "u2"), anchors.map { it.id })
    }
}
