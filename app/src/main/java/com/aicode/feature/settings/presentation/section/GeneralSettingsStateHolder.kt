package com.aicode.feature.settings.presentation.section

import android.content.Context
import com.aicode.feature.settings.data.repository.AgentSoundSettingsRepository
import com.aicode.feature.settings.data.repository.ApprovalNotificationSettingsRepository
import com.aicode.feature.execution.domain.DEFAULT_SFTP_CHANNEL_LIMIT
import com.aicode.feature.settings.data.repository.DEFAULT_RETRY_BASE_DELAY_SEC
import com.aicode.feature.settings.data.repository.DEFAULT_RETRY_MAX_DELAY_SEC
import com.aicode.feature.settings.data.repository.DEFAULT_SUBAGENT_MAX_RUNNING
import com.aicode.feature.settings.data.repository.GeneralSettingsRepository
import com.aicode.feature.settings.data.repository.KeepaliveSettingsRepository
import com.aicode.feature.settings.data.repository.LanguageSettingsRepository
import com.aicode.feature.settings.data.repository.LiveNotificationSettingsRepository
import com.aicode.feature.settings.data.repository.ScreenOnSettingsRepository
import com.aicode.feature.settings.domain.model.DefaultSessionMode
import com.aicode.feature.settings.domain.model.StartupSessionMode
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.scopes.ViewModelScoped
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

@ViewModelScoped
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class GeneralSettingsStateHolder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val generalSettingsRepository: GeneralSettingsRepository,
    private val keepaliveSettingsRepository: KeepaliveSettingsRepository,
    private val screenOnSettingsRepository: ScreenOnSettingsRepository,
    private val agentSoundSettingsRepository: AgentSoundSettingsRepository,
    private val liveNotificationSettingsRepository: LiveNotificationSettingsRepository,
    private val approvalNotificationSettingsRepository: ApprovalNotificationSettingsRepository,
    private val languageSettingsRepository: LanguageSettingsRepository
) : SectionStateHolder() {
    private val _keepaliveEnabled = MutableStateFlow(false)
    val keepaliveEnabled: StateFlow<Boolean> = _keepaliveEnabled.asStateFlow()

    private val _screenOnEnabled = MutableStateFlow(false)
    val screenOnEnabled: StateFlow<Boolean> = _screenOnEnabled.asStateFlow()

    private val _agentSoundEnabled = MutableStateFlow(false)
    val agentSoundEnabled: StateFlow<Boolean> = _agentSoundEnabled.asStateFlow()

    private val _liveNotificationEnabled = MutableStateFlow(false)
    val liveNotificationEnabled: StateFlow<Boolean> = _liveNotificationEnabled.asStateFlow()

    private val _approvalNotificationEnabled = MutableStateFlow(false)
    val approvalNotificationEnabled: StateFlow<Boolean> = _approvalNotificationEnabled.asStateFlow()

    private val _autoRemoveStaleModels = MutableStateFlow(true)
    val autoRemoveStaleModels: StateFlow<Boolean> = _autoRemoveStaleModels.asStateFlow()

    private val _startupSessionMode = MutableStateFlow(StartupSessionMode.NEW_SESSION)
    val startupSessionMode: StateFlow<StartupSessionMode> = _startupSessionMode.asStateFlow()

    private val _defaultSessionMode = MutableStateFlow(DefaultSessionMode.BUILD)
    val defaultSessionMode: StateFlow<DefaultSessionMode> = _defaultSessionMode.asStateFlow()

    private val _firstByteTimeoutSec = MutableStateFlow(300)
    val firstByteTimeoutSec: StateFlow<Int> = _firstByteTimeoutSec.asStateFlow()

    private val _streamIdleTimeoutSec = MutableStateFlow(300)
    val streamIdleTimeoutSec: StateFlow<Int> = _streamIdleTimeoutSec.asStateFlow()

    private val _maxNetworkRetries = MutableStateFlow(6)
    val maxNetworkRetries: StateFlow<Int> = _maxNetworkRetries.asStateFlow()

    private val _retryBaseDelaySec = MutableStateFlow(DEFAULT_RETRY_BASE_DELAY_SEC)
    val retryBaseDelaySec: StateFlow<Int> = _retryBaseDelaySec.asStateFlow()

    private val _retryMaxDelaySec = MutableStateFlow(DEFAULT_RETRY_MAX_DELAY_SEC)
    val retryMaxDelaySec: StateFlow<Int> = _retryMaxDelaySec.asStateFlow()

    private val _sftpChannelLimit = MutableStateFlow(DEFAULT_SFTP_CHANNEL_LIMIT)
    val sftpChannelLimit: StateFlow<Int> = _sftpChannelLimit.asStateFlow()

    private val _subagentMaxRunning = MutableStateFlow(DEFAULT_SUBAGENT_MAX_RUNNING)
    val subagentMaxRunning: StateFlow<Int> = _subagentMaxRunning.asStateFlow()

    private val _enterToSend = MutableStateFlow(false)
    val enterToSend: StateFlow<Boolean> = _enterToSend.asStateFlow()

    private val _autoExpandReasoning = MutableStateFlow(true)
    val autoExpandReasoning: StateFlow<Boolean> = _autoExpandReasoning.asStateFlow()

    private val _compactionThresholdPercent = MutableStateFlow(85)
    val compactionThresholdPercent: StateFlow<Int> = _compactionThresholdPercent.asStateFlow()

    private val _sendFileMaxSizeMb = MutableStateFlow(100)
    val sendFileMaxSizeMb: StateFlow<Int> = _sendFileMaxSizeMb.asStateFlow()

    private val _goalMaxTurns = MutableStateFlow(50)
    val goalMaxTurns: StateFlow<Int> = _goalMaxTurns.asStateFlow()

    private val _goalMaxTokens = MutableStateFlow(500_000)
    val goalMaxTokens: StateFlow<Int> = _goalMaxTokens.asStateFlow()

    private val _deleteExternalWorkspaceSessions = MutableStateFlow(false)
    val deleteExternalWorkspaceSessions: StateFlow<Boolean> = _deleteExternalWorkspaceSessions.asStateFlow()

    /** 用户选择的应用语言 tag（null 表示跟随系统）。 */
    private val _languageTag = MutableStateFlow<String?>(null)
    val languageTag: StateFlow<String?> = _languageTag.asStateFlow()

    /** 「提示词」页公告内容（跟随界面语言），与 [promptsAnnouncementOutdated] 配套供弹窗渲染。 */
    private val _promptsAnnouncementText = MutableStateFlow("")
    val promptsAnnouncementText: StateFlow<String> = _promptsAnnouncementText.asStateFlow()

    /** 「提示词」页公告是否需要弹出：本地未存哈希或与当前内容哈希不一致（内容更新过）时为 true。 */
    private val _promptsAnnouncementOutdated = MutableStateFlow(false)
    val promptsAnnouncementOutdated: StateFlow<Boolean> = _promptsAnnouncementOutdated.asStateFlow()

    override fun onAttached() {
        // 「提示词」页公告同样按「内容哈希比对」判断是否弹出。
        viewModelScope.launch {
            combine(_languageTag, generalSettingsRepository.promptsAnnouncementShownHashFlow) { tag, storedHash ->
                val text = loadPromptsAnnouncement(context, tag)
                _promptsAnnouncementText.value = text
                _promptsAnnouncementOutdated.value = storedHash != sha256(text)
            }.collect {}
        }

        viewModelScope.launch {
            keepaliveSettingsRepository.enabledFlow.collectLatest {
                _keepaliveEnabled.value = it
            }
        }

        viewModelScope.launch {
            screenOnSettingsRepository.enabledFlow.collectLatest {
                _screenOnEnabled.value = it
            }
        }

        viewModelScope.launch {
            agentSoundSettingsRepository.enabledFlow.collectLatest {
                _agentSoundEnabled.value = it
            }
        }

        viewModelScope.launch {
            liveNotificationSettingsRepository.enabledFlow.collectLatest {
                _liveNotificationEnabled.value = it
            }
        }

        viewModelScope.launch {
            approvalNotificationSettingsRepository.enabledFlow.collectLatest {
                _approvalNotificationEnabled.value = it
            }
        }

        viewModelScope.launch {
            generalSettingsRepository.autoRemoveStaleModelsFlow.collectLatest {
                _autoRemoveStaleModels.value = it
            }
        }

        viewModelScope.launch {
            generalSettingsRepository.startupSessionModeFlow.collectLatest {
                _startupSessionMode.value = it
            }
        }

        viewModelScope.launch {
            generalSettingsRepository.defaultSessionModeFlow.collectLatest {
                _defaultSessionMode.value = it
            }
        }

        viewModelScope.launch {
            generalSettingsRepository.firstByteTimeoutSecFlow.collectLatest {
                _firstByteTimeoutSec.value = it
            }
        }

        viewModelScope.launch {
            generalSettingsRepository.streamIdleTimeoutSecFlow.collectLatest {
                _streamIdleTimeoutSec.value = it
            }
        }

        viewModelScope.launch {
            generalSettingsRepository.maxNetworkRetriesFlow.collectLatest {
                _maxNetworkRetries.value = it
            }
        }

        viewModelScope.launch {
            generalSettingsRepository.retryBaseDelaySecFlow.collectLatest {
                _retryBaseDelaySec.value = it
            }
        }

        viewModelScope.launch {
            generalSettingsRepository.retryMaxDelaySecFlow.collectLatest {
                _retryMaxDelaySec.value = it
            }
        }

        viewModelScope.launch {
            generalSettingsRepository.sftpChannelLimitFlow.collectLatest {
                _sftpChannelLimit.value = it
            }
        }

        viewModelScope.launch {
            generalSettingsRepository.subagentMaxRunningFlow.collectLatest {
                _subagentMaxRunning.value = it
            }
        }

        viewModelScope.launch {
            generalSettingsRepository.enterToSendFlow.collectLatest {
                _enterToSend.value = it
            }
        }

        viewModelScope.launch {
            generalSettingsRepository.autoExpandReasoningFlow.collectLatest {
                _autoExpandReasoning.value = it
            }
        }

        viewModelScope.launch {
            generalSettingsRepository.compactionThresholdPercentFlow.collectLatest {
                _compactionThresholdPercent.value = it
            }
        }

        viewModelScope.launch {
            generalSettingsRepository.sendFileMaxSizeMbFlow.collectLatest {
                _sendFileMaxSizeMb.value = it
            }
        }

        viewModelScope.launch {
            generalSettingsRepository.goalMaxTurnsFlow.collectLatest {
                _goalMaxTurns.value = it
            }
        }

        viewModelScope.launch {
            generalSettingsRepository.goalMaxTokensFlow.collectLatest {
                _goalMaxTokens.value = it
            }
        }

        viewModelScope.launch {
            generalSettingsRepository.deleteExternalWorkspaceSessionsFlow.collectLatest {
                _deleteExternalWorkspaceSessions.value = it
            }
        }

        viewModelScope.launch {
            languageSettingsRepository.languageFlow.collectLatest {
                _languageTag.value = it
            }
        }
    }

    // 仅持久化标志位——启停 Service 由 AIEditorApp 监听 enabledFlow 统一完成。
    fun setKeepaliveEnabled(enabled: Boolean) {
        viewModelScope.launch {
            keepaliveSettingsRepository.setEnabled(enabled)
        }
    }

    // 仅持久化标志位——窗口 FLAG_KEEP_SCREEN_ON 的增删由 MainActivity 监听 enabledFlow 统一完成。
    fun setScreenOnEnabled(enabled: Boolean) {
        viewModelScope.launch {
            screenOnSettingsRepository.setEnabled(enabled)
        }
    }

    fun setAgentSoundEnabled(enabled: Boolean) {
        viewModelScope.launch {
            agentSoundSettingsRepository.setEnabled(enabled)
        }
    }

    fun setLiveNotificationEnabled(enabled: Boolean) {
        viewModelScope.launch {
            liveNotificationSettingsRepository.setEnabled(enabled)
        }
    }

    fun setApprovalNotificationEnabled(enabled: Boolean) {
        viewModelScope.launch {
            approvalNotificationSettingsRepository.setEnabled(enabled)
        }
    }

    /** 拉取模型成功后是否自动移除远端已不存在的本地模型。 */
    fun setAutoRemoveStaleModels(enabled: Boolean) {
        viewModelScope.launch {
            generalSettingsRepository.setAutoRemoveStaleModels(enabled)
        }
    }

    /** 启动（含切换工作区）时进入新会话还是最近会话。 */
    fun setStartupSessionMode(mode: StartupSessionMode) {
        viewModelScope.launch {
            generalSettingsRepository.setStartupSessionMode(mode)
        }
    }

    /** 新会话的初始模式：固定 BUILD / PLAN / AUTO，或记住上次手动切换的模式。 */
    fun setDefaultSessionMode(mode: DefaultSessionMode) {
        viewModelScope.launch {
            generalSettingsRepository.setDefaultSessionMode(mode)
        }
    }

    /** 流式请求首字超时（秒）；0 表示不限制。 */
    fun setFirstByteTimeoutSec(sec: Int) {
        viewModelScope.launch {
            generalSettingsRepository.setFirstByteTimeoutSec(sec)
        }
    }

    /** 流式响应相邻数据块间隔超时（秒）；0 表示不限制。 */
    fun setStreamIdleTimeoutSec(sec: Int) {
        viewModelScope.launch {
            generalSettingsRepository.setStreamIdleTimeoutSec(sec)
        }
    }

    /** 网络请求最大重试次数；0 表示不重试。 */
    fun setMaxNetworkRetries(count: Int) {
        viewModelScope.launch {
            generalSettingsRepository.setMaxNetworkRetries(count)
        }
    }

    /** 重试退避的首次等待（秒），之后逐次翻倍；0 表示不等待。 */
    fun setRetryBaseDelaySec(sec: Int) {
        viewModelScope.launch {
            generalSettingsRepository.setRetryBaseDelaySec(sec)
        }
    }

    /** 重试退避的单次等待上限（秒）。 */
    fun setRetryMaxDelaySec(sec: Int) {
        viewModelScope.launch {
            generalSettingsRepository.setRetryMaxDelaySec(sec)
        }
    }

    /** 远程模式下并发的 SFTP 通道上限。 */
    fun setSftpChannelLimit(limit: Int) {
        viewModelScope.launch {
            generalSettingsRepository.setSftpChannelLimit(limit)
        }
    }

    /** 每个会话同时运行的子代理上限。 */
    fun setSubagentMaxRunning(limit: Int) {
        viewModelScope.launch {
            generalSettingsRepository.setSubagentMaxRunning(limit)
        }
    }

    /** 回车键是否直接发送消息。 */
    fun setEnterToSend(enabled: Boolean) {
        viewModelScope.launch {
            generalSettingsRepository.setEnterToSend(enabled)
        }
    }

    /** 思考卡片是否默认展开正文。 */
    fun setAutoExpandReasoning(enabled: Boolean) {
        viewModelScope.launch {
            generalSettingsRepository.setAutoExpandReasoning(enabled)
        }
    }

    /** 自动压缩触发阈值（上下文窗口百分比，1..100）。 */
    fun setCompactionThresholdPercent(percent: Int) {
        viewModelScope.launch {
            generalSettingsRepository.setCompactionThresholdPercent(percent)
        }
    }

    /** sendFile 单个文件大小上限（MB，不小于 1）。 */
    fun setSendFileMaxSizeMb(mb: Int) {
        viewModelScope.launch {
            generalSettingsRepository.setSendFileMaxSizeMb(mb)
        }
    }

    /** goal 自主循环最大续跑轮数（不小于 1）。 */
    fun setGoalMaxTurns(turns: Int) {
        viewModelScope.launch {
            generalSettingsRepository.setGoalMaxTurns(turns)
        }
    }

    /** goal 自主循环 token 预算（不小于 1000）。 */
    fun setGoalMaxTokens(tokens: Int) {
        viewModelScope.launch {
            generalSettingsRepository.setGoalMaxTokens(tokens)
        }
    }

    /** 移除外部本地工作区时是否一并删除其聊天记录。 */
    fun setDeleteExternalWorkspaceSessions(enabled: Boolean) {
        viewModelScope.launch {
            generalSettingsRepository.setDeleteExternalWorkspaceSessions(enabled)
        }
    }

    /** 设置应用语言；tag 为空字符串或 null 表示跟随系统。 */
    fun setLanguage(tag: String?) {
        viewModelScope.launch {
            languageSettingsRepository.setLanguage(tag?.takeIf { it.isNotBlank() })
        }
    }

    /** 标记「提示词」页公告已展示；与容器公告同理，内容更新（哈希变）后自动重新弹。 */
    fun markPromptsAnnouncementShown() {
        viewModelScope.launch {
            generalSettingsRepository.markPromptsAnnouncementShown(sha256(_promptsAnnouncementText.value))
        }
    }
}

/** 读取「提示词」页公告 md（zh 用中文版，其余英文版）；读取失败返回空串（空内容不弹窗）。 */
private fun loadPromptsAnnouncement(context: Context, languageTag: String?): String {
    val lang = languageTag?.takeIf { it.isNotBlank() } ?: java.util.Locale.getDefault().language
    val zh = lang.startsWith("zh", ignoreCase = true)
    return runCatching {
        context.assets.open("announcements/prompts-guide.${if (zh) "zh" else "en"}.md")
            .bufferedReader().use { it.readText() }
    }.getOrDefault("")
}
