package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.container.BackendCapabilities
import com.aicode.feature.agent.domain.container.ExecutionBackend
import com.aicode.feature.agent.domain.container.ExecutionBackendRegistry
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.provider.AIProvider
import com.aicode.feature.agent.domain.provider.AIResponse
import com.aicode.feature.agent.domain.provider.AIStreamChunk
import com.aicode.feature.agent.domain.provider.ProviderInstanceFactory
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.tool.ToolParameter
import com.aicode.feature.agent.domain.tool.ToolRegistry
import com.aicode.feature.agent.domain.tool.ToolResult
import com.aicode.feature.plugin.data.PluginRecord
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginManifest
import com.aicode.feature.plugin.domain.PluginModelAccessDefinition
import com.aicode.feature.settings.data.remote.ModelMetadataService
import com.aicode.feature.settings.data.repository.DefaultModelSettingsRepository
import com.aicode.feature.settings.data.repository.ExecutionMode
import com.aicode.feature.settings.data.repository.ExecutionModeHolder
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import com.aicode.feature.agent.domain.provider.model.ProviderType
import com.aicode.feature.settings.domain.repository.AIProviderRepository
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.FileAccessProvider
import com.aicode.feature.workspace.domain.PathHomeResolver
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

internal object PluginModelServiceTestFixtures {

    const val WORKSPACE = "/root/workspace"

    val pluginId = "demo.team"

    val providerId = "provider-1"

    val modelId = "model-1"

    class CapturedRequest(
        val systemPrompt: String,
        val messages: List<AgentMessage>,
        val tools: List<AgentTool>
    )

    fun metadata(
        model: String = modelId,
        contextTokens: Int = 100_000,
        inputTokens: Int? = 90_000,
        outputTokens: Int? = 4_096
    ): ModelMetadata = ModelMetadata(
        id = model,
        displayName = model,
        contextTokens = contextTokens,
        inputTokens = inputTokens,
        outputTokens = outputTokens,
        supportsTools = true,
        supportsCustomTemperature = true,
        modelType = ModelMetadata.ModelType.CHAT,
        source = ModelMetadata.Source.MODELS_DEV
    )

    fun config(
        id: String = providerId,
        models: List<String> = listOf(modelId)
    ): AIProviderConfig = AIProviderConfig(
        id = id,
        name = "Provider",
        type = ProviderType.OPENAI,
        apiKey = "secret-key",
        baseUrl = "https://example.com/v1",
        defaultModel = modelId,
        models = models,
        selectedModel = modelId
    )

    fun installedPlugin(
        declared: Boolean = true,
        enabled: Boolean = true,
        version: String = "1.0.0",
        installRevision: String? = null,
        installedAt: Long = 1L,
        archiveSha256: String = ""
    ): InstalledPlugin = InstalledPlugin(
        record = PluginRecord(
            id = pluginId,
            version = version,
            enabled = enabled,
            installedAt = installedAt,
            origin = "local",
            archiveSha256 = archiveSha256,
            manifestSha256 = "",
            installRevision = installRevision
        ),
        status = com.aicode.feature.plugin.domain.PluginStatus.OK,
        manifest = mockk<PluginManifest>(),
        content = PluginContent(
            modelAccess = if (declared) PluginModelAccessDefinition(pluginId, "team chat") else null
        )
    )

    fun service(
        declared: Boolean = true,
        provider: AIProvider = mockk(relaxed = true),
        providerConfig: AIProviderConfig = config(),
        modelMetadata: ModelMetadata = metadata(),
        toolRegistry: ToolRegistry = ToolRegistry(),
        fileAccess: FileAccessProvider = mockk(relaxed = true),
        plugins: MutableStateFlow<List<InstalledPlugin>> = MutableStateFlow(listOf(installedPlugin(declared))),
        providerFactory: ProviderInstanceFactory? = null,
        modelMetadataService: ModelMetadataService? = null,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    ): PluginModelService {
        val pluginManager = mockk<PluginManager>(relaxed = true)
        every { pluginManager.plugins } returns plugins

        val repository = mockk<AIProviderRepository>(relaxed = true)
        coEvery { repository.getProviderById(any()) } returns providerConfig
        every { repository.getAllProviders() } returns flowOf(listOf(providerConfig))

        val metadataService = modelMetadataService ?: mockk<ModelMetadataService>(relaxed = true).also {
            coEvery { it.resolve(any(), any(), any()) } returns modelMetadata
            coEvery { it.resolveAll(any(), any(), any()) } answers {
                val ids = thirdArg<List<String>>()
                ids.associateWith { metadata(it) }
            }
        }

        val factory = providerFactory ?: mockk<ProviderInstanceFactory>(relaxed = true).also {
            coEvery { it.create(any(), any()) } returns provider
        }

        val defaultModel = mockk<DefaultModelSettingsRepository>(relaxed = true)
        coEvery { defaultModel.getDefaultProviderId() } returns providerId

        val homeResolver = mockk<PathHomeResolver>()
        every { homeResolver.home() } returns "/root"
        every { homeResolver.aicodeRoot() } returns "/root/.aicode"
        every { homeResolver.expandHome(any()) } answers { firstArg<String>() }

        val workspaceRepository = mockk<WorkspaceRepository>(relaxed = true)
        every { workspaceRepository.currentPath() } returns "$WORKSPACE"

        val executionModeHolder = mockk<ExecutionModeHolder>(relaxed = true)
        val localBackend = mockk<ExecutionBackend>(relaxed = true) {
            every { id } returns ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID
            every { capabilities } returns BackendCapabilities(isRemoteEnvironment = false)
            every { workspaceRootDisplay(any()) } returns "~/workspace"
        }
        every { executionModeHolder.currentMode() } returns ExecutionMode.LOCAL_PROOT
        every { executionModeHolder.currentBackend() } returns localBackend

        return PluginModelService(
            pluginManager = pluginManager,
            providerRepository = repository,
            providerFactory = factory,
            modelMetadataService = metadataService,
            defaultModelSettingsRepository = defaultModel,
            toolRegistry = toolRegistry,
            fileAccess = fileAccess,
            homeResolver = homeResolver,
            workspaceRepository = workspaceRepository,
            executionModeHolder = executionModeHolder,
            scope = scope
        )
    }

    suspend fun createHandle(service: PluginModelService): String {
        val created = service.create(pluginId, buildJsonObject {
            put("providerId", providerId)
            put("model", modelId)
            put("systemPrompt", "You are a team member")
        }).jsonObject
        return created.getValue("handle").jsonObject.getValue("id").jsonPrimitive.content
    }

    fun capturingProvider(
        response: AIResponse = AIResponse(content = "ok")
    ): Pair<AIProvider, CompletableDeferred<CapturedRequest>> {
        val provider = mockk<AIProvider>(relaxed = true)
        val captured = CompletableDeferred<CapturedRequest>()
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } answers {
            captured.complete(
                CapturedRequest(
                    systemPrompt = firstArg<String>(),
                    messages = secondArg<List<AgentMessage>>(),
                    tools = thirdArg<List<AgentTool>>()
                )
            )
            flowOf(AIStreamChunk.Final(response))
        }
        return provider to captured
    }

    suspend fun startCapturing(
        service: PluginModelService,
        handleId: String,
        messages: JsonArray,
        tools: JsonArray? = null,
        captured: CompletableDeferred<CapturedRequest>
    ): CapturedRequest {
        service.start(pluginId, buildJsonObject {
            put("handleId", handleId)
            put("messages", messages)
            tools?.let { put("tools", it) }
        }, "process")
        return withTimeout(5_000) { captured.await() }
    }

    suspend fun startError(
        service: PluginModelService,
        handleId: String,
        messages: JsonArray,
        tools: JsonArray? = null
    ): PluginHostException? = runCatching {
        service.start(pluginId, buildJsonObject {
            put("handleId", handleId)
            put("messages", messages)
            tools?.let { put("tools", it) }
        }, "process")
    }.exceptionOrNull() as? PluginHostException

    suspend fun assertStartCode(
        service: PluginModelService,
        handleId: String,
        messages: JsonArray,
        code: String,
        tools: JsonArray? = null
    ) {
        val error = startError(service, handleId, messages, tools)
        assertTrue("expected PluginHostException but was $error", error is PluginHostException)
        assertEquals(code, error?.code)
    }

    suspend fun readUntilDone(service: PluginModelService, streamId: String): JsonObject {
        var cursor = 0
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            val result = service.read(pluginId, buildJsonObject {
                put("streamId", streamId)
                put("cursor", cursor)
                put("waitMs", 500)
            }).jsonObject
            cursor = result.getValue("cursor").jsonPrimitive.int
            if (result.getValue("done").jsonPrimitive.boolean) return result
        }
        error("stream did not finish in time")
    }

    suspend fun startStream(
        service: PluginModelService,
        handleId: String,
        messages: JsonArray = JsonArray(listOf(userMessage("hi")))
    ): String = service.start(pluginId, buildJsonObject {
        put("handleId", handleId)
        put("messages", messages)
    }, "process").jsonObject.getValue("streamId").jsonPrimitive.content

    suspend fun readBatch(
        service: PluginModelService,
        streamId: String,
        cursor: Int,
        maxEvents: Int = 500
    ): JsonObject = service.read(pluginId, buildJsonObject {
        put("streamId", streamId)
        put("cursor", cursor)
        put("maxEvents", maxEvents)
        put("waitMs", 0)
    }).jsonObject

    fun assertPendingBatch(result: JsonObject) {
        assertFalse(result.getValue("done").jsonPrimitive.boolean)
        assertFalse(result.containsKey("status"))
        assertFalse(result.containsKey("final"))
        assertFalse(result.containsKey("error"))
    }

    fun userMessage(content: String = "hi", images: JsonArray? = null): JsonObject =
        buildJsonObject {
            put("role", "user")
            put("content", content)
            images?.let { put("images", it) }
        }

    fun assistantMessage(
        content: String = "",
        toolCalls: JsonArray? = null,
        reasoning: String? = null,
        providerState: JsonObject? = null
    ): JsonObject = buildJsonObject {
        put("role", "assistant")
        put("content", content)
        toolCalls?.let { put("toolCalls", it) }
        reasoning?.let { put("reasoning", it) }
        providerState?.let { put("providerState", it) }
    }

    fun toolMessage(
        toolCallId: String,
        name: String,
        content: String,
        images: JsonArray? = null
    ): JsonObject = buildJsonObject {
        put("role", "tool")
        put("toolCallId", toolCallId)
        put("name", name)
        put("content", content)
        images?.let { put("images", it) }
    }

    fun toolCallJson(
        id: String,
        name: String,
        arguments: JsonObject = JsonObject(emptyMap())
    ): JsonObject = buildJsonObject {
        put("id", id)
        put("name", name)
        put("arguments", arguments)
    }

    fun imageJson(
        mimeType: String = "image/png",
        path: String? = null,
        base64: String? = null
    ): JsonObject = buildJsonObject {
        put("mimeType", mimeType)
        path?.let { put("path", it) }
        base64?.let { put("base64", it) }
    }

    fun appTool(name: String): JsonObject = buildJsonObject {
        put("type", "app")
        put("name", name)
    }

    fun customTool(
        name: String,
        description: String? = null,
        inputSchema: JsonElement? = null
    ): JsonObject = buildJsonObject {
        put("type", "custom")
        put("name", name)
        description?.let { put("description", it) }
        inputSchema?.let { put("inputSchema", it) }
    }

    fun fakeTool(toolName: String, toolDescription: String = "fake tool"): AgentTool =
        object : AgentTool() {
            override val name = toolName
            override val description = toolDescription
            override val parameters: Map<String, ToolParameter> = emptyMap()
            override suspend fun execute(args: Map<String, JsonElement>): ToolResult =
                ToolResult.Success(JsonPrimitive("ok"))
        }

    fun stubFile(fileAccess: FileAccessProvider, path: String, bytes: ByteArray) {
        every { fileAccess.exists(path) } returns true
        every { fileAccess.isDirectory(path) } returns false
        every { fileAccess.fileSize(path) } returns bytes.size.toLong()
        every { fileAccess.readBytes(path) } returns bytes
    }
}
