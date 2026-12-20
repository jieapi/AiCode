package com.aicode.feature.plugin.runtime

import com.aicode.feature.execution.domain.BackendExecutionContext
import com.aicode.feature.agent.domain.session.ChatObservationEvents
import com.aicode.feature.plugin.domain.PluginHookEvents
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import com.aicode.core.workspace.model.WorkspaceRef
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Singleton
class PluginObservationEvents internal constructor(private val currentWorkspaceRef: () -> WorkspaceRef?) : ChatObservationEvents {
    @Inject
    constructor(workspaces: WorkspaceRepository) : this({ workspaces.activeWorkspace()?.ref })

    internal data class Event(val name: String, val sessionId: String, val workspaceRef: WorkspaceRef, val payload: JsonObject)

    internal data class PageEvent(val name: String, val payload: JsonObject, val workspaceRef: WorkspaceRef?)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val events = MutableSharedFlow<Event>(extraBufferCapacity = BUFFER_SIZE, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val pageEvents = MutableSharedFlow<PageEvent>(extraBufferCapacity = BUFFER_SIZE, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val dirtySessions = LinkedHashSet<Pair<String, WorkspaceRef>>()
    internal val changes = events.asSharedFlow()
    internal val pageChanges = pageEvents.asSharedFlow()

    internal fun hasPageObservers(): Boolean = pageEvents.subscriptionCount.value > 0

    /**
     * 绑定运行以绑定工作区为准；绑定没有工作区时返回 null（不回落前台），
     * 避免后台会话把事件发到 UI 当前打开的其他项目。
     */
    override fun captureWorkspaceRef(): WorkspaceRef? {
        val binding = BackendExecutionContext.binding()
        if (binding != null) {
            val workspace = binding.workspace ?: return null
            return workspace.ref.takeIf { it.backendInstanceId == binding.instanceId }
        }
        return currentWorkspaceRef()
    }

    internal fun publishPage(name: String, payload: JsonObject, workspaceRef: WorkspaceRef? = null) {
        pageEvents.tryEmit(PageEvent(name, payload, workspaceRef))
    }

    override fun sessionCreated(sessionId: String, source: String, workspaceRef: WorkspaceRef?) =
        emit(PluginHookEvents.CHAT_SESSION_CREATED, sessionId, workspaceRef) { put("source", source) }

    override fun sessionSelected(previousSessionId: String?, sessionId: String) {
        if (previousSessionId != sessionId) emit(PluginHookEvents.CHAT_SESSION_SELECTED, sessionId, captureWorkspaceRef()) {}
    }

    override fun modelChanged(
        sessionId: String, previousProviderId: String?, previousModel: String?, providerId: String, model: String,
        workspaceRef: WorkspaceRef?
    ) {
        if (previousProviderId == providerId && previousModel == model) return
        emit(PluginHookEvents.CHAT_MODEL_CHANGED, sessionId, workspaceRef) {
            put("previousProviderId", previousProviderId)
            put("previousModel", previousModel)
            put("providerId", providerId)
            put("model", model)
        }
    }

    override fun reasoningEffortChanged(
        sessionId: String, previousEffort: String?, effort: String, workspaceRef: WorkspaceRef?
    ) {
        if (previousEffort == effort) return
        emit(PluginHookEvents.CHAT_REASONING_EFFORT_CHANGED, sessionId, workspaceRef) {
            put("previousEffort", previousEffort)
            put("effort", effort)
        }
    }

    override fun modeChanged(sessionId: String, previousMode: String, mode: String, source: String, workspaceRef: WorkspaceRef?) {
        if (previousMode == mode) return
        emit(PluginHookEvents.CHAT_MODE_CHANGED, sessionId, workspaceRef) {
            put("previousMode", previousMode)
            put("mode", mode)
            put("source", source)
        }
    }

    override fun approvalChanged(sessionId: String?, requestId: String, kind: String, status: String, workspaceRef: WorkspaceRef?) {
        if (sessionId.isNullOrBlank()) return
        emit(PluginHookEvents.CHAT_APPROVAL_CHANGED, sessionId, workspaceRef) {
            put("requestId", requestId)
            put("kind", kind)
            put("status", status)
        }
    }

    override fun messagesChanged(sessionId: String, workspaceRef: WorkspaceRef) {
        val key = sessionId to workspaceRef
        val schedule = synchronized(dirtySessions) {
            if (key in dirtySessions) return
            val wasEmpty = dirtySessions.isEmpty()
            if (dirtySessions.size == BUFFER_SIZE) dirtySessions.remove(dirtySessions.first())
            dirtySessions.add(key)
            wasEmpty
        }
        if (!schedule) return
        scope.launch {
            delay(MESSAGE_BATCH_MS)
            val sessions = synchronized(dirtySessions) { dirtySessions.toList().also { dirtySessions.clear() } }
            sessions.forEach { (id, ref) -> emit(PluginHookEvents.CHAT_MESSAGES_CHANGED, id, ref) {} }
        }
    }

    private fun emit(name: String, sessionId: String, workspaceRef: WorkspaceRef?, fields: JsonObjectBuilder.() -> Unit) {
        if (workspaceRef == null) return
        events.tryEmit(Event(name, sessionId, workspaceRef, buildJsonObject {
            put("sessionId", sessionId)
            fields()
        }))
    }

    private companion object {
        const val BUFFER_SIZE = 128
        const val MESSAGE_BATCH_MS = 80L
    }
}
