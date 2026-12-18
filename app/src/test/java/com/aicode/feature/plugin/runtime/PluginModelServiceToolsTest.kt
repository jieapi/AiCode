package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.tool.ToolRegistry
import com.aicode.feature.plugin.domain.PluginHostException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.pluginId
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.service
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.createHandle
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.capturingProvider
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.startCapturing
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.assertStartCode
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.userMessage
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.assistantMessage
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.toolMessage
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.toolCallJson
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.imageJson
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.appTool
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.customTool
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.fakeTool

@OptIn(ExperimentalCoroutinesApi::class)
class PluginModelServiceToolsTest {

    @Test
    fun appToolFromRegistryIsPassedToProvider() = runBlocking {
        val registry = ToolRegistry()
        val tool = fakeTool("readFile")
        registry.register("readFile", tool)
        val (provider, captured) = capturingProvider()
        val service = service(provider = provider, toolRegistry = registry)
        val handleId = createHandle(service)

        val request = startCapturing(
            service = service,
            handleId = handleId,
            messages = JsonArray(listOf(userMessage())),
            tools = JsonArray(listOf(appTool("readFile"))),
            captured = captured
        )

        assertEquals(listOf("readFile"), request.tools.map { it.name })
        assertEquals("fake tool", request.tools.single().description)
    }

    @Test
    fun pluginNamespacedAppToolIsRejected() = runBlocking {
        val registry = ToolRegistry()
        registry.register("plugin__demo__echo", fakeTool("plugin__demo__echo"))
        val service = service(toolRegistry = registry)
        val handleId = createHandle(service)

        assertStartCode(
            service = service,
            handleId = handleId,
            messages = JsonArray(listOf(userMessage())),
            code = "TOOL_NOT_ALLOWED",
            tools = JsonArray(listOf(appTool("plugin__demo__echo")))
        )
    }

    @Test
    fun unknownAppToolIsRejected() = runBlocking {
        val service = service()
        val handleId = createHandle(service)

        assertStartCode(
            service = service,
            handleId = handleId,
            messages = JsonArray(listOf(userMessage())),
            code = "TOOL_NOT_FOUND",
            tools = JsonArray(listOf(appTool("missingTool")))
        )
    }

    @Test
    fun customToolSchemaIsPassedToProvider() = runBlocking {
        val schema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("query", buildJsonObject {
                    put("type", "string")
                    put("description", "搜索词")
                })
            })
            put("required", JsonArray(listOf(JsonPrimitive("query"))))
        }
        val (provider, captured) = capturingProvider()
        val service = service(provider = provider)
        val handleId = createHandle(service)

        val request = startCapturing(
            service = service,
            handleId = handleId,
            messages = JsonArray(listOf(userMessage())),
            tools = JsonArray(listOf(customTool("lookup_docs", "查询文档", schema))),
            captured = captured
        )

        val tool = request.tools.single()
        assertEquals("lookup_docs", tool.name)
        assertEquals("查询文档", tool.description)
        assertEquals(
            mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "query" to mapOf("type" to "string", "description" to "搜索词")
                ),
                "required" to listOf("query")
            ),
            tool.toJsonSchema()
        )
        val error = runCatching { tool.execute(emptyMap()) }.exceptionOrNull()
        assertTrue(error is UnsupportedOperationException)
    }

    @Test
    fun customToolValidationRejectsBadDefinitions() = runBlocking {
        val service = service()
        val handleId = createHandle(service)
        val messages = JsonArray(listOf(userMessage()))

        assertStartCode(service, handleId, messages, "PARAM_INVALID", JsonArray(listOf(
            customTool("bad name")
        )))
        assertStartCode(service, handleId, messages, "PARAM_INVALID", JsonArray(listOf(
            customTool("same"),
            customTool("same")
        )))
        assertStartCode(service, handleId, messages, "PARAM_INVALID", JsonArray(listOf(
            customTool("long_description", "x".repeat(601))
        )))
        assertStartCode(service, handleId, messages, "PARAM_INVALID", JsonArray(listOf(
            customTool("bad_schema", inputSchema = JsonPrimitive("not an object"))
        )))
        assertStartCode(service, handleId, messages, "PARAM_INVALID", JsonArray(listOf(
            customTool(
                "oversized_schema",
                inputSchema = buildJsonObject { put("description", "x".repeat(65 * 1024)) }
            )
        )))
        assertStartCode(service, handleId, messages, "PARAM_INVALID", JsonArray(
            (1..5).map { index ->
                customTool(
                    "schema_$index",
                    inputSchema = buildJsonObject { put("description", "x".repeat(60 * 1024)) }
                )
            }
        ))
        assertStartCode(service, handleId, messages, "PARAM_INVALID", JsonArray(
            (1..65).map { index -> customTool("tool_$index") }
        ))
        assertStartCode(service, handleId, messages, "PARAM_INVALID", JsonArray(listOf(
            buildJsonObject {
                put("type", "unknown")
                put("name", "whatever")
            }
        )))
    }

    @Test
    fun toolsMustBeAnArray() = runBlocking {
        val service = service()
        val handleId = createHandle(service)

        val error = runCatching {
            service.start(pluginId, buildJsonObject {
                put("handleId", handleId)
                put("messages", JsonArray(listOf(userMessage())))
                put("tools", "not-an-array")
            }, "process")
        }.exceptionOrNull()

        assertTrue(error is PluginHostException)
        assertEquals("PARAM_INVALID", (error as PluginHostException).code)
    }

    @Test
    fun toolCallsAndToolMessagesAreMapped() = runBlocking {
        val (provider, captured) = capturingProvider()
        val service = service(provider = provider)
        val handleId = createHandle(service)
        val thinkingBlocks = """[{"type":"thinking","thinking":"plan"}]"""

        val request = startCapturing(
            service = service,
            handleId = handleId,
            messages = JsonArray(listOf(
                userMessage("查一下"),
                assistantMessage(
                    content = "",
                    toolCalls = JsonArray(listOf(
                        toolCallJson(
                            id = "call_1",
                            name = "lookup",
                            arguments = buildJsonObject { put("query", "kotlin") }
                        )
                    )),
                    reasoning = "先查文档",
                    providerState = buildJsonObject {
                        put("signature", "sig-1")
                        put("thinkingBlocksJson", thinkingBlocks)
                    }
                ),
                toolMessage(
                    toolCallId = "call_1",
                    name = "lookup",
                    content = "结果正文",
                    images = JsonArray(listOf(
                        imageJson(mimeType = "image/webp", base64 = "AQID")
                    ))
                )
            )),
            captured = captured
        )

        val assistant = request.messages[1] as AgentMessage.AssistantMessage
        assertEquals("call_1", assistant.toolCalls.single().id)
        assertEquals("lookup", assistant.toolCalls.single().name)
        assertEquals("kotlin", assistant.toolCalls.single().arguments.getValue("query").jsonPrimitive.content)
        assertEquals("先查文档", assistant.reasoning)
        assertEquals("sig-1", assistant.signature)
        assertEquals(thinkingBlocks, assistant.thinkingBlocksJson)

        val toolResult = request.messages[2] as AgentMessage.ToolResultMessage
        assertEquals("call_1", toolResult.id)
        assertEquals("lookup", toolResult.toolName)
        assertEquals("结果正文", toolResult.result)
        assertEquals("image/webp", toolResult.images.single().mimeType)
        assertEquals("AQID", toolResult.images.single().base64Data)
    }

    @Test
    fun orphanToolMessageIsRejected() = runBlocking {
        val service = service()
        val handleId = createHandle(service)

        assertStartCode(
            service = service,
            handleId = handleId,
            messages = JsonArray(listOf(
                userMessage("hi"),
                toolMessage("call_missing", "lookup", "结果")
            )),
            code = "PARAM_INVALID"
        )
    }

    @Test
    fun toolCallsValidationRejectsBadEntries() = runBlocking {
        val service = service()
        val handleId = createHandle(service)

        val tooMany = JsonArray((1..33).map { index -> toolCallJson("call_$index", "lookup") })
        assertStartCode(service, handleId, JsonArray(listOf(
            assistantMessage(content = "ok", toolCalls = tooMany)
        )), "PARAM_INVALID")

        assertStartCode(service, handleId, JsonArray(listOf(
            assistantMessage(
                content = "ok",
                toolCalls = JsonArray(listOf(toolCallJson("", "lookup")))
            )
        )), "PARAM_INVALID")

        assertStartCode(service, handleId, JsonArray(listOf(
            assistantMessage(
                content = "ok",
                toolCalls = JsonArray(listOf(toolCallJson("call_1", "")))
            )
        )), "PARAM_INVALID")

        assertStartCode(service, handleId, JsonArray(listOf(
            assistantMessage(
                content = "ok",
                toolCalls = JsonArray(listOf(
                    buildJsonObject {
                        put("id", "call_1")
                        put("name", "lookup")
                        put("arguments", "not-an-object")
                    }
                ))
            )
        )), "PARAM_INVALID")

        val bigArguments = buildJsonObject { put("payload", "x".repeat(40 * 1024)) }
        assertStartCode(service, handleId, JsonArray(listOf(
            assistantMessage(
                content = "ok",
                toolCalls = JsonArray(listOf(
                    toolCallJson("call_1", "lookup", bigArguments),
                    toolCallJson("call_2", "lookup", bigArguments)
                ))
            )
        )), "PARAM_INVALID")
    }
}
