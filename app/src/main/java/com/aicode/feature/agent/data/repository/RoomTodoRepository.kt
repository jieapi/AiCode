package com.aicode.feature.agent.data.repository
import com.aicode.feature.agent.data.local.dao.TodoItemDao
import com.aicode.feature.agent.data.local.entity.toEntity
import com.aicode.feature.agent.domain.model.TodoItem
import com.aicode.feature.agent.domain.repository.TodoRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomTodoRepository @Inject constructor(
    private val dao: TodoItemDao
) : TodoRepository {

    override fun observeBySession(sessionId: String): Flow<List<TodoItem>> =
        dao.getBySession(sessionId).map { items -> items.map { it.toDomain() } }

    override suspend fun getBySessionOnce(sessionId: String): List<TodoItem> =
        dao.getBySessionOnce(sessionId).map { it.toDomain() }

    override suspend fun deleteBySession(sessionId: String) = dao.deleteBySession(sessionId)

    override suspend fun upsertAll(items: List<TodoItem>) =
        dao.upsertAll(items.map { it.toEntity() })
}
