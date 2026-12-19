package com.aicode.feature.agent.data.repository
import com.aicode.feature.agent.data.local.dao.CheckpointDao
import com.aicode.feature.agent.data.local.entity.toDomain
import com.aicode.feature.agent.data.local.entity.toEntity
import com.aicode.feature.agent.domain.model.Checkpoint
import com.aicode.feature.agent.domain.model.CheckpointFileSnapshot
import com.aicode.feature.agent.domain.repository.CheckpointRepository
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomCheckpointRepository @Inject constructor(
    private val dao: CheckpointDao
) : CheckpointRepository {

    override suspend fun insertCheckpoint(checkpoint: Checkpoint) =
        dao.insertCheckpoint(checkpoint.toEntity())

    override suspend fun countSnapshot(checkpointId: String, filePath: String): Int =
        dao.countSnapshot(checkpointId, filePath)

    override suspend fun insertFileSnapshot(snapshot: CheckpointFileSnapshot) =
        dao.insertFileSnapshot(snapshot.toEntity())

    override suspend fun getCheckpointsForSession(sessionId: String): List<Checkpoint> =
        dao.getCheckpointsForSession(sessionId).map { it.toDomain() }

    override suspend fun getFileSnapshotsForCheckpoint(checkpointId: String): List<CheckpointFileSnapshot> =
        dao.getFileSnapshotsForCheckpoint(checkpointId).map { it.toDomain() }

    override suspend fun deleteFileSnapshotsForSession(sessionId: String) =
        dao.deleteFileSnapshotsForSession(sessionId)

    override suspend fun deleteCheckpointsForSession(sessionId: String) =
        dao.deleteCheckpointsForSession(sessionId)

    override suspend fun getCheckpointBySessionAndMessage(sessionId: String, messageId: String): Checkpoint? =
        dao.getCheckpointBySessionAndMessage(sessionId, messageId)?.toDomain()
}
