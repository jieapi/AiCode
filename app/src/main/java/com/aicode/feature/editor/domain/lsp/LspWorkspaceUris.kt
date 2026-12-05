package com.aicode.feature.editor.domain.lsp

import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException

/**
 * 编辑器路径与语言服务器可见 URI 之间的唯一映射入口。
 *
 * 服务器永远只看到固定的工作区别名 [SERVER_WORKSPACE_URI]（即 `/root/workspace`），
 * 宿主工作区真实路径、项目集合以及 `~` 一律不出现在 initialize/文档 URI 中。
 * 反向解析只接受该别名下的 file URI，并同时对词法越界、非法转义与符号链接做校验。
 */
object LspWorkspaceUris {

    const val SERVER_WORKSPACE_PATH = "/root/workspace"
    const val SERVER_WORKSPACE_URI = "file://$SERVER_WORKSPACE_PATH"
    const val EDITOR_WORKSPACE_PREFIX = "~/workspace"

    /** 与编辑器当前可打开上限一致：超过 [MAX_FILE_BYTES] 的文档不启动/继续 LSP。 */
    const val MAX_FILE_BYTES = 512L * 1024

    /** 解析后的本地文档路径。 */
    data class LocalDocument(
        val workspaceRoot: String,
        val absolutePath: String,
        val relativePath: String,
        val serverUri: String,
        val editorPath: String
    )

    /**
     * 把编辑器传入的 path（容器路径 `~/workspace/...`、工作区绝对路径、相对路径）
     * 解析为固定别名下的服务器 URI。越界、特殊字符或与现有 FileAccess 语义不一致时返回 null。
     * 该入口会校验真实文件与符号链接，供 IO 线程使用。
     */
    fun resolveLocalDocument(workspaceRoot: String, path: String): LocalDocument? =
        resolveLocalDocument(workspaceRoot, path, verifyFile = true)

    /**
     * attach 阶段使用的纯词法解析：不触碰文件系统，UI 主线程可立即返回。
     * 真实文件/符号链接校验由会话在 IO 启动工作里调用 [validateLocalDocument] 补上。
     */
    fun resolveLocalDocumentLexical(workspaceRoot: String, path: String): LocalDocument? =
        resolveLocalDocument(workspaceRoot, path, verifyFile = false)

    private fun resolveLocalDocument(
        workspaceRoot: String,
        path: String,
        verifyFile: Boolean
    ): LocalDocument? {
        if (workspaceRoot.isBlank() || path.isEmpty()) return null
        val root = normalizeRoot(workspaceRoot, canonical = verifyFile) ?: return null
        val relative = relativePathFromEditorPath(root, path) ?: return null
        if (relative.isEmpty()) return null
        validateSegments(relative) ?: return null
        val target = File(root, relative)
        // 编辑器可能刚从 FileAccess 读到内容，但发送给第三方 server 前必须确认仍是工作区内的真实普通文件：
        // 目录、已删除文件、以及经符号链接指向工作区外的路径一律不送。
        if (verifyFile && (!target.isFile || !isContained(root, relative))) return null
        val absolute = target.absolutePath
        val uri = serverUriForRelative(relative) ?: return null
        return LocalDocument(
            workspaceRoot = root,
            absolutePath = absolute,
            relativePath = relative,
            serverUri = uri,
            editorPath = "$EDITOR_WORKSPACE_PREFIX/$relative"
        )
    }

    /** attach 的词法文档在 IO 启动前复核：真实普通文件、未越界、URI 仍一致。 */
    fun validateLocalDocument(document: LocalDocument): Boolean {
        if (document.relativePath.isEmpty()) return false
        val root = normalizeRoot(document.workspaceRoot) ?: return false
        if (!File(root, document.relativePath).isFile) return false
        if (!isContained(root, document.relativePath)) return false
        return serverUriForRelative(document.relativePath) == document.serverUri
    }

    /**
     * 服务器返回的 URI → 编辑器可加载路径（`~/workspace/...`）。
     * 只接受 [SERVER_WORKSPACE_URI] 下的普通文件路径，并校验解析后仍在工作区内（防符号链接逃逸）。
     */
    fun editorPathForServerUri(workspaceRoot: String, uri: String): String? {
        val relative = relativePathForServerUri(workspaceRoot, uri) ?: return null
        return "$EDITOR_WORKSPACE_PREFIX/$relative"
    }

    /**
     * 服务器返回的 URI → 工作区相对路径。校验失败（跨工作区、authority、查询/片段、
     * 编码分隔符、`..`、NUL/控制字符、符号链接指向工作区外）时返回 null。
     */
    fun relativePathForServerUri(workspaceRoot: String, uri: String): String? {
        val root = normalizeRoot(workspaceRoot) ?: return null
        val parsed = parseServerUri(uri) ?: return null
        validateSegments(parsed) ?: return null
        if (!File(root, parsed).isFile || !isContained(root, parsed)) return null
        return parsed
    }

    /** 工作区相对路径 → 固定别名下的 file URI；非法路径返回 null。 */
    fun serverUriForRelative(relativePath: String): String? {
        val normalized = validateSegments(relativePath) ?: return null
        if (normalized.isEmpty()) return null
        return runCatching {
            // 空 authority 让 URI 直接生成标准 file:///；toASCIIString 强制 Unicode/空格/%/# 按 RFC 3986 百分号编码。
            URI("file", "", "$SERVER_WORKSPACE_PATH/$normalized", null).toASCIIString()
        }.getOrNull()
    }

    /** URI 是否恰好是（或位于）服务器工作区别名下。 */
    fun isServerWorkspaceUri(uri: String): Boolean {
        val parsed = parseServerUri(uri) ?: return false
        return parsed.isNotEmpty()
    }

    fun isTooLarge(text: String): Boolean = utf8ByteLengthExceeds(text, MAX_FILE_BYTES)

    /**
     * 不复制整段字符串，按 UTF-8 字节数判断是否超过上限。
     * 未配对代理项按 UTF-8 替换字符（3 字节）计算，与实际编码结果一致。
     */
    fun utf8ByteLengthExceeds(text: String, maxBytes: Long): Boolean {
        if (maxBytes < 0) return true
        var bytes = 0L
        var i = 0
        while (i < text.length) {
            val c = text[i]
            bytes += when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                Character.isHighSurrogate(c) && i + 1 < text.length &&
                    Character.isLowSurrogate(text[i + 1]) -> {
                    i++
                    4
                }
                else -> 3
            }
            if (bytes > maxBytes) return true
            i++
        }
        return false
    }

    private fun normalizeRoot(rootPath: String, canonical: Boolean = true): String? {
        if (rootPath.isEmpty()) return null
        if (rootPath.any { it == '\u0000' || it == '\n' || it == '\r' }) return null
        if (rootPath.firstOrNull()?.isWhitespace() == true || rootPath.lastOrNull()?.isWhitespace() == true) {
            return null
        }
        val absolute = runCatching {
            if (canonical) File(rootPath).canonicalFile else File(rootPath).absoluteFile.normalize()
        }.getOrNull() ?: return null
        if (canonical && !absolute.isDirectory) return null
        return absolute.absolutePath.replace('\\', '/').trimEnd('/').ifEmpty { "/" }
    }

    private fun relativePathFromEditorPath(root: String, path: String): String? {
        // 与 WorkspacePathMapper 一致：路径首尾空白会被 FileAccess 裁掉，映射到错误文件时直接禁用 LSP。
        if (path != path.trim()) return null
        // 编辑器 path 只接受 FileAccess 认识的形式；file: URI 不作为普通路径隐式转换。
        if (path.startsWith("file:", ignoreCase = true)) return null
        // 这里的 # 是文件名的一部分；编辑器 path 不是 URI，不得按 fragment 截断。
        val raw = when {
            path.startsWith("$EDITOR_WORKSPACE_PREFIX/") ->
                path.removePrefix("$EDITOR_WORKSPACE_PREFIX/")
            path == EDITOR_WORKSPACE_PREFIX -> ""
            path.startsWith("$SERVER_WORKSPACE_PATH/") ->
                path.removePrefix("$SERVER_WORKSPACE_PATH/")
            path == SERVER_WORKSPACE_PATH -> ""
            path.startsWith("/") -> {
                val normalized = path.replace('\\', '/')
                val prefix = if (root == "/") "/" else "$root/"
                if (normalized == root) return ""
                if (!normalized.startsWith(prefix)) return null
                normalized.removePrefix(prefix)
            }
            else -> path
        }
        return validateSegments(raw)
    }

    /**
     * 只做一次标准 percent 解码，并拒绝编码后的 `/`、`\`、NUL 与任何非本地 authority。
     * 返回去除了固定别名前缀的相对路径（不包含首尾 `/`）。
     */
    private fun parseServerUri(value: String): String? {
        if (value.isEmpty() || value.startsWith("file://", ignoreCase = true).not()) return null
        val uri = try {
            URI(value)
        } catch (_: URISyntaxException) {
            return null
        }
        if (!uri.scheme.equals("file", ignoreCase = true)) return null
        if (uri.isOpaque) return null
        // file:///path 的 authority 为 null；file://host/path 的 authority 非空，一律拒绝。
        if (uri.rawAuthority != null) return null
        if (uri.rawQuery != null || uri.rawFragment != null || uri.rawUserInfo != null) return null

        val rawPath = uri.rawPath ?: return null
        val lowerRaw = rawPath.lowercase()
        if (ENCODED_SPECIALS.any { lowerRaw.contains(it) }) return null
        val decoded = try {
            uri.path
        } catch (_: IllegalArgumentException) {
            return null
        } ?: return null
        if (decoded.any { it == '\u0000' || it == '\\' || it.isISOControl() }) return null
        if (decoded == SERVER_WORKSPACE_PATH) return ""
        if (!decoded.startsWith("$SERVER_WORKSPACE_PATH/")) return null
        val relative = decoded.removePrefix("$SERVER_WORKSPACE_PATH/")
        return validateSegments(relative)
    }

    /**
     * 校验相对路径：拒绝空段（`//`）、`.`/`..`、首尾空白段、控制字符与反斜杠。
     * 返回规范化的 `/` 分隔相对路径；空路径表示工作区根。
     */
    private fun validateSegments(relativePath: String): String? {
        if (relativePath.indexOf('\u0000') >= 0) return null
        if (relativePath.contains('\\')) return null
        if (relativePath.any { it.isISOControl() }) return null
        if (relativePath.startsWith('/')) return null
        if (relativePath.isEmpty()) return ""
        val segments = relativePath.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        if (segments.any { it != it.trim() }) return null
        return segments.joinToString("/")
    }

    private fun isContained(root: String, relative: String): Boolean {
        if (relative.isEmpty()) return false
        val rootFile = File(root)
        val target = File(rootFile, relative)
        return try {
            val rootCanonical = rootFile.canonicalPath.trimEnd(File.separatorChar).ifEmpty { File.separator }
            val targetCanonical = target.canonicalPath
            val prefix = if (rootCanonical == File.separator) File.separator else "$rootCanonical${File.separator}"
            targetCanonical != rootCanonical && targetCanonical.startsWith(prefix)
        } catch (_: IOException) {
            false
        }
    }

    private val ENCODED_SPECIALS = listOf("%2f", "%5c", "%00", "%0a", "%0d")
}