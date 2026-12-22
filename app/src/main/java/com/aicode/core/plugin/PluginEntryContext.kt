package com.aicode.core.plugin

import kotlinx.serialization.json.JsonObject

/**
 * 槽位入口的调用上下文；不同槽位按需填字段。
 *
 * 页面通过 `aicode.context()` 读取；动作作为 handler 参数。路径统一使用当前执行环境的真实路径：
 * 本地模式为容器内路径，SSH 模式为远端路径。
 */
data class PluginEntryContext(
    val sessionId: String? = null,
    val path: String? = null,
    val isDirectory: Boolean? = null,
    val selection: String? = null,
    val language: String? = null,
    val lineStart: Int? = null,
    val lineEnd: Int? = null,
    /** 编辑器动作专用：宿主用来把返回的 edits 路由回发起动作的编辑器实例。 */
    val editorSessionId: String? = null,
    /** 编辑器动作专用：动作发起时的文档版本，插件原样回传，过期则拒绝写入。 */
    val documentVersion: Long? = null,
    /** 编辑器动作专用：选区起点的列号（1 基），用于构造精确的 edits。 */
    val startColumn: Int? = null,
    /** 编辑器动作专用：选区终点的列号（1 基，半开区间）。 */
    val endColumn: Int? = null,
    /** 选区超过传给插件的字符上限时，selection 会被截断；插件应拒绝写入。 */
    val selectionTruncated: Boolean = false,
    /** 编辑器动作专用：当前文档全文；超过传递上限时为 null。 */
    val documentText: String? = null,
    /** 当前文档超过传递上限，documentText 未传。 */
    val documentTruncated: Boolean = false,
    /** 编辑器动作专用：当前文档总行数（编辑器内容，不是磁盘）。 */
    val lineCount: Int? = null,
    /** 编辑器动作专用：当前文档是否有未保存修改。 */
    val dirty: Boolean = false,
    /** 聊天入口专用：当前会话用量，与面板脚本的 `context` 同构；`chat.input.toolbar` 填入，handler 以 `context` 收到。 */
    val dashboardContext: JsonObject? = null
)

/** 插件动作返回的一处文本替换；行列 1-based，end 为半开区间。 */
data class PluginTextEdit(
    val startLine: Int,
    val startColumn: Int,
    val endLine: Int,
    val endColumn: Int,
    val newText: String
)

/** 槽位动作的执行结果：提示文案、可选的编辑器修改，以及可选的卡片（Adaptive Card JSON，由宿主弹层渲染）。 */
data class PluginUiActionResult(
    val message: String? = null,
    val edits: List<PluginTextEdit> = emptyList(),
    val card: JsonObject? = null
)
