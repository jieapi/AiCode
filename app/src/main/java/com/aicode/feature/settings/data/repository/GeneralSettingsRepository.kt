package com.aicode.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aicode.core.datastore.preferencesCorruptionHandler
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.preferences.AgentRuntimeSettings
import com.aicode.feature.agent.domain.preferences.SessionModeMemory
import com.aicode.feature.agent.domain.provider.RetryBackoff
import com.aicode.feature.execution.domain.DEFAULT_SFTP_CHANNEL_LIMIT
import com.aicode.feature.settings.domain.model.DefaultSessionMode
import com.aicode.feature.settings.domain.model.StartupSessionMode
import com.aicode.feature.settings.domain.model.explicitMode
import com.aicode.feature.settings.domain.model.resolveNewSessionMode
import com.aicode.feature.workspace.domain.WorkspaceRemovalSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.generalDataStore by preferencesDataStore(
    name = "general_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/** 远程模式下并发的 SFTP 通道上限范围；默认值见 execution 的 [com.aicode.feature.execution.domain.SshTuning]。 */
internal const val MIN_SFTP_CHANNEL_LIMIT = 1
internal const val MAX_SFTP_CHANNEL_LIMIT = 20

/** 重试基础延迟与最大延迟的可调上限（秒）。 */
internal const val MAX_RETRY_DELAY_SEC = 3600

/** 重试退避首次等待默认 1 秒、单次上限默认 10 秒，与 DEFAULT_RETRY_BACKOFF 一致。 */
internal const val DEFAULT_RETRY_BASE_DELAY_SEC = 1
internal const val DEFAULT_RETRY_MAX_DELAY_SEC = 10

/** 每个会话同时运行的子代理上限：默认 20，可调范围 1..100。 */
internal const val DEFAULT_SUBAGENT_MAX_RUNNING = 20
internal const val MIN_SUBAGENT_MAX_RUNNING = 1
internal const val MAX_SUBAGENT_MAX_RUNNING = 100

/**
 * 「偏好设置」里的用户偏好。
 *
 * 包括：拉取模型成功后是否自动移除远端已不存在的本地模型（默认开启）、
 * 启动时进入新会话还是最近会话（默认新开会话）、新会话的初始模式（默认 BUILD，可选 PLAN / AUTO 或记住上次手动切换的模式）、
 * 首字 / 数据块间隔超时（秒）、
 * 网络请求的最大重试次数（默认 6）与重试退避的基础 / 最大延迟（默认 1 秒 / 10 秒）、回车发送、思考卡片是否默认展开（默认开启）、
 * 自动压缩阈值、sendFile 单个文件大小上限（默认 100MB）、
 * 移除外部本地工作区时是否一并删除其聊天记录（默认关闭）、
 * 远程模式下并发的 SFTP 通道上限（默认 3），
 * 以及每个会话同时运行的子代理上限（默认 20）。
 * DataStore 用法与 [KeepaliveSettingsRepository] 一致。
 */
@Singleton
class GeneralSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) : AgentRuntimeSettings, WorkspaceRemovalSettings, SessionModeMemory {
    private companion object {
        val AUTO_REMOVE_STALE_MODELS_KEY = booleanPreferencesKey("auto_remove_stale_models")
        val STARTUP_SESSION_MODE_KEY = stringPreferencesKey("startup_session_mode")
        val DEFAULT_SESSION_MODE_KEY = stringPreferencesKey("default_session_mode")
        val LAST_SESSION_MODE_KEY = stringPreferencesKey("last_session_mode")
        val FIRST_BYTE_TIMEOUT_SEC_KEY = intPreferencesKey("first_byte_timeout_sec")
        val STREAM_IDLE_TIMEOUT_SEC_KEY = intPreferencesKey("stream_idle_timeout_sec")
        val MAX_NETWORK_RETRIES_KEY = intPreferencesKey("max_network_retries")
        val RETRY_BASE_DELAY_SEC_KEY = intPreferencesKey("retry_base_delay_sec")
        val RETRY_MAX_DELAY_SEC_KEY = intPreferencesKey("retry_max_delay_sec")
        val SFTP_CHANNEL_LIMIT_KEY = intPreferencesKey("sftp_channel_limit")
        val SUBAGENT_MAX_RUNNING_KEY = intPreferencesKey("subagent_max_running")
        val ENTER_TO_SEND_KEY = booleanPreferencesKey("enter_to_send")
        val AUTO_EXPAND_REASONING_KEY = booleanPreferencesKey("auto_expand_reasoning")
        val COMPACTION_THRESHOLD_PERCENT_KEY = intPreferencesKey("compaction_threshold_percent")
        val SENDFILE_MAX_SIZE_MB_KEY = intPreferencesKey("sendfile_max_size_mb")
        val GOAL_MAX_TURNS_KEY = intPreferencesKey("goal_max_turns")
        val GOAL_MAX_TOKENS_KEY = intPreferencesKey("goal_max_tokens")
        val DELETE_EXTERNAL_WORKSPACE_SESSIONS_KEY = booleanPreferencesKey("delete_external_workspace_sessions")
        /** 「提示词」页使用说明公告已展示内容的哈希；无值或与当前内容哈希不一致时重新弹出。 */
        val PROMPTS_ANNOUNCEMENT_SHOWN_HASH_KEY = stringPreferencesKey("prompts_announcement_shown_hash")

        /** 首字超时默认 5 分钟，与原硬编码值一致。 */
        const val DEFAULT_FIRST_BYTE_TIMEOUT_SEC = 300

        /** 数据块间隔超时默认 5 分钟：服务端静默时能自行断开并重试，避免本轮永久停在「执行中」。 */
        const val DEFAULT_STREAM_IDLE_TIMEOUT_SEC = 300

        /** 网络重试次数默认 6，与原硬编码值一致。 */
        const val DEFAULT_MAX_NETWORK_RETRIES = 6

        /** 自动压缩阈值默认 85%。 */
        const val DEFAULT_COMPACTION_THRESHOLD_PERCENT = 85

        /** sendFile 单个文件大小上限默认 100MB，与原硬编码值一致。 */
        const val DEFAULT_SENDFILE_MAX_SIZE_MB = 100

        /** goal 自主循环最大续跑轮数默认 50。 */
        const val DEFAULT_GOAL_MAX_TURNS = 50

        /** goal 自主循环 token 预算默认 500k（按输入+输出累计）。 */
        const val DEFAULT_GOAL_MAX_TOKENS = 500_000
    }

    /** 拉取模型后自动对齐本地列表的开关流；未设置时回退到 true（默认开启）。 */
    val autoRemoveStaleModelsFlow: Flow<Boolean> =
        context.generalDataStore.data.map { it[AUTO_REMOVE_STALE_MODELS_KEY] ?: true }

    suspend fun setAutoRemoveStaleModels(enabled: Boolean) {
        context.generalDataStore.edit { it[AUTO_REMOVE_STALE_MODELS_KEY] = enabled }
    }

    /** 启动时会话偏好流；未设置或值无法识别时回退到 [StartupSessionMode.NEW_SESSION]。 */
    val startupSessionModeFlow: Flow<StartupSessionMode> = context.generalDataStore.data.map { prefs ->
        when (prefs[STARTUP_SESSION_MODE_KEY]) {
            StartupSessionMode.RECENT_SESSION.name -> StartupSessionMode.RECENT_SESSION
            else -> StartupSessionMode.NEW_SESSION
        }
    }

    suspend fun setStartupSessionMode(mode: StartupSessionMode) {
        context.generalDataStore.edit { it[STARTUP_SESSION_MODE_KEY] = mode.name }
    }

    /** 切换到工作区前读一次偏好，避免在会话初始化路径上多开一条收集流。 */
    override suspend fun startupSessionMode(): StartupSessionMode = startupSessionModeFlow.first()

    /** 备份快照：当前自动对齐开关。 */
    suspend fun autoRemoveStaleModelsSnapshot(): Boolean = autoRemoveStaleModelsFlow.first()

    /** 备份快照：当前启动时会话偏好名。 */
    suspend fun startupSessionModeSnapshot(): String = startupSessionModeFlow.first().name

    /** 从备份还原自动对齐开关。 */
    suspend fun restoreAutoRemoveStaleModels(enabled: Boolean) = setAutoRemoveStaleModels(enabled)

    /** 从备份还原启动时会话偏好；旧备份无此字段（null）或值无法识别时回退新开会话。 */
    suspend fun restoreStartupSessionMode(mode: String?) {
        setStartupSessionMode(
            StartupSessionMode.entries.firstOrNull { it.name == mode } ?: StartupSessionMode.NEW_SESSION
        )
    }

    /** 新会话初始模式偏好流；未设置或值无法识别时回退到 [DefaultSessionMode.BUILD]。 */
    val defaultSessionModeFlow: Flow<DefaultSessionMode> = context.generalDataStore.data.map { prefs ->
        DefaultSessionMode.entries.firstOrNull { it.name == prefs[DEFAULT_SESSION_MODE_KEY] } ?: DefaultSessionMode.BUILD
    }

    suspend fun setDefaultSessionMode(mode: DefaultSessionMode) {
        context.generalDataStore.edit { it[DEFAULT_SESSION_MODE_KEY] = mode.name }
    }

    /** 用户上次在工具栏手动切到的模式；从未切换过或值无法识别时为 null。 */
    private val lastSessionModeFlow: Flow<AgentMode?> = context.generalDataStore.data.map { prefs ->
        AgentMode.entries.firstOrNull { it.name == prefs[LAST_SESSION_MODE_KEY] }
    }

    /** 新建会话前读取一次初始模式。 */
    override suspend fun newSessionMode(): AgentMode =
        resolveNewSessionMode(defaultSessionModeFlow.first(), lastSessionModeFlow.first())

    /** 偏好里显式固定的新会话模式；「记住上次选择」时为 null。 */
    override suspend fun explicitSessionMode(): AgentMode? = defaultSessionModeFlow.first().explicitMode()

    /** 用户在工具栏手动切换模式后记录，供「记住上次选择」沿用。 */
    override suspend fun rememberUserMode(mode: AgentMode) {
        context.generalDataStore.edit { it[LAST_SESSION_MODE_KEY] = mode.name }
    }

    /** 备份快照：当前新会话初始模式偏好名。 */
    suspend fun defaultSessionModeSnapshot(): String = defaultSessionModeFlow.first().name

    /** 从备份还原新会话初始模式；旧备份无此字段（null）或值无法识别时回退 BUILD。 */
    suspend fun restoreDefaultSessionMode(mode: String?) {
        setDefaultSessionMode(DefaultSessionMode.entries.firstOrNull { it.name == mode } ?: DefaultSessionMode.BUILD)
    }

    /** 首字超时（秒）；0 表示不限制，未设置时回退到 300 秒。 */
    val firstByteTimeoutSecFlow: Flow<Int> = context.generalDataStore.data.map {
        (it[FIRST_BYTE_TIMEOUT_SEC_KEY] ?: DEFAULT_FIRST_BYTE_TIMEOUT_SEC).coerceAtLeast(0)
    }

    /** 流式响应相邻数据块间隔超时（秒）；0 表示不限制，未设置时回退到 300 秒。 */
    val streamIdleTimeoutSecFlow: Flow<Int> = context.generalDataStore.data.map {
        (it[STREAM_IDLE_TIMEOUT_SEC_KEY] ?: DEFAULT_STREAM_IDLE_TIMEOUT_SEC).coerceAtLeast(0)
    }

    suspend fun setFirstByteTimeoutSec(sec: Int) {
        context.generalDataStore.edit { it[FIRST_BYTE_TIMEOUT_SEC_KEY] = sec.coerceAtLeast(0) }
    }

    suspend fun setStreamIdleTimeoutSec(sec: Int) {
        context.generalDataStore.edit { it[STREAM_IDLE_TIMEOUT_SEC_KEY] = sec.coerceAtLeast(0) }
    }

    /** 装配 provider 前读取一次首字超时（毫秒）；0 表示不限制。 */
    override suspend fun firstByteTimeoutMs(): Long = firstByteTimeoutSecFlow.first() * 1000L

    /** 装配 provider 前读取一次数据块间隔超时（毫秒）；0 表示不限制。 */
    override suspend fun streamIdleTimeoutMs(): Long = streamIdleTimeoutSecFlow.first() * 1000L

    /** 备份快照：两个超时设置（秒）。 */
    suspend fun firstByteTimeoutSecSnapshot(): Int = firstByteTimeoutSecFlow.first()

    suspend fun streamIdleTimeoutSecSnapshot(): Int = streamIdleTimeoutSecFlow.first()

    suspend fun restoreFirstByteTimeoutSec(sec: Int) = setFirstByteTimeoutSec(sec)

    suspend fun restoreStreamIdleTimeoutSec(sec: Int) = setStreamIdleTimeoutSec(sec)

    /** 网络请求最大重试次数（不含首次请求）；0 表示不重试，未设置时回退到 6。 */
    val maxNetworkRetriesFlow: Flow<Int> = context.generalDataStore.data.map {
        (it[MAX_NETWORK_RETRIES_KEY] ?: DEFAULT_MAX_NETWORK_RETRIES).coerceAtLeast(0)
    }

    suspend fun setMaxNetworkRetries(count: Int) {
        context.generalDataStore.edit { it[MAX_NETWORK_RETRIES_KEY] = count.coerceAtLeast(0) }
    }

    /** 远程模式下并发的 SFTP 通道数上限；未设置时回退到 [DEFAULT_SFTP_CHANNEL_LIMIT]。 */
    val sftpChannelLimitFlow: Flow<Int> = context.generalDataStore.data.map {
        (it[SFTP_CHANNEL_LIMIT_KEY] ?: DEFAULT_SFTP_CHANNEL_LIMIT)
            .coerceIn(MIN_SFTP_CHANNEL_LIMIT, MAX_SFTP_CHANNEL_LIMIT)
    }

    suspend fun setSftpChannelLimit(limit: Int) {
        context.generalDataStore.edit {
            it[SFTP_CHANNEL_LIMIT_KEY] = limit.coerceIn(MIN_SFTP_CHANNEL_LIMIT, MAX_SFTP_CHANNEL_LIMIT)
        }
    }

    /** 每个会话同时运行的子代理上限；未设置时回退到 [DEFAULT_SUBAGENT_MAX_RUNNING]。 */
    val subagentMaxRunningFlow: Flow<Int> = context.generalDataStore.data.map {
        (it[SUBAGENT_MAX_RUNNING_KEY] ?: DEFAULT_SUBAGENT_MAX_RUNNING)
            .coerceIn(MIN_SUBAGENT_MAX_RUNNING, MAX_SUBAGENT_MAX_RUNNING)
    }

    suspend fun setSubagentMaxRunning(limit: Int) {
        context.generalDataStore.edit {
            it[SUBAGENT_MAX_RUNNING_KEY] = limit.coerceIn(MIN_SUBAGENT_MAX_RUNNING, MAX_SUBAGENT_MAX_RUNNING)
        }
    }

    /** 派发子代理前读取一次并发上限。 */
    override suspend fun subagentMaxRunning(): Int = subagentMaxRunningFlow.first()

    /** 装配 provider 前读取一次最大重试次数。 */
    override suspend fun maxNetworkRetries(): Int = maxNetworkRetriesFlow.first()

    /** 备份快照：最大重试次数。 */
    suspend fun maxNetworkRetriesSnapshot(): Int = maxNetworkRetriesFlow.first()

    suspend fun restoreMaxNetworkRetries(count: Int) = setMaxNetworkRetries(count)

    /** 重试退避的首次等待（秒），之后逐次翻倍；未设置时回退到 1。 */
    val retryBaseDelaySecFlow: Flow<Int> = context.generalDataStore.data.map {
        (it[RETRY_BASE_DELAY_SEC_KEY] ?: DEFAULT_RETRY_BASE_DELAY_SEC).coerceIn(0, MAX_RETRY_DELAY_SEC)
    }

    /** 重试退避的单次等待上限（秒）；未设置时回退到 10。 */
    val retryMaxDelaySecFlow: Flow<Int> = context.generalDataStore.data.map {
        (it[RETRY_MAX_DELAY_SEC_KEY] ?: DEFAULT_RETRY_MAX_DELAY_SEC).coerceIn(0, MAX_RETRY_DELAY_SEC)
    }

    suspend fun setRetryBaseDelaySec(sec: Int) {
        context.generalDataStore.edit { it[RETRY_BASE_DELAY_SEC_KEY] = sec.coerceIn(0, MAX_RETRY_DELAY_SEC) }
    }

    suspend fun setRetryMaxDelaySec(sec: Int) {
        context.generalDataStore.edit { it[RETRY_MAX_DELAY_SEC_KEY] = sec.coerceIn(0, MAX_RETRY_DELAY_SEC) }
    }

    /** 装配 provider 前读取一次重试退避参数（毫秒）。 */
    override suspend fun retryBackoff(): RetryBackoff = RetryBackoff(
        baseDelayMs = retryBaseDelaySecFlow.first() * 1000L,
        maxDelayMs = retryMaxDelaySecFlow.first() * 1000L
    )

    /** 备份快照：重试退避的基础 / 最大延迟（秒）。 */
    suspend fun retryBaseDelaySecSnapshot(): Int = retryBaseDelaySecFlow.first()

    suspend fun retryMaxDelaySecSnapshot(): Int = retryMaxDelaySecFlow.first()

    suspend fun restoreRetryBaseDelaySec(sec: Int) = setRetryBaseDelaySec(sec)

    suspend fun restoreRetryMaxDelaySec(sec: Int) = setRetryMaxDelaySec(sec)

    /** 回车键是否直接发送消息；默认关闭（回车换行，由发送按钮发送）。 */
    val enterToSendFlow: Flow<Boolean> =
        context.generalDataStore.data.map { it[ENTER_TO_SEND_KEY] ?: false }

    suspend fun setEnterToSend(enabled: Boolean) {
        context.generalDataStore.edit { it[ENTER_TO_SEND_KEY] = enabled }
    }

    /** 思考卡片是否默认展开正文；默认开启。 */
    override val autoExpandReasoningFlow: Flow<Boolean> =
        context.generalDataStore.data.map { it[AUTO_EXPAND_REASONING_KEY] ?: true }

    suspend fun setAutoExpandReasoning(enabled: Boolean) {
        context.generalDataStore.edit { it[AUTO_EXPAND_REASONING_KEY] = enabled }
    }

    /** 自动压缩触发阈值（上下文窗口的百分比）；默认 90，限定 1..100。 */
    val compactionThresholdPercentFlow: Flow<Int> = context.generalDataStore.data.map {
        (it[COMPACTION_THRESHOLD_PERCENT_KEY] ?: DEFAULT_COMPACTION_THRESHOLD_PERCENT).coerceIn(1, 100)
    }

    suspend fun setCompactionThresholdPercent(percent: Int) {
        context.generalDataStore.edit { it[COMPACTION_THRESHOLD_PERCENT_KEY] = percent.coerceIn(1, 100) }
    }

    /** 压缩前读取一次触发阈值百分比。 */
    override suspend fun compactionThresholdPercent(): Int = compactionThresholdPercentFlow.first()

    /** 备份快照：回车发送开关与压缩阈值。 */
    suspend fun enterToSendSnapshot(): Boolean = enterToSendFlow.first()

    suspend fun compactionThresholdPercentSnapshot(): Int = compactionThresholdPercentFlow.first()

    suspend fun restoreEnterToSend(enabled: Boolean) = setEnterToSend(enabled)

    suspend fun restoreCompactionThresholdPercent(percent: Int) = setCompactionThresholdPercent(percent)

    /** sendFile 单个文件大小上限（MB）；默认 100，下限 1，不设上限。 */
    override val sendFileMaxSizeMbFlow: Flow<Int> = context.generalDataStore.data.map {
        (it[SENDFILE_MAX_SIZE_MB_KEY] ?: DEFAULT_SENDFILE_MAX_SIZE_MB).coerceAtLeast(1)
    }

    suspend fun setSendFileMaxSizeMb(mb: Int) {
        context.generalDataStore.edit { it[SENDFILE_MAX_SIZE_MB_KEY] = mb.coerceAtLeast(1) }
    }

    /** goal 自主循环最大续跑轮数；默认 50，下限 1。 */
    val goalMaxTurnsFlow: Flow<Int> = context.generalDataStore.data.map {
        (it[GOAL_MAX_TURNS_KEY] ?: DEFAULT_GOAL_MAX_TURNS).coerceAtLeast(1)
    }

    suspend fun setGoalMaxTurns(turns: Int) {
        context.generalDataStore.edit { it[GOAL_MAX_TURNS_KEY] = turns.coerceAtLeast(1) }
    }

    /** 启动 goal 循环前读取一次轮次上限。 */
    override suspend fun goalMaxTurns(): Int = goalMaxTurnsFlow.first()

    /** goal 自主循环 token 预算（输入+输出累计）；默认 500000，下限 1000。 */
    val goalMaxTokensFlow: Flow<Int> = context.generalDataStore.data.map {
        (it[GOAL_MAX_TOKENS_KEY] ?: DEFAULT_GOAL_MAX_TOKENS).coerceAtLeast(1000)
    }

    suspend fun setGoalMaxTokens(tokens: Int) {
        context.generalDataStore.edit { it[GOAL_MAX_TOKENS_KEY] = tokens.coerceAtLeast(1000) }
    }

    /** 启动 goal 循环前读取一次 token 预算。 */
    override suspend fun goalMaxTokens(): Int = goalMaxTokensFlow.first()

    /** 执行 sendFile 前读取一次单个文件大小上限（MB）。 */
    override suspend fun sendFileMaxSizeMb(): Int = sendFileMaxSizeMbFlow.first()

    /** 备份快照：sendFile 单个文件大小上限。 */
    suspend fun sendFileMaxSizeMbSnapshot(): Int = sendFileMaxSizeMbFlow.first()

    suspend fun restoreSendFileMaxSizeMb(mb: Int) = setSendFileMaxSizeMb(mb)

    /** 移除外部本地工作区时是否一并删除其聊天记录；默认关闭（仅解除关联、保留聊天记录）。 */
    override val deleteExternalWorkspaceSessionsFlow: Flow<Boolean> =
        context.generalDataStore.data.map { it[DELETE_EXTERNAL_WORKSPACE_SESSIONS_KEY] ?: false }

    suspend fun setDeleteExternalWorkspaceSessions(enabled: Boolean) {
        context.generalDataStore.edit { it[DELETE_EXTERNAL_WORKSPACE_SESSIONS_KEY] = enabled }
    }

    /** 移除外部工作区前读取一次该偏好。 */
    override suspend fun deleteExternalWorkspaceSessions(): Boolean = deleteExternalWorkspaceSessionsFlow.first()

    /** 「提示词」页公告已展示内容的哈希；无值表示从未展示过。 */
    val promptsAnnouncementShownHashFlow: Flow<String?> = context.generalDataStore.data.map { prefs ->
        prefs[PROMPTS_ANNOUNCEMENT_SHOWN_HASH_KEY]
    }

    suspend fun markPromptsAnnouncementShown(hash: String) {
        context.generalDataStore.edit { it[PROMPTS_ANNOUNCEMENT_SHOWN_HASH_KEY] = hash }
    }

    /** 备份快照：外部工作区聊天记录处理偏好。 */
    suspend fun deleteExternalWorkspaceSessionsSnapshot(): Boolean = deleteExternalWorkspaceSessionsFlow.first()

    suspend fun restoreDeleteExternalWorkspaceSessions(enabled: Boolean) = setDeleteExternalWorkspaceSessions(enabled)
}