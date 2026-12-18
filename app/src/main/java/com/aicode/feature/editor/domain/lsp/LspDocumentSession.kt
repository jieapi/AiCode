package com.aicode.feature.editor.domain.lsp

import kotlinx.coroutines.flow.StateFlow

/** 一个编辑器文档的本地 LSP 会话；生命周期与当前 UI 句柄一致。 */
interface LspDocumentSession {
    val state: StateFlow<LspDocumentState>

    /** UI 每次改动只调用这里：非阻塞、不做 IO，立即让旧版本请求/诊断失效。 */
    fun changed(revision: Long)

    /** UI debounce 后从主线程取当前 buffer 调用；启动/失效时也应保存最新快照。 */
    suspend fun sync(text: String, revision: Long)

    /** 文件确实写盘成功后调用；传写入成功的快照，不能覆盖更新的未保存修改。 */
    suspend fun saved(text: String, revision: Long)

    suspend fun completion(
        text: String,
        revision: Long,
        position: LspPosition,
        triggerCharacter: String? = null
    ): List<LspCompletion>

    suspend fun hover(text: String, revision: Long, position: LspPosition): String?

    suspend fun definition(
        text: String,
        revision: Long,
        position: LspPosition
    ): List<LspNavigationTarget>

    /**
     * 必须由 UI 已确认选择，并带上用户确认时看到的插件安装修订号。修订号不匹配
     * （候选项在点击前被更新/替换）时拒绝，要求重新选择。
     */
    fun choose(serverId: String, expectedPluginRevision: String? = null)

    fun retry()

    /** 执行插件声明的安装命令；仅当当前状态提供安装入口时生效。 */
    fun install()

    fun prepareContainer()

    fun close()
}

/** 编辑器可加载的工作区路径（`~/workspace/...`）与 0-based UTF-16 位置。 */
data class LspNavigationTarget(val path: String, val position: LspPosition)

data class LspDocumentState(
    val status: LspStatus,
    val server: LspServerSpec? = null,
    val candidates: List<LspServerSpec> = emptyList(),
    val capabilities: LspCapabilities? = null,
    val diagnostics: List<LspDiagnostic> = emptyList(),
    val canPrepareContainer: Boolean = false,
    /** 当前 server 声明了安装命令，且缺少启动命令时可在状态条直接安装。 */
    val canInstallServer: Boolean = false,
    val installingServer: Boolean = false,
    val installServerFailed: Boolean = false,
    /** 最近一次安装失败的详情（退出码与截断输出）。 */
    val installServerMessage: String? = null
)

enum class LspStatus {
    /** 非本地后端、无匹配 server 或绑定/路径已失效；UI 应隐藏 LSP。 */
    UNAVAILABLE,
    DISABLED,
    CHOOSE_SERVER,
    NEEDS_CONTAINER,
    STARTING,
    READY,
    FAILED,
    PAUSED,
    TOO_LARGE,
    MISSING_COMMAND
}
