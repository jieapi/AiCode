package com.aicode.feature.agent.domain.session

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.aicode.feature.agent.data.local.database.AgentDatabase
import com.aicode.feature.agent.data.local.dao.AgentMessageDao
import com.aicode.feature.agent.data.local.entity.AgentMessageEntity
import com.aicode.feature.agent.data.repository.RoomMessageRepository
import com.aicode.feature.plugin.runtime.PluginObservationEvents
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 上下文历史缓存按会话数 LRU 淘汰：每份缓存是整段会话消息，不设上限会随进程内跑过的会话数无限累积。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class MessagePersistenceUseCaseHistoryCacheTest {

    private lateinit var db: AgentDatabase
    private lateinit var dao: AgentMessageDao
    private lateinit var useCase: MessagePersistenceUseCase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AgentDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = db.agentMessageDao()
        useCase = MessagePersistenceUseCase(RoomMessageRepository(dao, db), PluginObservationEvents { null })
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun buildHistory_reusesCachedListAndEvictsLeastRecentlyUsedSessions() = runTest {
        repeat(5) { i ->
            dao.insert(
                AgentMessageEntity(
                    id = "m${i + 1}",
                    sessionId = "s${i + 1}",
                    role = "USER",
                    content = "c${i + 1}",
                    timestamp = (i + 1).toLong()
                )
            )
        }
        // 把插入触发的失效通知同步消化掉，之后的缓存命中不受版本号抖动影响。
        db.invalidationTracker.refreshVersionsSync()

        val first = useCase.buildHistory("s1", "pending")
        assertSame("同版本同 marker 必须复用缓存", first, useCase.buildHistory("s1", "pending"))

        (2..5).forEach { useCase.buildHistory("s$it", "pending") }

        val rebuilt = useCase.buildHistory("s1", "pending")
        assertNotSame("超出上限后最早使用的会话必须被淘汰并重建", first, rebuilt)
        assertEquals(first, rebuilt)

        val latest = useCase.buildHistory("s5", "pending")
        assertSame("最近使用的会话仍在缓存中", latest, useCase.buildHistory("s5", "pending"))
    }
}
