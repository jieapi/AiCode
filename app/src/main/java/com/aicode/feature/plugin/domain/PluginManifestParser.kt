package com.aicode.feature.plugin.domain

import com.aicode.feature.plugin.domain.manifest.ContributesManifestParser
import com.aicode.feature.plugin.domain.manifest.MAX_DESCRIPTION
import com.aicode.feature.plugin.domain.manifest.MAX_LICENSE
import com.aicode.feature.plugin.domain.manifest.MAX_NAME
import com.aicode.feature.plugin.domain.manifest.ManifestMetadataParser
import com.aicode.feature.plugin.domain.manifest.ManifestReaderContext
import com.aicode.feature.plugin.domain.manifest.DEVELOPMENT_ID_PREFIX
import com.aicode.feature.plugin.domain.manifest.PLUGIN_ID
import com.aicode.feature.plugin.domain.manifest.RuntimeManifestParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** 宿主实现的插件 API 版本；清单 `engines.pluginApi` 的范围必须包含它。 */
object PluginApi {
    val VERSION = SemVer(1, 1, 0)
}

sealed interface ManifestParseResult {
    data class Success(val manifest: PluginManifest) : ManifestParseResult
    data class Failure(val errors: List<PluginError>) : ManifestParseResult
}

/**
 * `plugin.json` 的解析器：已知字段严格校验，未知字段与未知贡献类型按前向兼容忽略。
 * 只做静态结构校验，不读取包内其他文件，也不执行任何代码。
 */
object PluginManifestParser {
    const val MAX_MANIFEST_BYTES = 256 * 1024

    fun parse(text: String, hostApi: SemVer = PluginApi.VERSION): ManifestParseResult {
        val root = try {
            Json.parseToJsonElement(text)
        } catch (e: IllegalArgumentException) {
            return failure(PluginErrorCode.MANIFEST_NOT_JSON, e.message?.lineSequence()?.firstOrNull().orEmpty().take(120))
        }
        val obj = root as? JsonObject ?: return failure(PluginErrorCode.MANIFEST_NOT_JSON, "root")
        return read(obj, ManifestReaderContext(hostApi))
    }

    private fun failure(code: PluginErrorCode, detail: String) =
        ManifestParseResult.Failure(listOf(PluginError(code, detail)))

    private fun read(obj: JsonObject, ctx: ManifestReaderContext): ManifestParseResult {
        val metadata = ManifestMetadataParser(ctx)
        val runtimeParser = RuntimeManifestParser(ctx)
        val contributesParser = ContributesManifestParser(ctx)

        val manifestVersion = metadata.readManifestVersion(obj)
        val id = metadata.readPluginId(obj)
        val name = metadata.readLocalized(obj, "name", MAX_NAME)
        val version = metadata.readVersion(obj)
        val publisher = metadata.readPublisher(obj, id)
        val repository = metadata.readRepository(obj)
        val description = metadata.readLocalized(obj, "description", MAX_DESCRIPTION, allowNewlines = true)
        val license = metadata.readText(obj, "license", MAX_LICENSE)
        val engines = metadata.readEngines(obj)
        val runtime = runtimeParser.readRuntime(obj)
        val contributes = contributesParser.readContributes(obj)
        val icon = metadata.readIcon(obj)

        val needsRuntime = contributes != null && (
            contributes.tools.isNotEmpty() || contributes.hooks.isNotEmpty() ||
                contributes.uiEntries.any { it.handler != null } || contributes.dashboards.isNotEmpty() ||
                contributes.executionBackends.isNotEmpty() ||
                contributes.workflows.isNotEmpty() ||
                contributes.sessions.isNotEmpty()
            )
        if (needsRuntime && runtime == null) ctx.missing("runtime")
        if (ctx.errors.isNotEmpty()) return ManifestParseResult.Failure(ctx.errors.toList())

        return ManifestParseResult.Success(
            PluginManifest(
                manifestVersion = requireNotNull(manifestVersion),
                id = requireNotNull(id),
                name = requireNotNull(name),
                version = requireNotNull(version),
                publisher = requireNotNull(publisher),
                repository = requireNotNull(repository),
                description = requireNotNull(description),
                license = requireNotNull(license),
                pluginApi = requireNotNull(engines),
                skills = requireNotNull(contributes).skills,
                agents = contributes.agents,
                languages = contributes.languages,
                completions = contributes.completions,
                languageServers = contributes.languageServers,
                workspaceTools = contributes.workspaceTools,
                uiEntries = contributes.uiEntries,
                dashboards = contributes.dashboards,
                runtime = runtime,
                tools = contributes.tools,
                hooks = contributes.hooks,
                mcp = contributes.mcp,
                executionBackends = contributes.executionBackends,
                workflows = contributes.workflows,
                sessions = contributes.sessions,
                shizuku = contributes.shizuku,
                overlay = contributes.overlay,
                backup = contributes.backup,
                modelAccess = contributes.modelAccess,
                themes = contributes.themes,
                configPage = contributes.configPage ?: contributesParser.readConfigPage(obj["configPage"], "configPage"),
                icon = icon
            )
        )
    }

    const val MAX_PATH_LENGTH = 200
    const val MAX_PATH_DEPTH = 8

    /** 插件 ID 同时用作安装目录名，读取已保存记录时也要用它拦住被篡改的值。开发插件的记录带 [DEVELOPMENT_ID_PREFIX]。 */
    fun isValidPluginId(id: String): Boolean = PLUGIN_ID.matches(id) || isDevelopmentPluginId(id)

    /** 开发插件在宿主内的 ID：开发环境与已安装环境相互独立，同清单 ID 的两份插件并存。 */
    fun developmentPluginId(manifestId: String): String = DEVELOPMENT_ID_PREFIX + manifestId

    fun isDevelopmentPluginId(id: String): Boolean =
        id.startsWith(DEVELOPMENT_ID_PREFIX) && PLUGIN_ID.matches(id.removePrefix(DEVELOPMENT_ID_PREFIX))

    /** 清单 `icon` 以 `.png` / `.webp` 结尾时按包内位图路径解析，其余值按内置图标名处理。 */
    fun isIconFilePath(value: String): Boolean {
        val lower = value.lowercase()
        return lower.endsWith(".png") || lower.endsWith(".webp")
    }

    /** 包内相对路径：不含绝对路径、`.` / `..` 段、空段、反斜杠与控制字符，长度与深度有限。 */
    fun isSafeRelativePath(path: String): Boolean {
        if (path.isEmpty() || path.length > MAX_PATH_LENGTH) return false
        if (path.startsWith('/') || path.contains('\\') || path.any { it.isISOControl() }) return false
        val segments = path.split('/')
        if (segments.size > MAX_PATH_DEPTH) return false
        return segments.none { it.isEmpty() || it == "." || it == ".." }
    }
}
