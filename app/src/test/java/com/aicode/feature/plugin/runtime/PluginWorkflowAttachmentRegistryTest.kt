package com.aicode.feature.plugin.runtime

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.agent.domain.session.external.ExternalSessionSummary
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric 配置与其余测试保持一致（SDK 28 + 普通 Application）：不指定时 Robolectric 会读取合并清单，
 * 每个测试方法都拉起完整的 [com.aicode.AIEditorApp]（Hilt 依赖图、DataStore、后台协程），
 * 既拖慢测试，也会把单测 JVM 的堆顶满，让后续测试在 512 MB 默认堆上 OOM。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class PluginWorkflowAttachmentRegistryTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun registry(
        vararg pluginIds: String,
        store: ExternalSessionStore = ExternalSessionStore()
    ): PluginWorkflowAttachmentRegistry {
        val pluginMocks = pluginIds.map { id ->
            mockk<InstalledPlugin> {
                every { this@mockk.id } returns id
                every { isActive } returns true
            }
        }
        val manager = mockk<PluginManager> {
            every { this@mockk.plugins } returns MutableStateFlow(pluginMocks)
        }
        return PluginWorkflowAttachmentRegistry(context, manager, store)
    }

    private fun material(name: String, bytes: ByteArray): PluginWorkflowAttachmentRegistry.Material {
        val file = File(context.cacheDir, "test-$name")
        file.writeBytes(bytes)
        return PluginWorkflowAttachmentRegistry.Material(
            fileName = name,
            mimeType = "text/plain",
            localPath = file.absolutePath
        )
    }

    @Test
    fun openReadClose_bindsHandleToRunAndReportsEof() = runTest {
        val registry = registry("demo.codex")
        val descriptors = registry.openTurn(
            pluginId = "demo.codex",
            sessionKey = "room:s1",
            runId = "run-1",
            materials = listOf(material("note.txt", "0123456789".toByteArray()))
        )
        val descriptor = descriptors.single()
        assertEquals(10L, descriptor.size)

        val first = registry.read(
            "demo.codex",
            buildJsonObject {
                put("attachmentId", descriptor.id)
                put("turnId", "run-1")
                put("offset", 0)
                put("maxBytes", 4)
            }
        )
        assertEquals("MDEyMw==", first["data"]?.toString()?.trim('"'))
        assertEquals(false, first["eof"]?.toString()?.toBoolean())
        assertEquals(10L, first["size"]?.toString()?.toLong())

        val rest = registry.read(
            "demo.codex",
            buildJsonObject {
                put("attachmentId", descriptor.id)
                put("turnId", "run-1")
                put("offset", 4)
                put("maxBytes", PluginWorkflowAttachmentRegistry.MAX_CHUNK_BYTES)
            }
        )
        assertTrue(rest["eof"]?.toString()?.toBoolean() == true)

        registry.closeRun("demo.codex", "run-1")
        val expired = assertThrows(PluginHostException::class.java) {
            kotlinx.coroutines.runBlocking {
                registry.read(
                    "demo.codex",
                    buildJsonObject {
                        put("attachmentId", descriptor.id)
                        put("turnId", "run-1")
                    }
                )
            }
        }
        assertEquals("ATTACHMENT_EXPIRED", expired.code)
    }

    @Test
    fun otherPluginCannotReadHandle() = runTest {
        val registry = registry("demo.codex", "other.plugin")
        val descriptor = registry.openTurn(
            pluginId = "demo.codex",
            sessionKey = "room:s1",
            runId = "run-1",
            materials = listOf(material("note.txt", "abc".toByteArray()))
        ).single()

        val failure = assertThrows(PluginHostException::class.java) {
            kotlinx.coroutines.runBlocking {
                registry.read(
                    "other.plugin",
                    buildJsonObject {
                        put("attachmentId", descriptor.id)
                        put("turnId", "run-1")
                    }
                )
            }
        }
        assertEquals("ATTACHMENT_EXPIRED", failure.code)
        registry.closeRun("demo.codex", "run-1")
    }

    @Test
    fun revokePluginAndSessionInvalidateHandles() = runTest {
        val registry = registry("demo.one", "demo.two")
        val first = registry.openTurn(
            pluginId = "demo.one",
            sessionKey = "room:s1",
            runId = "run-1",
            materials = listOf(material("one.txt", "a".toByteArray()))
        ).single()
        val second = registry.openTurn(
            pluginId = "demo.two",
            sessionKey = "room:s2",
            runId = "run-2",
            materials = listOf(material("two.txt", "b".toByteArray()))
        ).single()

        registry.revokePlugin("demo.one")
        registry.revokeSession("room:s2")

        assertThrows(PluginHostException::class.java) {
            kotlinx.coroutines.runBlocking {
                registry.read("demo.one", buildJsonObject { put("attachmentId", first.id)
                    put("turnId", "run-1") })
            }
        }
        assertThrows(PluginHostException::class.java) {
            kotlinx.coroutines.runBlocking {
                registry.read("demo.two", buildJsonObject { put("attachmentId", second.id)
                    put("turnId", "run-2") })
            }
        }
    }

    @Test
    fun rejectsMissingLocalSourceAndTooManyFiles() = runTest {
        val registry = registry("demo.codex")
        val missing = PluginWorkflowAttachmentRegistry.Material(
            fileName = "missing.txt",
            mimeType = "text/plain",
            localPath = File(context.cacheDir, "does-not-exist").absolutePath
        )
        val failure = assertThrows(PluginHostException::class.java) {
            kotlinx.coroutines.runBlocking {
                registry.openTurn("demo.codex", "room:s1", "run-1", listOf(missing))
            }
        }
        assertEquals("ATTACHMENT_UNAVAILABLE", failure.code)

        val tooMany = (1..PluginWorkflowAttachmentRegistry.MAX_FILES + 1).map {
            material("many-$it.txt", byteArrayOf(it.toByte()))
        }
        val tooManyFailure = assertThrows(PluginHostException::class.java) {
            kotlinx.coroutines.runBlocking {
                registry.openTurn("demo.codex", "room:s1", "run-2", tooMany)
            }
        }
        assertEquals("ATTACHMENT_TOO_MANY", tooManyFailure.code)
    }

    @Test
    fun externalSessionRemovalInvalidatesHandleOnRead() = runTest {
        val store = ExternalSessionStore()
        val sourceKey = "demo.one:harness"
        store.upsert(
            pluginId = "demo.one",
            sourceId = "harness",
            sessions = listOf(
                ExternalSessionSummary(
                    id = ExternalSessionSummary.compositeId(sourceKey, "s1"),
                    sessionId = "s1",
                    sourceKey = sourceKey,
                    sourceTitle = "Harness",
                    pluginId = "demo.one",
                    pluginName = "Demo",
                    pluginVersion = "1.0.0",
                    title = "Session"
                )
            )
        )
        val registry = registry("demo.one", store = store)
        val descriptor = registry.openTurn(
            pluginId = "demo.one",
            sessionKey = "external:demo.one:${ExternalSessionSummary.compositeId(sourceKey, "s1")}",
            runId = "run-1",
            materials = listOf(material("note.txt", "abc".toByteArray()))
        ).single()

        store.remove("demo.one", "harness", listOf("s1"))
        val failure = assertThrows(PluginHostException::class.java) {
            kotlinx.coroutines.runBlocking {
                registry.read("demo.one", buildJsonObject { put("attachmentId", descriptor.id)
                put("turnId", "run-1") })
            }
        }
        assertEquals("ATTACHMENT_EXPIRED", failure.code)
    }
}
