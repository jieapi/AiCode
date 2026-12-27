package com.aicode.feature.plugin.runtime

import com.aicode.feature.execution.domain.BackendExecutionContext
import com.aicode.feature.agent.domain.session.ChatObservationEvents
import com.aicode.feature.agent.domain.session.ExternalSessionObservation
import com.aicode.feature.plugin.domain.ChatEvent
import com.aicode.feature.plugin.domain.HookEventSpec
import com.aicode.feature.plugin.domain.PluginObserveEvent
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import com.aicode.core.workspace.model.WorkspaceRef
import dagger.Lazy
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

@Singleton
class PluginObservationEvents internal constructor(private val currentWorkspaceRef: () -> WorkspaceRef?) : ChatObservationEvents {
    @Inject
    constructor(workspaces: Lazy<WorkspaceRepository>) : this({ workspaces.get().activeWorkspace()?.ref })

    /** 一条待派发的 `chat.*` 事件；[event] 已带会话身份，派发器可按归属补查结果再 [ChatEvent.withIdentity]。 */
    internal data class Event(
        val event: PluginObserveEvent,
        val sessionId: String,
        val workspaceRef: WorkspaceRef,
        /** 会话已从 Room 删除、无法再反查归属时仍按发出时捕获的工作区派发。 */
        val sessionGone: Boolean = false,
        /** 旧会话没有 workspaceRef 时用于校验归属的工作区路径。 */
        val workspacePath: String? = null,
        /** 外部会话来源身份；摘要已被移除时也能路由到所属插件。 */
        val external: ExternalSessionObservation? = null
    )

    /** 推给插件页面的事件；payload 是序列化后的完整 hook payload，页面按 `event` 判别键路由。 */
    internal data class PageEvent(val spec: HookEventSpec, val payload: JsonObject, val workspaceRef: WorkspaceRef?)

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

    internal fun publishPage(spec: HookEventSpec, payload: JsonObject, workspaceRef: WorkspaceRef? = null) {
        pageEvents.tryEmit(PageEvent(spec, payload, workspaceRef))
    }

    override fun sessionCreated(sessionId: String, source: String, workspaceRef: WorkspaceRef?) =
        emit(ChatEvent.SessionCreated(sessionId, LOCAL, null, null, source), sessionId, workspaceRef)

    override fun sessionSelected(previousSessionId: String?, sessionId: String) {
        if (previousSessionId != sessionId) {
            emit(ChatEvent.SessionSelected(sessionId, LOCAL, null, null), sessionId, captureWorkspaceRef())
        }
    }

    override fun modelChanged(
        sessionId: String, previousProviderId: String?, previousModel: String?, providerId: String, model: String,
        workspaceRef: WorkspaceRef?
    ) {
        if (previousProviderId == providerId && previousModel == model) return
        emit(
            ChatEvent.ModelChanged(
                sessionId, LOCAL, null, null, previousProviderId, previousModel, providerId, model
            ),
            sessionId, workspaceRef
        )
    }

    override fun reasoningEffortChanged(
        sessionId: String, previousEffort: String?, effort: String, workspaceRef: WorkspaceRef?
    ) {
        if (previousEffort == effort) return
        emit(ChatEvent.ReasoningEffortChanged(sessionId, LOCAL, null, null, previousEffort, effort), sessionId, workspaceRef)
    }

    override fun modeChanged(sessionId: String, previousMode: String, mode: String, source: String, workspaceRef: WorkspaceRef?) {
        if (previousMode == mode) return
        emit(ChatEvent.ModeChanged(sessionId, LOCAL, null, null, previousMode, mode, source), sessionId, workspaceRef)
    }

    override fun approvalChanged(sessionId: String?, requestId: String, kind: String, status: String, workspaceRef: WorkspaceRef?) {
        if (sessionId.isNullOrBlank()) return
        emit(
            ChatEvent.ApprovalChanged(sessionId, LOCAL, null, null, requestId, kind, status),
            sessionId, workspaceRef
        )
    }

    override fun sessionDeleted(
        sessionId: String, workspaceRef: WorkspaceRef?, workspacePath: String?, external: ExternalSessionObservation?
    ) = emit(
        ChatEvent.SessionDeleted(sessionId, LOCAL, null, null),
        sessionId,
        workspaceRef,
        sessionGone = true,
        workspacePath = workspacePath,
        external = external
    )

    override fun sessionRewound(
        sessionId: String, messageId: String, option: String, workspaceRef: WorkspaceRef?, external: ExternalSessionObservation?
    ) = emit(
        ChatEvent.SessionRewound(sessionId, LOCAL, null, null, messageId, option),
        sessionId, workspaceRef, external = external
    )

    override fun messageEdited(
        sessionId: String, messageId: String, content: String?, workspaceRef: WorkspaceRef?, external: ExternalSessionObservation?
    ) = emit(
        ChatEvent.MessageEdited(sessionId, LOCAL, null, null, messageId, content),
        sessionId, workspaceRef, external = external
    )

    override fun messagesDeleted(
        sessionId: String, messageIds: List<String>, workspaceRef: WorkspaceRef?, external: ExternalSessionObservation?
    ) {
        if (messageIds.isEmpty()) return
        emit(
            ChatEvent.MessagesDeleted(sessionId, LOCAL, null, null, messageIds),
            sessionId, workspaceRef, external = external
        )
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
            sessions.forEach { (id, ref) ->
                emit(ChatEvent.MessagesChanged(id, LOCAL, null, null), id, ref)
            }
        }
    }

    override fun queueChanged(sessionId: String, workspaceRef: WorkspaceRef?) {
        emit(
            ChatEvent.QueueChanged(sessionId, LOCAL, null, null),
            sessionId,
            workspaceRef
        )
    }

    /** 外部会话事件带上来源身份；本地会话的 `pluginId` / `sourceKey` 显式为 null。 */
    private fun emit(
        event: ChatEvent,
        sessionId: String,
        workspaceRef: WorkspaceRef?,
        sessionGone: Boolean = false,
        workspacePath: String? = null,
        external: ExternalSessionObservation? = null
    ) {
        if (workspaceRef == null) return
        val identified = if (external != null) {
            event.withIdentity(EXTERNAL, external.pluginId, external.sourceKey)
        } else {
            event
        }
        events.tryEmit(
            Event(
                event = identified,
                sessionId = sessionId,
                workspaceRef = workspaceRef,
                sessionGone = sessionGone,
                workspacePath = workspacePath,
                external = external
            )
        )
    }

    private companion object {
        const val BUFFER_SIZE = 128
        const val MESSAGE_BATCH_MS = 80L
        const val LOCAL = "local"
        const val EXTERNAL = "external"
    }
}
