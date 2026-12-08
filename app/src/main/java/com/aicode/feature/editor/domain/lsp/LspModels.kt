package com.aicode.feature.editor.domain.lsp

import kotlinx.serialization.json.JsonObject

/**
 * 一个本地 LSP server 的静态描述。
 *
 * 全局 id 为 `<pluginId>:<id>`；[extensions] 为不带点的小写扩展名，[filenames] 按文件名精确匹配。
 */
data class LspServerSpec(
    val id: String,
    val name: String,
    val languageId: String,
    val extensions: Set<String>,
    val filenames: Set<String> = emptySet(),
    val command: List<String>,
    val initializationOptions: JsonObject? = null,
    val settings: JsonObject = JsonObject(emptyMap()),
    val pluginRevision: String? = null,
    /** 用户点按安装按钮时才执行的容器内命令；null 表示插件未声明。 */
    val install: List<String>? = null
) {

    fun matches(path: String): Boolean {
        val fileName = path.substringAfterLast('/').substringAfterLast('\\')
        if (fileName.isEmpty()) return false
        if (fileName in filenames) return true
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0 || dot == fileName.lastIndex) return false
        val extension = fileName.substring(dot + 1)
        return extensions.any { it.trimStart('.').equals(extension, ignoreCase = true) }
    }
}

data class LspPosition(val line: Int, val character: Int)

data class LspRange(val start: LspPosition, val end: LspPosition)

data class LspTextEdit(val range: LspRange, val newText: String)

data class LspCompletion(
    val label: String,
    val detail: String?,
    val insertText: String?,
    val textEdit: LspTextEdit?,
    val additionalTextEdits: List<LspTextEdit>,
    val sortText: String?
)

data class LspLocation(val uri: String, val range: LspRange)

data class LspDiagnostic(
    val range: LspRange,
    val severity: Int?,
    val message: String,
    val source: String? = null,
    val code: String? = null
)

data class LspDiagnostics(
    val uri: String,
    val version: Int?,
    val items: List<LspDiagnostic>
)

data class LspCapabilities(
    val completion: Boolean,
    val hover: Boolean,
    val definition: Boolean,
    val pullDiagnostics: Boolean,
    val completionTriggers: Set<String>
)

class LspException(message: String, cause: Throwable? = null) : Exception(message, cause)