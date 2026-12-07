package com.aicode.feature.settings.presentation.component

import com.aicode.feature.onboarding.domain.OnboardingStep
import com.aicode.feature.onboarding.presentation.onboardingTarget
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import com.aicode.core.ui.AdaptiveModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.platform.LocalClipboard
import android.content.ClipData
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.AppTextField
import com.aicode.core.ui.FloatingSelectionBar
import com.aicode.core.ui.FloatingTabBar
import com.aicode.core.ui.FloatingTabItem
import com.aicode.core.ui.SelectionActionButton
import com.aicode.core.ui.SelectionActionDangerButton
import com.aicode.core.ui.SelectionToggleAction
import com.aicode.feature.settings.data.local.CustomModelMetadataStore
import com.aicode.feature.settings.data.local.ProviderPreset
import com.aicode.feature.settings.domain.model.AIProviderConfig
import com.aicode.feature.settings.domain.model.DEFAULT_PROVIDER_MAX_CONCURRENT_REQUESTS
import com.aicode.feature.settings.domain.model.KeyRotationStrategy
import com.aicode.feature.settings.domain.model.ModelMetadata
import com.aicode.feature.settings.domain.model.ProviderKey
import com.aicode.feature.settings.domain.model.ProviderType
import com.aicode.feature.settings.data.repository.ProxyConfig
import com.aicode.feature.settings.domain.model.ProxyType
import com.aicode.feature.settings.domain.model.mergeModelMetadata
import com.aicode.feature.settings.domain.model.modelMetadataKey
import com.aicode.feature.settings.domain.model.sanitized
import com.aicode.feature.settings.presentation.FetchState
import com.aicode.feature.settings.presentation.SettingsViewModel
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.ArrowLeft
import compose.icons.feathericons.Check
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.ChevronUp
import android.widget.Toast
import compose.icons.feathericons.Copy
import compose.icons.feathericons.Terminal
import compose.icons.feathericons.Cpu
import compose.icons.feathericons.DownloadCloud
import compose.icons.feathericons.Eye
import compose.icons.feathericons.EyeOff
import compose.icons.feathericons.FileText
import compose.icons.feathericons.Folder
import compose.icons.feathericons.Play
import compose.icons.feathericons.Plus
import compose.icons.feathericons.Sliders
import compose.icons.feathericons.Trash2
import compose.icons.feathericons.X
import com.aicode.feature.agent.presentation.component.AdaptiveCardView
import com.aicode.feature.settings.domain.model.ProviderDashboardResult
import com.aicode.feature.settings.domain.model.ProviderDashboardState
import androidx.compose.ui.res.stringResource
import com.aicode.R
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProviderEditorScreen(
    viewModel: SettingsViewModel,
    initialProvider: AIProviderConfig?,
    onNavigateBack: () -> Unit,
    onSave: (AIProviderConfig) -> Unit,
    /**
     * 从预设库新建时预填的名称/类型/Base URL/模型列表；
     * 仅当 [initialProvider] 为 null（新建场景）时生效。
     */
    presetPrefill: ProviderPreset? = null,
    initialTab: Int = 0,
    onboardingStep: OnboardingStep? = null,
    onOnboardingModelAdded: (() -> Unit)? = null,
    onOnboardingDismissFetchDialog: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val presetType by remember {
        mutableStateOf(presetPrefill?.type?.let { runCatching { ProviderType.valueOf(it) }.getOrNull() })
    }
    var name by remember { mutableStateOf(initialProvider?.name ?: presetPrefill?.name ?: "") }
    var apiKey by remember { mutableStateOf(initialProvider?.apiKey ?: "") }
    var apiKeyVisible by remember { mutableStateOf(false) }
    var multiKeyEnabled by remember { mutableStateOf(initialProvider?.multiKeyEnabled ?: false) }
    val apiKeys = remember { mutableStateListOf<ProviderKey>().apply { addAll(initialProvider?.apiKeys ?: emptyList()) } }
    var keyRotationStrategy by remember { mutableStateOf(initialProvider?.keyRotationStrategy ?: KeyRotationStrategy.SEQUENTIAL) }
    var keyCooldownMinutes by remember { mutableIntStateOf(initialProvider?.keyCooldownMinutes ?: 5) }
    var keySwitchStatusCodes by remember {
        mutableStateOf(initialProvider?.keySwitchStatusCodes?.joinToString(",") ?: "")
    }
    var maxConcurrentRequests by remember {
        mutableStateOf((initialProvider?.maxConcurrentRequests ?: DEFAULT_PROVIDER_MAX_CONCURRENT_REQUESTS).toString())
    }
    var baseUrl by remember { mutableStateOf(initialProvider?.baseUrl ?: presetPrefill?.baseUrl ?: "") }
    var useFullUrl by remember { mutableStateOf(initialProvider?.useFullUrl ?: false) }
    var useResponseApi by remember { mutableStateOf(initialProvider?.useResponseApi ?: false) }
    var useResponseWebSocket by remember { mutableStateOf(initialProvider?.useResponseWebSocket ?: false) }
    var anthropicCacheBreakpoints by remember { mutableStateOf(initialProvider?.anthropicCacheBreakpoints ?: true) }
    var openaiChatCacheKey by remember { mutableStateOf(initialProvider?.openaiChatCacheKey ?: false) }
    var dashboardScriptPath by remember { mutableStateOf(initialProvider?.dashboardScriptPath ?: "") }
    val scriptParams = remember {
        mutableStateListOf<Pair<String, String>>().apply {
            addAll(initialProvider?.scriptParams?.toList() ?: emptyList())
        }
    }
    val customHeaders = remember {
        mutableStateListOf<Pair<String, String>>().apply {
            addAll(initialProvider?.customHeaders?.toList() ?: emptyList())
        }
    }
    var proxyEnabled by remember { mutableStateOf(initialProvider?.proxyEnabled ?: false) }
    var proxyType by remember { mutableStateOf(initialProvider?.proxyType ?: ProxyType.HTTP) }
    var proxyHost by remember { mutableStateOf(initialProvider?.proxyHost ?: "") }
    var proxyPort by remember { mutableIntStateOf(initialProvider?.proxyPort ?: 0) }
    var proxyUsername by remember { mutableStateOf(initialProvider?.proxyUsername ?: "") }
    var proxyPassword by remember { mutableStateOf(initialProvider?.proxyPassword ?: "") }
    var isEnabled by remember { mutableStateOf(initialProvider?.isEnabled ?: true) }
    var type by remember { mutableStateOf(initialProvider?.type ?: presetType ?: ProviderType.OPENAI) }
    val providerId = remember { initialProvider?.id ?: System.currentTimeMillis().toString() }
    val models = remember {
        mutableStateListOf<String>().apply {
            addAll(initialProvider?.models ?: presetPrefill?.models ?: emptyList())
        }
    }
    val customMetadataStore = remember { CustomModelMetadataStore(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var customMetadata by remember { mutableStateOf<Map<String, ModelMetadata>>(emptyMap()) }
    var editingModel by remember { mutableStateOf<String?>(null) }
    val pagerState = rememberPagerState(initialPage = initialTab) { 2 }
    LaunchedEffect(initialTab) {
        if (pagerState.currentPage != initialTab) {
            pagerState.animateScrollToPage(initialTab)
        }
    }
    var showTypeSheet by remember { mutableStateOf(false) }
    var showAddModelSheet by remember { mutableStateOf(false) }
    var showFetchDialog by remember { mutableStateOf(false) }
    var showScriptPickerSheet by remember { mutableStateOf(false) }
    var showProxyPage by remember { mutableStateOf(false) }
    var showKeysPage by remember { mutableStateOf(false) }
    var showHeadersSheet by remember { mutableStateOf(false) }
    var showScriptParamsSheet by remember { mutableStateOf(false) }
    var fetchDialogKey by remember { mutableIntStateOf(0) }

    // 两个 tab 的滚动状态提升到页面层，聚合出「是否正在滚动」供底部 tab栏滚动弱化（同 Git 页面）。
    val configScrollState = rememberScrollState()
    val modelsListState = rememberLazyListState()
    var modelsOrderDirty by remember { mutableStateOf(false) }
    val tabsScrolling by remember {
        derivedStateOf {
            configScrollState.isScrollInProgress || modelsListState.isScrollInProgress
        }
    }

    val fetchState by viewModel.fetchState.collectAsStateWithLifecycle()
    val autoRemoveStaleModels by viewModel.autoRemoveStaleModels.collectAsStateWithLifecycle()
    val testResults by viewModel.testResults.collectAsStateWithLifecycle()
    val testing by viewModel.testing.collectAsStateWithLifecycle()
    val proxyTestState by viewModel.proxyTestState.collectAsStateWithLifecycle()
    val dashboardTestState by viewModel.dashboardTestState.collectAsStateWithLifecycle()
    val dashboardScripts by viewModel.dashboardScripts.collectAsStateWithLifecycle()
    val modelMetadata by viewModel.modelMetadata.collectAsStateWithLifecycle()
    val modelIdSet by remember {
        derivedStateOf { models.toSet() }
    }

    DisposableEffect(Unit) {
        viewModel.resetFetchState()
        viewModel.clearTestResults()
        viewModel.clearDashboardTestState()
        onDispose {
            viewModel.resetFetchState()
            viewModel.clearTestResults()
            viewModel.clearDashboardTestState()
        }
    }

    LaunchedEffect(type, modelIdSet) {
        viewModel.resolveModelMetadata(providerId, type, models.toList())
    }

    LaunchedEffect(onboardingStep) {
        if (onboardingStep == OnboardingStep.SIMULATE_FETCH_DIALOG) {
            fetchDialogKey++
            showFetchDialog = true
        }
    }

    LaunchedEffect(providerId) {
        customMetadata = customMetadataStore.all()
    }

    fun currentConfig() = AIProviderConfig(
        id = providerId,
        name = name.ifEmpty { context.getString(R.string.provider_new) },
        type = type,
        apiKey = apiKey,
        multiKeyEnabled = multiKeyEnabled,
        apiKeys = apiKeys.toList(),
        keyRotationStrategy = keyRotationStrategy,
        keyCooldownMinutes = keyCooldownMinutes,
        keySwitchStatusCodes = keySwitchStatusCodes.split(",").mapNotNull { it.trim().toIntOrNull() },
        maxConcurrentRequests = maxConcurrentRequests.toIntOrNull()
            ?.coerceAtLeast(0)
            ?: if (maxConcurrentRequests.isBlank()) DEFAULT_PROVIDER_MAX_CONCURRENT_REQUESTS else Int.MAX_VALUE,
        baseUrl = baseUrl.ifBlank { defaultProviderBaseUrl(type) },
        useFullUrl = useFullUrl,
        isEnabled = isEnabled,
        defaultModel = initialProvider?.defaultModel ?: "",
        models = models.toList(),
        selectedModel = initialProvider?.selectedModel ?: "",
        useResponseApi = useResponseApi,
        useResponseWebSocket = useResponseWebSocket,
        anthropicCacheBreakpoints = anthropicCacheBreakpoints,
        openaiChatCacheKey = openaiChatCacheKey,
        dashboardScriptPath = dashboardScriptPath,
        dashboardRefreshInterval = initialProvider?.dashboardRefreshInterval ?: 5,
        customHeaders = customHeaders.filter { it.first.isNotBlank() }.toMap(),
        sortOrder = initialProvider?.sortOrder ?: -1,
        proxyEnabled = proxyEnabled,
        proxyType = proxyType,
        proxyHost = proxyHost,
        proxyPort = proxyPort,
        proxyUsername = proxyUsername,
        proxyPassword = proxyPassword,
        scriptParams = scriptParams.filter { it.first.isNotBlank() }.toMap()
    ).sanitized()

    // 新建场景下判断用户是否填写了实质内容：名称、API Key、Base URL 任一非空白，或已添加模型 / DIY 脚本参数。
    // 全空白时退出编辑页（防止新建一个名为「默认供应商」的空记录）。
    fun hasSubstantiveInput(): Boolean =
        initialProvider != null ||
            name.isNotBlank() ||
            apiKey.isNotBlank() ||
            apiKeys.any { it.value.isNotBlank() } ||
            baseUrl.isNotBlank() ||
            dashboardScriptPath.isNotBlank() ||
            scriptParams.any { it.first.isNotBlank() } ||
            customHeaders.any { it.first.isNotBlank() } ||
            models.isNotEmpty()

    var lastSubmittedConfig by remember {
        mutableStateOf(if (initialProvider != null) currentConfig() else null)
    }

    fun saveCurrent() {
        if (!hasSubstantiveInput()) return
        val config = currentConfig()
        if (config == lastSubmittedConfig) return
        onSave(config)
        lastSubmittedConfig = config
    }

    // 拉取成功后自动对齐：远端已不存在的本地模型直接移除（可在「偏好设置」关掉）。拉取失败或返回空列表时不动列表。
    LaunchedEffect(fetchState, showFetchDialog, autoRemoveStaleModels) {
        if (!autoRemoveStaleModels) return@LaunchedEffect
        val state = fetchState
        if (!showFetchDialog || state !is FetchState.Success) return@LaunchedEffect
        val remote = state.models.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (remote.isEmpty()) return@LaunchedEffect
        val stale = models.filterNot { it in remote }
        if (stale.isNotEmpty()) {
            models.removeAll(stale)
            saveCurrent()
            Toast.makeText(
                context,
                context.getString(R.string.provider_models_aligned_removed, stale.size),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val modelsReorderableState = rememberReorderableLazyListState(modelsListState) { from, to ->
        if (from.index !in models.indices || to.index !in models.indices || from.index == to.index) return@rememberReorderableLazyListState
        models.add(to.index, models.removeAt(from.index))
        modelsOrderDirty = true
    }
    val hapticFeedback = LocalHapticFeedback.current

    var isSelectionMode by rememberSaveable { mutableStateOf(false) }
    val selectedModels = remember { mutableStateListOf<String>() }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage == 0 && isSelectionMode) {
            isSelectionMode = false
            selectedModels.clear()
        }
    }

    fun saveAndNavigateBack() {
        modelsOrderDirty = false
        saveCurrent()
        onNavigateBack()
    }

    if (showProxyPage || showKeysPage) {
        BackHandler {
            showProxyPage = false
            showKeysPage = false
        }
    } else if (isSelectionMode) {
        BackHandler {
            isSelectionMode = false
            selectedModels.clear()
        }
    } else {
        BackHandler { saveAndNavigateBack() }
    }

    Scaffold(
        containerColor = settingsPageBackground(),
        topBar = {
            TopAppBar(
                title = { Text(if (initialProvider == null) stringResource(R.string.provider_add) else stringResource(R.string.provider_edit)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = settingsPageBackground(),
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                navigationIcon = {
                    IconButton(onClick = {
                        if (isSelectionMode) {
                            isSelectionMode = false
                            selectedModels.clear()
                        } else {
                            saveAndNavigateBack()
                        }
                    }) {
                        Icon(FeatherIcons.ArrowLeft, contentDescription = stringResource(R.string.common_back))
                    }
                },
                actions = {
                    if (pagerState.currentPage == 1 && models.isNotEmpty()) {
                        SelectionToggleAction(
                            active = isSelectionMode,
                            onToggle = {
                                isSelectionMode = !isSelectionMode
                                if (!isSelectionMode) selectedModels.clear()
                            },
                            contentDescription = stringResource(R.string.provider_models_select)
                        )
                    }
                    IconButton(onClick = {
                        scope.launch { pagerState.animateScrollToPage(1) }
                        showAddModelSheet = true
                    }) {
                        Icon(FeatherIcons.Plus, contentDescription = stringResource(R.string.provider_add_model))
                    }
                }
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            HorizontalPager(
                state = pagerState,
                userScrollEnabled = !isSelectionMode,
                modifier = Modifier.fillMaxSize()
            ) { tab ->
                if (tab == 0) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(configScrollState)
                            .padding(horizontal = Spacing.lg)
                            .padding(bottom = 70.dp),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                    // ── 基本信息 ──
                    SettingsGroupHeader(text = stringResource(R.string.provider_section_basic))
                    SettingsGroup(
                        modifier = Modifier.onboardingTarget(OnboardingStep.PROVIDER_CONFIG_INFO)
                    ) {
                        ProviderTextFieldRow(
                            label = stringResource(R.string.common_name),
                            value = name,
                            onValueChange = { name = it }
                        )
                        if (!multiKeyEnabled) {
                            ProviderTextFieldRow(
                                label = stringResource(R.string.provider_api_key),
                                value = apiKey,
                                onValueChange = { apiKey = it },
                                visualTransformation = if (apiKeyVisible) {
                                    VisualTransformation.None
                                } else {
                                    PasswordVisualTransformation()
                                },
                                trailing = {
                                    Icon(
                                        imageVector = if (apiKeyVisible) FeatherIcons.EyeOff else FeatherIcons.Eye,
                                        contentDescription = stringResource(
                                            if (apiKeyVisible) R.string.provider_hide_api_key else R.string.provider_show_api_key
                                        ),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clickable { apiKeyVisible = !apiKeyVisible }
                                            .padding(2.dp)
                                    )
                                }
                            )
                        }
                        ProviderTextFieldRow(
                            label = stringResource(R.string.provider_base_url),
                            value = baseUrl,
                            onValueChange = { baseUrl = it }
                        )
                        SettingsDivider()
                        SettingsRow(
                            icon = null,
                            title = stringResource(R.string.provider_headers_title),
                            subtitle = if (customHeaders.isEmpty()) {
                                stringResource(R.string.provider_headers_desc)
                            } else {
                                stringResource(R.string.provider_headers_count, customHeaders.count { it.first.isNotBlank() })
                            },
                            onClick = { showHeadersSheet = true },
                            trailing = {
                                Text(
                                    text = if (customHeaders.isEmpty()) {
                                        stringResource(R.string.provider_headers_add)
                                    } else {
                                        stringResource(R.string.provider_headers_manage)
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        )
                        SettingsDivider()
                        SettingsRow(
                            icon = null,
                            title = stringResource(R.string.provider_section_type),
                            onClick = { showTypeSheet = true },
                            trailing = {
                                Text(
                                    text = providerTypeLabel(type),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        )
                    }

                    // ── 选项 ──
                    SettingsGroupHeader(text = stringResource(R.string.provider_section_options))
                    SettingsGroup {
                        ProviderSwitchRow(
                            title = stringResource(R.string.common_enabled),
                            checked = isEnabled,
                            onCheckedChange = { isEnabled = it }
                        )
                        SettingsDivider()
                        ProviderTextFieldRow(
                            label = stringResource(R.string.provider_max_concurrent_requests),
                            value = maxConcurrentRequests,
                            onValueChange = { value ->
                                if (value.all { it in '0'..'9' }) maxConcurrentRequests = value
                            },
                            placeholder = DEFAULT_PROVIDER_MAX_CONCURRENT_REQUESTS.toString(),
                            keyboardType = KeyboardType.Number
                        )
                        Text(
                            text = stringResource(R.string.provider_max_concurrent_requests_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs)
                        )
                        SettingsDivider()
                        ProviderSwitchRow(
                            title = stringResource(R.string.provider_full_url),
                            subtitle = stringResource(R.string.provider_full_url_desc),
                            checked = useFullUrl,
                            onCheckedChange = { useFullUrl = it }
                        )
                        // 新版端点开关：OpenAI 是 Responses API，Gemini 是 Interactions API，
                        // 共用 useResponseApi 一个字段（语义一致：切到该家的新版统一端点）。
                        if (type == ProviderType.OPENAI || type == ProviderType.GEMINI) {
                            SettingsDivider()
                            ProviderSwitchRow(
                                title = stringResource(
                                    if (type == ProviderType.GEMINI) R.string.provider_interactions_api
                                    else R.string.provider_response_api
                                ),
                                checked = useResponseApi,
                                onCheckedChange = { useResponseApi = it }
                            )
                        }
                        if (type == ProviderType.OPENAI && useResponseApi) {
                            SettingsDivider()
                            ProviderSwitchRow(
                                title = stringResource(R.string.provider_response_websocket_title),
                                subtitle = stringResource(R.string.provider_response_websocket_subtitle),
                                checked = useResponseWebSocket,
                                onCheckedChange = { useResponseWebSocket = it }
                            )
                        }
                        if (type == ProviderType.OPENAI) {
                            SettingsDivider()
                            ProviderSwitchRow(
                                title = stringResource(R.string.provider_cache_openai_chat_title),
                                subtitle = stringResource(R.string.provider_cache_openai_chat_subtitle),
                                checked = openaiChatCacheKey,
                                onCheckedChange = { openaiChatCacheKey = it }
                            )
                        }
                        if (type == ProviderType.ANTHROPIC) {
                            SettingsDivider()
                            ProviderSwitchRow(
                                title = stringResource(R.string.provider_cache_anthropic_title),
                                subtitle = stringResource(R.string.provider_cache_anthropic_subtitle),
                                checked = anthropicCacheBreakpoints,
                                onCheckedChange = { anthropicCacheBreakpoints = it }
                            )
                        }
                        SettingsDivider()
                        ProviderSwitchRow(
                            title = stringResource(R.string.provider_multi_key_title),
                            subtitle = stringResource(R.string.provider_multi_key_subtitle),
                            checked = multiKeyEnabled,
                            onCheckedChange = { enabled ->
                                multiKeyEnabled = enabled
                                // 开启时把已填的单 Key 带进列表，避免输入框隐藏后看起来「刚填的 Key 丢了」。
                                if (enabled && apiKeys.isEmpty() && apiKey.isNotBlank()) apiKeys.add(ProviderKey(apiKey))
                            }
                        )
                        if (multiKeyEnabled) {
                            SettingsDivider()
                            SettingsRow(
                                icon = null,
                                title = stringResource(R.string.provider_multi_key_manage),
                                onClick = { showKeysPage = true },
                                trailing = {
                                    Text(
                                        text = stringResource(
                                            R.string.provider_multi_key_summary,
                                            apiKeys.count { it.value.isNotBlank() },
                                            keyRotationStrategyLabel(keyRotationStrategy)
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            )
                        }
                        SettingsDivider()
                        SettingsRow(
                            icon = null,
                            title = stringResource(R.string.proxy_title),
                            onClick = { showProxyPage = true },
                            trailing = {
                                Text(
                                    text = if (proxyEnabled) {
                                        "${proxyTypeLabel(proxyType)} ${proxyHost}:${proxyPort}"
                                    } else {
                                        stringResource(R.string.provider_proxy_off)
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        )
                    }

                    // ── 自定义面板 (DIY) ──
                    SettingsGroupHeader(text = stringResource(R.string.provider_section_dashboard))
                    SettingsGroup {
                        ProviderTextFieldRow(
                            label = stringResource(R.string.provider_dashboard_script),
                            value = dashboardScriptPath,
                            onValueChange = { dashboardScriptPath = it },
                            placeholder = stringResource(R.string.provider_dashboard_script_placeholder),
                            trailing = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (dashboardScriptPath.isNotBlank()) {
                                        IconButton(
                                            onClick = { dashboardScriptPath = "" },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                imageVector = FeatherIcons.X,
                                                contentDescription = stringResource(R.string.provider_dashboard_clear_script),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            showScriptPickerSheet = true
                                            viewModel.loadDashboardScripts()
                                        },
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        Icon(
                                            imageVector = FeatherIcons.Folder,
                                            contentDescription = stringResource(R.string.provider_dashboard_select_script),
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }
                        )
                        SettingsDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.lg, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.provider_dashboard_test_btn),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.provider_dashboard_script_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(Spacing.sm))
                            IconButton(
                                onClick = {
                                    focusManager.clearFocus()
                                    viewModel.testDashboardScript(currentConfig(), dashboardScriptPath)
                                },
                                enabled = dashboardScriptPath.isNotBlank() && dashboardTestState !is ProviderDashboardState.Loading,
                                modifier = Modifier.size(36.dp)
                            ) {
                                if (dashboardTestState is ProviderDashboardState.Loading) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                } else {
                                    Icon(
                                        imageVector = FeatherIcons.Play,
                                        contentDescription = stringResource(R.string.provider_dashboard_run_test),
                                        tint = if (dashboardScriptPath.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                        SettingsDivider()
                        SettingsRow(
                            icon = null,
                            title = stringResource(R.string.provider_script_params_title),
                            subtitle = if (scriptParams.isEmpty()) {
                                stringResource(R.string.provider_script_params_desc)
                            } else {
                                stringResource(R.string.provider_script_params_count, scriptParams.count { it.first.isNotBlank() })
                            },
                            onClick = { showScriptParamsSheet = true },
                            trailing = {
                                Text(
                                    text = if (scriptParams.isEmpty()) {
                                        stringResource(R.string.provider_script_param_add)
                                    } else {
                                        stringResource(R.string.provider_script_param_manage)
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        )
                        if (dashboardTestState !is ProviderDashboardState.Idle) {
                            SettingsDivider()
                            DashboardTestResultBox(
                                state = dashboardTestState,
                                providerName = name.ifBlank { stringResource(R.string.provider_dashboard_preview_title) }
                            )
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = Spacing.lg)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = Spacing.md, end = Spacing.xs, top = Spacing.sm, bottom = Spacing.sm),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            stringResource(R.string.provider_models_count, models.size),
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                fetchDialogKey++
                                showFetchDialog = true
                            },
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            ),
                            modifier = Modifier.onboardingTarget(OnboardingStep.PROVIDER_FETCH_MODELS)
                        ) {
                            Icon(FeatherIcons.DownloadCloud, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(Spacing.xs))
                            Text(stringResource(R.string.provider_fetch_models))
                        }
                    }
                    if (models.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(vertical = Spacing.xl),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                            ) {
                                Text(
                                    text = stringResource(R.string.provider_no_models),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = stringResource(R.string.provider_no_models_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            state = modelsListState,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(bottom = if (isSelectionMode) 88.dp else 70.dp)
                        ) {
                            itemsIndexed(
                                items = models,
                                key = { _, model -> model }
                            ) { index, model ->
                                ReorderableItem(
                                    state = modelsReorderableState,
                                    key = model
                                ) { isDragging ->
                                    val isFirst = index == 0
                                    val isLast = index == models.lastIndex
                                    val shape = if (isDragging) {
                                        RoundedCornerShape(Radius.lg)
                                    } else {
                                        RoundedCornerShape(
                                            topStart = if (isFirst) Radius.lg else 0.dp,
                                            topEnd = if (isFirst) Radius.lg else 0.dp,
                                            bottomStart = if (isLast) Radius.lg else 0.dp,
                                            bottomEnd = if (isLast) Radius.lg else 0.dp
                                        )
                                    }
                                    val dragScale by animateFloatAsState(
                                        targetValue = if (isDragging) 0.95f else 1f,
                                        animationSpec = tween(durationMillis = if (isDragging) 120 else 220),
                                        label = "modelDragScale"
                                    )
                                    val dragElevation by animateDpAsState(
                                        targetValue = if (isDragging) 8.dp else 0.dp,
                                        animationSpec = tween(durationMillis = if (isDragging) 120 else 220),
                                        label = "modelDragElevation"
                                    )
                                    Surface(
                                        shape = shape,
                                        color = MaterialTheme.semanticColors.cardSurface,
                                        shadowElevation = dragElevation,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .zIndex(if (isDragging) 1f else 0f)
                                            .graphicsLayer {
                                                scaleX = dragScale
                                                scaleY = dragScale
                                            }
                                    ) {
                                        ProviderModelRow(
                                            model = model,
                                            metadata = mergeModelMetadata(model, modelMetadata[modelMetadataKey(providerId, model)], customMetadata[modelMetadataKey(providerId, model)]),
                                            testing = model in testing,
                                            result = testResults[model],
                                            onTest = { viewModel.testModel(currentConfig(), model) },
                                            onEdit = {
                                                editingModel = model
                                                showAddModelSheet = true
                                            },
                                            onRemove = {
                                                models.remove(model)
                                                selectedModels.remove(model)
                                                scope.launch {
                                                    customMetadataStore.remove(providerId, model)
                                                    customMetadata = customMetadataStore.all()
                                                }
                                                saveCurrent()
                                            },
                                            showDivider = !isLast && !isDragging,
                                            selectionMode = isSelectionMode,
                                            selected = model in selectedModels,
                                            onToggleSelect = {
                                                if (model in selectedModels) {
                                                    selectedModels.remove(model)
                                                } else {
                                                    selectedModels.add(model)
                                                }
                                            },
                                            dragModifier = if (isSelectionMode) Modifier else Modifier.longPressDraggableHandle(
                                                onDragStarted = {
                                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                                },
                                                onDragStopped = {
                                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.GestureEnd)
                                                    if (modelsOrderDirty) {
                                                        modelsOrderDirty = false
                                                        saveCurrent()
                                                    }
                                                }
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }

            AnimatedVisibility(
                visible = !isSelectionMode,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut()
            ) {
                FloatingTabBar(
                    pagerState = pagerState,
                    items = listOf(
                        FloatingTabItem(FeatherIcons.Sliders, stringResource(R.string.provider_config)),
                        FloatingTabItem(FeatherIcons.Cpu, stringResource(R.string.common_model))
                    ),
                    maskColor = settingsPageBackground(),
                    isScrolling = tabsScrolling
                )
            }

            val allModelsSelected = models.isNotEmpty() && selectedModels.size == models.size
            FloatingSelectionBar(
                visible = isSelectionMode,
                selectedCount = selectedModels.size,
                allSelected = allModelsSelected,
                onToggleSelectAll = {
                    if (allModelsSelected) {
                        selectedModels.clear()
                    } else {
                        selectedModels.clear()
                        selectedModels.addAll(models)
                    }
                },
                onExit = {
                    isSelectionMode = false
                    selectedModels.clear()
                },
                selectedCountText = stringResource(R.string.provider_models_selected_count, selectedModels.size),
                selectAllText = stringResource(
                    if (allModelsSelected) R.string.provider_models_deselect_all else R.string.provider_models_select_all
                ),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                val anySelectedTesting = selectedModels.any { it in testing }
                SelectionActionButton(
                    text = stringResource(R.string.provider_models_batch_test),
                    icon = FeatherIcons.Play,
                    enabled = selectedModels.isNotEmpty(),
                    loading = anySelectedTesting,
                    tint = MaterialTheme.colorScheme.primary,
                    onClick = {
                        selectedModels.filterNot { it in testing }.forEach { m ->
                            viewModel.testModel(currentConfig(), m)
                        }
                    }
                )
                SelectionActionDangerButton(
                    text = stringResource(R.string.provider_models_batch_delete),
                    enabled = selectedModels.isNotEmpty(),
                    onClick = { showBatchDeleteConfirm = true }
                )
            }
        }
    }

    if (showTypeSheet) {
        ProviderTypeSelectionSheet(
            selected = type,
            onSelected = { type = it },
            onDismiss = { showTypeSheet = false }
        )
    }

    if (showProxyPage) {
        ProviderProxyPage(
            config = ProxyConfig(
                enabled = proxyEnabled,
                type = proxyType,
                host = proxyHost,
                port = proxyPort,
                username = proxyUsername,
                password = proxyPassword
            ),
            testState = proxyTestState,
            onBack = { showProxyPage = false },
            onSetEnabled = { proxyEnabled = it },
            onSetType = { proxyType = it },
            onSetHost = { proxyHost = it },
            onSetPort = { proxyPort = it },
            onSetUsername = { proxyUsername = it },
            onSetPassword = { proxyPassword = it },
            onTestProxy = { url ->
                viewModel.testProxy(
                    ProxyConfig(
                        enabled = true,
                        type = proxyType,
                        host = proxyHost,
                        port = proxyPort,
                        username = proxyUsername,
                        password = proxyPassword
                    ),
                    url
                )
            }
        )
    }

    if (showKeysPage) {
        ProviderKeysPage(
            keys = apiKeys,
            strategy = keyRotationStrategy,
            cooldownMinutes = keyCooldownMinutes,
            switchStatusCodes = keySwitchStatusCodes,
            onBack = { showKeysPage = false },
            onSetStrategy = { keyRotationStrategy = it },
            onSetCooldownMinutes = { keyCooldownMinutes = it },
            onSetSwitchStatusCodes = { keySwitchStatusCodes = it }
        )
    }

    if (showScriptPickerSheet) {
        ScriptPickerBottomSheet(
            scripts = dashboardScripts,
            onSelect = { selectedScript ->
                dashboardScriptPath = selectedScript
                showScriptPickerSheet = false
            },
            onDismiss = { showScriptPickerSheet = false }
        )
    }

    if (showHeadersSheet) {
        ProviderHeadersSheet(
            headers = customHeaders,
            onDismiss = { showHeadersSheet = false }
        )
    }

    if (showScriptParamsSheet) {
        ProviderScriptParamsSheet(
            params = scriptParams,
            onDismiss = { showScriptParamsSheet = false }
        )
    }

    if (showAddModelSheet) {
        key(editingModel) {
            AddModelSheet(
                existingModels = models,
                title = if (editingModel != null) {
                    stringResource(R.string.provider_edit_model)
                } else {
                    stringResource(R.string.provider_add_model)
                },
                confirmLabel = if (editingModel != null) {
                    stringResource(R.string.common_save)
                } else {
                    stringResource(R.string.common_add)
                },
                initial = editingModel?.let { mergeModelMetadata(it, modelMetadata[modelMetadataKey(providerId, it)], customMetadata[modelMetadataKey(providerId, it)]) },
                resolveDefault = { id -> viewModel.resolveAutoModelMetadata(type, id) },
                onSave = { model, meta ->
                    val editing = editingModel
                    if (editing != null && model != editing) {
                        val idx = models.indexOf(editing)
                        if (idx >= 0) models[idx] = model else models.add(model)
                    } else if (model !in models) {
                        models.add(model)
                    }
                    scope.launch {
                        if (editing != null && model != editing) {
                            customMetadataStore.remove(providerId, editing)
                        }
                        customMetadataStore.put(providerId, model, meta)
                        customMetadata = customMetadataStore.all()
                    }
                    saveCurrent()
                    editingModel = null
                    showAddModelSheet = false
                },
                onDismiss = {
                    editingModel = null
                    showAddModelSheet = false
                }
            )
        }
    }

    if (showBatchDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            title = { Text(stringResource(R.string.provider_models_batch_delete_title)) },
            text = {
                Text(stringResource(R.string.provider_models_batch_delete_confirm, selectedModels.size))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showBatchDeleteConfirm = false
                        val toDelete = selectedModels.toList()
                        models.removeAll(toDelete.toSet())
                        selectedModels.clear()
                        isSelectionMode = false
                        scope.launch {
                            toDelete.forEach { m -> customMetadataStore.remove(providerId, m) }
                            customMetadata = customMetadataStore.all()
                        }
                        saveCurrent()
                    }
                ) {
                    Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirm = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    // 模型拉取结果弹窗
    if (showFetchDialog) {
        key(fetchDialogKey) {
            FetchModelsDialog(
                fetchState = fetchState,
                providerId = providerId,
                modelMetadata = modelMetadata,
                existingModels = models,
                isOnboarding = onboardingStep == OnboardingStep.SIMULATE_FETCH_DIALOG,
                onFetchModels = { viewModel.fetchModels(currentConfig()) },
                onAddModel = { m ->
                    if (m !in models) {
                        models.add(m)
                        saveCurrent()
                    }
                },
                onAddModels = { list ->
                    val toAdd = list.filter { it !in models }
                    if (toAdd.isNotEmpty()) {
                        models.addAll(toAdd)
                        saveCurrent()
                    }
                },
                onDismiss = {
                    showFetchDialog = false
                    viewModel.resetFetchState()
                },
                onOnboardingModelAdded = onOnboardingModelAdded,
                onOnboardingDismissFetchDialog = onOnboardingDismissFetchDialog
            )
        }
    }
}

internal fun defaultProviderBaseUrl(type: ProviderType): String = when (type) {
    ProviderType.ANTHROPIC -> "https://api.anthropic.com/"
    ProviderType.GEMINI -> "https://generativelanguage.googleapis.com/"
    else -> "https://api.openai.com/"
}

/** 提供商类型选择底部弹窗，样式与主题选择弹窗一致。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProviderProxyPage(
    config: ProxyConfig,
    testState: SettingsViewModel.ProxyTestUiState,
    onBack: () -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onSetType: (ProxyType) -> Unit,
    onSetHost: (String) -> Unit,
    onSetPort: (Int) -> Unit,
    onSetUsername: (String) -> Unit,
    onSetPassword: (String) -> Unit,
    onTestProxy: (String) -> Unit
) {
    Scaffold(
        containerColor = settingsPageBackground(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.proxy_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = settingsPageBackground(),
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(FeatherIcons.ArrowLeft, contentDescription = stringResource(R.string.common_back))
                    }
                }
            )
        }
    ) { padding ->
        ProxySection(
            config = config,
            testState = testState,
            onTestProxy = onTestProxy,
            onSetEnabled = onSetEnabled,
            onSetType = onSetType,
            onSetHost = onSetHost,
            onSetPort = onSetPort,
            onSetUsername = onSetUsername,
            onSetPassword = onSetPassword,
            onSetNoProxy = {},
            showNoProxy = false,
            modifier = Modifier.padding(padding)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProviderTypeSelectionSheet(
    selected: ProviderType,
    onSelected: (ProviderType) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState()
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = Spacing.xl)
        ) {
            Text(
                text = stringResource(R.string.provider_section_type),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(horizontal = Spacing.lg)
                    .padding(bottom = Spacing.md)
            )
            ProviderType.entries.forEach { providerType ->
                val isSelected = providerType == selected
                Surface(
                    onClick = {
                        onDismiss()
                        onSelected(providerType)
                    },
                    color = Color.Transparent
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = providerTypeLabel(providerType),
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSelected) {
                            Icon(
                                imageVector = FeatherIcons.Check,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun providerTypeLabel(type: ProviderType): String = when (type) {
    ProviderType.OPENAI -> "OpenAI"
    ProviderType.ANTHROPIC -> "Anthropic"
    ProviderType.GEMINI -> "Gemini"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScriptPickerBottomSheet(
    scripts: List<String>,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = Spacing.xl)
        ) {
            Text(
                text = stringResource(R.string.provider_dashboard_select_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .padding(horizontal = Spacing.lg)
                    .padding(bottom = Spacing.sm)
            )
            Text(
                text = stringResource(R.string.provider_dashboard_script_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(horizontal = Spacing.lg)
                    .padding(bottom = Spacing.md)
            )

            if (scripts.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(Spacing.xl),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.provider_dashboard_no_scripts),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                scripts.forEach { scriptName ->
                    Surface(
                        onClick = { onSelect(scriptName) },
                        color = Color.Transparent
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = FeatherIcons.FileText,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(Spacing.md))
                            Text(
                                text = scriptName,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 脚本原始输出底部弹窗。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RawOutputBottomSheet(
    rawOutput: String,
    onDismiss: () -> Unit
) {
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.semanticColors.cardSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            // 顶栏：标题 + 复制按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.provider_dashboard_raw_output),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                IconButton(
                    onClick = {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("rawOutput", rawOutput)))
                        }
                        copied = true
                        Toast.makeText(context, context.getString(R.string.common_copy_success), Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = if (copied) FeatherIcons.Check else FeatherIcons.Copy,
                        contentDescription = stringResource(R.string.common_copy),
                        tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // 原始输出内容容器
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.semanticColors.mutedSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(Spacing.md)
                ) {
                    Text(
                        text = rawOutput,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 18.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@Composable
private fun DashboardTestResultBox(
    state: ProviderDashboardState,
    providerName: String = ""
) {
    var lastSuccessResult by remember { mutableStateOf<ProviderDashboardResult?>(null) }
    var lastError by remember { mutableStateOf<String?>(null) }
    var lastRawOutput by remember { mutableStateOf("") }
    var isExpanded by remember { mutableStateOf(false) }
    var showRawOutputSheet by remember { mutableStateOf(false) }
    val light = settingsLightMode()

    LaunchedEffect(state) {
        when (state) {
            is ProviderDashboardState.Success -> {
                lastSuccessResult = state.result
                lastRawOutput = state.result.rawOutput
                lastError = null
            }
            is ProviderDashboardState.Error -> {
                lastError = state.message
                lastRawOutput = state.rawOutput
                lastSuccessResult = null
            }
            is ProviderDashboardState.Loading -> {
                // 保持已有的 lastSuccessResult，不清除，防止高度塌陷
            }
            ProviderDashboardState.Idle -> {
                lastSuccessResult = null
                lastError = null
                lastRawOutput = ""
            }
        }
    }

    val isRunning = state is ProviderDashboardState.Loading

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        if (lastSuccessResult != null) {
            val card = lastSuccessResult!!.card
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.semanticColors.mutedSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (isRunning) 0.6f else 1f)
            ) {
                if (!isExpanded) {
                    // 折叠状态（Compact）
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { isExpanded = true }
                            .padding(start = Spacing.md, top = 8.dp, bottom = 8.dp, end = Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (providerName.isNotBlank()) {
                            Text(
                                text = providerName,
                                style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(end = Spacing.md)
                            )
                        }
                        Box(modifier = Modifier.weight(1f)) {
                            AdaptiveCardView(
                                card = card,
                                isExpanded = false
                            )
                        }
                        if (lastRawOutput.isNotBlank()) {
                            IconButton(
                                onClick = { showRawOutputSheet = true },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = FeatherIcons.Terminal,
                                    contentDescription = stringResource(R.string.provider_dashboard_raw_output),
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        IconButton(
                            onClick = { isExpanded = true },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = FeatherIcons.ChevronDown,
                                contentDescription = stringResource(R.string.common_expand),
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    // 展开状态
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = providerName.ifBlank { stringResource(R.string.provider_dashboard_preview_title) },
                                style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (lastRawOutput.isNotBlank()) {
                                    IconButton(
                                        onClick = { showRawOutputSheet = true },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = FeatherIcons.Terminal,
                                            contentDescription = stringResource(R.string.provider_dashboard_raw_output),
                                            modifier = Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { isExpanded = false },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = FeatherIcons.ChevronUp,
                                        contentDescription = stringResource(R.string.common_collapse),
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        AdaptiveCardView(
                            card = card,
                            isExpanded = true
                        )
                    }
                }
            }
        } else if (lastError != null) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(Spacing.md)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            Icon(
                                imageVector = FeatherIcons.AlertCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                            Column {
                                Text(
                                    text = stringResource(R.string.provider_dashboard_test_failed),
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.error
                                )
                                lastError?.takeIf { it.isNotBlank() }?.let { message ->
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                        }
                        if (lastRawOutput.isNotBlank()) {
                            IconButton(
                                onClick = { showRawOutputSheet = true },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = FeatherIcons.Terminal,
                                    contentDescription = stringResource(R.string.provider_dashboard_raw_output),
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        } else if (isRunning) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(
                    text = stringResource(R.string.provider_dashboard_loading),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (showRawOutputSheet && lastRawOutput.isNotBlank()) {
        RawOutputBottomSheet(
            rawOutput = lastRawOutput,
            onDismiss = { showRawOutputSheet = false }
        )
    }
}

/** 自定义请求头编辑弹窗：Header 名-值列表，发送请求时完全覆盖同名默认头，值支持 {{SESSION_ID}} / {{API_KEY}} 占位符。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProviderHeadersSheet(
    headers: SnapshotStateList<Pair<String, String>>,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val configuration = LocalConfiguration.current
    val screenHeight = configuration.screenHeightDp.dp
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = { WindowInsets(0.dp) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = screenHeight * 0.88f)
                .imePadding()
        ) {
            // 顶部标题栏：居中标题 + 右侧关闭。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Spacer(modifier = Modifier.size(36.dp))
                Text(
                    text = stringResource(R.string.provider_headers_title),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    ),
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurface
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                    Icon(
                        FeatherIcons.X,
                        contentDescription = stringResource(R.string.common_close),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                text = stringResource(R.string.provider_headers_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 8.dp)
            )

            // 列表编辑区：可滚动，超出弹窗高度可滚动查看。
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (headers.isEmpty()) {
                    Text(
                        text = stringResource(R.string.provider_headers_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = Spacing.md)
                    )
                } else {
                    headers.forEachIndexed { index, (name, value) ->
                        Card(
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                AppTextField(
                                    value = name,
                                    onValueChange = { headers[index] = it to value },
                                    label = stringResource(R.string.provider_headers_name),
                                    placeholder = stringResource(R.string.provider_headers_name_hint),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                AppTextField(
                                    value = value,
                                    onValueChange = { headers[index] = name to it },
                                    label = stringResource(R.string.provider_headers_value),
                                    placeholder = stringResource(R.string.provider_headers_value_hint),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    IconButton(
                                        onClick = { headers.removeAt(index) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            FeatherIcons.Trash2,
                                            contentDescription = stringResource(R.string.provider_headers_remove),
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(Spacing.xs))
            }

            // 底部：添加一行 + 完成按钮。
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = Spacing.xl)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    onClick = { headers.add("" to "") },
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            FeatherIcons.Plus,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(Spacing.xs))
                        Text(
                            text = stringResource(R.string.provider_headers_add),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Button(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(stringResource(R.string.common_done))
                }
            }
        }
    }
}

/** 自定义面板 (DIY) 脚本参数编辑弹窗：Key-Value 列表，保存后注入为 AICODE_KEY_<KEY> 环境变量。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProviderScriptParamsSheet(
    params: SnapshotStateList<Pair<String, String>>,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val configuration = LocalConfiguration.current
    val screenHeight = configuration.screenHeightDp.dp
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = { WindowInsets(0.dp) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = screenHeight * 0.88f)
                .imePadding()
        ) {
            // 顶部标题栏：居中标题 + 右侧关闭。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Spacer(modifier = Modifier.size(36.dp))
                Text(
                    text = stringResource(R.string.provider_script_params_title),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    ),
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurface
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                    Icon(
                        FeatherIcons.X,
                        contentDescription = stringResource(R.string.common_close),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                text = stringResource(R.string.provider_script_params_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 8.dp)
            )

            // 列表编辑区：可滚动，超出弹窗高度可滚动查看。
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (params.isEmpty()) {
                    Text(
                        text = stringResource(R.string.provider_script_params_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = Spacing.md)
                    )
                } else {
                    params.forEachIndexed { index, (k, v) ->
                        Card(
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                AppTextField(
                                    value = k,
                                    onValueChange = { params[index] = it to v },
                                    label = stringResource(R.string.provider_script_param_key),
                                    placeholder = stringResource(R.string.provider_script_param_key_hint),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                AppTextField(
                                    value = v,
                                    onValueChange = { params[index] = k to it },
                                    label = stringResource(R.string.provider_script_param_value),
                                    placeholder = stringResource(R.string.provider_script_param_value_hint),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    IconButton(
                                        onClick = { params.removeAt(index) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            FeatherIcons.Trash2,
                                            contentDescription = stringResource(R.string.provider_script_param_remove),
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(Spacing.xs))
            }

            // 底部：添加一行 + 完成按钮。
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = Spacing.xl)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    onClick = { params.add("" to "") },
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            FeatherIcons.Plus,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(Spacing.xs))
                        Text(
                            text = stringResource(R.string.provider_script_param_add),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Button(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(stringResource(R.string.common_done))
                }
            }
        }
    }
}
