package com.aicode.feature.backup.data

import com.aicode.core.security.KeystoreCipher
import com.aicode.feature.agent.data.local.entity.AgentMessageEntity
import com.aicode.feature.agent.data.local.entity.ChatSessionEntity
import com.aicode.feature.agent.data.local.entity.TodoItemEntity
import com.aicode.feature.backup.domain.AgentMessageDto
import com.aicode.feature.backup.domain.ChatSessionDto
import com.aicode.feature.backup.domain.ProviderDto
import com.aicode.feature.backup.domain.RemoteConnectionDto
import com.aicode.feature.backup.domain.RemoteMountDto
import com.aicode.feature.backup.domain.RestoreStats
import com.aicode.feature.backup.domain.TodoItemDto
import com.aicode.feature.settings.data.local.entity.AIProviderEntity
import com.aicode.feature.agent.domain.provider.model.DEFAULT_PROVIDER_MAX_CONCURRENT_REQUESTS
import com.aicode.feature.workspace.data.local.entity.RemoteConnectionEntity
import com.aicode.feature.workspace.data.local.entity.RemoteMountEntity
import com.aicode.feature.workspace.domain.model.RemoteProtocol
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// ── Entity ↔ DTO 转换 ──────────────────────────────────────

internal fun AIProviderEntity.toDto() = ProviderDto(
    id = id,
    name = name,
    type = type,
    apiKey = KeystoreCipher.decryptString(apiKey),
    baseUrl = baseUrl,
    defaultModel = defaultModel,
    models = models,
    selectedModel = selectedModel,
    isEnabled = isEnabled,
    useFullUrl = useFullUrl,
    useResponseApi = useResponseApi,
    useResponseWebSocket = useResponseWebSocket,
    anthropicCacheBreakpoints = anthropicCacheBreakpoints,
    openaiChatCacheKey = openaiChatCacheKey,
    dashboardScriptPath = dashboardScriptPath,
    dashboardRefreshInterval = dashboardRefreshInterval,
    sortOrder = sortOrder,
    multiKeyEnabled = multiKeyEnabled,
    apiKeys = KeystoreCipher.decryptString(apiKeys),
    keyRotationStrategy = keyRotationStrategy,
    keyFailoverThreshold = keyFailoverThreshold,
    keyCooldownMinutes = keyCooldownMinutes,
    scriptParams = KeystoreCipher.decryptString(scriptParams),
    keySwitchStatusCodes = keySwitchStatusCodes,
    maxConcurrentRequests = maxConcurrentRequests
)

internal fun ProviderDto.toEntity() = AIProviderEntity(
    id = id,
    name = name,
    type = type,
    apiKey = KeystoreCipher.encryptString(apiKey),
    baseUrl = baseUrl,
    defaultModel = defaultModel,
    models = models,
    selectedModel = selectedModel,
    isEnabled = isEnabled,
    useFullUrl = useFullUrl,
    useResponseApi = useResponseApi,
    useResponseWebSocket = useResponseWebSocket ?: false,
    anthropicCacheBreakpoints = anthropicCacheBreakpoints ?: true,
    openaiChatCacheKey = openaiChatCacheKey ?: false,
    dashboardScriptPath = dashboardScriptPath ?: "",
    dashboardRefreshInterval = dashboardRefreshInterval ?: 5,
    sortOrder = sortOrder ?: 0,
    multiKeyEnabled = multiKeyEnabled ?: false,
    apiKeys = KeystoreCipher.encryptString(apiKeys ?: ""),
    keyRotationStrategy = keyRotationStrategy ?: "SEQUENTIAL",
    keyFailoverThreshold = keyFailoverThreshold ?: 2,
    keyCooldownMinutes = keyCooldownMinutes ?: 5,
    scriptParams = KeystoreCipher.encryptString(scriptParams ?: ""),
    keySwitchStatusCodes = keySwitchStatusCodes ?: "",
    maxConcurrentRequests = (maxConcurrentRequests ?: DEFAULT_PROVIDER_MAX_CONCURRENT_REQUESTS)
        .coerceAtLeast(0)
)

internal fun RemoteConnectionEntity.toDto() = RemoteConnectionDto(
    id, name, protocol.name, host, port, username, authType,
    KeystoreCipher.decryptString(authData), passphrase?.let { KeystoreCipher.decryptString(it) },
    sortOrder
)

/** 旧备份可能含已移除的协议（本地通道），此类记录跳过不恢复。 */
internal fun RemoteConnectionDto.toEntity(): RemoteConnectionEntity? {
    val parsed = runCatching { RemoteProtocol.valueOf(protocol) }.getOrNull() ?: return null
    return RemoteConnectionEntity(
        id, name, parsed, host, port, username, authType,
        if (authType.equals("PASSWORD", ignoreCase = true)) KeystoreCipher.encryptString(authData) else authData,
        passphrase?.let { KeystoreCipher.encryptString(it) },
        sortOrder = sortOrder ?: 0
    )
}

internal fun RemoteMountEntity.toDto() = RemoteMountDto(id, connectionId, remotePath, localMountPath, isActive, autoConnect)
internal fun RemoteMountDto.toEntity() = RemoteMountEntity(id, connectionId, remotePath, localMountPath, isActive, autoConnect)

internal fun ChatSessionEntity.toDto() = ChatSessionDto(
    id = id, title = title, createdAt = createdAt, updatedAt = updatedAt, workspacePath = workspacePath,
    mode = mode, modeBeforePlan = modeBeforePlan, reasoningEffort = reasoningEffort, fastMode = fastMode, providerId = providerId,
    model = model, isPinned = isPinned, parentId = parentId, subagentType = subagentType,
    workflowId = workflowId, workflowState = workflowState,
    backendInstanceId = backendInstanceId, workspaceId = workspaceId
)

internal fun ChatSessionDto.toEntity() = ChatSessionEntity(
    id = id, title = title, createdAt = createdAt, updatedAt = updatedAt, workspacePath = workspacePath,
    mode = mode, modeBeforePlan = modeBeforePlan, reasoningEffort = reasoningEffort, fastMode = fastMode, providerId = providerId,
    model = model, isPinned = isPinned, parentId = parentId, subagentType = subagentType,
    workflowId = workflowId, workflowState = workflowState,
    backendInstanceId = backendInstanceId, workspaceId = workspaceId
)

internal fun AgentMessageEntity.toDto() = AgentMessageDto(
    id = id,
    sessionId = sessionId,
    role = role,
    content = content,
    timestamp = timestamp,
    toolCallsJson = toolCallsJson,
    toolCallId = toolCallId,
    toolName = toolName,
    toolArgs = toolArgs,
    isError = isError,
    reasoning = reasoning,
    signature = signature,
    attachmentsJson = attachmentsJson,
    isCompacted = isCompacted,
    isContextSummary = isContextSummary,
    isCompactionMarker = isCompactionMarker,
    thinkingBlocksJson = thinkingBlocksJson,
    isContextExcluded = isContextExcluded,
    compactedBySummaryId = compactedBySummaryId,
    ttfbMillis = ttfbMillis,
    generationWindowMillis = generationWindowMillis
)

internal fun AgentMessageDto.toEntity(): AgentMessageEntity {
    val summary = isContextSummary || (role == "ASSISTANT" && content.startsWith(
        com.aicode.feature.agent.domain.model.CONTEXT_SUMMARY_LEGACY_PREFIX
    ))
    val excluded = isContextExcluded || (
        isCompacted && !summary && !isCompactionMarker && role == "ASSISTANT" &&
            toolCallsJson == null && compactedBySummaryId == null && isLegacyUsageTable(content)
    )
    return AgentMessageEntity(
        id, sessionId, role, content, timestamp, toolCallsJson, toolCallId, toolName, toolArgs,
        isError, reasoning, signature, attachmentsJson, isCompacted && !excluded, summary, isCompactionMarker,
        thinkingBlocksJson = thinkingBlocksJson,
        isContextExcluded = excluded,
        compactedBySummaryId = if (excluded) null else compactedBySummaryId,
        ttfbMillis = ttfbMillis,
        generationWindowMillis = generationWindowMillis
    )
}

private fun isLegacyUsageTable(content: String): Boolean {
    val lines = content.split('\n')
    if (lines.size != 7 || lines[0] != "| 项目 | 今日 | 累计 |" || lines[1] != "|---|---|---|") {
        return false
    }
    val labels = listOf("调用次数", "输入 tokens", "输出 tokens", "缓存命中 tokens", "预估费用")
    return labels.indices.all { index ->
        val line = lines[index + 2]
        line.startsWith("| ${labels[index]} | ") && line.endsWith(" |") &&
            line.count { it == '|' } == 4 && line.split('|').let { columns ->
                columns[2].startsWith(" ") && columns[2].endsWith(" ") &&
                    columns[3].startsWith(" ") && columns[3].endsWith(" ")
            }
    }
}

internal fun TodoItemEntity.toDto() = TodoItemDto(id, sessionId, subject, description, status, priority, order, createdAt, updatedAt)
internal fun TodoItemDto.toEntity() = TodoItemEntity(id, sessionId, subject, description, status, priority, order, createdAt, updatedAt)

internal fun RestoreStats.toJson(): JsonObject = buildJsonObject {
    put("providers", providers)
    put("remoteConnections", remoteConnections)
    put("remoteMounts", remoteMounts)
    put("chatSessions", chatSessions)
    put("agentMessages", agentMessages)
    put("todoItems", todoItems)
    put("mcpServers", mcpServers)
    put("globalPermissionRules", globalPermissionRules)
    put("workspaceFiles", workspaceFiles)
}
