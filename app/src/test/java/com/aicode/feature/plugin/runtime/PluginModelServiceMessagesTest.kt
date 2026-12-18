package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.provider.AIProvider
import com.aicode.feature.agent.domain.provider.AIResponse
import com.aicode.feature.agent.domain.provider.AIStreamChunk
import com.aicode.feature.agent.domain.tool.ToolCall
import com.aicode.feature.workspace.domain.FileAccessProvider
import io.mockk.every
import io.mockk.mockk
import java.util.Base64
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.WORKSPACE
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.metadata
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.service
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.createHandle
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.capturingProvider
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.startCapturing
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.assertStartCode
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.readUntilDone
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.startStream
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.userMessage
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.assistantMessage
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.imageJson
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.customTool
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.stubFile

@OptIn(ExperimentalCoroutinesApi::class)
class PluginModelServiceMessagesTest {

    @Test
    fun reasoningAndProviderStateLimitsAreEnforced() = runBlocking {
        val service = service()
        val handleId = createHandle(service)

        assertStartCode(service, handleId, JsonArray(listOf(
            assistantMessage(content = "ok", reasoning = "x".repeat(64 * 1024 + 1))
        )), "PARAM_INVALID")

        assertStartCode(service, handleId, JsonArray(listOf(
            assistantMessage(
                content = "ok",
                providerState = buildJsonObject {
                    put("signature", "s".repeat(200 * 1024))
                    put("thinkingBlocksJson", "t".repeat(60 * 1024))
                }
            )
        )), "PARAM_INVALID")
    }

    @Test
    fun messageTextLimitsAreEnforced() = runBlocking {
        val service = service()
        val handleId = createHandle(service)

        assertStartCode(service, handleId, JsonArray(listOf(
            userMessage("x".repeat(128 * 1024 + 1))
        )), "PARAM_INVALID")

        assertStartCode(service, handleId, JsonArray(
            (1..5).map { userMessage("x".repeat(110 * 1024)) }
        ), "PARAM_INVALID")
    }

    @Test
    fun imageFromPathIsLoadedWithPriority() = runBlocking {
        val fileAccess = mockk<FileAccessProvider>(relaxed = true)
        stubFile(fileAccess, "$WORKSPACE/pic.png", byteArrayOf(1, 2, 3))
        val (provider, captured) = capturingProvider()
        val service = service(provider = provider, fileAccess = fileAccess)
        val handleId = createHandle(service)

        val request = startCapturing(
            service = service,
            handleId = handleId,
            messages = JsonArray(listOf(
                userMessage(
                    content = "",
                    images = JsonArray(listOf(
                        imageJson(mimeType = "image/png", path = "pic.png", base64 = "AAAA")
                    ))
                )
            )),
            captured = captured
        )

        val image = (request.messages.single() as AgentMessage.UserMessage).images.single()
        assertEquals("image/png", image.mimeType)
        assertEquals("AQID", image.base64Data)
        assertEquals("pic.png", image.path)
    }

    @Test
    fun imageFromBase64IsAccepted() = runBlocking {
        val (provider, captured) = capturingProvider()
        val service = service(provider = provider)
        val handleId = createHandle(service)
        val encoded = Base64.getEncoder().encodeToString(byteArrayOf(9, 8, 7))

        val request = startCapturing(
            service = service,
            handleId = handleId,
            messages = JsonArray(listOf(
                userMessage(
                    content = "",
                    images = JsonArray(listOf(
                        imageJson(mimeType = "image/jpeg", base64 = encoded)
                    ))
                )
            )),
            captured = captured
        )

        val image = (request.messages.single() as AgentMessage.UserMessage).images.single()
        assertEquals("image/jpeg", image.mimeType)
        assertEquals(encoded, image.base64Data)
    }

    @Test
    fun unsupportedImageTypeIsRejected() = runBlocking {
        val service = service()
        val handleId = createHandle(service)

        assertStartCode(service, handleId, JsonArray(listOf(
            userMessage(
                content = "",
                images = JsonArray(listOf(imageJson(mimeType = "image/bmp", base64 = "AQID")))
            )
        )), "IMAGE_TYPE_UNSUPPORTED")
    }

    @Test
    fun imageLimitsAreEnforced() = runBlocking {
        val fileAccess = mockk<FileAccessProvider>(relaxed = true)
        every { fileAccess.exists("$WORKSPACE/huge.png") } returns true
        every { fileAccess.isDirectory("$WORKSPACE/huge.png") } returns false
        every { fileAccess.fileSize("$WORKSPACE/huge.png") } returns 8L * 1024 * 1024 + 1
        val bigImage = ByteArray(6 * 1024 * 1024)
        stubFile(fileAccess, "$WORKSPACE/big.png", bigImage)
        val service = service(fileAccess = fileAccess)
        val handleId = createHandle(service)
        val tiny = Base64.getEncoder().encodeToString(byteArrayOf(1))

        assertStartCode(service, handleId, JsonArray(listOf(
            userMessage(
                content = "",
                images = JsonArray((1..5).map { imageJson(base64 = tiny) })
            )
        )), "IMAGE_TOO_LARGE")

        assertStartCode(service, handleId, JsonArray(
            (1..3).map {
                userMessage(
                    content = "",
                    images = JsonArray((1..3).map { imageJson(base64 = tiny) })
                )
            }
        ), "IMAGE_TOO_LARGE")

        assertStartCode(service, handleId, JsonArray(listOf(
            userMessage(
                content = "",
                images = JsonArray(listOf(imageJson(path = "huge.png")))
            )
        )), "IMAGE_TOO_LARGE")

        val oversizedInline = Base64.getEncoder().encodeToString(ByteArray(1024 * 1024 + 1))
        assertStartCode(service, handleId, JsonArray(listOf(
            userMessage(
                content = "",
                images = JsonArray(listOf(imageJson(base64 = oversizedInline)))
            )
        )), "IMAGE_TOO_LARGE")

        assertStartCode(service, handleId, JsonArray(listOf(
            userMessage(
                content = "",
                images = JsonArray((1..3).map { imageJson(path = "big.png") })
            )
        )), "IMAGE_TOO_LARGE")
    }

    @Test
    fun inlineImageTotalIsCapped() = runBlocking {
        val service = service()
        val handleId = createHandle(service)
        val chunk = Base64.getEncoder().encodeToString(ByteArray(700 * 1024))

        assertStartCode(service, handleId, JsonArray(listOf(
            userMessage(
                content = "",
                images = JsonArray((1..3).map { imageJson(base64 = chunk) })
            )
        )), "IMAGE_TOO_LARGE")
    }

    @Test
    fun finalIncludesToolCallsProviderStateAndImages() = runBlocking {
        val provider = mockk<AIProvider>(relaxed = true)
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returns flowOf(
            AIStreamChunk.Final(
                AIResponse(
                    content = "done",
                    toolCalls = listOf(
                        ToolCall(
                            id = "call_1",
                            name = "lookup",
                            arguments = mapOf("query" to JsonPrimitive("kotlin"))
                        )
                    ),
                    signature = "sig-1",
                    thinkingBlocksJson = """[{"type":"thinking"}]""",
                    images = listOf(AgentImage(mimeType = "image/png", base64Data = "QUJD"))
                )
            )
        )
        val service = service(provider = provider)
        val handleId = createHandle(service)
        val streamId = startStream(service, handleId)

        val result = readUntilDone(service, streamId)
        assertEquals("success", result.getValue("status").jsonPrimitive.content)
        val final = result.getValue("final").jsonObject

        val call = final.getValue("toolCalls").jsonArray.single().jsonObject
        assertEquals("call_1", call.getValue("id").jsonPrimitive.content)
        assertEquals("lookup", call.getValue("name").jsonPrimitive.content)

        val providerState = final.getValue("providerState").jsonObject
        assertEquals("sig-1", providerState.getValue("signature").jsonPrimitive.content)
        assertEquals(
            """[{"type":"thinking"}]""",
            providerState.getValue("thinkingBlocksJson").jsonPrimitive.content
        )

        val image = final.getValue("images").jsonArray.single().jsonObject
        assertEquals("image/png", image.getValue("mimeType").jsonPrimitive.content)
        assertEquals("QUJD", image.getValue("base64").jsonPrimitive.content)
        assertEquals(1, final.getValue("imageCount").jsonPrimitive.int)
        assertFalse(final.containsKey("imagesTruncated"))
    }

    @Test
    fun finalDropsOversizedImages() = runBlocking {
        val provider = mockk<AIProvider>(relaxed = true)
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returns flowOf(
            AIStreamChunk.Final(
                AIResponse(
                    content = "done",
                    images = listOf(
                        AgentImage(mimeType = "image/png", base64Data = "QUJD"),
                        AgentImage(mimeType = "image/png", base64Data = "A".repeat(2 * 1024 * 1024 + 1))
                    )
                )
            )
        )
        val service = service(provider = provider)
        val handleId = createHandle(service)
        val streamId = startStream(service, handleId)

        val final = readUntilDone(service, streamId).getValue("final").jsonObject

        assertEquals(1, final.getValue("images").jsonArray.size)
        assertTrue(final.getValue("imagesTruncated").jsonPrimitive.boolean)
        assertEquals(2, final.getValue("imageCount").jsonPrimitive.int)
    }

    @Test
    fun toolsCountTowardContextEstimate() = runBlocking {
        val (provider, captured) = capturingProvider()
        val service = service(
            provider = provider,
            modelMetadata = metadata(contextTokens = 2_000, inputTokens = null, outputTokens = null)
        )
        val handleId = createHandle(service)
        val messages = JsonArray(listOf(userMessage("hi")))

        startCapturing(service, handleId, messages, captured = captured)

        assertStartCode(
            service = service,
            handleId = handleId,
            messages = messages,
            code = "CONTEXT_TOO_LARGE",
            tools = JsonArray(listOf(
                customTool(
                    "huge_schema",
                    inputSchema = buildJsonObject { put("description", "x".repeat(16 * 1024)) }
                )
            ))
        )
    }
}
