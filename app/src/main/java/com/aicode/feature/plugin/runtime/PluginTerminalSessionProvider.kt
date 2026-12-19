package com.aicode.feature.plugin.runtime

import com.aicode.feature.execution.domain.TabFinishedEvent
import com.aicode.feature.execution.domain.TabInfo
import com.aicode.feature.execution.domain.TerminalSessionProvider
import com.aicode.feature.execution.domain.TerminalTabStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 基于插件 `terminal` handler 的 [TerminalSessionProvider] 实现。
 */
internal class PluginTerminalSessionProvider(
    private val support: PluginBackendSupport
) : TerminalSessionProvider {

    private val _tabFinishedEvents = MutableSharedFlow<TabFinishedEvent>(extraBufferCapacity = 16)
    override val tabFinishedEvents: SharedFlow<TabFinishedEvent> = _tabFinishedEvents.asSharedFlow()

    private fun terminalHandler(): String =
        support.definition.handlers.terminal
            ?: throw IllegalStateException("执行后端缺少 terminal handler: ${support.id}")

    override suspend fun startBackgroundCommand(
        command: String,
        title: String?,
        notify: Boolean,
        sourceSessionId: String?
    ): String {
        val meta = support.callJson(
            handler = terminalHandler(),
            args = buildJsonObject {
                put("backendId", support.id)
                put("op", "start")
                put("command", command)
                if (title != null) put("title", title)
                put("notify", notify)
                if (sourceSessionId != null) put("sourceSessionId", sourceSessionId)
            }
        )
        return meta["tabId"]?.stringVal()?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("插件 terminal.start 未返回有效的 tabId")
    }

    override suspend fun startPluginCommand(
        command: String,
        title: String?,
        pluginId: String
    ): String {
        val meta = support.callJson(
            handler = terminalHandler(),
            args = buildJsonObject {
                put("backendId", support.id)
                put("op", "start")
                put("command", command)
                if (title != null) put("title", title)
                put("ownerPluginId", pluginId)
            }
        )
        return meta["tabId"]?.stringVal()?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("插件 terminal.start 未返回有效的 tabId")
    }

    override fun tabStatus(id: String): TerminalTabStatus? = runBlocking(Dispatchers.IO) {
        runCatching {
            val meta = support.callJson(
                handler = terminalHandler(),
                args = buildJsonObject {
                    put("backendId", support.id)
                    put("op", "status")
                    put("tabId", id)
                }
            )
            if (meta["exists"]?.booleanVal() == false) return@runCatching null
            val running = meta["running"]?.booleanVal() ?: return@runCatching null
            val exitCode = meta["exitCode"]?.intVal()
            TerminalTabStatus(running = running, exitCode = exitCode)
        }.getOrNull()
    }

    override fun sendInput(id: String, input: String, appendNewline: Boolean): Boolean =
        runBlocking(Dispatchers.IO) {
            runCatching {
                val meta = support.callJson(
                    handler = terminalHandler(),
                    args = buildJsonObject {
                        put("backendId", support.id)
                        put("op", "send")
                        put("tabId", id)
                        put("input", input)
                        put("appendNewline", appendNewline)
                    }
                )
                meta["ok"]?.booleanVal() ?: true
            }.getOrDefault(false)
        }

    override fun writeToTab(id: String, text: String): Boolean =
        runBlocking(Dispatchers.IO) {
            runCatching {
                val meta = support.callJson(
                    handler = terminalHandler(),
                    args = buildJsonObject {
                        put("backendId", support.id)
                        put("op", "write")
                        put("tabId", id)
                        put("text", text)
                    }
                )
                meta["ok"]?.booleanVal() ?: true
            }.getOrDefault(false)
        }

    override fun writeBytesToTab(id: String, vararg bytes: Int): Boolean =
        runBlocking(Dispatchers.IO) {
            runCatching {
                val raw = ByteArray(bytes.size) { bytes[it].toByte() }
                val meta = support.callJson(
                    handler = terminalHandler(),
                    args = buildJsonObject {
                        put("backendId", support.id)
                        put("op", "writeBytes")
                        put("tabId", id)
                    },
                    payload = raw
                )
                meta["ok"]?.booleanVal() ?: true
            }.getOrDefault(false)
        }

    override fun getTabOutput(id: String): String? = runBlocking(Dispatchers.IO) {
        runCatching {
            val result = support.callBinary(
                handler = terminalHandler(),
                args = buildJsonObject {
                    put("backendId", support.id)
                    put("op", "read")
                    put("tabId", id)
                }
            )
            val meta = support.unwrapMeta(result)
            if (meta["exists"]?.booleanVal() == false) return@runCatching null
            if (result.payload.isNotEmpty()) {
                result.payload.toString(Charsets.UTF_8)
            } else {
                meta["output"]?.stringVal()
            }
        }.getOrNull()
    }

    override fun tabOutput(id: String): Flow<ByteArray>? {
        if (tabStatus(id) == null) return null
        val handler = terminalHandler()
        return flow {
            try {
                support.runtimeManager.openBinaryStream(
                    pluginId = support.definition.pluginId,
                    version = support.definition.pluginVersion,
                    runtime = support.definition.runtime,
                    handler = handler,
                    args = buildJsonObject {
                        put("backendId", support.id)
                        put("op", "stream")
                        put("tabId", id)
                    },
                    method = BACKEND_INVOKE_METHOD
                ).collect { chunk ->
                    if (chunk.payload.isNotEmpty()) {
                        emit(chunk.payload)
                    } else {
                        chunk.meta["text"]?.stringVal()?.takeIf { it.isNotEmpty() }?.let {
                            emit(it.toByteArray(Charsets.UTF_8))
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PluginProcessException) {
                if (e.code in BINARY_FALLBACK_CODES) {
                    getTabOutput(id)?.takeIf { it.isNotEmpty() }?.let {
                        emit(it.toByteArray(Charsets.UTF_8))
                    }
                } else {
                    throw e
                }
            }
        }
    }

    override fun listTabs(): List<TabInfo> = runBlocking(Dispatchers.IO) {
        runCatching {
            val meta = support.callJson(
                handler = terminalHandler(),
                args = buildJsonObject {
                    put("backendId", support.id)
                    put("op", "list")
                }
            )
            val arr = meta["tabs"] as? JsonArray ?: return@runCatching emptyList()
            arr.mapNotNull { el ->
                val item = el as? JsonObject ?: return@mapNotNull null
                val ownerPluginId = item["ownerPluginId"]?.stringVal()
                if (ownerPluginId != null) return@mapNotNull null
                val tabId = item["id"]?.stringVal() ?: return@mapNotNull null
                TabInfo(
                    id = tabId,
                    title = item["title"]?.stringVal() ?: tabId,
                    isBackground = item["isBackground"]?.booleanVal() ?: true,
                    running = item["running"]?.booleanVal() ?: false,
                    command = item["command"]?.stringVal(),
                    ownerPluginId = null
                )
            }
        }.getOrDefault(emptyList())
    }

    override fun closeTab(id: String): Boolean = runBlocking(Dispatchers.IO) {
        runCatching {
            val meta = support.callJson(
                handler = terminalHandler(),
                args = buildJsonObject {
                    put("backendId", support.id)
                    put("op", "close")
                    put("tabId", id)
                }
            )
            meta["ok"]?.booleanVal() ?: true
        }.getOrDefault(false)
    }
}
