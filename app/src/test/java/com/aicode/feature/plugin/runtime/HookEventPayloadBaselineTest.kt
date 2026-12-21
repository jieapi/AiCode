package com.aicode.feature.plugin.runtime

import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.agent.domain.hook.AgentObserveEvent
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.plugin.domain.HookEventSpec
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 录制全部 observe / transform / review 事件实际发给插件的 payload 基线。
 * 类路径上没有 `hook-event-payloads.json` 时把捕获结果写到 `src/test/resources` 并提示重新运行；
 * 存在时逐事件比对，派发器重构后 payload 有任何未登记的键或值变化都会失败。
 */
class HookEventPayloadBaselineTest : PluginHookDispatcherTestBase() {

    private data class Invocation(val handler: String, val args: JsonObject, val method: String)

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun hookPayloadsMatchBaseline() = runTest(timeout = 60.seconds) {
        val invocations = CopyOnWriteArrayList<Invocation>()
        val hooks = BASELINE_SPECS.map { hook(it.event, it).copy(mode = it.mode) }
        stubPlugin(listOf(plugin(hooks = hooks)), hooks)
        coEvery { runtime.invoke(any(), any(), any(), any(), any(), any(), any()) } answers {
            invocations += Invocation(handler = arg(3), args = arg(4), method = arg(5))
            JsonNull
        }
        every { foreground.current() } returns false

        dispatcher.dispatchAppStarted("1.0.0")
        dispatcher.dispatchPluginInstalled(PLUGIN_ID, "0.9.0")
        dispatcher.dispatchPluginEnabled(PLUGIN_ID)
        dispatcher.dispatchPluginDisabled(PLUGIN_ID)
        dispatcher.dispatchPluginUninstalled(PLUGIN_ID)
        dispatcher.dispatchProviderModelsChanged("plugin:$PLUGIN_ID:codex", listOf("gpt-5"), listOf("o3"))
        dispatcher.dispatch(
            AgentObserveEvent.RunStarted(runId = "r1", sessionId = "s1", mode = "build", scope = "main", agentName = null)
        )
        dispatcher.dispatch(
            AgentObserveEvent.RunFinished(
                runId = "r1", sessionId = "s1", mode = "build", scope = "main", agentName = null,
                status = "success", toolCalls = 2, errorCode = null
            )
        )
        dispatcher.dispatch(
            AgentObserveEvent.RequestStarted(
                runId = "r1", sessionId = "s1", mode = "build", scope = "main", agentName = null,
                requestId = "q1", messageCount = 3, toolCount = 1, estimatedInputTokens = 1200
            )
        )
        dispatcher.dispatch(
            AgentObserveEvent.RequestFinished(
                runId = "r1", sessionId = "s1", mode = "build", scope = "main", agentName = null,
                requestId = "q1", status = "success", inputTokens = 100, outputTokens = 20, toolCalls = 1,
                durationMs = 321, stopReason = "tool_use", errorCode = null
            )
        )
        dispatcher.dispatch(
            AgentObserveEvent.ToolStarted(
                runId = "r1", sessionId = "s1", mode = "build", scope = "main", agentName = null,
                callId = "c1", toolName = "bash"
            )
        )
        dispatcher.dispatch(
            AgentObserveEvent.ToolFinished(
                runId = "r1", sessionId = "s1", mode = "build", scope = "main", agentName = null,
                callId = "c1", toolName = "bash", status = "success", durationMs = 12
            )
        )
        dispatcher.dispatch(
            AgentObserveEvent.Compaction(
                runId = "r1", sessionId = "s1", mode = "build", scope = "main", agentName = null,
                estimatedInputTokens = 90_000
            )
        )

        val arguments = JsonObject(emptyMap())
        dispatcher.beforeToolCall(
            sessionId = "s1", runId = "r1", callId = "c1", toolName = "bash",
            mode = "build", scope = "main", agentName = null, arguments = arguments
        )
        dispatcher.afterToolCall(
            sessionId = "s1", runId = "r1", callId = "c1", toolName = "bash",
            mode = "build", scope = "main", agentName = null, data = { JsonPrimitive("x") }
        )
        dispatcher.beforeHttpRequest(
            url = "https://example.com", method = "POST", headers = mapOf("Authorization" to "Bearer t"),
            body = "{}", context = null
        )
        dispatcher.reviewPermission(
            runId = "r1", sessionId = "s1", mode = "build", scope = "main", agentName = null,
            callId = "c1", toolName = "bash", arguments = arguments, excludedPluginId = null
        )

        val appState = MutableStateFlow(false)
        every { foreground.isForeground } returns appState
        val a = Workspace(name = "a", path = "/ws/a", id = "ws-a", instanceId = "backend-a")
        val b = a.copy(name = "b", path = "/ws/b", id = "ws-b")
        val current = MutableStateFlow<Workspace?>(a)
        val committed = MutableStateFlow<Workspace?>(a)
        val workspaces = mockk<WorkspaceRepository>()
        every { workspaces.committedSelection } returns committed
        every { workspaces.activeWorkspace() } answers { current.value }
        val sessions = mockk<SessionUseCase>()
        coEvery { sessions.getSessionById(any()) } answers {
            ChatSession(firstArg(), "s1", 0, 0, a.path, workspaceRef = a.ref)
        }
        val observations = PluginObservationEvents { current.value?.ref }
        dispatcher.startObserving(backgroundScope, observations, workspaces, sessions)
        runCurrent()

        // 会话事件要在切到 b 之前全部送达：切换后 a 的会话事件会被归属检查丢弃。
        observations.sessionCreated("s1", "user", a.ref)
        observations.sessionSelected(null, "s1")
        observations.modelChanged("s1", null, null, "openai", "gpt-4", a.ref)
        observations.reasoningEffortChanged("s1", null, "high", a.ref)
        observations.modeChanged("s1", "BUILD", "PLAN", "user", a.ref)
        observations.approvalChanged("s1", "req1", "tool", "pending", a.ref)
        observations.sessionDeleted("s1", a.ref, null, null)
        observations.sessionRewound("s1", "m1", "code", a.ref, null)
        observations.messageEdited("s1", "m1", null, a.ref, null)
        observations.messagesDeleted("s1", listOf("m1", "m2"), a.ref, null)
        observations.messagesChanged("s1", a.ref)
        awaitInvocations(invocations, SESSION_EVENTS)

        appState.value = true
        runCurrent()
        committed.value = b
        current.value = b
        runCurrent()

        awaitInvocations(invocations, BASELINE_SPECS.map { it.event }.toSet())

        assertEquals(
            "存在非 hook.invoke 的调用",
            emptyList<String>(),
            invocations.map { it.method }.filter { it != "hook.invoke" }
        )
        val duplicated = invocations.groupingBy { it.handler }.eachCount().filterValues { it > 1 }.keys
        assertTrue("同一 hook 被重复调用: $duplicated", duplicated.isEmpty())
        val captured = invocations.associate { it.handler.removePrefix(HANDLER_PREFIX) to it.args }
        assertEquals("捕获到的事件集合与预期不符", BASELINE_SPECS.map { it.event }.toSet(), captured.keys)

        val resource = javaClass.classLoader?.getResource(BASELINE_RESOURCE)
        if (resource == null) {
            writeBaseline(captured)
            println("基线已生成，请重新运行测试确认比对通过")
            return@runTest
        }
        val baseline = Json.parseToJsonElement(resource.openStream().bufferedReader().use { it.readText() }).jsonObject
        val diffs = mutableListOf<String>()
        val unexpected = baseline.keys - captured.keys
        if (unexpected.isNotEmpty()) diffs += "基线含未录制的事件: $unexpected"
        for ((event, actual) in captured) {
            val expected = baseline[event] as? JsonObject
            if (expected == null) {
                diffs += "$event: 基线缺失"
                continue
            }
            diffs += baselineDiffs(event, expected, actual)
        }
        println("hook payload 基线比对：${captured.size} 个事件，差异 ${diffs.size} 处")
        assertTrue("hook payload 与基线不一致:\n${diffs.joinToString("\n")}", diffs.isEmpty())
    }

    /** observe 派发与消息合批跑在真实 IO 调度器上，虚拟时间推不动，只能在 Default 上按真实时间轮询。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun TestScope.awaitInvocations(invocations: List<Invocation>, expected: Set<String>) {
        val complete = withContext(Dispatchers.Default) {
            withTimeoutOrNull(AWAIT_TIMEOUT_MS) {
                while (!capturedEvents(invocations).containsAll(expected)) delay(POLL_MS)
                true
            } ?: false
        }
        runCurrent()
        assertTrue(
            "等待 hook 调用超时，未捕获: ${expected - capturedEvents(invocations)}",
            complete
        )
    }

    private fun capturedEvents(invocations: List<Invocation>): Set<String> =
        invocations.mapTo(HashSet()) { it.handler.removePrefix(HANDLER_PREFIX) }

    private fun writeBaseline(captured: Map<String, JsonObject>) {
        val file = File("src/test/resources/$BASELINE_RESOURCE")
        file.parentFile?.mkdirs()
        val sorted = JsonObject(BASELINE_SPECS.map { it.event }.sorted().associateWith { captured.getValue(it) })
        file.writeText(BASELINE_JSON.encodeToString(JsonElement.serializer(), sorted) + "\n")
    }

    private companion object {
        const val BASELINE_RESOURCE = "hook-event-payloads.json"
        const val HANDLER_PREFIX = "hooks."
        const val AWAIT_TIMEOUT_MS = 10_000L
        const val POLL_MS = 10L

        /** 每次运行都不同的值：只要求键存在。 */
        val DYNAMIC_KEYS = setOf("launchId", "startedAt", "finishedAt")

        val BASELINE_JSON = Json { prettyPrint = true }

        /** 经 startObserving 的会话事件；它们按当前活动工作区归属，必须在工作区切换前送达。 */
        val SESSION_EVENTS = setOf(
            HookEventSpec.CHAT_SESSION_CREATED,
            HookEventSpec.CHAT_SESSION_SELECTED,
            HookEventSpec.CHAT_MODEL_CHANGED,
            HookEventSpec.CHAT_REASONING_EFFORT_CHANGED,
            HookEventSpec.CHAT_MODE_CHANGED,
            HookEventSpec.CHAT_APPROVAL_CHANGED,
            HookEventSpec.CHAT_SESSION_DELETED,
            HookEventSpec.CHAT_SESSION_REWOUND,
            HookEventSpec.CHAT_MESSAGE_EDITED,
            HookEventSpec.CHAT_MESSAGES_DELETED,
            HookEventSpec.CHAT_MESSAGES_CHANGED
        ).map { it.event }.toSet()

        /** 基线录制的全部事件；hook 的模式直接取自事件规格。 */
        val BASELINE_SPECS: List<HookEventSpec> = listOf(
            HookEventSpec.APP_STARTED,
            HookEventSpec.APP_FOREGROUND_CHANGED,
            HookEventSpec.WORKSPACE_CHANGED,
            HookEventSpec.PLUGIN_INSTALLED,
            HookEventSpec.PLUGIN_ENABLED,
            HookEventSpec.PLUGIN_DISABLED,
            HookEventSpec.PLUGIN_UNINSTALLED,
            HookEventSpec.PROVIDER_MODEL_ADDED,
            HookEventSpec.PROVIDER_MODEL_REMOVED,
            HookEventSpec.CHAT_SESSION_CREATED,
            HookEventSpec.CHAT_SESSION_SELECTED,
            HookEventSpec.CHAT_SESSION_DELETED,
            HookEventSpec.CHAT_SESSION_REWOUND,
            HookEventSpec.CHAT_MODEL_CHANGED,
            HookEventSpec.CHAT_REASONING_EFFORT_CHANGED,
            HookEventSpec.CHAT_MODE_CHANGED,
            HookEventSpec.CHAT_MESSAGES_CHANGED,
            HookEventSpec.CHAT_MESSAGE_EDITED,
            HookEventSpec.CHAT_MESSAGES_DELETED,
            HookEventSpec.CHAT_APPROVAL_CHANGED,
            HookEventSpec.AGENT_RUN_STARTED,
            HookEventSpec.AGENT_RUN_FINISHED,
            HookEventSpec.AGENT_REQUEST_STARTED,
            HookEventSpec.AGENT_REQUEST_FINISHED,
            HookEventSpec.AGENT_TOOL_STARTED,
            HookEventSpec.AGENT_TOOL_FINISHED,
            HookEventSpec.AGENT_COMPACTION,
            HookEventSpec.AGENT_TOOL_BEFORE,
            HookEventSpec.AGENT_TOOL_AFTER,
            HookEventSpec.AGENT_HTTP_BEFORE,
            HookEventSpec.AGENT_PERMISSION_REVIEW
        )
    }

    /**
     * 改造后的 payload 与基线的差异规则：
     * - 每个事件新增 `event` 判别键，值必须等于事件名；
     * - `chat.*` 事件由事件类序列化，基线没有的 `pluginId` / `sourceKey` 以 null 补齐（本地会话）；
     *   `chat.message.edited` 本地会话不携带正文，`content` 同样显式为 null；
     * - 动态键只比存在，其余键值必须与基线相同，基线 JSON 本身不改。
     */
    private fun baselineDiffs(eventName: String, expected: JsonObject, actual: JsonObject): List<String> {
        val diffs = mutableListOf<String>()
        val nullableAdditions = buildSet {
            if (eventName.startsWith("chat.")) {
                if ("pluginId" !in expected) add("pluginId")
                if ("sourceKey" !in expected) add("sourceKey")
            }
            if (eventName == HookEventSpec.CHAT_MESSAGE_EDITED.event && "content" !in expected) add("content")
        }
        val allowedKeys = expected.keys + "event" + nullableAdditions
        val missing = allowedKeys - actual.keys
        val extra = actual.keys - allowedKeys
        if (missing.isNotEmpty()) diffs += "$eventName: 缺少键 $missing"
        if (extra.isNotEmpty()) diffs += "$eventName: 多余键 $extra"
        if ((actual["event"] as? JsonPrimitive)?.content != eventName) {
            diffs += "$eventName.event: 判别键应为事件名，实际=${actual["event"]}"
        }
        for (key in nullableAdditions) {
            if (key in actual && actual[key] != JsonNull) {
                diffs += "$eventName.$key: 本地会话应为 null，实际=${actual[key]}"
            }
        }
        for (key in expected.keys intersect actual.keys) {
            if (key in DYNAMIC_KEYS) continue
            if (expected.getValue(key) != actual.getValue(key)) {
                diffs += "$eventName.$key: 值不同 基线=${expected.getValue(key)} 实际=${actual.getValue(key)}"
            }
        }
        return diffs
    }
}
