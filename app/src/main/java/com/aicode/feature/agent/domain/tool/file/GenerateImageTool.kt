package com.aicode.feature.agent.domain.tool.file

import android.util.Base64
import com.aicode.core.util.AILogger
import com.aicode.core.util.FileLogger
import com.aicode.core.workspace.FileAccessProvider
import com.aicode.feature.agent.data.repository.ImageGenModelSettingsRepository
import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.provider.GeneratedImage
import com.aicode.feature.agent.domain.provider.ImageGenerationPort
import com.aicode.feature.agent.domain.provider.ImageGenerationRequest
import com.aicode.feature.agent.domain.provider.ImageGenerationResult
import com.aicode.feature.agent.domain.provider.ImageGenerationUsage
import com.aicode.feature.agent.domain.provider.enrichWithHttpErrorBody
import com.aicode.feature.agent.domain.provider.model.ProviderType
import com.aicode.feature.agent.domain.repository.AIProviderRepository
import com.aicode.feature.agent.domain.tool.AbstractContextualTool
import com.aicode.feature.agent.domain.tool.ParameterType
import com.aicode.feature.agent.domain.tool.PendingToolPermission
import com.aicode.feature.agent.domain.tool.ToolCapability
import com.aicode.feature.agent.domain.tool.ToolParameter
import com.aicode.feature.agent.domain.tool.ToolPermissionPolicy
import com.aicode.feature.agent.domain.tool.ToolResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.util.UUID
import javax.inject.Inject

/**
 * 生图工具：按提示词调用生图模型生成位图。
 *
 * 使用「设置 → 默认模型 → 生图模型」配置的 provider + 模型（如 gpt-image-1 / dall-e-3）；
 * 未配置时返回带设置指引的错误。生成的图片：
 * - 始终以 [AgentImage] 返回给工作流，聊天区可直接渲染；
 * - 传入 `output_path` 时同时落盘到工作区（多张时自动加序号后缀）。
 *
 * 调用上游、Key 轮换与响应解析由 [ImageGenerationPort] 承担；调用失败时把错误信息原样作为工具结果返回。
 */
class GenerateImageTool @Inject constructor(
    private val fileAccess: FileAccessProvider,
    private val imageGenModelSettingsRepository: ImageGenModelSettingsRepository,
    private val aiProviderRepository: AIProviderRepository,
    private val imageGenerationPort: ImageGenerationPort
) : AbstractContextualTool() {

    override val name = "generateImage"
    override val description = "根据文本描述生成图片并在聊天区展示给用户。支持指定尺寸与张数，可选通过 output_path 同时保存为工作区文件。"
    override val permissionPolicy = ToolPermissionPolicy.ASK
    override val capabilities = setOf(ToolCapability.NETWORK_WRITE, ToolCapability.WRITE_WORKSPACE)
    override val parameters = mapOf(
        "prompt" to ToolParameter(
            name = "prompt",
            type = ParameterType.STRING,
            description = "图片内容的详细描述（主体、风格、构图、色调、氛围等）。",
            required = true
        ),
        "size" to ToolParameter(
            name = "size",
            type = ParameterType.STRING,
            description = "图片尺寸，如 1024x1024（默认）、1024x1536、1536x1024。",
            required = false
        ),
        "n" to ToolParameter(
            name = "n",
            type = ParameterType.INTEGER,
            description = "生成张数，默认 1，最多 4。dall-e-3 只支持 1 张。",
            required = false
        ),
        "quality" to ToolParameter(
            name = "quality",
            type = ParameterType.STRING,
            description = "画质：GPT Image 系列支持 low / medium / high / auto（默认 auto）；dall-e-3 支持 standard / hd（默认 standard）。",
            required = false,
            enum = listOf("low", "medium", "high", "auto", "standard", "hd")
        ),
        "background" to ToolParameter(
            name = "background",
            type = ParameterType.STRING,
            description = "背景：transparent / opaque / auto（默认 auto），仅 GPT Image 系列模型支持；transparent 需配合 png 或 webp 输出格式。",
            required = false,
            enum = listOf("transparent", "opaque", "auto")
        ),
        "moderation" to ToolParameter(
            name = "moderation",
            type = ParameterType.STRING,
            description = "内容审核级别：low / auto（默认 auto），仅 GPT Image 系列模型支持。",
            required = false,
            enum = listOf("low", "auto")
        ),
        "style" to ToolParameter(
            name = "style",
            type = ParameterType.STRING,
            description = "风格：vivid / natural，仅 dall-e-3 支持。",
            required = false,
            enum = listOf("vivid", "natural")
        ),
        "output_format" to ToolParameter(
            name = "output_format",
            type = ParameterType.STRING,
            description = "输出格式：png / jpeg / webp（默认 png），仅 GPT Image 系列模型支持。",
            required = false,
            enum = listOf("png", "jpeg", "webp")
        ),
        "output_path" to ToolParameter(
            name = "output_path",
            type = ParameterType.STRING,
            description = "保存路径（可选）。不传默认保存到 ~/.aicode/generated-images/；传了则保存到指定路径，如 ~/workspace/assets/image.png。",
            required = false
        )
    )

    override fun buildPermissionRequest(
        callId: String,
        args: Map<String, JsonElement>,
        argsPreview: String
    ): PendingToolPermission {
        val prompt = args["prompt"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val outputPath = args["output_path"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val count = args["n"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 1
        return PendingToolPermission(
            id = callId,
            toolName = name,
            title = "确认生成图片",
            summary = "AI 请求调用生图模型生成图片",
            details = if (outputPath.isBlank()) {
                "提示词：$prompt\n数量：$count\n保存到：$DEFAULT_OUTPUT_DIR/"
            } else {
                "提示词：$prompt\n数量：$count\n保存到：$outputPath"
            },
            argsPreview = argsPreview
        )
    }

    override suspend fun executeWithContext(
        args: Map<String, JsonElement>,
        context: AgentContext
    ): ToolResult = withContext(Dispatchers.IO) {
        val prompt = args["prompt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (prompt.isEmpty()) {
            return@withContext ToolResult.Error("缺少必需参数：prompt", "MISSING_PROMPT")
        }
        val size = args["size"]?.jsonPrimitive?.contentOrNull?.trim()?.ifBlank { null }
            ?: DEFAULT_SIZE
        val n = args["n"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 1
        if (n !in 1..MAX_IMAGES) {
            return@withContext ToolResult.Error("n 取值必须在 1 到 $MAX_IMAGES 之间，当前为 $n", "INVALID_PARAMS")
        }
        val quality = args["quality"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.ifBlank { null }
        val background = args["background"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.ifBlank { null }
        val moderation = args["moderation"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.ifBlank { null }
        val style = args["style"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.ifBlank { null }
        val outputFormat = args["output_format"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.ifBlank { null }
        val outputPath = args["output_path"]?.jsonPrimitive?.contentOrNull?.trim()?.ifBlank { null }

        var lastProviderId = ""
        try {
            val provider = resolveImageGenProvider()
            lastProviderId = provider.id
            val request = ImageGenerationRequest(
                provider = provider,
                sessionId = context.sessionId,
                prompt = prompt,
                n = n,
                size = size,
                quality = quality,
                background = background,
                moderation = moderation,
                style = style,
                outputFormat = outputFormat
            )
            // Gemini 官方图像模型走 Interactions / generateContent 通道，OpenAI 特有参数在该通道忽略、也不校验。
            if (provider.type == ProviderType.GEMINI) {
                return@withContext buildGeminiResult(
                    imageGenerationPort.generate(request), n, outputPath, provider.effectiveModel
                )
            }
            val model = provider.effectiveModel
            val isGptImage = model.startsWith("gpt-image", ignoreCase = true)
            val isDalle2 = model.equals("dall-e-2", ignoreCase = true)
            val isDalle3 = model.equals("dall-e-3", ignoreCase = true)
            GenerateImageTool.validateImageParams(
                model, isGptImage, isDalle2, isDalle3, n, quality,
                background, moderation, style, outputFormat
            )?.let {
                return@withContext ToolResult.Error(it, "INVALID_PARAMS")
            }
            buildSuccess(imageGenerationPort.generate(request), n, outputPath, model)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val enriched = e.enrichWithHttpErrorBody()
            FileLogger.e(TAG, "generateImage 失败", enriched)
            AILogger.logError(context.sessionId, lastProviderId, enriched, 0)
            ToolResult.Error(enriched.message ?: "生图调用失败", "IMAGE_GEN_FAILED")
        }
    }

    private suspend fun resolveImageGenProvider(): com.aicode.feature.agent.domain.provider.model.AIProviderConfig {
        val providerId = imageGenModelSettingsRepository.getImageGenProviderId().trim()
        val model = imageGenModelSettingsRepository.getImageGenModel().trim()
        if (providerId.isEmpty() || model.isEmpty()) {
            throw IllegalStateException("未配置生图模型：请到「设置 → 默认模型 → 生图模型」中选择支持图像输出的模型（如 gpt-image-1 / dall-e-3）。")
        }
        val config = aiProviderRepository.getProviderById(providerId)
            ?: throw IllegalStateException("生图模型配置的供应商不存在或已被删除，请到「设置 → 默认模型 → 生图模型」重新选择。")
        if (!config.isEnabled) throw IllegalStateException("生图模型配置的供应商「${config.name}」未启用。")
        if (!config.hasUsableApiKey) throw IllegalStateException("生图模型配置的供应商「${config.name}」未填写 API Key。")
        return config.copy(selectedModel = model)
    }

    /** OpenAI 通道结果：调用失败直接报错；否则落盘并组装（可能部分成功）。 */
    private fun buildSuccess(
        result: ImageGenerationResult,
        requestedN: Int,
        outputPath: String?,
        model: String
    ): ToolResult {
        if (result.failureReason != null) {
            return ToolResult.Error(result.failureReason, "IMAGE_GEN_FAILED")
        }
        if (result.images.isEmpty() && result.failedCount == 0) {
            return ToolResult.Error("生图服务未返回图片数据", "EMPTY_RESULT")
        }
        val persisted = persistImages(result.images, outputPath)
        if (persisted.agentImages.isEmpty()) {
            return ToolResult.Error("未能获取生成的图片内容（图片无效、过大或下载失败）", "EMPTY_RESULT")
        }
        return buildImageResult(
            persisted.agentImages, persisted.savedDisplayPaths, persisted.filesList, model, requestedN,
            outputPath, result.failedCount + persisted.failedCount, usage = result.usage
        )
    }

    /** Gemini 通道结果：多张走多次调用，中途失败时已落盘的图片仍作为部分成功返回并带原因。 */
    private fun buildGeminiResult(
        result: ImageGenerationResult,
        requestedN: Int,
        outputPath: String?,
        model: String
    ): ToolResult {
        val persisted = persistImages(result.images, outputPath)
        if (persisted.agentImages.isNotEmpty()) {
            val failedCount = (result.failedCount + persisted.failedCount)
                .coerceAtLeast(requestedN - persisted.agentImages.size)
            return buildImageResult(
                persisted.agentImages, persisted.savedDisplayPaths, persisted.filesList, model, requestedN,
                outputPath, failedCount, failureReason = result.failureReason
            )
        }
        return if (result.failureReason != null) {
            ToolResult.Error(result.failureReason, "IMAGE_GEN_FAILED")
        } else {
            ToolResult.Error("Gemini 生图未返回图片数据（模型可能只回复了文本，或图片无效或过大）", "EMPTY_RESULT")
        }
    }

    /** 把端口取回的图片逐张落盘；单张失败只计数，不中断其余图片。 */
    private fun persistImages(images: List<GeneratedImage>, outputPath: String?): PersistedImages {
        val effectiveBasePath = outputPath ?: createDefaultBasePath()
        val overwrite = outputPath != null
        val agentImages = mutableListOf<AgentImage>()
        val savedDisplayPaths = mutableListOf<String>()
        val filesList = mutableListOf<JsonObject>()
        var totalBytes = 0L
        var failedCount = 0
        images.forEachIndexed { index, image ->
            try {
                totalBytes += persistImage(
                    image.base64Data, effectiveBasePath, overwrite, agentImages,
                    savedDisplayPaths, filesList, totalBytes
                )
            } catch (e: Exception) {
                failedCount++
                FileLogger.w(TAG, "处理第 ${index + 1} 张生图结果失败", e)
            }
        }
        return PersistedImages(agentImages, savedDisplayPaths, filesList, failedCount)
    }

    private class PersistedImages(
        val agentImages: List<AgentImage>,
        val savedDisplayPaths: List<String>,
        val filesList: List<JsonObject>,
        val failedCount: Int
    )

    /** 单张图落盘：base64 → 按真实格式写文件 → 组装 AgentImage 与 files 附件。 */
    private fun persistImage(
        base64: String,
        effectiveBasePath: String,
        overwrite: Boolean,
        agentImages: MutableList<AgentImage>,
        savedDisplayPaths: MutableList<String>,
        filesList: MutableList<JsonObject>,
        currentTotalBytes: Long
    ): Long {
        val bytes = decodeImageBase64(base64)
        checkedTotalBytes(currentTotalBytes, bytes.size)
        persistImageBytes(
            bytes, base64, effectiveBasePath, overwrite,
            agentImages, savedDisplayPaths, filesList
        )
        return bytes.size.toLong()
    }

    private fun persistImageBytes(
        bytes: ByteArray,
        base64: String,
        effectiveBasePath: String,
        overwrite: Boolean,
        agentImages: MutableList<AgentImage>,
        savedDisplayPaths: MutableList<String>,
        filesList: MutableList<JsonObject>
    ) {
        if (bytes.isEmpty()) throw IOException("图片内容为空")
        val format = detectImageFormat(bytes)
        val targetPath = buildTargetPath(effectiveBasePath, agentImages.size, format)
        val realMime = mimeForFormat(format)
        fileAccess.writeBytes(targetPath, bytes, overwrite = overwrite)
        val displayPath = fileAccess.toDisplayPath(targetPath)
        val localFile = fileAccess.copyToLocal(targetPath)
        val fileName = targetPath.substringAfterLast('/')

        agentImages.add(AgentImage(mimeType = realMime, base64Data = base64, path = displayPath))
        savedDisplayPaths.add(displayPath)
        filesList.add(
            JsonObject(
                mapOf(
                    "path" to JsonPrimitive(displayPath),
                    "local_path" to JsonPrimitive(localFile.absolutePath),
                    "name" to JsonPrimitive(fileName),
                    "mime_type" to JsonPrimitive(realMime),
                    "size_bytes" to JsonPrimitive(bytes.size.toLong()),
                    "is_image" to JsonPrimitive(true)
                )
            )
        )
    }

    private fun buildImageResult(
        agentImages: List<AgentImage>,
        savedDisplayPaths: List<String>,
        filesList: List<JsonObject>,
        model: String,
        requestedCount: Int,
        outputPath: String?,
        failedCount: Int,
        failureReason: String? = null,
        usage: ImageGenerationUsage? = null
    ): ToolResult {
        val effectiveFailedCount = failedCount.coerceAtLeast(0)
        val content = buildString {
            append("已生成 ${agentImages.size} 张图片")
            if (effectiveFailedCount > 0) append("，另有 $effectiveFailedCount 张失败")
            if (!failureReason.isNullOrBlank()) append("（").append(failureReason).append("）")
            if (outputPath == null) append("，已保存至 $DEFAULT_OUTPUT_DIR/：")
            else append("，已保存至指定路径：")
            savedDisplayPaths.forEach { p -> append("\n- ").append(p) }
        }
        val data = mutableMapOf<String, JsonElement>(
            "status" to JsonPrimitive(if (effectiveFailedCount > 0) "partial" else "generated"),
            "content" to JsonPrimitive(content),
            "image_count" to JsonPrimitive(agentImages.size),
            "failed_count" to JsonPrimitive(effectiveFailedCount),
            "model" to JsonPrimitive(model),
            "requested_count" to JsonPrimitive(requestedCount),
            "files" to JsonArray(filesList)
        )
        data["usage"] = usage?.let { value ->
            JsonObject(
                mapOf(
                    "input_tokens" to JsonPrimitive(value.inputTokens),
                    "output_tokens" to JsonPrimitive(value.outputTokens),
                    "total_tokens" to JsonPrimitive(value.totalTokens)
                )
            )
        } ?: JsonNull
        return ToolResult.Success(JsonObject(data), images = agentImages)
    }

    private fun decodeImageBase64(base64: String): ByteArray {
        if (estimatedDecodedBytes(base64.length) > MAX_IMAGE_BYTES) {
            throw IOException("图片超过 ${MAX_IMAGE_BYTES / 1024 / 1024}MB 限制")
        }
        val bytes = Base64.decode(base64, Base64.DEFAULT)
        if (bytes.size > MAX_IMAGE_BYTES) {
            throw IOException("图片超过 ${MAX_IMAGE_BYTES / 1024 / 1024}MB 限制")
        }
        return bytes
    }

    private fun checkedTotalBytes(current: Long, additional: Int): Long {
        val total = current + additional
        if (total > MAX_TOTAL_IMAGE_BYTES) {
            throw IOException("本次图片总大小超过 ${MAX_TOTAL_IMAGE_BYTES / 1024 / 1024}MB 限制")
        }
        return total
    }

    private fun createDefaultBasePath(): String =
        "$DEFAULT_OUTPUT_DIR/gen_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"

    /** 输出路径派生：去掉调用方后缀、按真实格式落盘，多张在文件名后加 _1/_2 序号。
     * 扩展名点只在最后一个路径分隔符之后找：`~/.aicode/...` 这类路径自身的点不能当扩展名分隔符。 */
    private fun buildTargetPath(basePath: String, index: Int, format: String): String {
        val slash = basePath.lastIndexOf('/')
        val dot = basePath.lastIndexOf('.', basePath.length - 1).takeIf { it > slash } ?: -1
        val base = if (dot > 0) basePath.substring(0, dot) else basePath
        val suffix = if (index == 0) "" else "_${index + 1}"
        return "$base$suffix.${extForFormat(format)}"
    }

    /** 从字节流 magic number 判定真实图片格式（网关可能忽略 output_format，直接看内容最可靠）。 */
    private fun detectImageFormat(bytes: ByteArray): String {
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte()
        ) return FORMAT_PNG
        if (bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
        ) return FORMAT_JPEG
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        ) return FORMAT_WEBP
        return FORMAT_PNG
    }

    private fun mimeForFormat(format: String): String = when (format) {
        FORMAT_JPEG -> "image/jpeg"
        FORMAT_WEBP -> "image/webp"
        else -> "image/png"
    }

    private fun extForFormat(format: String): String = if (format == FORMAT_JPEG) "jpg" else format

    internal companion object {
        const val TAG = "GenerateImageTool"
        const val DEFAULT_OUTPUT_DIR = "~/.aicode/generated-images"
        const val DEFAULT_SIZE = "1024x1024"
        const val MAX_IMAGES = 4
        const val MAX_IMAGE_BYTES = ImageGenerationPort.MAX_IMAGE_BYTES
        const val MAX_TOTAL_IMAGE_BYTES = 48L * 1024 * 1024
        const val FORMAT_PNG = "png"
        const val FORMAT_JPEG = "jpeg"
        const val FORMAT_WEBP = "webp"
        val QUALITY_GPT_IMAGE = setOf("low", "medium", "high", "auto")
        val QUALITY_DALLE3 = setOf("standard", "hd")
        val QUALITY_DALLE2 = setOf("standard")
        val BACKGROUNDS = setOf("transparent", "opaque", "auto")
        val MODERATIONS = setOf("low", "auto")
        val STYLES = setOf("vivid", "natural")
        val OUTPUT_FORMATS = setOf("png", "jpeg", "webp")

        internal fun validateImageParams(
            model: String,
            isGptImage: Boolean,
            isDalle2: Boolean,
            isDalle3: Boolean,
            n: Int,
            quality: String?,
            background: String?,
            moderation: String?,
            style: String?,
            outputFormat: String?
        ): String? {
            if (background != null && background !in BACKGROUNDS) return "background 取值 $background 不支持，可选：${BACKGROUNDS.joinToString(" / ")}。"
            if (moderation != null && moderation !in MODERATIONS) return "moderation 取值 $moderation 不支持，可选：${MODERATIONS.joinToString(" / ")}。"
            if (style != null && style !in STYLES) return "style 取值 $style 不支持，可选：${STYLES.joinToString(" / ")}。"
            if (outputFormat != null && outputFormat !in OUTPUT_FORMATS) return "output_format 取值 $outputFormat 不支持，可选：${OUTPUT_FORMATS.joinToString(" / ")}。"
            if (!isGptImage && background != null) return "background 参数仅 GPT Image 系列模型支持，当前模型 $model 不支持。"
            if (!isGptImage && moderation != null) return "moderation 参数仅 GPT Image 系列模型支持，当前模型 $model 不支持。"
            if (!isGptImage && outputFormat != null) return "output_format 参数仅 GPT Image 系列模型支持，当前模型 $model 不支持。"
            if (!isDalle3 && style != null) return "style 参数仅 dall-e-3 支持，当前模型 $model 不支持。"
            if (isDalle3 && n > 1) return "dall-e-3 一次只能生成 1 张（n=1），需要多张请改用 GPT Image 系列模型。"
            if (quality != null) {
                val allowed = when {
                    isGptImage -> QUALITY_GPT_IMAGE
                    isDalle3 -> QUALITY_DALLE3
                    isDalle2 -> QUALITY_DALLE2
                    else -> return "quality 参数仅 OpenAI 官方生图模型（gpt-image 系列 / dall-e-2 / dall-e-3）支持，当前模型 $model 不支持。"
                }
                if (quality !in allowed) return "quality 取值 $quality 当前模型 $model 不支持，可选：${allowed.joinToString(" / ")}。"
            }
            return null
        }

        internal fun estimatedDecodedBytes(base64Length: Int): Long = base64Length.toLong() * 3 / 4
    }
}
