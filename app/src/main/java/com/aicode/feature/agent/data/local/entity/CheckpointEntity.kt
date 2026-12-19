package com.aicode.feature.agent.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.aicode.feature.agent.domain.model.Checkpoint

@Entity(
    tableName = "session_checkpoints",
    indices = [Index(value = ["sessionId"])]
)
data class CheckpointEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val userMessageId: String,
    val promptSnippet: String,
    val createdAt: Long = System.currentTimeMillis()
)

fun CheckpointEntity.toDomain(): Checkpoint = Checkpoint(
    id = id,
    sessionId = sessionId,
    userMessageId = userMessageId,
    promptSnippet = promptSnippet,
    createdAt = createdAt
)

fun Checkpoint.toEntity(): CheckpointEntity = CheckpointEntity(
    id = id,
    sessionId = sessionId,
    userMessageId = userMessageId,
    promptSnippet = promptSnippet,
    createdAt = createdAt
)
