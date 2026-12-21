package com.aicode.feature.plugin.runtime

import com.aicode.feature.plugin.data.PluginChatDisplayPermissionRepository
import com.aicode.feature.plugin.data.PluginRecord
import com.aicode.feature.plugin.domain.HookEventSpec
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.plugin.domain.PluginHook
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginManifest
import com.aicode.feature.plugin.domain.PluginRuntime
import com.aicode.feature.plugin.domain.PluginStatus
import com.aicode.feature.plugin.overlay.AppForegroundMonitor
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonNull

abstract class PluginHookDispatcherTestBase {

    protected val PLUGIN_ID = "demo.hooks"

    protected val SECOND_PLUGIN_ID = "other.plugins"

    protected val manager = mockk<PluginManager>()

    protected val runtime = mockk<PluginRuntimeManager>()

    protected val foreground = mockk<AppForegroundMonitor>(relaxed = true)

    protected val chatDisplayPermissions = mockk<PluginChatDisplayPermissionRepository>(relaxed = true)

    protected val externalSessionStore = ExternalSessionStore()

    protected val dispatcher = PluginHookDispatcher(
        pluginManager = manager,
        runtime = runtime,
        appForegroundMonitor = foreground,
        chatDisplayPermissions = chatDisplayPermissions,
        externalSessionStore = externalSessionStore
    )

    protected val record = PluginRecord(
        id = PLUGIN_ID,
        version = "1.0.0",
        enabled = true,
        installedAt = 1_000L,
        origin = "local",
        archiveSha256 = "archive-sha256",
        manifestSha256 = "manifest-sha256"
    )

    protected val runtimeRef = PluginRuntime(
        pluginId = PLUGIN_ID,
        type = "javascript",
        installDir = File("/tmp/$PLUGIN_ID"),
        entryFile = File("/tmp/$PLUGIN_ID/main.js"),
        command = listOf("node", "main.js")
    )

    protected val hooks = listOf(
        hook("on-installed", HookEventSpec.PLUGIN_INSTALLED),
        hook("on-uninstalled", HookEventSpec.PLUGIN_UNINSTALLED),
        hook("on-enabled", HookEventSpec.PLUGIN_ENABLED),
        hook("on-disabled", HookEventSpec.PLUGIN_DISABLED)
    )

    /** 声明 [spec] 事件的 hook；模式默认 observe，可写事件的测试再按需 copy 成 transform / review。 */
    protected fun hook(localId: String, spec: HookEventSpec) = PluginHook(
        pluginId = PLUGIN_ID,
        localId = localId,
        event = spec.event,
        handler = "hooks.$localId",
        runtime = runtimeRef
    )

    protected fun plugin(
        record: PluginRecord = this.record,
        hooks: List<PluginHook> = this.hooks
    ) = InstalledPlugin(
        record = record,
        status = PluginStatus.OK,
        manifest = mockk<PluginManifest>(relaxed = true),
        content = PluginContent(runtime = runtimeRef, hooks = hooks)
    )

    protected fun stubPlugin(plugins: List<InstalledPlugin>, activeHooks: List<PluginHook>) {
        every { manager.ensureLoaded() } just Runs
        every { manager.plugins } returns MutableStateFlow(plugins)
        every { manager.activeHooks() } returns activeHooks
        coEvery { runtime.invoke(any(), any(), any(), any(), any(), any(), any()) } returns JsonNull
    }
}
