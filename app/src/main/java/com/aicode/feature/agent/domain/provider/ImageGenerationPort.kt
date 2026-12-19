package com.aicode.feature.agent.domain.provider

import com.aicode.feature.agent.domain.provider.model.AIProviderConfig

/**
 * 生图端口入参：[provider] 决定通道（OpenAI Images / Gemini）、地址、Key 轮换与并发上限，其余为生图参数。
 * Gemini 通道忽略 OpenAI 特有的 size / quality / background / moderation / style / outputFormat。
 */
data class ImageGenerationRequest(
    val provider: AIProviderConfig,
    val sessionId: String?,
    val prompt: String,
    val n: Int,
    val size: String,
    val quality: String? = null,
    val background: String? = null,
    val moderation: String? = null,
    val style: String? = null,
    val outputFormat: String? = null
)

/** 已取回的一张生成图片（base64，不带 data URL 前缀）。 */
data class GeneratedImage(
    val base64Data: String
)

/** 生图接口返回的 token 用量（gpt-image 系返回，dall-e 系与 Gemini 无此字段）。 */
data class ImageGenerationUsage(
    val inputTokens: Int,
    val outputTokens: Int,
    val totalTokens: Int
)

/**
 * 生图结果：[images] 为已取回的图片；[failedCount] 为请求张数中上游未能产出图片的张数；
 * [failureReason] 非空表示本次调用失败（可能已部分成功）；[usage] 仅 OpenAI 通道携带。
 */
data class ImageGenerationResult(
    val images: List<GeneratedImage>,
    val failedCount: Int = 0,
    val failureReason: String? = null,
    val usage: ImageGenerationUsage? = null
)

/** 文生图端口：按 provider 分派到对应通道，内部处理 Key 轮换、失败上报与响应解析。 */
interface ImageGenerationPort {
    suspend fun generate(request: ImageGenerationRequest): ImageGenerationResult

    companion object {
        /** 单张生成图片的字节上限（base64 估算与解码后双重校验）。 */
        const val MAX_IMAGE_BYTES: Long = 20L * 1024 * 1024
    }
}
