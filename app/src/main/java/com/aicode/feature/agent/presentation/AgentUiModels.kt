package com.aicode.feature.agent.presentation

import androidx.compose.runtime.Immutable
import com.aicode.feature.agent.domain.model.AgentAttachment
import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.model.AgentUIMessage
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.model.GoalStatus
import com.aicode.feature.agent.domain.provider.RetryErrorInfo
import com.aicode.feature.agent.domain.session.external.ExternalSessionSummary
import com.aicode.core.workspace.FileEntry
import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.core.workspace.model.WorkspaceType

/**
 * 侧边栏文件树的根节点：工作区根与当前容器根各一个。
 * 根节点不可重命名/删除，只能在其下新建。
 */
@Immutable
sealed interface FileTreeRoot {
    /** 根节点显示名。 */
    val label: String

    /** 拖拽排序与节点 key 用的稳定标识。 */
    val key: String

    /** 工作区根：显示名固定为 `workspace`，对应容器路径 `~/workspace`。 */
    data object Workspace : FileTreeRoot {
        override val label: String = "workspace"
        override val key: String = "workspace"
    }

    /**
     * 用户通过文件树「+」挂载的本机文件夹（宿主真实目录），自动挂到容器内 [mountPath]（`/mnt/<名称>`）。
     * 与工作区/容器不同，它不随执行模式变化：远程模式下仍读写当前设备上的目录。
     */
    data class LocalFolder(val hostPath: String, val mountPath: String) : FileTreeRoot {
        override val label: String =
            mountPath.trimEnd('/').substringAfterLast('/').ifBlank { mountPath }
        override val key: String = "local:$hostPath"
    }

    /** 用户从容器内挑选目录挂成的根快捷入口；按执行后端实例隔离。 */
    data class ContainerFolder(val path: String, val scope: String? = null) : FileTreeRoot {
        override val label: String =
            path.trimEnd('/').substringAfterLast('/').ifBlank { path }
        override val key: String = if (scope.isNullOrEmpty()) "containerFolder:$path"
        else "containerFolder:$scope:$path"
    }

    /** 通过系统目录选择器挂载的 SAF 目录；无宿主路径，不绑定容器，经 ContentResolver 读写。 */
    data class SafFolder(val path: String, val uri: String) : FileTreeRoot {
        override val label: String =
            path.trimEnd('/').substringAfterLast('/').ifBlank { path }
        override val key: String = "saf:$path"
    }

    /**
     * 当前容器根，对应容器内 `/`。
     * 图标与「容器与镜像」列表一致：[osId] 识别到系统时用该系统 logo，
     * 未识别时 [remote] 为真用服务器图标、为假用硬盘图标。
     */
    data class Container(
        override val label: String,
        val osId: String?,
        val remote: Boolean
    ) : FileTreeRoot {
        override val key: String = "container"
    }
}

/**
 * 侧边栏文件树的一个可见节点（已按展开状态扁平化，携带 [depth] 供 UI 缩进）。
 * 从工作区根与当前容器根就地展开：只有 [FileBrowseState.Success] 里出现的节点才是当前可见的。
 */
@Immutable
data class FileTreeNode(
    val entry: FileEntry,
    /** 容器绝对路径（如 `~/workspace/app/src`、`/etc/apk`）；根节点为其根路径（`~/workspace`、`/`）。 */
    val path: String,
    /** 列表项的稳定 key：根节点用 [FileTreeRoot.key]，子节点按「所在根 + 路径」区分，避免路径重复时 key 冲突。 */
    val key: String,
    /** 缩进层级：根为 0，其直接子项为 1，依此类推。 */
    val depth: Int,
    /** 根节点信息；非根节点为 null。 */
    val root: FileTreeRoot? = null,
    /** 目录是否已展开；非目录恒为 false。 */
    val isExpanded: Boolean,
    /** 展开该目录时读取子项失败（如权限不足）；工作区根读取失败走 [FileBrowseState.Error]。 */
    val hasError: Boolean = false,
    /** 被工作区根 .gitignore 命中：UI 以橙色弱化显示（类 VSCode）。 */
    val ignored: Boolean = false
)

/** 文件浏览剪切板：一次只能持有一项，复制或剪切后待粘贴。 */
@Immutable
data class BrowseClipboard(
    /** 源条目所在目录路径。 */
    val sourcePath: String,
    /** 源条目显示名（UI 提示用）。 */
    val sourceName: String,
    /** 是否剪切（粘贴成功后删除源）。 */
    val isCut: Boolean,
    /** 复制/剪切发生时的工作区 ref；切区后旧剪贴板作废。 */
    val workspaceRef: WorkspaceRef? = null,
    val workspacePath: String = ""
)

/** 单轮工作流的最终结果状态（供 [AgentUIState.Result] 使用）。 */
enum class WorkflowStatus {
    SUCCESS, PARTIAL_SUCCESS, FAILED, CANCELLED
}

sealed class AgentUIState {
    object Idle : AgentUIState()
    object Loading : AgentUIState()
    object Streaming : AgentUIState()
    data class Result(val status: WorkflowStatus) : AgentUIState()
    data class Error(val message: String) : AgentUIState()
}

/** 侧边栏「文件」Tab 的文件树读取状态。远程模式走 SFTP/exec，读取可能失败或较慢，故区分三态。 */
sealed interface FileBrowseState {
    data object Loading : FileBrowseState
    data class Success(val nodes: List<FileTreeNode>) : FileBrowseState
    data class Error(val detail: String?) : FileBrowseState
}

/** 侧边栏按执行后端的可见工作区分组；[sessions] 为该工作区的根会话，[externalSessions] 为归属到它且能对应已注册工作区的外部会话。 */
@Immutable
data class WorkspaceSessionGroup(
    val ref: WorkspaceRef,
    val name: String,
    val path: String,
    val type: WorkspaceType = WorkspaceType.INTERNAL,
    val available: Boolean = true,
    val sessions: List<ChatSession> = emptyList(),
    val externalSessions: List<ExternalSessionSummary> = emptyList(),
    val worktreeParentPath: String? = null
)

/** 一条聊天记录搜索命中：会话标题 + 消息片段，供侧边栏结果行展示。 */
@Immutable
data class ChatSearchHit(
    val sessionId: String,
    val sessionTitle: String,
    val messageId: String,
    /** 命中词为中心的正文片段（已折叠换行空白，两端按需加省略号）。 */
    val snippet: String,
    val timestamp: Long,
    /** 命中会话所属工作区；legacy 记录无 ref，只能按 [workspacePath] 匹配。 */
    val workspaceRef: WorkspaceRef? = null,
    val workspacePath: String = ""
)

/** 侧边栏聊天记录搜索状态：当前关键词与命中的扁平结果（按时间倒序）。 */
@Immutable
data class ChatSearchState(
    val query: String = "",
    val loading: Boolean = false,
    val hits: List<ChatSearchHit> = emptyList()
)

/**
 * 单次 LLM 请求完成事件（含当次消耗的 Token）。
 */
@Immutable
data class LlmCallEvent(
    val sessionId: String,
    val inputTokens: Int,
    val outputTokens: Int,
    val cachedTokens: Int = 0,
    val timestamp: Long = System.currentTimeMillis()
)

/**
 * 网络请求重试状态（仅用于 UI 实时展示「正在重试 (N/M)...」提示）。
 * [error] 为触发重试的错误摘要，UI 据此展示具体原因（如 429/500/网络断开）。
 * 与 [AgentUIState] 解耦：重试是 Streaming 的子状态，不改变顶层 agent 状态机。
 */
@Immutable
data class RetryState(val attempt: Int, val maxRetries: Int, val error: RetryErrorInfo? = null)

@Immutable
data class RequestQueueState(val requestsAhead: Int)

/**
 * 多 Key 自动切换状态（仅用于 UI 实时展示「已切换到第 N/M 个 Key」提示）。
 * 只在切换后重发前短暂存在，重新出内容或本轮结束即清除。
 */
@Immutable
data class KeySwitchState(val newIndex: Int, val total: Int)

@Immutable
data class StreamingAssistantMessage(
    val sessionId: String,
    val messageId: String,
    val content: String = "",
    val reasoning: String = "",
    val settled: Boolean = false,
    val reasoningStartMs: Long? = null,
    val reasoningEndMs: Long? = null,
    val persisted: Boolean = false
)

/**
 * 一次会话消息查询的结果快照。
 * - [sessionId]：这批消息所属会话；null 表示当前还没有解析出会话（冷启动中）。
 * - [messages]：已过滤、可直接渲染的消息列表。
 * - [loaded]：是否已经从数据库读到该会话的数据，用以区分「加载中」与「空会话」。
 */
@Immutable
data class ChatMessagesState(
    val sessionId: String?,
    val messages: List<AgentUIMessage>,
    val loaded: Boolean,
    val hasMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    /** 这批消息对应的分页上限；每次补载完成都会变，哪怕补载的行全被过滤、可见消息数没变。 */
    val limit: Int = 0
)

/**
 * 「不出墨」的码点：虽非空白、也不属格式(Cf)/控制(Cc)，却渲染为零宽或纯空白。
 * 关键是 Hangul filler 一族——它们的 Unicode 类别是 Lo(其他字母)，所以**任何按类别判定的
 * 方案都抓不到**，必须显式列举。这是上一版「只过滤 Cf/Cc」修复失效的真正原因：部分模型在
 * 纯工具调用轮次吐出 U+3164 等填充字符，每调一次工具就漏出一个空气泡。
 */
internal val BLANK_GLYPH_CODE_POINTS: Set<Char> = setOf(
    0x115F, 0x1160, 0x3164, 0xFFA0, // Hangul filler（Lo，零宽，按类别抓不到）
    0x2800,                         // Braille pattern blank（So，纯空点）
    0x034F,                         // 组合用字位连接符 CGJ
    0x17B4, 0x17B5,                 // Khmer 固有元音（零宽）
    0x2060, 0xFEFF,                 // 词连接符 / BOM（Cf，冗余兜底）
    0x200B, 0x200C, 0x200D,         // 零宽空格 / ZWNJ / ZWJ（Cf，冗余兜底）
).mapTo(HashSet()) { it.toChar() }

/**
 * 文本是否含「可见(出墨)」内容。判定 = 至少有一个字符既非空白、又不属不可见类别(Cf/Cc/代理)、
 * 也不在 [BLANK_GLYPH_CODE_POINTS] 黑名单内。比 [CharSequence.isBlank] 严格得多：
 * 后者只把 whitespace 当空，会让零宽/填充字符漏出空白气泡。
 * 这是「是否渲染助手气泡」的唯一关门，持久化归一化与各渲染/过滤层共用它，改此一处即全链路生效。
 * 注意：保留代理对(emoji 等)与普通可见字符；零宽连接符 ZWJ 只在「整条文本是否为空」上当空，
 * 不会从展示文本里被剔除，故 emoji 连字序列不受影响。
 */
fun CharSequence.hasVisibleContent(): Boolean {
    var i = 0
    while (i < length) {
        val ch = get(i)
        if (!ch.isWhitespace() && ch.category != CharCategory.FORMAT &&
            ch.category != CharCategory.CONTROL && ch !in BLANK_GLYPH_CODE_POINTS
        ) {
            // 代理区划（emoji 所在补全平面）仅在成对的合法高/低代理时算可见，孤立或残缺代理仍判空
            if (ch.category != CharCategory.SURROGATE) return true
            if (Character.isHighSurrogate(ch) && i + 1 < length && Character.isLowSurrogate(get(i + 1))) return true
        }
        i++
    }
    return false
}

/**
 * 运行中工具的实时累积输出。仅存内存、不落库：用于在该工具消息气泡里实时叠加显示
 * 命令逐行 stdout；命令结束后清空，最终完整结果走正常 persist 落库。
 */
@Immutable
data class RunningToolOutput(val messageId: String, val text: String, val toolName: String = "", val toolArgs: String = "")

data class QueuedRequest(
    val id: String,
    val request: String,
    val createdAt: Long = System.currentTimeMillis(),
    val modelRequest: String = request,
    val currentFile: String?,
    val selectedCode: String?,
    val projectRoot: String,
    val inputImages: List<AgentImage> = emptyList(),
    val inputAttachments: List<AgentAttachment> = emptyList(),
    val isAutoTrigger: Boolean = false,
    /** 是否把本轮用户消息落库；goal 续跑等内部轮次置 false，避免污染会话历史。 */
    val persistUserMessage: Boolean = true
)

/** 会话级持续目标（goal）的 UI 快照：文本、状态与已续跑轮数。 */
@Immutable
data class SessionGoalUi(
    val text: String,
    val status: GoalStatus,
    val turnCount: Int
)

/** 子代理卡片的运行状态。卡片主体从工具结果渲染，这里只补「本进程内才知道」的实时信息。 */
enum class SubAgentCardStatus { RUNNING, COMPLETED, FAILED, STOPPED }

/**
 * 某个子代理的实时卡片状态（按子会话 id 索引）。
 *
 * 仅存内存：进程重启后历史消息里的卡片回退为静态展示（agent、任务、档位与模型仍能从工具结果解析），
 * 不会显示一个假的「运行中」。
 *
 * @property excerpt 完成时的结果摘要，与完成通知里的是同一份（[com.aicode.feature.agent.domain.subagent.SubAgentDigester] 产出）。
 * @property changedFiles 子代理改过的文件，卡片上以 chips 展示。
 * @property elapsedMs 从派发到结束的耗时；运行中为 null。
 */
@Immutable
data class SubAgentCardState(
    val subSessionId: String,
    val agentName: String? = null,
    val title: String = "",
    val status: SubAgentCardStatus = SubAgentCardStatus.RUNNING,
    val excerpt: String? = null,
    val changedFiles: List<String> = emptyList(),
    val elapsedMs: Long? = null,
    val startedAt: Long = System.currentTimeMillis()
)
