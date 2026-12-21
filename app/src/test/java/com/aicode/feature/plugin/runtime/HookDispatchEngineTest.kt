package com.aicode.feature.plugin.runtime

import com.aicode.feature.plugin.data.PluginRecord
import com.aicode.feature.plugin.domain.HookEventSpec
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.plugin.domain.PluginHook
import com.aicode.feature.plugin.domain.PluginHookModes
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginManifest
import com.aicode.feature.plugin.domain.PluginRuntime
import com.aicode.feature.plugin.domain.PluginStatus
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 派发引擎的熔断、并发额度排队与 hook 索引缓存；运行时用 [HookRuntimeInvoker] 假实现替代，时间用虚拟时钟驱动。 */
@OptIn(ExperimentalCoroutinesApi::class)
class HookDispatchEngineTest {

    private val pluginId = "demo.engine"

    private val runtimeRef = PluginRuntime(
        pluginId = pluginId,
        type = "javascript",
        installDir = File("/tmp/$pluginId"),
        entryFile = File("/tmp/$pluginId/main.js"),
        command = listOf("node", "main.js")
    )

    private val record = PluginRecord(
        id = pluginId,
        version = "1.0.0",
        enabled = true,
        installedAt = 1L,
        origin = "local",
        archiveSha256 = "archive",
        manifestSha256 = "manifest"
    )

    private val manager = mockk<PluginManager>()

    private val payload = buildJsonObject { put("event", HookEventSpec.APP_STARTED.event) }

    private fun hook(localId: String, mode: String = PluginHookModes.OBSERVE) = PluginHook(
        pluginId = pluginId,
        localId = localId,
        event = HookEventSpec.APP_STARTED.event,
        handler = "hooks.$localId",
        runtime = runtimeRef,
        mode = mode
    )

    private fun plugin(content: PluginContent) = InstalledPlugin(
        record = record,
        status = PluginStatus.OK,
        manifest = mockk<PluginManifest>(relaxed = true),
        content = content
    )

    private fun stubPlugins(plugins: MutableStateFlow<List<InstalledPlugin>>) {
        every { manager.ensureLoaded() } just Runs
        every { manager.plugins } returns plugins
    }

    @Test
    fun threeFailuresOpenCircuitAndProbeRecoversAfterCoolDown() = runTest {
        var now = 0L
        val calls = AtomicInteger()
        val invoker = object : HookRuntimeInvoker {
            override suspend fun invoke(
                pluginId: String,
                version: String,
                runtime: PluginRuntime,
                handler: String,
                args: JsonObject,
                method: String,
                timeoutMs: Long
            ): JsonElement {
                if (calls.incrementAndGet() <= 3) throw PluginProcessException("PLUGIN_TIMEOUT", "timeout")
                return JsonNull
            }
        }
        val flaky = hook("flaky")
        stubPlugins(MutableStateFlow(listOf(plugin(PluginContent(runtime = runtimeRef, hooks = listOf(flaky))))))
        val engine = HookDispatchEngine(manager, invoker) { now }

        repeat(3) { index ->
            val error = runCatching { engine.performHookCall(flaky, "1.0.0", payload, timeoutMs = 30_000L) }.exceptionOrNull()
            assertTrue("第 ${index + 1} 次失败应向上抛出，实际: $error", error is PluginProcessException)
        }
        assertEquals(3, calls.get())

        now = 59_999L
        assertNull("熔断打开期间应直接跳过", engine.performHookCall(flaky, "1.0.0", payload, timeoutMs = 30_000L))
        assertEquals("熔断打开期间不应再调用运行时", 3, calls.get())

        now = 60_001L
        assertEquals(JsonNull, engine.performHookCall(flaky, "1.0.0", payload, timeoutMs = 30_000L))
        assertEquals("冷却结束后放行一次探测", 4, calls.get())
        assertEquals(JsonNull, engine.performHookCall(flaky, "1.0.0", payload, timeoutMs = 30_000L))
        assertEquals("探测成功后恢复正常调用", 5, calls.get())
    }

    @Test
    fun observeHookGivesUpFullSlotAfterOneSecondWhileTransformWaitsForItsBudget() = runTest {
        val gate = CompletableDeferred<Unit>()
        val entered = AtomicInteger()
        val invoker = object : HookRuntimeInvoker {
            override suspend fun invoke(
                pluginId: String,
                version: String,
                runtime: PluginRuntime,
                handler: String,
                args: JsonObject,
                method: String,
                timeoutMs: Long
            ): JsonElement {
                entered.incrementAndGet()
                gate.await()
                return JsonNull
            }
        }
        val engine = HookDispatchEngine(manager, invoker)

        val blockers = (1..8).map { hook("block-$it") }
        val held = blockers.map { blocker -> async { engine.performHookCall(blocker, "1.0.0", payload, timeoutMs = 60_000L) } }
        runCurrent()
        assertEquals("8 个并发额度应全部被占住", 8, entered.get())

        val observeStartedAt = testScheduler.currentTime
        assertNull(engine.performHookCall(hook("observe-ninth"), "1.0.0", payload, timeoutMs = 30_000L))
        assertEquals("observe 额度满时只等 1 秒，不等 30 秒", 1_000L, testScheduler.currentTime - observeStartedAt)
        assertEquals("排队的 hook 不应到达运行时", 8, entered.get())

        val transformStartedAt = testScheduler.currentTime
        assertNull(engine.performHookCall(hook("transform-ninth", PluginHookModes.TRANSFORM), "1.0.0", payload, timeoutMs = 5_000L))
        assertEquals("transform 按自己的预算排队", 5_000L, testScheduler.currentTime - transformStartedAt)
        assertEquals(8, entered.get())

        gate.complete(Unit)
        held.awaitAll()
        assertEquals(8, entered.get())
    }

    @Test
    fun hooksForRescansOnlyWhenPluginListInstanceChanges() = runTest {
        val declared = hook("declared")
        val content = mockk<PluginContent>()
        every { content.hooks } returns listOf(declared)
        val plugins = MutableStateFlow(listOf(plugin(content)))
        stubPlugins(plugins)
        val engine = HookDispatchEngine(manager, mockk<HookRuntimeInvoker>())

        val spec = HookEventSpec.APP_STARTED
        assertEquals(listOf("1.0.0" to declared), engine.hooksFor(spec))
        assertEquals(listOf("1.0.0" to declared), engine.hooksFor(spec))
        assertTrue(engine.hasHooks(spec))
        assertFalse(engine.hasHooks(HookEventSpec.WORKSPACE_CHANGED))
        assertTrue(engine.isActiveHook(declared, spec))
        assertFalse("模式不匹配的规格不应视为生效", engine.isActiveHook(declared, HookEventSpec.AGENT_TOOL_BEFORE))
        verify(exactly = 1) { content.hooks }

        plugins.value = listOf(plugin(content))
        assertEquals(listOf("1.0.0" to declared), engine.hooksFor(spec))
        verify(exactly = 2) { content.hooks }
    }
}
