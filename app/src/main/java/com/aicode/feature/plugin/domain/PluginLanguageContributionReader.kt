package com.aicode.feature.plugin.domain

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * `contributes.languages` / `contributes.completions` / `contributes.languageServers`
 * 三个贡献字段的读取逻辑。
 *
 * 错误统一写回 [onError]，本地化文本与扩展名 / 文件名列表校验由调用方注入，
 * 以保持原有的错误累积顺序，同时不扩大 [PluginManifestParser.Reader] 的私有 helper 可见性。
 */
internal class PluginLanguageContributionReader(
    private val localId: Regex,
    private val maxName: Int,
    private val onError: (code: PluginErrorCode, detail: String) -> Unit,
    private val parseLocalized: (
        raw: JsonElement,
        path: String,
        maxLength: Int,
        allowNewlines: Boolean
    ) -> LocalizedText?,
    private val readExtensions: (
        raw: JsonElement?,
        path: String,
        lowercase: Boolean,
        trim: Boolean
    ) -> List<String>?,
    private val readFilenames: (
        raw: JsonElement?,
        path: String,
        lowercase: Boolean,
        trim: Boolean
    ) -> List<String>?
) {
    private fun invalid(path: String) = onError(PluginErrorCode.FIELD_INVALID, path)

    private fun JsonElement.stringOrNull(): String? =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** 缺省视为空列表；每项声明合法 scope 与包内 grammar，扩展名 / 文件名至少有一个。 */
    fun readLanguages(raw: JsonElement?, path: String): List<PluginLanguageRef>? {
        if (raw == null) return emptyList()
        val array = raw as? JsonArray ?: return null.also { invalid(path) }
        if (array.size > MAX_LANGUAGES) return null.also { invalid(path) }
        val result = mutableListOf<PluginLanguageRef>()
        var ok = true
        array.forEachIndexed { index, element ->
            val itemPath = "$path[$index]"
            val item = element as? JsonObject
            if (item == null) {
                invalid(itemPath)
                ok = false
                return@forEachIndexed
            }
            item.keys.filter { it !in LANGUAGE_KEYS }.forEach {
                onError(PluginErrorCode.UNSUPPORTED_FIELD, "$itemPath.$it")
                ok = false
            }
            val id = item["id"]?.stringOrNull()?.takeIf { localId.matches(it) }
            val nameRaw = item["name"]
            val name = if (nameRaw != null) parseLocalized(nameRaw, "$itemPath.name", maxName, false) else null
            val scopeName = item["scopeName"]?.stringOrNull()?.trim()?.takeIf { SCOPE_NAME.matches(it) }
            val grammar = item["grammar"]?.stringOrNull()?.trim()?.takeIf {
                PluginManifestParser.isSafeRelativePath(it) && it.endsWith(".json", ignoreCase = true)
            }
            val extensions = readExtensions(item["extensions"], "$itemPath.extensions", true, true)
            val filenames = readFilenames(item["filenames"], "$itemPath.filenames", false, true)
            if (id == null) { invalid("$itemPath.id"); ok = false }
            if (name == null) { invalid("$itemPath.name"); ok = false }
            if (scopeName == null) { invalid("$itemPath.scopeName"); ok = false }
            if (grammar == null) { invalid("$itemPath.grammar"); ok = false }
            if (extensions == null) ok = false
            if (filenames == null) ok = false
            if (extensions != null && filenames != null && extensions.isEmpty() && filenames.isEmpty()) {
                invalid(itemPath)
                ok = false
            }
            if (id != null && name != null && scopeName != null && grammar != null &&
                extensions != null && filenames != null
            ) {
                if (result.any { it.id == id }) {
                    onError(PluginErrorCode.DUPLICATE_ID, "$path.$id")
                    ok = false
                } else if (result.any { it.scopeName == scopeName }) {
                    onError(PluginErrorCode.DUPLICATE_ID, "$path.$scopeName")
                    ok = false
                } else {
                    result += PluginLanguageRef(id, name, scopeName, grammar, extensions, filenames)
                }
            }
        }
        return if (ok) result else null
    }

    /**
     * `contributes.completions`：每项指定一份包内 JSON 词表，并按扩展名 / 文件名匹配文件。
     * 词表不绑定 grammar，插件也可以给内置语言补充候选。
     */
    fun readCompletions(raw: JsonElement?, path: String): List<PluginCompletionRef>? {
        if (raw == null) return emptyList()
        val array = raw as? JsonArray ?: return null.also { invalid(path) }
        if (array.size > MAX_COMPLETIONS) return null.also { invalid(path) }
        val result = mutableListOf<PluginCompletionRef>()
        var ok = true
        array.forEachIndexed { index, element ->
            val itemPath = "$path[$index]"
            val item = element as? JsonObject
            if (item == null) {
                invalid(itemPath)
                ok = false
                return@forEachIndexed
            }
            item.keys.filter { it !in COMPLETION_KEYS }.forEach {
                onError(PluginErrorCode.UNSUPPORTED_FIELD, "$itemPath.$it")
                ok = false
            }
            val id = item["id"]?.stringOrNull()?.takeIf { localId.matches(it) }
            val file = item["file"]?.stringOrNull()?.trim()?.takeIf {
                PluginManifestParser.isSafeRelativePath(it) && it.endsWith(".json", ignoreCase = true)
            }
            val extensions = readExtensions(item["extensions"], "$itemPath.extensions", true, true)
            val filenames = readFilenames(item["filenames"], "$itemPath.filenames", false, true)
            if (id == null) { invalid("$itemPath.id"); ok = false }
            if (file == null) { invalid("$itemPath.file"); ok = false }
            if (extensions == null) ok = false
            if (filenames == null) ok = false
            if (extensions != null && filenames != null && extensions.isEmpty() && filenames.isEmpty()) {
                invalid(itemPath)
                ok = false
            }
            if (id != null && file != null && extensions != null && filenames != null) {
                if (result.any { it.id == id }) {
                    onError(PluginErrorCode.DUPLICATE_ID, "$path.$id")
                    ok = false
                } else {
                    result += PluginCompletionRef(id, file, extensions, filenames)
                }
            }
        }
        return if (ok) result else null
    }

    /**
     * `contributes.languageServers`：纯声明式本地 LSP server，不需要 runtime。
     * 命令只接受容器 PATH 中的简单可执行名与不含路径的 argv，避免借清单启动包内文件。
     */
    fun readLanguageServers(raw: JsonElement?, path: String): List<PluginLanguageServerRef>? {
        if (raw == null) return emptyList()
        val array = raw as? JsonArray ?: return null.also { invalid(path) }
        if (array.size > MAX_LANGUAGE_SERVERS) return null.also { invalid(path) }
        val result = mutableListOf<PluginLanguageServerRef>()
        var ok = true
        array.forEachIndexed { index, element ->
            val itemPath = "$path[$index]"
            val item = element as? JsonObject
            if (item == null) {
                invalid(itemPath)
                ok = false
                return@forEachIndexed
            }
            item.keys.filter { it !in LANGUAGE_SERVER_KEYS }.forEach {
                onError(PluginErrorCode.UNSUPPORTED_FIELD, "$itemPath.$it")
                ok = false
            }
            var valid = true
            val id = item["id"]?.stringOrNull()?.takeIf { localId.matches(it) }
            val nameRaw = item["name"]
            val name = if (nameRaw != null) parseLocalized(nameRaw, "$itemPath.name", maxName, false) else null
            val languageId = item["languageId"]?.stringOrNull()?.takeIf { LANGUAGE_SERVER_LANGUAGE_ID.matches(it) }
            val extensions = readExtensions(item["extensions"], "$itemPath.extensions", false, false)
            val filenames = readFilenames(item["filenames"], "$itemPath.filenames", false, false)
            val command = readLanguageServerCommand(item["command"], "$itemPath.command")
            val initRaw = item["initializationOptions"]
            val initializationOptions = if (initRaw != null) {
                readLanguageServerJsonObject(initRaw, "$itemPath.initializationOptions")
            } else null
            if (initRaw != null && initializationOptions == null) valid = false
            val settingsRaw = item["settings"]
            val settings = if (settingsRaw != null) {
                readLanguageServerJsonObject(settingsRaw, "$itemPath.settings")
            } else JsonObject(emptyMap())
            if (settingsRaw != null && settings == null) valid = false
            val installRaw = item["install"]
            val install = if (installRaw != null) {
                readLanguageServerInstallCommand(installRaw, "$itemPath.install")
            } else null
            if (installRaw != null && install == null) valid = false

            if (id == null) { invalid("$itemPath.id"); valid = false }
            if (name == null) { invalid("$itemPath.name"); valid = false }
            if (languageId == null) { invalid("$itemPath.languageId"); valid = false }
            if (extensions == null) valid = false
            if (filenames == null) valid = false
            if (extensions != null && filenames != null && extensions.isEmpty() && filenames.isEmpty()) {
                invalid(itemPath)
                valid = false
            }
            if (command == null) valid = false
            if (valid && id != null && name != null && languageId != null &&
                extensions != null && filenames != null && command != null && settings != null
            ) {
                if (result.any { it.id == id }) {
                    onError(PluginErrorCode.DUPLICATE_ID, "$path.$id")
                    ok = false
                } else {
                    result += PluginLanguageServerRef(
                        id = id,
                        name = name,
                        languageId = languageId,
                        extensions = extensions,
                        filenames = filenames,
                        command = command,
                        initializationOptions = initializationOptions,
                        settings = settings,
                        install = install
                    )
                }
            } else {
                ok = false
            }
        }
        return if (ok) result else null
    }

    /**
     * 首个命令项必须是 PATH 中的简单命令名；其余 argv 不含控制符、路径分隔符或 `..`，
     * 因此插件不能借命令参数引用包内或宿主文件。
     */
    private fun readLanguageServerCommand(raw: JsonElement?, path: String): List<String>? {
        if (raw == null) {
            onError(PluginErrorCode.FIELD_MISSING, path)
            return null
        }
        val array = raw as? JsonArray ?: return null.also { invalid(path) }
        if (array.isEmpty() || array.size > MAX_LANGUAGE_SERVER_COMMAND_PARTS) {
            return null.also { invalid(path) }
        }
        val parts = mutableListOf<String>()
        array.forEachIndexed { index, element ->
            val part = (element as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                ?: return null.also { invalid("$path[$index]") }
            if (index == 0) {
                if (!LANGUAGE_SERVER_COMMAND.matches(part)) return null.also { invalid("$path[$index]") }
            } else {
                val hasPath = part.isEmpty() || part.length > MAX_LANGUAGE_SERVER_COMMAND_CHARS ||
                    part.any { it == '/' || it == '\\' || it.isISOControl() } || part.contains("..")
                if (hasPath) return null.also { invalid("$path[$index]") }
            }
            parts += part
        }
        return parts
    }

    /**
     * 可选安装命令：首项必须是受限的包管理器，参数按 argv 保存、由宿主逐项引用后执行。
     * 不允许 shell、解释器或下载器，避免在用户点按后执行任意脚本。
     */
    private fun readLanguageServerInstallCommand(raw: JsonElement?, path: String): List<String>? {
        val array = raw as? JsonArray ?: return null.also { invalid(path) }
        if (array.isEmpty() || array.size > MAX_LANGUAGE_SERVER_INSTALL_PARTS) {
            return null.also { invalid(path) }
        }
        val parts = mutableListOf<String>()
        array.forEachIndexed { index, element ->
            val part = (element as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                ?: return null.also { invalid("$path[$index]") }
            if (index == 0) {
                if (part !in LANGUAGE_SERVER_INSTALLERS) return null.also { invalid("$path[$index]") }
            } else {
                val invalidArg = part.isEmpty() ||
                    part.length > MAX_LANGUAGE_SERVER_COMMAND_CHARS ||
                    part.any { it.isISOControl() } ||
                    part.contains("..")
                if (invalidArg) return null.also { invalid("$path[$index]") }
            }
            parts += part
        }
        return parts
    }

    /** 初始化参数与 settings 只接受 JSON 对象，并限制序列化后的 UTF-8 字节数。 */
    private fun readLanguageServerJsonObject(raw: JsonElement, path: String): JsonObject? {
        val obj = raw as? JsonObject ?: return null.also { invalid(path) }
        val bytes = obj.toString().toByteArray(Charsets.UTF_8).size
        if (bytes > MAX_LANGUAGE_SERVER_JSON_BYTES) return null.also { invalid(path) }
        return obj
    }

    private companion object {
        val LANGUAGE_KEYS = setOf("id", "name", "scopeName", "grammar", "extensions", "filenames")
        val COMPLETION_KEYS = setOf("id", "file", "extensions", "filenames")
        val LANGUAGE_SERVER_KEYS = setOf(
            "id", "name", "languageId", "extensions", "filenames", "command",
            "initializationOptions", "settings", "install"
        )
        val SCOPE_NAME = Regex("^(source|text)\\.[A-Za-z0-9_+.-]{1,120}$")
        val LANGUAGE_SERVER_LANGUAGE_ID = Regex("^[A-Za-z0-9][A-Za-z0-9_.+-]{0,63}$")
        val LANGUAGE_SERVER_COMMAND = Regex("^[A-Za-z0-9][A-Za-z0-9_.+-]{0,63}$")

        /** 允许作为安装命令首项的包管理器；不含 shell、解释器与下载器。 */
        val LANGUAGE_SERVER_INSTALLERS = setOf(
            "npm", "pnpm", "yarn", "bun",
            "pip", "pip3", "pipx", "uv",
            "go", "cargo", "rustup", "gem", "composer", "dotnet", "opam",
            "apk", "apt", "apt-get", "dnf", "yum", "pacman", "zypper"
        )

        const val MAX_LANGUAGES = 16
        const val MAX_COMPLETIONS = 16
        const val MAX_LANGUAGE_SERVERS = 16
        const val MAX_LANGUAGE_SERVER_COMMAND_PARTS = 16
        const val MAX_LANGUAGE_SERVER_INSTALL_PARTS = 16
        const val MAX_LANGUAGE_SERVER_COMMAND_CHARS = 200
        const val MAX_LANGUAGE_SERVER_JSON_BYTES = 32 * 1024
    }
}