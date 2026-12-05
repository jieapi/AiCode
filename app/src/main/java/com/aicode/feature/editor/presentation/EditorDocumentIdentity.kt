package com.aicode.feature.editor.presentation

/**
 * 一次成功打开的文档身份。
 *
 * 不能只用内容/语法做编辑器 key：路径先变、旧内容后到，或同内容的不同文件，
 * 都会让 AndroidView 沿用上一条文档的 View/语言。后端与工作区也参与身份，
 * 避免刷新或切后端后把旧会话误当成当前文档。
 */
data class EditorDocumentIdentity(
    val backendInstanceId: String,
    val backendId: String,
    val environmentCacheKey: String,
    val workspaceInstanceId: String?,
    val workspacePath: String?,
    val path: String,
    val loadToken: Long
) {
    val id: String
        get() = buildString {
            append(backendInstanceId)
            append('\u0000')
            append(backendId)
            append('\u0000')
            append(environmentCacheKey)
            append('\u0000')
            append(workspaceInstanceId.orEmpty())
            append('\u0000')
            append(workspacePath.orEmpty())
            append('\u0000')
            append(path)
            append('\u0000')
            append(loadToken)
        }
}