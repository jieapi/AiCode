package com.aicode.feature.plugin.runtime

import com.aicode.core.util.FileLogger
import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.feature.agent.domain.hook.AgentHookDispatcher
import com.aicode.feature.agent.domain.hook.ToolDelegation as AgentToolDelegation
import com.aicode.feature.agent.domain.provider.AgentHttpRequestContext
import com.aicode.feature.agent.domain.provider.PluginProviderIds
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.domain.tool.ToolResult
import com.aicode.feature.plugin.data.PluginChatDisplayPermissionRepository
import com.aicode.feature.plugin.data.PluginPackageReader
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginHookEvents
import com.aicode.feature.plugin.domain.PluginHookModes
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.overlay.AppForegroundMonitor
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * 把 AI 运行与插件生命周期事件分发给生效插件声明的 hook。
 *
 * 只读事件异步派发，只报告运行元数据，不携带消息正文、工具参数或工具结果；
 * 插件停用/卸载事件在状态变更前等待该插件自己的 hook，超时后继续。
 * 可写事件（`agent.tool.before` / `agent.tool.after` / `agent.http.before` / `chat.message.display`）同步等待插件结果，
 * 携带对应工具的参数、成功结果、请求或助手正文，由宿主校验后应用。执行失败都不向主流程抛出；
 * 可写 hook 失败时保持原值继续，聊天显示路径不写插件返回内容或日志。
 *
 * 本类只保留公共方法签名：派发引擎见 [HookDispatchEngine]，可写 hook 的变换与审核语义见 [HookTransformHandlers]。
 */
@Singleton
class PluginHookDispatcher @Inject constructor(
    pluginManager: PluginManager,
    runtime: PluginRuntimeManager,
    private val appForegroundMonitor: AppForegroundMonitor,
    chatDisplayPermissions: PluginChatDisplayPermissionRepository,
    private val externalSessionStore: ExternalSessionStore
) : AgentHookDispatcher {
    private val engine = HookDispatchEngine(pluginManager, runtime)
    private val transformHandlers = HookTransformHandlers(
        engine = engine,
        pluginManager = pluginManager,
        runtime = runtime,
        appForegroundMonitor = appForegroundMonitor,
        chatDisplayPermissions = chatDisplayPermissions
    )

    /** 各 hook 的连续失败与熔断状态；`agent.permission.review` 的 allow/deny 不计入失败。 */
    val hookHealth: StateFlow<Map<String, HookHealth>> = engine.hookHealth

    /**
     * 是否存在生效的 `agent.http.before` transform hook。拦截器据此在读取请求体之前决定
     * 是否走 hook；索引随 [PluginManager.plugins] 的列表实例更新。
     */
    fun hasHttpHooks(): Boolean =
        engine.hasHooks(PluginHookEvents.AGENT_HTTP_BEFORE, PluginHookModes.TRANSFORM)

    /**
     * `chat.message.display` 的多插件授权转化调用。
     *
     * 只接受本机原生聊天里已完成助手消息的纯文本；只调用原文中出现其命名空间 token 的插件，
     * 每个插件都拿到同一份原始正文，插件之间不串联。只应用原文实际出现、owner 是调用插件
     * 自己的 token。多个插件在总预算内并行，单个失败不影响其他插件；落地前逐插件复核授权
     * 与安装实例，变化过的结果直接丢弃。这里刻意不调用 [HookDispatchEngine.writeHookLogs]：
     * 插件返回的 `logs` 不应把可能含敏感原文的内容写进宿主日志。
     */
    internal suspend fun transformChatMessageDisplay(
        sessionId: String,
        messageId: String,
        text: String
    ): String? = transformHandlers.transformChatMessageDisplay(sessionId, messageId, text)

    /** App 进程启动完成；声明 `app.started` 的插件会在此拉起进程，resident 运行时不受空闲回收。 */
    fun dispatchAppStarted(appVersion: String) {
        engine.dispatchObserve(
            event = PluginHookEvents.APP_STARTED,
            payload = buildJsonObject {
                put("launchId", UUID.randomUUID().toString())
                put("startedAt", System.currentTimeMillis())
                put("appVersion", appVersion)
                put("process", "main")
            }
        )
    }

    fun startObserving(
        appScope: CoroutineScope,
        observations: PluginObservationEvents,
        workspaces: WorkspaceRepository,
        sessions: SessionUseCase
    ) {
        appScope.launch {
            appForegroundMonitor.isForeground.drop(1).collect { foreground ->
                val name = PluginHookEvents.APP_FOREGROUND_CHANGED
                val payload = buildJsonObject { put("isForeground", foreground) }
                observations.publishPage(name, payload)
                engine.dispatchObserve(name, payload)
            }
        }
        appScope.launch {
            var previous = workspaces.committedSelection.value?.ref
            workspaces.committedSelection.collect { workspace ->
                val current = workspace?.ref
                if (current == previous) return@collect
                val name = PluginHookEvents.WORKSPACE_CHANGED
                val payload = buildJsonObject {
                    put("previousWorkspaceKey", previous?.stableKey?.let { PluginPackageReader.sha256Hex(it.toByteArray()) })
                    put("workspaceKey", current?.stableKey?.let { PluginPackageReader.sha256Hex(it.toByteArray()) })
                    put("backendId", workspace?.backendId)
                }
                previous = current
                observations.publishPage(name, payload, current)
                engine.dispatchObserve(name, payload) { workspaces.activeWorkspace()?.ref == current }
            }
        }
        appScope.launch {
            observations.changes.collect { event ->
                if (!observations.hasPageObservers() &&
                    engine.hooksFor(event.name, PluginHookModes.OBSERVE).isEmpty()) return@collect
                val workspace = workspaces.activeWorkspace()?.takeIf { it.ref == event.workspaceRef } ?: return@collect
                // 本地会话按 Room 记录归属；外部会话不在 Room 里，按摘要声明的 backend + workspace 归属。
                val localSession = try {
                    sessions.getSessionById(event.sessionId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    FileLogger.w(TAG, "会话事件归属检查失败: ${e.javaClass.simpleName}")
                    null
                }
                val explicitExternal = event.external
                val external = if (localSession == null && explicitExternal == null) {
                    externalSessionStore.findSession(event.sessionId)
                } else null
                val belongs = when {
                    localSession != null -> localSession.belongsToPluginWorkspace(workspace)
                    // 事件由外部会话主动发出时已绑定目标工作区，摘要删除后仍可路由。
                    explicitExternal != null -> true
                    external != null -> external.backendId != null && external.workspaceId != null &&
                        WorkspaceRef(external.backendId, external.workspaceId) == event.workspaceRef
                    // 已删除的本地会话查不到 Room 记录；无 ref 的旧会话按路径校验收敛归属。
                    event.sessionGone -> event.workspacePath.isNullOrBlank() ||
                        event.workspacePath.trimEnd('/') == workspace.path.trimEnd('/')
                    else -> false
                }
                if (!belongs) return@collect
                if (workspaces.activeWorkspace()?.ref != event.workspaceRef) return@collect
                val payload = when {
                    explicitExternal != null -> JsonObject(
                        event.payload + mapOf(
                            "sessionSource" to JsonPrimitive("external"),
                            "pluginId" to JsonPrimitive(explicitExternal.pluginId),
                            "sourceKey" to JsonPrimitive(explicitExternal.sourceKey)
                        )
                    )
                    external != null -> JsonObject(
                        event.payload + mapOf(
                            "sessionSource" to JsonPrimitive("external"),
                            "pluginId" to JsonPrimitive(external.pluginId),
                            "sourceKey" to JsonPrimitive(external.sourceKey)
                        )
                    )
                    else -> JsonObject(event.payload + ("sessionSource" to JsonPrimitive("local")))
                }
                observations.publishPage(event.name, payload, event.workspaceRef)
                engine.dispatchObserve(event.name, payload) {
                    workspaces.activeWorkspace()?.ref == event.workspaceRef
                }
            }
        }
    }

    /** 插件安装或版本替换完成；只通知该插件自身，[previousVersion] 非空表示更新。 */
    fun dispatchPluginInstalled(pluginId: String, previousVersion: String?) {
        engine.dispatchPluginEvent(
            event = PluginHookEvents.PLUGIN_INSTALLED,
            pluginId = pluginId,
            payload = { plugin ->
                buildJsonObject {
                    put("pluginId", pluginId)
                    put("version", plugin.record.version)
                    put("installedAt", plugin.record.installedAt)
                    put(
                        "previousVersion",
                        if (previousVersion == null) JsonNull else JsonPrimitive(previousVersion)
                    )
                }
            }
        )
    }

    /** 插件启用生效后；只通知该插件自身。 */
    fun dispatchPluginEnabled(pluginId: String) {
        engine.dispatchPluginEvent(
            event = PluginHookEvents.PLUGIN_ENABLED,
            pluginId = pluginId,
            payload = { plugin -> pluginLifecyclePayload(plugin) }
        )
    }

    /** 使用者改动供应商模型列表；只派发给提供该供应商的插件，非插件注册的供应商不发。 */
    internal fun dispatchProviderModelsChanged(providerId: String, added: Collection<String>, removed: Collection<String>) {
        val pluginId = PluginProviderIds.pluginIdOf(providerId) ?: return
        added.forEach { model ->
            engine.dispatchPluginEvent(PluginHookEvents.PROVIDER_MODEL_ADDED, pluginId) {
                buildJsonObject {
                    put("providerId", providerId)
                    put("model", model)
                    put("source", "user")
                }
            }
        }
        removed.forEach { model ->
            engine.dispatchPluginEvent(PluginHookEvents.PROVIDER_MODEL_REMOVED, pluginId) {
                buildJsonObject {
                    put("providerId", providerId)
                    put("model", model)
                    put("source", "user")
                }
            }
        }
    }

    /**
     * 插件停用生效前；此时插件仍可运行。等待该插件自己的 hook 返回，
     * 超时或失败只记日志，调用方随后继续停用。
     */
    suspend fun dispatchPluginDisabled(pluginId: String) {
        engine.dispatchPluginEventAndAwait(
            event = PluginHookEvents.PLUGIN_DISABLED,
            pluginId = pluginId,
            payload = { plugin -> pluginLifecyclePayload(plugin) }
        )
    }

    /** 插件卸载生效前；安装目录与数据目录尚未删除，等待最多 10 秒后继续卸载。 */
    suspend fun dispatchPluginUninstalled(pluginId: String) {
        engine.dispatchPluginEventAndAwait(
            event = PluginHookEvents.PLUGIN_UNINSTALLED,
            pluginId = pluginId,
            payload = { plugin -> pluginLifecyclePayload(plugin) }
        )
    }

    override fun dispatchRunStarted(
        sessionId: String,
        runId: String,
        mode: String,
        scope: String,
        agentName: String?
    ) {
        engine.dispatchObserve(
            event = PluginHookEvents.AGENT_RUN_STARTED,
            payload = engine.payload(runId, sessionId, mode, scope, agentName) {
                put("status", "started")
                put("toolCalls", 0)
                put("errorCode", JsonNull)
            }
        )
    }

    /** [status] 取 `success` / `error` / `cancelled`；[toolCalls] 是本次运行的工具调用次数。 */
    override fun dispatchRunFinished(
        sessionId: String,
        runId: String,
        mode: String,
        scope: String,
        agentName: String?,
        status: String,
        toolCalls: Int,
        errorCode: String?
    ) {
        engine.dispatchObserve(
            event = PluginHookEvents.AGENT_RUN_FINISHED,
            payload = engine.payload(runId, sessionId, mode, scope, agentName) {
                put("status", status)
                put("toolCalls", toolCalls)
                put("errorCode", if (errorCode == null) JsonNull else JsonPrimitive(errorCode))
            }
        )
    }

    /** 一次模型请求即将发出。 */
    override fun dispatchRequestStarted(
        sessionId: String?,
        runId: String,
        requestId: String,
        mode: String,
        scope: String,
        agentName: String?,
        messageCount: Int,
        toolCount: Int,
        estimatedInputTokens: Int
    ) {
        if (sessionId == null) return
        engine.dispatchObserve(
            event = PluginHookEvents.AGENT_REQUEST_STARTED,
            payload = engine.payload(runId, sessionId, mode, scope, agentName) {
                put("requestId", requestId)
                put("messageCount", messageCount)
                put("toolCount", toolCount)
                put("estimatedInputTokens", estimatedInputTokens)
            }
        )
    }

    /** 一次模型响应结束（成功、失败或取消）。 */
    override fun dispatchRequestFinished(
        sessionId: String?,
        runId: String,
        requestId: String,
        mode: String,
        scope: String,
        agentName: String?,
        status: String,
        inputTokens: Int,
        outputTokens: Int,
        toolCalls: Int,
        durationMs: Int,
        stopReason: String?,
        errorCode: String?
    ) {
        if (sessionId == null) return
        engine.dispatchObserve(
            event = PluginHookEvents.AGENT_REQUEST_FINISHED,
            payload = engine.payload(runId, sessionId, mode, scope, agentName) {
                put("requestId", requestId)
                put("status", status)
                put("inputTokens", inputTokens)
                put("outputTokens", outputTokens)
                put("toolCalls", toolCalls)
                put("durationMs", durationMs)
                put("stopReason", if (stopReason == null) JsonNull else JsonPrimitive(stopReason))
                put("errorCode", if (errorCode == null) JsonNull else JsonPrimitive(errorCode))
            }
        )
    }

    /** 一次工具调用真正开始执行。 */
    override fun dispatchToolStarted(
        sessionId: String?,
        runId: String,
        callId: String,
        toolName: String,
        mode: String,
        scope: String,
        agentName: String?
    ) {
        if (sessionId == null) return
        engine.dispatchObserve(
            event = PluginHookEvents.AGENT_TOOL_STARTED,
            payload = engine.payload(runId, sessionId, mode, scope, agentName) {
                put("callId", callId)
                put("toolName", toolName)
            }
        )
    }

    /** 一次工具调用结束；[status] 取 `success` / `error`。 */
    override fun dispatchToolFinished(
        sessionId: String?,
        runId: String,
        callId: String,
        toolName: String,
        mode: String,
        scope: String,
        agentName: String?,
        status: String,
        durationMs: Int
    ) {
        if (sessionId == null) return
        engine.dispatchObserve(
            event = PluginHookEvents.AGENT_TOOL_FINISHED,
            payload = engine.payload(runId, sessionId, mode, scope, agentName) {
                put("callId", callId)
                put("toolName", toolName)
                put("status", status)
                put("durationMs", durationMs)
            }
        )
    }

    /** 上下文压缩实际发生。 */
    override fun dispatchCompaction(
        sessionId: String?,
        runId: String,
        mode: String,
        scope: String,
        agentName: String?,
        estimatedInputTokens: Int
    ) {
        if (sessionId == null) return
        engine.dispatchObserve(
            event = PluginHookEvents.AGENT_COMPACTION,
            payload = engine.payload(runId, sessionId, mode, scope, agentName) {
                put("compacted", true)
                put("estimatedInputTokens", estimatedInputTokens)
            }
        )
    }

    /**
     * 工具执行前的可写 hook。按插件安装顺序依次等待结果：可拒绝调用或改写参数，
     * 改写后的参数由调用方重新走完整权限判断；超时、异常与格式错误都按“未改动”跳过。
     */
    override suspend fun beforeToolCall(
        sessionId: String?,
        runId: String,
        callId: String,
        toolName: String,
        mode: String,
        scope: String,
        agentName: String?,
        arguments: JsonObject
    ): ToolBeforeHookResult = transformHandlers.beforeToolCall(
        sessionId = sessionId,
        runId = runId,
        callId = callId,
        toolName = toolName,
        mode = mode,
        scope = scope,
        agentName = agentName,
        arguments = arguments
    )

    override suspend fun executeDelegatedTool(
        delegation: AgentToolDelegation,
        runId: String,
        callId: String,
        toolName: String,
        arguments: JsonObject,
        onProgress: suspend (String) -> Unit
    ): ToolResult {
        val pluginDelegation = delegation as? ToolDelegation
            ?: return ToolResult.Error("Tool delegate is no longer active", "PLUGIN_DELEGATE_INACTIVE")
        return transformHandlers.executeDelegatedTool(
            delegation = pluginDelegation,
            runId = runId,
            callId = callId,
            toolName = toolName,
            arguments = arguments,
            onProgress = onProgress
        )
    }

    /**
     * 工具成功结束后的可写 hook。只允许改写结果的 `data`；每个 hook 拿到上一个 hook 改写后的值，
     * 失败或超时保持当前值。只应传入 `status=success` 的结果；按需求值 [data]，避免无 hook 时解析结果。
     */
    override suspend fun afterToolCall(
        sessionId: String?,
        runId: String,
        callId: String,
        toolName: String,
        mode: String,
        scope: String,
        agentName: String?,
        data: () -> JsonElement?
    ): ToolAfterHookResult = transformHandlers.afterToolCall(
        sessionId = sessionId,
        runId = runId,
        callId = callId,
        toolName = toolName,
        mode = mode,
        scope = scope,
        agentName = agentName,
        data = data
    )

    /**
     * provider HTTP 请求发出前的可写 hook。每次实际发送都会执行，重试或换 Key 可能重复触发；
     * 插件应保持幂等。返回的 URL/headers/body 由调用方校验后再重建请求。
     *
     * [context] 来自内置对话生成请求，同一逻辑请求的重试/换 Key 复用同一实例；
     * 没有可信生成上下文时为 null，payload 中对应公共字段显式为 null。
     */
    suspend fun beforeHttpRequest(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: String,
        context: AgentHttpRequestContext? = null
    ): HttpRequestHookResult = transformHandlers.beforeHttpRequest(
        url = url,
        method = method,
        headers = headers,
        body = body,
        context = context
    )

    /**
     * 宿主判定为 ASK 后、弹出用户确认前的代审核。按插件 ID 顺序逐个询问：
     * allow/deny 立即生效，pass 继续下一个；全部不处理则回到 UI。超时、异常与格式错误都按 pass。
     * 插件不能审核自己提供的工具，避免自批。
     */
    override suspend fun reviewPermission(
        runId: String,
        sessionId: String?,
        mode: String,
        scope: String,
        agentName: String?,
        callId: String,
        toolName: String,
        arguments: JsonObject,
        excludedPluginId: String?
    ): PermissionReviewHookResult = transformHandlers.reviewPermission(
        runId = runId,
        sessionId = sessionId,
        mode = mode,
        scope = scope,
        agentName = agentName,
        callId = callId,
        toolName = toolName,
        arguments = arguments,
        excludedPluginId = excludedPluginId
    )

    private fun pluginLifecyclePayload(plugin: InstalledPlugin): JsonObject = buildJsonObject {
        put("pluginId", plugin.id)
        put("version", plugin.record.version)
    }

    private companion object {
        const val TAG = "PluginHook"
    }
}
