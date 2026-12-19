package com.aicode.feature.settings.presentation

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicode.core.theme.ThemePackSlot
import com.aicode.core.util.LogLevel
import com.aicode.feature.agent.data.local.dao.ChatSessionDao
import com.aicode.feature.agent.data.local.dao.LlmCallRecordDao
import com.aicode.feature.execution.domain.ConnectionState
import com.aicode.feature.execution.domain.ContainerImageCatalog
import com.aicode.feature.execution.domain.ContainerImageEntry
import com.aicode.feature.execution.domain.ContainerInstaller
import com.aicode.feature.execution.domain.ContainerOsDetector
import com.aicode.feature.execution.domain.ContainerProfile
import com.aicode.feature.execution.domain.ExecutionBackend
import com.aicode.feature.execution.domain.ExecutionBackendRegistry
import com.aicode.feature.execution.domain.RemoteSshConnection
import com.aicode.feature.agent.domain.mcp.McpConfigRepository
import com.aicode.feature.agent.domain.mcp.McpManager
import com.aicode.feature.agent.domain.mcp.McpScope
import com.aicode.feature.agent.domain.mcp.McpServerConfig
import com.aicode.feature.agent.domain.mcp.McpServerEntry
import com.aicode.feature.agent.domain.mcp.McpServerStatus
import com.aicode.feature.agent.domain.mcp.McpToolDescriptor
import com.aicode.feature.agent.domain.permission.PermissionRule
import com.aicode.feature.agent.domain.permission.PermissionRulesRepository
import com.aicode.feature.agent.domain.provider.ProviderRequestConcurrencyLimiter
import com.aicode.feature.agent.domain.skill.SkillConfigRepository
import com.aicode.feature.agent.domain.skill.SkillForm
import com.aicode.feature.agent.domain.skill.SkillRepository
import com.aicode.feature.agent.domain.skill.SkillScope
import com.aicode.feature.agent.domain.subagent.AgentDefinitionConfigRepository
import com.aicode.feature.agent.domain.subagent.AgentDefinitionForm
import com.aicode.feature.agent.domain.subagent.AgentDefinitionRepository
import com.aicode.feature.agent.domain.subagent.AgentDefinitionScope
import com.aicode.feature.agent.domain.subagent.SubagentModelTier
import com.aicode.feature.agent.domain.subagent.SubagentTierSelection
import com.aicode.feature.agent.domain.tool.ToolRegistry
import com.aicode.feature.agent.presentation.run.ExecutionBackendSwitchCoordinator
import com.aicode.feature.editor.data.lsp.LspLocalRuntime
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginTheme
import com.aicode.feature.settings.data.remote.ApkDownloader
import com.aicode.feature.settings.data.remote.ApkVerifier
import com.aicode.feature.settings.data.remote.ContainerImageDownloader
import com.aicode.feature.settings.data.remote.ContainerImageVersionProbe
import com.aicode.feature.settings.data.remote.ModelApiService
import com.aicode.feature.settings.data.remote.ModelMetadataService
import com.aicode.feature.settings.data.remote.ModelTestResult
import com.aicode.feature.settings.data.remote.UpdateCheckService
import com.aicode.feature.settings.data.repository.AgentSoundSettingsRepository
import com.aicode.feature.settings.data.repository.AppThemeMode
import com.aicode.feature.settings.data.repository.AppearanceConfiguration
import com.aicode.feature.settings.data.repository.ApprovalNotificationSettingsRepository
import com.aicode.feature.settings.data.repository.BackgroundSettingsRepository
import com.aicode.feature.settings.data.repository.CompactionModelSettingsRepository
import com.aicode.feature.execution.data.ContainerSettingsRepository
import com.aicode.feature.settings.data.repository.DefaultModelSettingsRepository
import com.aicode.feature.execution.data.DownloadedImageRecord
import com.aicode.feature.execution.data.ExecutionMode
import com.aicode.feature.execution.data.ExecutionModeHolder
import com.aicode.feature.execution.data.ExecutionModeRepository
import com.aicode.feature.settings.data.repository.GeneralSettingsRepository
import com.aicode.feature.settings.data.repository.ImageGenModelSettingsRepository
import com.aicode.feature.settings.data.repository.KeepaliveSettingsRepository
import com.aicode.feature.settings.data.repository.LanguageSettingsRepository
import com.aicode.feature.settings.data.repository.LiveNotificationSettingsRepository
import com.aicode.feature.settings.data.repository.LogSettingsRepository
import com.aicode.core.net.ProxyConfig
import com.aicode.feature.settings.data.repository.ProxySettingsRepository
import com.aicode.feature.settings.data.repository.ScreenOnSettingsRepository
import com.aicode.feature.settings.data.repository.StartupSessionMode
import com.aicode.feature.settings.data.repository.SubagentTierSettingsRepository
import com.aicode.feature.settings.data.repository.ThemePackRepository
import com.aicode.feature.settings.data.repository.ThemeSettingsRepository
import com.aicode.feature.settings.data.repository.TitleModelSettingsRepository
import com.aicode.feature.settings.data.repository.ToolSafetySettingsRepository
import com.aicode.feature.settings.data.repository.UpdateChannel
import com.aicode.feature.settings.data.repository.UpdateCheckSettingsRepository
import com.aicode.feature.settings.data.repository.VisionModelSettingsRepository
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.DashboardContext
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import com.aicode.feature.agent.domain.provider.model.ProviderDashboardState
import com.aicode.feature.agent.domain.provider.model.ProviderType
import com.aicode.core.net.ProxyType
import com.aicode.feature.settings.domain.repository.AIProviderRepository
import com.aicode.feature.settings.domain.service.ModelCostCalculator
import com.aicode.feature.settings.domain.service.ProviderDashboardRunner
import com.aicode.feature.settings.presentation.section.AppearanceSettingsStateHolder
import com.aicode.feature.settings.presentation.section.ContainerSettingsStateHolder
import com.aicode.feature.settings.presentation.section.GeneralSettingsStateHolder
import com.aicode.feature.settings.presentation.section.LogSettingsStateHolder
import com.aicode.feature.settings.presentation.section.McpSettingsStateHolder
import com.aicode.feature.settings.presentation.section.ModelSelectionStateHolder
import com.aicode.feature.settings.presentation.section.PermissionSettingsStateHolder
import com.aicode.feature.settings.presentation.section.ProviderSettingsStateHolder
import com.aicode.feature.settings.presentation.section.ProxySettingsStateHolder
import com.aicode.feature.settings.presentation.section.SkillsAndSubAgentsStateHolder
import com.aicode.feature.settings.presentation.section.TokenStatsStateHolder
import com.aicode.feature.settings.presentation.section.UpdateCheckStateHolder
import com.aicode.feature.settings.plugin.PluginSettingsContribution
import com.aicode.feature.terminal.data.repository.TerminalSettings
import com.aicode.feature.terminal.data.repository.TerminalSettingsRepository
import com.aicode.feature.workspace.domain.model.RemoteConnection
import com.aicode.feature.workspace.domain.repository.RemoteRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @param:ApplicationContext context: Context,
    repository: AIProviderRepository,
    modelApiService: ModelApiService,
    requestConcurrencyLimiter: ProviderRequestConcurrencyLimiter,
    modelMetadataService: ModelMetadataService,
    logSettingsRepository: LogSettingsRepository,
    themeSettingsRepository: ThemeSettingsRepository,
    themePacks: ThemePackRepository,
    pluginManager: PluginManager,
    backgroundSettingsRepository: BackgroundSettingsRepository,
    keepaliveSettingsRepository: KeepaliveSettingsRepository,
    screenOnSettingsRepository: ScreenOnSettingsRepository,
    agentSoundSettingsRepository: AgentSoundSettingsRepository,
    liveNotificationSettingsRepository: LiveNotificationSettingsRepository,
    approvalNotificationSettingsRepository: ApprovalNotificationSettingsRepository,
    generalSettingsRepository: GeneralSettingsRepository,
    languageSettingsRepository: LanguageSettingsRepository,
    mcpConfigRepository: McpConfigRepository,
    mcpManager: McpManager,
    permissionRulesRepository: PermissionRulesRepository,
    toolSafetySettingsRepository: ToolSafetySettingsRepository,
    skillRepository: SkillRepository,
    agentDefinitionRepository: AgentDefinitionRepository,
    agentDefinitionConfigRepository: AgentDefinitionConfigRepository,
    toolRegistry: ToolRegistry,
    skillConfigRepository: SkillConfigRepository,
    visionModelSettingsRepository: VisionModelSettingsRepository,
    imageGenModelSettingsRepository: ImageGenModelSettingsRepository,
    compactionModelSettingsRepository: CompactionModelSettingsRepository,
    titleModelSettingsRepository: TitleModelSettingsRepository,
    subagentTierSettingsRepository: SubagentTierSettingsRepository,
    defaultModelSettingsRepository: DefaultModelSettingsRepository,
    containerSettingsRepository: ContainerSettingsRepository,
    containerImageCatalog: ContainerImageCatalog,
    containerImageDownloader: ContainerImageDownloader,
    containerImageVersionProbe: ContainerImageVersionProbe,
    containerInstaller: ContainerInstaller,
    containerOsDetector: ContainerOsDetector,
    executionModeRepository: ExecutionModeRepository,
    executionModeHolder: ExecutionModeHolder,
    executionBackendRegistry: ExecutionBackendRegistry,
    executionBackendSwitchCoordinator: ExecutionBackendSwitchCoordinator,
    remoteSshConnection: RemoteSshConnection,
    remoteRepository: RemoteRepository,
    chatSessionDao: ChatSessionDao,
    llmCallRecordDao: LlmCallRecordDao,
    modelCostCalculator: ModelCostCalculator,
    updateCheckSettingsRepository: UpdateCheckSettingsRepository,
    updateCheckService: UpdateCheckService,
    apkDownloader: ApkDownloader,
    apkVerifier: ApkVerifier,
    providerDashboardRunner: ProviderDashboardRunner,
    terminalSettingsRepository: TerminalSettingsRepository,
    proxySettingsRepository: ProxySettingsRepository,
    lspLocalRuntime: LspLocalRuntime,
    pluginSettings: PluginSettingsContribution
) : ViewModel() {
    private val generalHolder = GeneralSettingsStateHolder(
        context = context,
        generalSettingsRepository = generalSettingsRepository,
        keepaliveSettingsRepository = keepaliveSettingsRepository,
        screenOnSettingsRepository = screenOnSettingsRepository,
        agentSoundSettingsRepository = agentSoundSettingsRepository,
        liveNotificationSettingsRepository = liveNotificationSettingsRepository,
        approvalNotificationSettingsRepository = approvalNotificationSettingsRepository,
        languageSettingsRepository = languageSettingsRepository,
        viewModelScope = viewModelScope
    )
    private val appearanceHolder = AppearanceSettingsStateHolder(
        themeSettingsRepository = themeSettingsRepository,
        themePacks = themePacks,
        pluginManager = pluginManager,
        backgroundSettingsRepository = backgroundSettingsRepository,
        terminalSettingsRepository = terminalSettingsRepository,
        viewModelScope = viewModelScope
    )
    private val proxyHolder = ProxySettingsStateHolder(
        context = context,
        proxySettingsRepository = proxySettingsRepository,
        viewModelScope = viewModelScope
    )
    private val providerHolder = ProviderSettingsStateHolder(
        context = context,
        repository = repository,
        modelApiService = modelApiService,
        requestConcurrencyLimiter = requestConcurrencyLimiter,
        modelMetadataService = modelMetadataService,
        providerDashboardRunner = providerDashboardRunner,
        defaultModelSettingsRepository = defaultModelSettingsRepository,
        visionModelSettingsRepository = visionModelSettingsRepository,
        imageGenModelSettingsRepository = imageGenModelSettingsRepository,
        compactionModelSettingsRepository = compactionModelSettingsRepository,
        titleModelSettingsRepository = titleModelSettingsRepository,
        subagentTierSettingsRepository = subagentTierSettingsRepository,
        viewModelScope = viewModelScope
    )
    private val modelSelectionHolder = ModelSelectionStateHolder(
        defaultModelSettingsRepository = defaultModelSettingsRepository,
        visionModelSettingsRepository = visionModelSettingsRepository,
        compactionModelSettingsRepository = compactionModelSettingsRepository,
        titleModelSettingsRepository = titleModelSettingsRepository,
        subagentTierSettingsRepository = subagentTierSettingsRepository,
        imageGenModelSettingsRepository = imageGenModelSettingsRepository,
        viewModelScope = viewModelScope
    )
    private val logHolder = LogSettingsStateHolder(
        context = context,
        logSettingsRepository = logSettingsRepository,
        chatSessionDao = chatSessionDao,
        viewModelScope = viewModelScope
    )
    private val mcpHolder = McpSettingsStateHolder(
        context = context,
        mcpConfigRepository = mcpConfigRepository,
        mcpManager = mcpManager,
        viewModelScope = viewModelScope
    )
    private val skillsHolder = SkillsAndSubAgentsStateHolder(
        context = context,
        skillRepository = skillRepository,
        skillConfigRepository = skillConfigRepository,
        agentDefinitionRepository = agentDefinitionRepository,
        agentDefinitionConfigRepository = agentDefinitionConfigRepository,
        toolRegistry = toolRegistry,
        executionBackendRegistry = executionBackendRegistry,
        connectionState = remoteSshConnection.connectionState,
        viewModelScope = viewModelScope
    )
    private val containerHolder = ContainerSettingsStateHolder(
        context = context,
        containerSettingsRepository = containerSettingsRepository,
        containerImageCatalog = containerImageCatalog,
        containerImageDownloader = containerImageDownloader,
        containerImageVersionProbe = containerImageVersionProbe,
        containerInstaller = containerInstaller,
        containerOsDetector = containerOsDetector,
        executionModeRepository = executionModeRepository,
        executionModeHolder = executionModeHolder,
        executionBackendRegistry = executionBackendRegistry,
        executionBackendSwitchCoordinator = executionBackendSwitchCoordinator,
        remoteSshConnection = remoteSshConnection,
        remoteRepository = remoteRepository,
        lspLocalRuntime = lspLocalRuntime,
        languageTag = generalHolder.languageTag,
        viewModelScope = viewModelScope
    )
    private val tokenStatsHolder = TokenStatsStateHolder(
        llmCallRecordDao = llmCallRecordDao,
        modelCostCalculator = modelCostCalculator,
        providers = providerHolder.providers,
        viewModelScope = viewModelScope
    )
    private val updateHolder = UpdateCheckStateHolder(
        context = context,
        updateCheckSettingsRepository = updateCheckSettingsRepository,
        updateCheckService = updateCheckService,
        apkDownloader = apkDownloader,
        apkVerifier = apkVerifier,
        viewModelScope = viewModelScope
    )
    private val permissionHolder = PermissionSettingsStateHolder(
        permissionRulesRepository = permissionRulesRepository,
        toolSafetySettingsRepository = toolSafetySettingsRepository,
        viewModelScope = viewModelScope
    )

    val pluginSettings: PluginSettingsContribution = pluginSettings

    // ── 终端 / 外观 ──

    val terminalSettings: StateFlow<TerminalSettings> get() = appearanceHolder.terminalSettings
    fun setTerminalTheme(themeId: String) = appearanceHolder.setTerminalTheme(themeId)
    fun setTerminalFontSize(sizeSp: Int) = appearanceHolder.setTerminalFontSize(sizeSp)
    fun setTerminalCursorStyle(style: Int) = appearanceHolder.setTerminalCursorStyle(style)
    fun setTerminalFontPath(path: String) = appearanceHolder.setTerminalFontPath(path)
    fun setTerminalShowPluginTabs(enabled: Boolean) = appearanceHolder.setTerminalShowPluginTabs(enabled)

    val themeMode: StateFlow<AppThemeMode> get() = appearanceHolder.themeMode
    val themePresetId: StateFlow<String?> get() = appearanceHolder.themePresetId
    val dynamicColorEnabled: StateFlow<Boolean> get() = appearanceHolder.dynamicColorEnabled
    internal val appearance: StateFlow<AppearanceConfiguration> get() = appearanceHolder.appearance
    internal val availableThemePacks get() = appearanceHolder.availableThemePacks
    internal val themePacksLoaded get() = appearanceHolder.themePacksLoaded
    val backgroundImagePath: StateFlow<String?> get() = appearanceHolder.backgroundImagePath
    val backgroundAlpha: StateFlow<Float> get() = appearanceHolder.backgroundAlpha
    fun setThemeMode(mode: AppThemeMode) = appearanceHolder.setThemeMode(mode)
    fun setThemePreset(id: String) = appearanceHolder.setThemePreset(id)
    fun setDynamicColorEnabled(enabled: Boolean) = appearanceHolder.setDynamicColorEnabled(enabled)
    internal fun loadThemePacks() = appearanceHolder.loadThemePacks()
    internal suspend fun applyThemePack(theme: PluginTheme, slots: Set<ThemePackSlot>): Boolean =
        appearanceHolder.applyThemePack(theme, slots)
    internal suspend fun selectAppearancePreset(id: String): Boolean =
        appearanceHolder.selectAppearancePreset(id)
    internal suspend fun selectDynamicAppearance(): Boolean = appearanceHolder.selectDynamicAppearance()
    internal suspend fun useBuiltInIcons(): Boolean = appearanceHolder.useBuiltInIcons()
    internal suspend fun selectTerminalAppearance(id: String): Boolean =
        appearanceHolder.selectTerminalAppearance(id)
    internal suspend fun useBuiltInEditorTheme(): Boolean = appearanceHolder.useBuiltInEditorTheme()
    internal suspend fun selectAppearanceBackground(usePersonal: Boolean): Boolean =
        appearanceHolder.selectAppearanceBackground(usePersonal)
    internal suspend fun resetAppearanceSources(): Boolean = appearanceHolder.resetAppearanceSources()
    fun setBackgroundImage(uri: Uri) = appearanceHolder.setBackgroundImage(uri)
    fun clearBackgroundImage() = appearanceHolder.clearBackgroundImage()
    fun setBackgroundAlpha(alpha: Float) = appearanceHolder.setBackgroundAlpha(alpha)

    // ── 全局代理 ──

    val proxyConfig: StateFlow<ProxyConfig> get() = proxyHolder.proxyConfig

    /** 代理连通性测试状态。 */
    sealed interface ProxyTestUiState {
        data object Idle : ProxyTestUiState
        data object Testing : ProxyTestUiState
        data class Success(val message: String) : ProxyTestUiState
        data class Error(val message: String) : ProxyTestUiState
    }

    val proxyTestState: StateFlow<ProxyTestUiState> get() = proxyHolder.proxyTestState
    fun setProxyEnabled(enabled: Boolean) = proxyHolder.setProxyEnabled(enabled)
    fun setProxyType(type: ProxyType) = proxyHolder.setProxyType(type)
    fun setProxyHost(host: String) = proxyHolder.setProxyHost(host)
    fun setProxyPort(port: Int) = proxyHolder.setProxyPort(port)
    fun setProxyUsername(username: String) = proxyHolder.setProxyUsername(username)
    fun setProxyPassword(password: String) = proxyHolder.setProxyPassword(password)
    fun setProxyNoProxy(noProxy: String) = proxyHolder.setProxyNoProxy(noProxy)
    fun testProxy(probeUrl: String) = proxyHolder.testProxy(probeUrl)
    fun testProxy(cfg: ProxyConfig, probeUrl: String) = proxyHolder.testProxy(cfg, probeUrl)

    // ── 提供商与模型 ──

    val providers: StateFlow<List<AIProviderConfig>> get() = providerHolder.providers
    val fetchState: StateFlow<FetchState> get() = providerHolder.fetchState
    val testResults: StateFlow<Map<String, ModelTestResult>> get() = providerHolder.testResults
    val modelMetadata: StateFlow<Map<String, ModelMetadata>> get() = providerHolder.modelMetadata
    val testing: StateFlow<Set<String>> get() = providerHolder.testing
    val dashboardTestState: StateFlow<ProviderDashboardState> get() = providerHolder.dashboardTestState
    val dashboardScripts: StateFlow<List<String>> get() = providerHolder.dashboardScripts
    val providerDashboards: StateFlow<Map<String, ProviderDashboardState>> get() = providerHolder.providerDashboards
    fun setProviderEnabled(id: String, isEnabled: Boolean) = providerHolder.setProviderEnabled(id, isEnabled)
    fun setProvidersEnabled(ids: Collection<String>, isEnabled: Boolean) =
        providerHolder.setProvidersEnabled(ids, isEnabled)
    fun saveProvider(provider: AIProviderConfig) = providerHolder.saveProvider(provider)
    fun deleteProvider(id: String) = providerHolder.deleteProvider(id)
    fun deleteProviders(ids: Collection<String>) = providerHolder.deleteProviders(ids)
    fun reorderProviders(fromIndex: Int, toIndex: Int) = providerHolder.reorderProviders(fromIndex, toIndex)
    fun fetchModels(provider: AIProviderConfig) = providerHolder.fetchModels(provider)
    suspend fun resolveAutoModelMetadata(type: ProviderType, modelId: String): ModelMetadata =
        providerHolder.resolveAutoModelMetadata(type, modelId)
    fun resolveModelMetadata(providerId: String, type: ProviderType, modelIds: List<String>) =
        providerHolder.resolveModelMetadata(providerId, type, modelIds)
    fun loadAllModelMetadata() = providerHolder.loadAllModelMetadata()
    fun resetFetchState() = providerHolder.resetFetchState()
    fun testModel(provider: AIProviderConfig, model: String) = providerHolder.testModel(provider, model)
    suspend fun runModelTest(provider: AIProviderConfig, model: String): ModelTestResult =
        providerHolder.runModelTest(provider, model)
    fun clearTestResults() = providerHolder.clearTestResults()
    fun loadDashboardScripts() = providerHolder.loadDashboardScripts()
    fun testDashboardScript(provider: AIProviderConfig, scriptPath: String) =
        providerHolder.testDashboardScript(provider, scriptPath)
    fun clearDashboardTestState() = providerHolder.clearDashboardTestState()
    fun refreshProviderDashboard(
        provider: AIProviderConfig,
        context: DashboardContext? = null,
        force: Boolean = false
    ) = providerHolder.refreshProviderDashboard(provider, context, force)
    fun selectModel(providerId: String, model: String) = providerHolder.selectModel(providerId, model)

    val defaultModelProviderId: StateFlow<String> get() = modelSelectionHolder.defaultModelProviderId
    val defaultModel: StateFlow<String> get() = modelSelectionHolder.defaultModel
    val visionProviderId: StateFlow<String> get() = modelSelectionHolder.visionProviderId
    val visionModel: StateFlow<String> get() = modelSelectionHolder.visionModel
    val compactionProviderId: StateFlow<String> get() = modelSelectionHolder.compactionProviderId
    val compactionModel: StateFlow<String> get() = modelSelectionHolder.compactionModel
    val titleProviderId: StateFlow<String> get() = modelSelectionHolder.titleProviderId
    val titleModel: StateFlow<String> get() = modelSelectionHolder.titleModel
    val subagentTierSelections: StateFlow<Map<SubagentModelTier, SubagentTierSelection>> get() = modelSelectionHolder.subagentTierSelections
    val imageGenProviderId: StateFlow<String> get() = modelSelectionHolder.imageGenProviderId
    val imageGenModel: StateFlow<String> get() = modelSelectionHolder.imageGenModel
    fun setVisionModel(providerId: String, model: String) = modelSelectionHolder.setVisionModel(providerId, model)
    fun clearVisionModel() = modelSelectionHolder.clearVisionModel()
    fun setCompactionModel(providerId: String, model: String) = modelSelectionHolder.setCompactionModel(providerId, model)
    fun clearCompactionModel() = modelSelectionHolder.clearCompactionModel()
    fun setTitleModel(providerId: String, model: String) = modelSelectionHolder.setTitleModel(providerId, model)
    fun clearTitleModel() = modelSelectionHolder.clearTitleModel()
    fun setSubagentTierModel(tier: SubagentModelTier, providerId: String, model: String) =
        modelSelectionHolder.setSubagentTierModel(tier, providerId, model)
    fun clearSubagentTier(tier: SubagentModelTier) = modelSelectionHolder.clearSubagentTier(tier)
    fun setImageGenModel(providerId: String, model: String) = modelSelectionHolder.setImageGenModel(providerId, model)
    fun clearImageGenModel() = modelSelectionHolder.clearImageGenModel()

    // ── 通用设置 ──

    val keepaliveEnabled: StateFlow<Boolean> get() = generalHolder.keepaliveEnabled
    val screenOnEnabled: StateFlow<Boolean> get() = generalHolder.screenOnEnabled
    val agentSoundEnabled: StateFlow<Boolean> get() = generalHolder.agentSoundEnabled
    val liveNotificationEnabled: StateFlow<Boolean> get() = generalHolder.liveNotificationEnabled
    val approvalNotificationEnabled: StateFlow<Boolean> get() = generalHolder.approvalNotificationEnabled
    val autoRemoveStaleModels: StateFlow<Boolean> get() = generalHolder.autoRemoveStaleModels
    val startupSessionMode: StateFlow<StartupSessionMode> get() = generalHolder.startupSessionMode
    val firstByteTimeoutSec: StateFlow<Int> get() = generalHolder.firstByteTimeoutSec
    val streamIdleTimeoutSec: StateFlow<Int> get() = generalHolder.streamIdleTimeoutSec
    val maxNetworkRetries: StateFlow<Int> get() = generalHolder.maxNetworkRetries
    val sftpChannelLimit: StateFlow<Int> get() = generalHolder.sftpChannelLimit
    val subagentMaxRunning: StateFlow<Int> get() = generalHolder.subagentMaxRunning
    val enterToSend: StateFlow<Boolean> get() = generalHolder.enterToSend
    val autoExpandReasoning: StateFlow<Boolean> get() = generalHolder.autoExpandReasoning
    val compactionThresholdPercent: StateFlow<Int> get() = generalHolder.compactionThresholdPercent
    val sendFileMaxSizeMb: StateFlow<Int> get() = generalHolder.sendFileMaxSizeMb
    val goalMaxTurns: StateFlow<Int> get() = generalHolder.goalMaxTurns
    val goalMaxTokens: StateFlow<Int> get() = generalHolder.goalMaxTokens
    val deleteExternalWorkspaceSessions: StateFlow<Boolean> get() = generalHolder.deleteExternalWorkspaceSessions
    val languageTag: StateFlow<String?> get() = generalHolder.languageTag
    val promptsAnnouncementText: StateFlow<String> get() = generalHolder.promptsAnnouncementText
    val promptsAnnouncementOutdated: StateFlow<Boolean> get() = generalHolder.promptsAnnouncementOutdated
    fun setKeepaliveEnabled(enabled: Boolean) = generalHolder.setKeepaliveEnabled(enabled)
    fun setScreenOnEnabled(enabled: Boolean) = generalHolder.setScreenOnEnabled(enabled)
    fun setAgentSoundEnabled(enabled: Boolean) = generalHolder.setAgentSoundEnabled(enabled)
    fun setLiveNotificationEnabled(enabled: Boolean) = generalHolder.setLiveNotificationEnabled(enabled)
    fun setApprovalNotificationEnabled(enabled: Boolean) = generalHolder.setApprovalNotificationEnabled(enabled)
    fun setAutoRemoveStaleModels(enabled: Boolean) = generalHolder.setAutoRemoveStaleModels(enabled)
    fun setStartupSessionMode(mode: StartupSessionMode) = generalHolder.setStartupSessionMode(mode)
    fun setFirstByteTimeoutSec(sec: Int) = generalHolder.setFirstByteTimeoutSec(sec)
    fun setStreamIdleTimeoutSec(sec: Int) = generalHolder.setStreamIdleTimeoutSec(sec)
    fun setMaxNetworkRetries(count: Int) = generalHolder.setMaxNetworkRetries(count)
    fun setSftpChannelLimit(limit: Int) = generalHolder.setSftpChannelLimit(limit)
    fun setSubagentMaxRunning(limit: Int) = generalHolder.setSubagentMaxRunning(limit)
    fun setEnterToSend(enabled: Boolean) = generalHolder.setEnterToSend(enabled)
    fun setAutoExpandReasoning(enabled: Boolean) = generalHolder.setAutoExpandReasoning(enabled)
    fun setCompactionThresholdPercent(percent: Int) = generalHolder.setCompactionThresholdPercent(percent)
    fun setSendFileMaxSizeMb(mb: Int) = generalHolder.setSendFileMaxSizeMb(mb)
    fun setGoalMaxTurns(turns: Int) = generalHolder.setGoalMaxTurns(turns)
    fun setGoalMaxTokens(tokens: Int) = generalHolder.setGoalMaxTokens(tokens)
    fun setDeleteExternalWorkspaceSessions(enabled: Boolean) =
        generalHolder.setDeleteExternalWorkspaceSessions(enabled)
    fun setLanguage(tag: String?) = generalHolder.setLanguage(tag)
    fun markPromptsAnnouncementShown() = generalHolder.markPromptsAnnouncementShown()

    // ── 日志 ──

    val logLevel: StateFlow<LogLevel> get() = logHolder.logLevel
    internal val logViewer: SettingsLogViewer get() = logHolder.logViewer
    fun setLogLevel(level: LogLevel) = logHolder.setLogLevel(level)

    // ── MCP ──

    val mcpEntries: StateFlow<List<McpServerEntry>> get() = mcpHolder.mcpEntries
    val mcpStatuses: StateFlow<List<McpServerStatus>> get() = mcpHolder.mcpStatuses
    val mcpReloading: StateFlow<Boolean> get() = mcpHolder.mcpReloading
    val mcpAuthState: StateFlow<McpAuthUiState> get() = mcpHolder.mcpAuthState
    val mcpImportState: StateFlow<McpImportUiState> get() = mcpHolder.mcpImportState
    fun upsertMcpServer(originalName: String?, initialScope: McpScope?, config: McpServerConfig, scope: McpScope) =
        mcpHolder.upsertMcpServer(originalName, initialScope, config, scope)
    fun saveAndAuthorizeMcpServer(
        originalName: String?,
        initialScope: McpScope?,
        config: McpServerConfig,
        scope: McpScope
    ) = mcpHolder.saveAndAuthorizeMcpServer(originalName, initialScope, config, scope)
    fun deleteMcpServer(name: String, scope: McpScope) = mcpHolder.deleteMcpServer(name, scope)
    fun deleteMcpServers(targets: List<Pair<String, McpScope>>) = mcpHolder.deleteMcpServers(targets)
    fun setMcpServersEnabled(targets: List<Pair<String, McpScope>>, enabled: Boolean) =
        mcpHolder.setMcpServersEnabled(targets, enabled)
    fun reconnectMcpServers(names: Collection<String>) = mcpHolder.reconnectMcpServers(names)
    fun setMcpServerEnabled(name: String, enabled: Boolean, scope: McpScope) =
        mcpHolder.setMcpServerEnabled(name, enabled, scope)
    fun authorizeMcpServer(name: String) = mcpHolder.authorizeMcpServer(name)
    fun cancelMcpAuthorize(name: String) = mcpHolder.cancelMcpAuthorize(name)
    fun importMcpServersFromJson(raw: String, scope: McpScope) = mcpHolder.importMcpServersFromJson(raw, scope)
    fun clearMcpImportState() = mcpHolder.clearMcpImportState()
    fun logoutMcpServer(name: String) = mcpHolder.logoutMcpServer(name)
    fun clearMcpAuthState() = mcpHolder.clearMcpAuthState()
    fun reloadMcp() = mcpHolder.reloadMcp()
    fun reloadMcpServer(name: String) = mcpHolder.reloadMcpServer(name)
    fun getMcpServerTools(serverName: String?): List<McpToolDescriptor> = mcpHolder.getMcpServerTools(serverName)

    // ── 技能与子代理 ──

    val skills: StateFlow<List<SkillUiEntry>> get() = skillsHolder.skills
    val skillSaveState: StateFlow<SkillSaveState> get() = skillsHolder.skillSaveState
    val skillImportState: StateFlow<SkillImportState> get() = skillsHolder.skillImportState
    val skillDeleting: StateFlow<Set<String>> get() = skillsHolder.skillDeleting
    val subAgents: StateFlow<List<SubAgentUiEntry>> get() = skillsHolder.subAgents
    val subAgentSaveState: StateFlow<SubAgentSaveState> get() = skillsHolder.subAgentSaveState
    val subAgentDeleting: StateFlow<Set<String>> get() = skillsHolder.subAgentDeleting
    fun refreshSkills() = skillsHolder.refreshSkills()
    fun setSkillEnabled(name: String, enabled: Boolean, scope: SkillScope) =
        skillsHolder.setSkillEnabled(name, enabled, scope)
    fun setSkillsEnabled(targets: List<Pair<String, SkillScope>>, enabled: Boolean) =
        skillsHolder.setSkillsEnabled(targets, enabled)
    fun deleteSkill(name: String, scope: SkillScope) = skillsHolder.deleteSkill(name, scope)
    fun deleteSkills(targets: List<Pair<String, SkillScope>>) = skillsHolder.deleteSkills(targets)
    fun saveSkill(form: SkillForm, scope: SkillScope, originalName: String? = null) =
        skillsHolder.saveSkill(form, scope, originalName)
    fun clearSkillSaveState() = skillsHolder.clearSkillSaveState()
    fun importSkillFromMarkdown(uri: Uri, scope: SkillScope) = skillsHolder.importSkillFromMarkdown(uri, scope)
    fun importSkillsFromZip(uri: Uri, scope: SkillScope) = skillsHolder.importSkillsFromZip(uri, scope)
    fun clearSkillImportState() = skillsHolder.clearSkillImportState()
    fun refreshSubAgents() = skillsHolder.refreshSubAgents()
    fun setSubAgentEnabled(name: String, enabled: Boolean, scope: AgentDefinitionScope) =
        skillsHolder.setSubAgentEnabled(name, enabled, scope)
    fun setSubAgentsEnabled(targets: List<Pair<String, AgentDefinitionScope>>, enabled: Boolean) =
        skillsHolder.setSubAgentsEnabled(targets, enabled)
    fun saveSubAgent(
        form: AgentDefinitionForm,
        scope: AgentDefinitionScope,
        originalName: String? = null
    ) = skillsHolder.saveSubAgent(form, scope, originalName)
    fun clearSubAgentSaveState() = skillsHolder.clearSubAgentSaveState()
    fun availableToolNames(): List<String> = skillsHolder.availableToolNames()
    fun deleteSubAgent(name: String, scope: AgentDefinitionScope) = skillsHolder.deleteSubAgent(name, scope)
    fun deleteSubAgents(targets: List<Pair<String, AgentDefinitionScope>>) = skillsHolder.deleteSubAgents(targets)

    // ── 权限规则 ──

    val globalRules: StateFlow<List<PermissionRule>> get() = permissionHolder.globalRules
    val projectRules: StateFlow<List<PermissionRule>> get() = permissionHolder.projectRules
    val currentProjectName: StateFlow<String?> get() = permissionHolder.currentProjectName
    val disableSafetyInterception: StateFlow<Boolean> get() = permissionHolder.disableSafetyInterception
    fun deleteGlobalRule(rule: PermissionRule) = permissionHolder.deleteGlobalRule(rule)
    fun deleteProjectRule(rule: PermissionRule) = permissionHolder.deleteProjectRule(rule)
    fun promoteRuleToGlobal(rule: PermissionRule) = permissionHolder.promoteRuleToGlobal(rule)
    fun setDisableSafetyInterception(disabled: Boolean) = permissionHolder.setDisableSafetyInterception(disabled)

    // ── 容器与执行后端 ──

    val activeProfileId: StateFlow<String> get() = containerHolder.activeProfileId
    val defaultContainerId: StateFlow<String> get() = containerHolder.defaultContainerId
    val customProfiles: StateFlow<List<ContainerProfile>> get() = containerHolder.customProfiles
    val profiles: StateFlow<List<ContainerProfile>> get() = containerHolder.profiles
    val containerOsMap: StateFlow<Map<String, String>> get() = containerHolder.containerOsMap
    val containerAnnouncementText: StateFlow<String> get() = containerHolder.containerAnnouncementText
    val containerAnnouncementOutdated: StateFlow<Boolean> get() = containerHolder.containerAnnouncementOutdated
    val imageCatalog: StateFlow<List<ContainerImageEntry>> get() = containerHolder.imageCatalog
    val imageSourceOptions: StateFlow<List<String>> get() = containerHolder.imageSourceOptions
    val selectedImageSource: StateFlow<String> get() = containerHolder.selectedImageSource
    val downloadedImages: StateFlow<Map<String, DownloadedImageRecord>> get() = containerHolder.downloadedImages
    val sourceUnavailableIds: StateFlow<Set<String>> get() = containerHolder.sourceUnavailableIds
    val imageVersions: StateFlow<Map<String, String>> get() = containerHolder.imageVersions
    val containerImageDownload: StateFlow<ContainerImageDownloadUiState> get() = containerHolder.containerImageDownload
    val containerReset: StateFlow<ContainerResetUiState?> get() = containerHolder.containerReset
    val executionMode: StateFlow<ExecutionMode> get() = containerHolder.executionMode
    val activeBackend: StateFlow<ExecutionBackend> get() = containerHolder.activeBackend
    val activeBackendId: StateFlow<String> get() = containerHolder.activeBackendId
    val pluginExecutionBackends: StateFlow<List<ExecutionBackend>> get() = containerHolder.pluginExecutionBackends
    val connectionState: StateFlow<ConnectionState> get() = containerHolder.connectionState
    val remoteConnections: StateFlow<List<RemoteConnection>> get() = containerHolder.remoteConnections
    fun reconnectSsh() = containerHolder.reconnectSsh()
    fun setActiveContainerProfile(id: String) = containerHolder.setActiveContainerProfile(id)
    fun setDefaultContainerId(id: String) = containerHolder.setDefaultContainerId(id)
    fun setActiveExecutionBackend(id: String) = containerHolder.setActiveExecutionBackend(id)
    fun resetContainer(profile: ContainerProfile) = containerHolder.resetContainer(profile)
    fun restoreBuiltinAlpine() = containerHolder.restoreBuiltinAlpine()
    fun saveCustomContainerProfile(profile: ContainerProfile) = containerHolder.saveCustomContainerProfile(profile)
    fun reorderContainerProfiles(fromIndex: Int, toIndex: Int) =
        containerHolder.reorderContainerProfiles(fromIndex, toIndex)
    fun editCustomContainerProfile(profile: ContainerProfile) = containerHolder.editCustomContainerProfile(profile)
    fun deleteContainerProfile(profile: ContainerProfile) = containerHolder.deleteContainerProfile(profile)
    fun markContainerAnnouncementShown() = containerHolder.markContainerAnnouncementShown()
    fun setImageSource(sourceId: String) = containerHolder.setImageSource(sourceId)
    fun sourceDisplayName(sourceId: String, languageTag: String?): String =
        containerHolder.sourceDisplayName(sourceId, languageTag)
    fun startContainerImageDownload(entry: ContainerImageEntry, sourceId: String) =
        containerHolder.startContainerImageDownload(entry, sourceId)
    fun cancelContainerImageDownload() = containerHolder.cancelContainerImageDownload()
    fun importDownloadedImage(entryId: String, fileUri: String) =
        containerHolder.importDownloadedImage(entryId, fileUri)
    fun deleteDownloadedImage(entryId: String) = containerHolder.deleteDownloadedImage(entryId)
    fun deleteDownloadedImages(entryIds: Set<String>) = containerHolder.deleteDownloadedImages(entryIds)

    // ── Token 统计 ──

    val tokenStatsPeriod: StateFlow<TokenStatsPeriod> get() = tokenStatsHolder.tokenStatsPeriod
    val tokenStats: StateFlow<TokenStatsUiState> get() = tokenStatsHolder.tokenStats
    val filterProviderId: StateFlow<String?> get() = tokenStatsHolder.filterProviderId
    val filterModel: StateFlow<String?> get() = tokenStatsHolder.filterModel
    fun setTokenStatsPeriod(period: TokenStatsPeriod) = tokenStatsHolder.setTokenStatsPeriod(period)
    fun setFilterProviderId(providerId: String?) = tokenStatsHolder.setFilterProviderId(providerId)
    fun setFilterModel(model: String?) = tokenStatsHolder.setFilterModel(model)
    fun clearTokenStatsFilters() = tokenStatsHolder.clearTokenStatsFilters()
    fun setFilterCallKind(kind: String?) = tokenStatsHolder.setFilterCallKind(kind)
    fun setFilterCallStatus(status: String?) = tokenStatsHolder.setFilterCallStatus(status)
    fun setTokenStatsPage(page: Int) = tokenStatsHolder.setTokenStatsPage(page)
    fun setProviderStatsPage(page: Int) = tokenStatsHolder.setProviderStatsPage(page)
    fun setModelStatsPage(page: Int) = tokenStatsHolder.setModelStatsPage(page)
    fun resetTokenStats() = tokenStatsHolder.resetTokenStats()

    // ── 检查更新 ──

    val updateCheckState: StateFlow<UpdateCheckUiState> get() = updateHolder.updateCheckState
    val updateCheckVisible: StateFlow<Boolean> get() = updateHolder.updateCheckVisible
    val updateCheckEnabled: StateFlow<Boolean> get() = updateHolder.updateCheckEnabled
    val updateCheckChannel: StateFlow<UpdateChannel> get() = updateHolder.updateCheckChannel
    val updateCheckMirror: StateFlow<String> get() = updateHolder.updateCheckMirror
    val inAppInstallSupported: Boolean get() = updateHolder.inAppInstallSupported
    fun checkUpdate(manual: Boolean) = updateHolder.checkUpdate(manual)
    fun downloadAndInstall() = updateHolder.downloadAndInstall()
    fun dismissUpdateCheck() = updateHolder.dismissUpdateCheck()
    fun setUpdateCheckEnabled(enabled: Boolean) = updateHolder.setUpdateCheckEnabled(enabled)
    fun setUpdateCheckChannel(channel: UpdateChannel) = updateHolder.setUpdateCheckChannel(channel)
    fun setUpdateCheckMirror(mirror: String) = updateHolder.setUpdateCheckMirror(mirror)
}
