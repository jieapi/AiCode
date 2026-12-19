package com.aicode.feature.settings.presentation

import com.aicode.R
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.model.CallSummary
import com.aicode.feature.agent.domain.model.DayCallStats
import com.aicode.feature.agent.domain.model.ModelCallStats
import com.aicode.feature.agent.domain.model.ProviderCallStats
import com.aicode.feature.agent.domain.model.RecentCallRecord
import com.aicode.feature.agent.domain.provider.model.ModelTestResult
import com.aicode.feature.agent.domain.skill.SkillImportReport
import com.aicode.feature.agent.domain.skill.SkillSaveError
import com.aicode.feature.agent.domain.skill.SkillScope
import com.aicode.feature.agent.domain.subagent.AgentDefinitionScope
import com.aicode.feature.agent.domain.subagent.AgentSaveError
import com.aicode.feature.agent.domain.subagent.InjectPart
import com.aicode.feature.settings.data.remote.UpdateAsset
import java.io.File

sealed class FetchState {
    object Idle : FetchState()
    object Loading : FetchState()
    data class Success(val models: List<String>, val debugInfo: ModelTestResult? = null) : FetchState()
    data class Error(val message: String, val debugInfo: ModelTestResult? = null) : FetchState()
}

/** 镜像下载页的完整 UI 状态：空闲 / 下载中（进度）/ 下载完成（可安装）/ 失败。 */
sealed interface ContainerImageDownloadUiState {
    data object Idle : ContainerImageDownloadUiState
    data class Downloading(
        val entryId: String,
        val name: String,
        val version: String,
        val sourceId: String,
        val bytesRead: Long,
        val totalBytes: Long
    ) : ContainerImageDownloadUiState
    data class Done(
        val entryId: String,
        val name: String,
        val version: String,
        val fileUri: String
    ) : ContainerImageDownloadUiState
    data class Error(val entryId: String, val message: String) : ContainerImageDownloadUiState
}

/** 重置容器的进行状态：重置中才有值，[deleted] 为已删除的文件与目录数。 */
data class ContainerResetUiState(val name: String, val deleted: Int)

data class McpAuthUiState(
    val serverName: String? = null,
    val inProgress: Boolean = false,
    val error: String? = null,
    val success: Boolean = false
)

data class McpImportUiState(
    val inProgress: Boolean = false,
    val error: String? = null,
    val importedCount: Int? = null
)

/** 检查更新弹窗状态（全局弹窗宿主在主页 AppNavigation 层渲染，自动/手动共用）。 */
sealed interface UpdateCheckUiState {
    data object Idle : UpdateCheckUiState
    data object Checking : UpdateCheckUiState
    data object UpToDate : UpdateCheckUiState

    /** 检测到新版本。[asset] 为该版本可下载的更新包；Release 没挂 APK 时为 null（只能去浏览器下载）。 */
    data class NewVersion(
        val latestTag: String,
        val changelog: String,
        val asset: UpdateAsset? = null
    ) : UpdateCheckUiState

    /** 正在下载更新包（关闭弹窗不中断，重开可见进度）。 */
    data class Downloading(
        val latestTag: String,
        val percent: Int,
        val downloaded: Long,
        val total: Long
    ) : UpdateCheckUiState

    /** 更新包已落盘并通过自检，等待拉起安装器。[needPermission] 为真表示还没授权安装未知应用。 */
    data class ReadyToInstall(
        val previous: NewVersion,
        val apk: File,
        val needPermission: Boolean
    ) : UpdateCheckUiState

    /** 下载或自检失败。[previous] 保留版本信息，供「重试」与「浏览器下载」继续使用。 */
    data class DownloadFailed(
        val previous: NewVersion,
        val message: String,
        /** 换镜像只影响下载来源；自检判定同版本/更旧时换镜像无用，不展示该提示。 */
        val showMirrorHint: Boolean = true
    ) : UpdateCheckUiState

    data class Error(val message: String) : UpdateCheckUiState
}

/** Token 统计周期：决定统计起始时间与趋势粒度（今天=小时粒度，其余=天粒度）。 */
enum class TokenStatsPeriod(val labelRes: Int, val startMillis: (Long) -> Long) {
    TODAY(R.string.settings_token_stats_period_today, { now ->
        java.util.Calendar.getInstance().apply {
            timeInMillis = now
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
    }),
    LAST_7_DAYS(R.string.settings_token_stats_period_7d, { now -> now - 7 * 86_400_000L }),
    LAST_30_DAYS(R.string.settings_token_stats_period_30d, { now -> now - 30 * 86_400_000L }),
    ALL(R.string.settings_token_stats_period_all, { 0L })
}

/** Token 统计页的完整 UI 状态，由周期 + 5 个聚合 Flow 组合而成。 */
data class TokenStatsUiState(
    val period: TokenStatsPeriod = TokenStatsPeriod.LAST_7_DAYS,
    val summary: CallSummary? = null,
    val trend: List<DayCallStats> = emptyList(),
    val providers: List<ProviderCallStats> = emptyList(),
    val models: List<ModelCallStats> = emptyList(),
    val recentCalls: List<RecentCallRecord> = emptyList(),
    /** 调用明细当前页（0 起）。 */
    val callsPage: Int = 0,
    /** 当前周期调用总数，供分页显示总页数。 */
    val callsTotal: Int = 0,
    /** 渠道当前页（0 起）。 */
    val providersPage: Int = 0,
    /** 渠道总数。 */
    val providersTotal: Int = 0,
    /** 模型当前页（0 起）。 */
    val modelsPage: Int = 0,
    /** 模型总数。 */
    val modelsTotal: Int = 0,
    /** 当前周期总费用（USD，渠道自定义单价优先，否则回退 models.dev 单价估算）。 */
    val totalCostUsd: Double = 0.0,
    /** 调用明细分页内每条记录的费用（key=记录 id，null=模型无单价）。 */
    val recentCallCosts: Map<Long, Double?> = emptyMap(),
    /** 筛选：指定供应商 ID（null 为不限）。 */
    val filterProviderId: String? = null,
    /** 筛选：指定模型名（null 为不限）。 */
    val filterModel: String? = null,
    val filterCallKind: String? = null,
    val filterCallStatus: String? = null,
    /** 可供筛选的供应商列表（id to 名称）。 */
    val availableProviders: List<Pair<String, String>> = emptyList(),
    /** 可供筛选的模型列表。 */
    val availableModels: List<String> = emptyList(),
    /** 各供应商 ID 对应的密钥/凭据数量。 */
    val providerKeyCounts: Map<String, Int> = emptyMap()
)

/** 技能列表页的 UI 状态：技能 + 来源作用域 + 启停状态。 */
data class SkillUiEntry(
    val name: String,
    val description: String,
    val scope: SkillScope,
    val disabled: Boolean,
    val instructions: String,
    /** 手写技能里的 `required_tools`，编辑页不展示，保存时原样写回。 */
    val requiredTools: List<String> = emptyList()
)

/** 子代理列表页的 UI 状态：定义内容 + 来源作用域 + 启停状态。 */
data class SubAgentUiEntry(
    val name: String,
    val description: String,
    val scope: AgentDefinitionScope,
    val disabled: Boolean,
    val providerId: String?,
    val model: String?,
    val reasoningEffort: String?,
    val mode: AgentMode?,
    val allowedTools: List<String>,
    val disallowedTools: List<String>,
    val inject: Set<InjectPart>,
    val prompt: String,
    val filePath: String?
)

/** 技能编辑页的保存结果：UI 据此决定是退回列表还是就地报错。 */
sealed interface SkillSaveState {
    data object Idle : SkillSaveState
    data object Saving : SkillSaveState
    data object Saved : SkillSaveState
    data class Failed(val error: SkillSaveError) : SkillSaveState
}

/** 技能导入的 UI 状态：空闲 / 导入中 / 完成（含结果报告）。 */
sealed interface SkillImportState {
    data object Idle : SkillImportState
    data object Running : SkillImportState
    data class Done(val report: SkillImportReport) : SkillImportState
}

/** 子代理编辑页的保存结果：UI 据此决定是退回列表还是就地报错。 */
sealed interface SubAgentSaveState {
    data object Idle : SubAgentSaveState
    data object Saving : SubAgentSaveState
    data object Saved : SubAgentSaveState
    data class Failed(val error: AgentSaveError) : SubAgentSaveState
}

