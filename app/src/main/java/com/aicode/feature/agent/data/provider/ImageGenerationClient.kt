package com.aicode.feature.agent.data.provider

import android.util.Base64
import com.aicode.core.util.AILogger
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.data.remote.gemini.GeminiApi
import com.aicode.feature.agent.data.remote.openai.ImageGenerationRequest as OpenAiImageRequest
import com.aicode.feature.agent.data.remote.openai.ImageGenerationResponse
import com.aicode.feature.agent.data.remote.openai.OpenAIApi
import com.aicode.feature.agent.domain.provider.GeneratedImage
import com.aicode.feature.agent.domain.provider.ImageGenerationPort
import com.aicode.feature.agent.domain.provider.ImageGenerationRequest
import com.aicode.feature.agent.domain.provider.ImageGenerationResult
import com.aicode.feature.agent.domain.provider.ImageGenerationUsage
import com.aicode.feature.agent.domain.provider.ProviderKeyRotator
import com.aicode.feature.agent.domain.provider.ProviderRequestConcurrencyLimiter
import com.aicode.feature.agent.domain.provider.enrichWithHttpErrorBody
import com.aicode.feature.agent.domain.provider.isKeySwitchFailure
import com.aicode.feature.agent.domain.provider.joinUrl
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ProviderKey
import com.aicode.feature.agent.domain.provider.model.ProviderType
import com.aicode.feature.agent.domain.provider.resolveCustomHeaders
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 生图端口的 data 实现：按 provider 类型分派到 OpenAI Images API 或 Gemini，内部处理
 * Key 轮换与失败上报、请求并发限流、HTTP 错误富化与响应解析，只把图片 base64 交给调用方落盘。
 */
@Singleton
class ImageGenerationClient @Inject constructor(
    private val openAIApi: OpenAIApi,
    private val geminiApi: GeminiApi,
    private val httpClient: OkHttpClient,
    private val keyRotator: ProviderKeyRotator,
    private val requestConcurrencyLimiter: ProviderRequestConcurrencyLimiter
) : ImageGenerationPort {

    override suspend fun generate(request: ImageGenerationRequest): ImageGenerationResult {
        val provider = request.provider
        val key = keyRotator.activeKey(provider, request.sessionId) ?: provider.effectiveApiKeys.first()
        // Gemini 官方图像模型走 Interactions 协议（v1beta/interactions），OpenAI 的
        // /v1/images/generations 端点打不通；设了 Gemini 生图模型时切独立通道，
        // OpenAI 特有的参数（size/quality/background 等）在 Gemini 分支里忽略。
        return if (provider.type == ProviderType.GEMINI) {
            generateViaGemini(provider, key, request)
        } else {
            generateViaOpenAi(provider, key, request)
        }
    }

    /** OpenAI Images 通道：单次请求返回全部图片（b64_json 或 url）。 */
    private suspend fun generateViaOpenAi(
        provider: AIProviderConfig,
        key: ProviderKey,
        request: ImageGenerationRequest
    ): ImageGenerationResult {
        val model = provider.effectiveModel
        val isGptImage = model.startsWith("gpt-image", ignoreCase = true)
        val isDalle3 = model.equals("dall-e-3", ignoreCase = true)
        FileLogger.i(TAG, "generateImage provider=${provider.id} model=$model prompt=${request.prompt} n=${request.n} size=${request.size}")

        // 地址跟随本次取用的 Key 条目：同一条 Key 配不同中转时也各走各的。
        val baseUrl = provider.effectiveBaseUrl(key)
        val url = if (provider.useFullUrl) baseUrl else joinUrl(baseUrl, "v1/images/generations")
        // 兼容性规则：
        // 1. 只有真正的官方 GPT Image 系列模型（如 gpt-image-1 / gpt-image-1.5）才支持 output_format，且其默认就返回 base64、不支持 response_format；
        // 2. 其它模型（DALL-E、各类聚合网关如 agnes/OneAPI/NewAPI/Flux/SD 等）必须传 response_format=b64_json 才会返回 base64，
        //    且绝对不能传 output_format（带上会直接被网关报 HTTP 400：output_format is not supported）。
        val body = OpenAiImageRequest(
            model = model,
            prompt = request.prompt,
            n = request.n,
            size = request.size,
            quality = request.quality,
            response_format = if (!isGptImage) "b64_json" else null,
            output_format = if (isGptImage) request.outputFormat else null,
            background = if (isGptImage) request.background else null,
            moderation = if (isGptImage) request.moderation else null,
            style = if (isDalle3) request.style else null
        )
        var seq = 0
        try {
            seq = AILogger.logRequest(request.sessionId, provider.id, model, "POST", url, body)
            val response = requestConcurrencyLimiter.withPermit(provider.id, provider.maxConcurrentRequests) {
                openAIApi.createImage(
                    url = url,
                    authorization = "Bearer ${key.value}",
                    extraHeaders = resolveCustomHeaders(provider.customHeaders, request.sessionId, key.value),
                    request = body
                )
            }
            AILogger.logResponse(request.sessionId, provider.id, response, seq)
            return collectOpenAiImages(response)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return failure(e, provider.id, key.id, request.sessionId, seq, "generateImage", "生图调用失败")
        }
    }

    /** 把每条结果解析为 base64：优先 b64_json，否则下载 url；单条失败计入 failedCount。 */
    private fun collectOpenAiImages(response: ImageGenerationResponse): ImageGenerationResult {
        val images = mutableListOf<GeneratedImage>()
        var failedCount = 0
        response.data.forEachIndexed { index, item ->
            try {
                val base64 = when {
                    !item.b64_json.isNullOrBlank() -> item.b64_json
                    !item.url.isNullOrBlank() -> Base64.encodeToString(downloadImageBytes(item.url), Base64.NO_WRAP)
                    else -> throw IOException("结果中缺少 base64 与 URL")
                }
                images += GeneratedImage(base64)
            } catch (e: Exception) {
                failedCount++
                FileLogger.w(TAG, "处理第 ${index + 1} 张生图结果失败", e)
            }
        }
        return ImageGenerationResult(
            images = images,
            failedCount = failedCount,
            usage = response.usage?.let {
                ImageGenerationUsage(it.input_tokens, it.output_tokens, it.total_tokens)
            }
        )
    }

    /**
     * Gemini 生图通道：跟随 provider 的 useResponseApi 设置。开启走 Interactions 非流式端点
     * （从 `steps` 时间线解析图片）；关闭（默认）走 generateContent（图像模型原生支持，从
     * candidates[].parts 的 inlineData 解析）。多张走多次调用；OpenAI 特有参数忽略。
     */
    private suspend fun generateViaGemini(
        provider: AIProviderConfig,
        key: ProviderKey,
        request: ImageGenerationRequest
    ): ImageGenerationResult {
        FileLogger.i(TAG, "generateImage(Gemini) provider=${provider.id} model=${provider.effectiveModel} prompt=${request.prompt} n=${request.n}")
        return if (provider.useResponseApi) {
            generateViaGeminiInteractions(provider, key, request)
        } else {
            generateViaGeminiGenerateContent(provider, key, request)
        }
    }

    /** Interactions 通道：非流式 createInteraction，从响应 steps 提取图片。 */
    private suspend fun generateViaGeminiInteractions(
        provider: AIProviderConfig,
        key: ProviderKey,
        request: ImageGenerationRequest
    ): ImageGenerationResult {
        val model = provider.effectiveModel
        val sessionId = request.sessionId
        val baseUrl = provider.effectiveBaseUrl(key)
        val url = if (provider.useFullUrl) baseUrl else joinUrl(baseUrl, "v1beta/interactions")
        val images = mutableListOf<GeneratedImage>()
        var failedCount = 0
        var lastSeq = 0
        try {
            for (index in 0 until request.n) {
                val body = mapOf("model" to model, "input" to request.prompt, "store" to false)
                lastSeq = AILogger.logRequest(sessionId, provider.id, model, "POST", url, body)
                val response = requestConcurrencyLimiter.withPermit(provider.id, provider.maxConcurrentRequests) {
                    geminiApi.createInteraction(
                        url = url,
                        apiKey = key.value,
                        extraHeaders = resolveCustomHeaders(provider.customHeaders, sessionId, key.value),
                        request = body
                    )
                }
                AILogger.logResponse(sessionId, provider.id, response, lastSeq)
                val status = response.get("status")?.takeIf { it.isJsonPrimitive }?.asString
                if (status == "failed" || status == "cancelled" || status == "budget_exceeded") {
                    val reason = response.get("errors")?.takeIf { it.isJsonArray }?.asJsonArray
                        ?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
                        ?.get("message")?.takeIf { it.isJsonPrimitive }?.asString
                        ?: "Gemini 生图失败（status=$status）"
                    failedCount += request.n - index
                    return ImageGenerationResult(images, failedCount, reason)
                }
                val parsed = parseInteractionSteps(response.get("steps")?.takeIf { it.isJsonArray }?.asJsonArray)
                    .images.map { GeneratedImage(it.base64Data) }
                images += parsed
                if (parsed.isEmpty()) failedCount++
                if (index == 0 && parsed.isEmpty() && request.n > 1) break
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return failure(
                e, provider.id, key.id, sessionId, lastSeq, "generateImage(Gemini)", "Gemini 生图调用失败",
                images = images, failedCount = maxOf(failedCount, request.n - images.size)
            )
        }
        return ImageGenerationResult(images, failedCount)
    }

    /**
     * generateContent 通道：图像模型（Nano Banana）原生支持该端点，图片在
     * candidates[].content.parts 的 inlineData（camelCase）中整块返回。
     */
    private suspend fun generateViaGeminiGenerateContent(
        provider: AIProviderConfig,
        key: ProviderKey,
        request: ImageGenerationRequest
    ): ImageGenerationResult {
        val model = provider.effectiveModel
        val sessionId = request.sessionId
        val baseUrl = provider.effectiveBaseUrl(key)
        val url = if (provider.useFullUrl) baseUrl else joinUrl(baseUrl, "v1beta/models/$model:generateContent")
        val images = mutableListOf<GeneratedImage>()
        var failedCount = 0
        var lastSeq = 0
        try {
            for (index in 0 until request.n) {
                val body = mapOf(
                    "contents" to listOf(mapOf("parts" to listOf(mapOf("text" to request.prompt))))
                )
                lastSeq = AILogger.logRequest(sessionId, provider.id, model, "POST", url, body)
                val response = requestConcurrencyLimiter.withPermit(provider.id, provider.maxConcurrentRequests) {
                    geminiApi.generateContent(
                        url = url,
                        apiKey = key.value,
                        extraHeaders = resolveCustomHeaders(provider.customHeaders, sessionId, key.value),
                        request = body
                    )
                }
                AILogger.logResponse(sessionId, provider.id, response, lastSeq)
                val parsed = extractGenerateContentImageData(response).map { GeneratedImage(it) }
                images += parsed
                if (parsed.isEmpty()) failedCount++
                if (index == 0 && parsed.isEmpty() && request.n > 1) break
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return failure(
                e, provider.id, key.id, sessionId, lastSeq, "generateImage(Gemini)", "Gemini 生图调用失败",
                images = images, failedCount = maxOf(failedCount, request.n - images.size)
            )
        }
        return ImageGenerationResult(images, failedCount)
    }

    /** 从 generateContent 响应提取图片 base64 列表（inlineData / inline_data 都认）。 */
    private fun extractGenerateContentImageData(response: com.google.gson.JsonObject): List<String> {
        val parts = response.get("candidates")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("content")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("parts")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: return emptyList()
        return parts.mapNotNull { partEl ->
            val part = partEl.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val inline = part.get("inlineData") ?: part.get("inline_data")
            (inline?.takeIf { it.isJsonObject }?.asJsonObject)?.get("data")
                ?.takeIf { it.isJsonPrimitive }?.asString
                ?.takeIf { it.isNotBlank() }
        }
    }

    /** 调用失败收尾：富化 HTTP 错误体、命中切换条件时上报 Key 失败、记日志，并带回已取回的部分结果。 */
    private fun failure(
        e: Exception,
        providerId: String,
        keyId: String,
        sessionId: String?,
        seq: Int,
        call: String,
        fallbackMessage: String,
        images: List<GeneratedImage> = emptyList(),
        failedCount: Int = 0
    ): ImageGenerationResult {
        val enriched = e.enrichWithHttpErrorBody()
        if (enriched.isKeySwitchFailure()) keyRotator.reportFailure(providerId, sessionId, keyId)
        FileLogger.e(TAG, "$call 失败", enriched)
        AILogger.logError(sessionId, providerId, enriched, seq)
        return ImageGenerationResult(images, failedCount, enriched.message ?: fallbackMessage)
    }

    private fun downloadImageBytes(url: String): ByteArray {
        val req = Request.Builder().url(url).build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("下载图片失败 HTTP ${resp.code}: $url")
            val body = resp.body ?: throw IOException("图片响应体为空：$url")
            val contentLength = body.contentLength()
            if (contentLength > MAX_IMAGE_BYTES) {
                throw IOException("图片超过 ${MAX_IMAGE_BYTES / 1024 / 1024}MB 限制")
            }
            val initialSize = contentLength.takeIf { it in 1..MAX_IMAGE_BYTES }?.toInt() ?: DEFAULT_BUFFER_SIZE
            val output = ByteArrayOutputStream(initialSize)
            body.byteStream().use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_IMAGE_BYTES) {
                        throw IOException("图片超过 ${MAX_IMAGE_BYTES / 1024 / 1024}MB 限制")
                    }
                    output.write(buffer, 0, read)
                }
            }
            return output.toByteArray()
        }
    }

    private companion object {
        // 日志标签沿用拆分前的名字，既有日志过滤仍能命中。
        const val TAG = "GenerateImageTool"
        const val MAX_IMAGE_BYTES = ImageGenerationPort.MAX_IMAGE_BYTES
    }
}
