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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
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
import com.aicode.core.ui.FloatingSelectionBar
import com.aicode.core.ui.FloatingTabBar
import com.aicode.core.ui.rememberNavigationBarBottomInset
import com.aicode.core.ui.FloatingTabItem
import com.aicode.core.ui.SelectionActionButton
import com.aicode.core.ui.SelectionActionDangerButton
import com.aicode.core.ui.SelectionToggleAction
import com.aicode.feature.settings.data.local.CustomModelMetadataStore
import com.aicode.feature.settings.data.local.ProviderPreset
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.DEFAULT_PROVIDER_MAX_CONCURRENT_REQUESTS
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import com.aicode.feature.agent.domain.provider.model.ProviderKey
import com.aicode.feature.agent.domain.provider.model.ProviderType
import com.aicode.core.net.ProxyConfig
import com.aicode.feature.agent.domain.provider.model.mergeModelMetadata
import com.aicode.feature.agent.domain.provider.model.modelMetadataKey
import com.aicode.feature.settings.presentation.FetchState
import com.aicode.feature.settings.presentation.SettingsViewModel
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowLeft
import android.widget.Toast
import compose.icons.feathericons.Cpu
import compose.icons.feathericons.DownloadCloud
import compose.icons.feathericons.Eye
import compose.icons.feathericons.EyeOff
import compose.icons.feathericons.Folder
import compose.icons.feathericons.Play
import compose.icons.feathericons.Plus
import compose.icons.feathericons.Sliders
import compose.icons.feathericons.X
import com.aicode.feature.agent.domain.provider.model.ProviderDashboardState
import androidx.compose.ui.res.stringResource
import com.aicode.R
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import com.aicode.core.ui.SettingsDivider
import com.aicode.core.ui.SettingsGroup
import com.aicode.core.ui.SettingsGroupHeader
import com.aicode.core.ui.SettingsRow
import com.aicode.core.ui.settingsPageBackground
import com.aicode.core.ui.AppIcon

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
    val editorState = remember { ProviderEditorState(context, initialProvider, presetPrefill) }
    var apiKeyVisible by remember { mutableStateOf(false) }
    val customMetadataStore = remember { CustomModelMetadataStore(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var customMetadata by remember { mutableStateOf<Map<String, ModelMetadata>>(emptyMap()) }
    var editingModel by remember { mutableStateOf<String?>(null) }
    val pagerState = rememberPagerState(initialPage = initialTab) { 2 }
    val navBottom = rememberNavigationBarBottomInset()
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
        derivedStateOf { editorState.models.toSet() }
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

    LaunchedEffect(editorState.type, modelIdSet) {
        viewModel.resolveModelMetadata(editorState.providerId, editorState.type, editorState.models.toList())
    }

    LaunchedEffect(onboardingStep) {
        if (onboardingStep == OnboardingStep.SIMULATE_FETCH_DIALOG) {
            fetchDialogKey++
            showFetchDialog = true
        }
    }

    LaunchedEffect(editorState.providerId) {
        customMetadata = customMetadataStore.all()
    }

    // 拉取成功后自动对齐：远端已不存在的本地模型直接移除（可在「偏好设置」关掉）。拉取失败或返回空列表时不动列表。
    LaunchedEffect(fetchState, showFetchDialog, autoRemoveStaleModels) {
        if (!autoRemoveStaleModels) return@LaunchedEffect
        val state = fetchState
        if (!showFetchDialog || state !is FetchState.Success) return@LaunchedEffect
        val remote = state.models.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (remote.isEmpty()) return@LaunchedEffect
        val stale = editorState.models.filterNot { it in remote }
        if (stale.isNotEmpty()) {
            editorState.models.removeAll(stale)
            editorState.saveCurrent(onSave)
            Toast.makeText(
                context,
                context.getString(R.string.provider_models_aligned_removed, stale.size),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val modelsReorderableState = rememberReorderableLazyListState(modelsListState) { from, to ->
        if (from.index !in editorState.models.indices || to.index !in editorState.models.indices || from.index == to.index) return@rememberReorderableLazyListState
        editorState.models.add(to.index, editorState.models.removeAt(from.index))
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
        editorState.saveCurrent(onSave)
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
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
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
                        AppIcon(FeatherIcons.ArrowLeft, contentDescription = stringResource(R.string.common_back))
                    }
                },
                actions = {
                    if (pagerState.currentPage == 1 && editorState.models.isNotEmpty()) {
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
                        AppIcon(FeatherIcons.Plus, contentDescription = stringResource(R.string.provider_add_model))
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
                            .navigationBarsPadding()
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
                            value = editorState.name,
                            onValueChange = { editorState.name = it }
                        )
                        if (!editorState.multiKeyEnabled) {
                            ProviderTextFieldRow(
                                label = stringResource(R.string.provider_api_key),
                                value = editorState.apiKey,
                                onValueChange = { editorState.apiKey = it },
                                visualTransformation = if (apiKeyVisible) {
                                    VisualTransformation.None
                                } else {
                                    PasswordVisualTransformation()
                                },
                                trailing = {
                                    AppIcon(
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
                            value = editorState.baseUrl,
                            onValueChange = { editorState.baseUrl = it }
                        )
                        SettingsDivider()
                        SettingsRow(
                            icon = null,
                            title = stringResource(R.string.provider_headers_title),
                            subtitle = if (editorState.customHeaders.isEmpty()) {
                                stringResource(R.string.provider_headers_desc)
                            } else {
                                stringResource(R.string.provider_headers_count, editorState.customHeaders.count { it.first.isNotBlank() })
                            },
                            onClick = { showHeadersSheet = true },
                            trailing = {
                                Text(
                                    text = if (editorState.customHeaders.isEmpty()) {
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
                                    text = providerTypeLabel(editorState.type),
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
                            checked = editorState.isEnabled,
                            onCheckedChange = { editorState.isEnabled = it }
                        )
                        SettingsDivider()
                        ProviderTextFieldRow(
                            label = stringResource(R.string.provider_max_concurrent_requests),
                            value = editorState.maxConcurrentRequests,
                            onValueChange = { value ->
                                if (value.all { it in '0'..'9' }) editorState.maxConcurrentRequests = value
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
                            checked = editorState.useFullUrl,
                            onCheckedChange = { editorState.useFullUrl = it }
                        )
                        // 新版端点开关：OpenAI 是 Responses API，Gemini 是 Interactions API，
                        // 共用 useResponseApi 一个字段（语义一致：切到该家的新版统一端点）。
                        if (editorState.type == ProviderType.OPENAI || editorState.type == ProviderType.GEMINI) {
                            SettingsDivider()
                            ProviderSwitchRow(
                                title = stringResource(
                                    if (editorState.type == ProviderType.GEMINI) R.string.provider_interactions_api
                                    else R.string.provider_response_api
                                ),
                                checked = editorState.useResponseApi,
                                onCheckedChange = { editorState.useResponseApi = it }
                            )
                        }
                        if (editorState.type == ProviderType.OPENAI && editorState.useResponseApi) {
                            SettingsDivider()
                            ProviderSwitchRow(
                                title = stringResource(R.string.provider_response_websocket_title),
                                subtitle = stringResource(R.string.provider_response_websocket_subtitle),
                                checked = editorState.useResponseWebSocket,
                                onCheckedChange = { editorState.useResponseWebSocket = it }
                            )
                        }
                        if (editorState.type == ProviderType.OPENAI) {
                            SettingsDivider()
                            ProviderSwitchRow(
                                title = stringResource(R.string.provider_cache_openai_chat_title),
                                subtitle = stringResource(R.string.provider_cache_openai_chat_subtitle),
                                checked = editorState.openaiChatCacheKey,
                                onCheckedChange = { editorState.openaiChatCacheKey = it }
                            )
                        }
                        if (editorState.type == ProviderType.ANTHROPIC) {
                            SettingsDivider()
                            ProviderSwitchRow(
                                title = stringResource(R.string.provider_cache_anthropic_title),
                                subtitle = stringResource(R.string.provider_cache_anthropic_subtitle),
                                checked = editorState.anthropicCacheBreakpoints,
                                onCheckedChange = { editorState.anthropicCacheBreakpoints = it }
                            )
                        }
                        SettingsDivider()
                        ProviderSwitchRow(
                            title = stringResource(R.string.provider_multi_key_title),
                            subtitle = stringResource(R.string.provider_multi_key_subtitle),
                            checked = editorState.multiKeyEnabled,
                            onCheckedChange = { enabled ->
                                editorState.multiKeyEnabled = enabled
                                // 开启时把已填的单 Key 带进列表，避免输入框隐藏后看起来「刚填的 Key 丢了」。
                                if (enabled && editorState.apiKeys.isEmpty() && editorState.apiKey.isNotBlank()) editorState.apiKeys.add(ProviderKey(editorState.apiKey))
                            }
                        )
                        if (editorState.multiKeyEnabled) {
                            SettingsDivider()
                            SettingsRow(
                                icon = null,
                                title = stringResource(R.string.provider_multi_key_manage),
                                onClick = { showKeysPage = true },
                                trailing = {
                                    Text(
                                        text = stringResource(
                                            R.string.provider_multi_key_summary,
                                            editorState.apiKeys.count { it.value.isNotBlank() },
                                            keyRotationStrategyLabel(editorState.keyRotationStrategy)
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
                                    text = if (editorState.proxyEnabled) {
                                        "${proxyTypeLabel(editorState.proxyType)} ${editorState.proxyHost}:${editorState.proxyPort}"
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
                            value = editorState.dashboardScriptPath,
                            onValueChange = { editorState.dashboardScriptPath = it },
                            placeholder = stringResource(R.string.provider_dashboard_script_placeholder),
                            trailing = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (editorState.dashboardScriptPath.isNotBlank()) {
                                        IconButton(
                                            onClick = { editorState.dashboardScriptPath = "" },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            AppIcon(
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
                                        AppIcon(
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
                                    viewModel.testDashboardScript(editorState.currentConfig(), editorState.dashboardScriptPath)
                                },
                                enabled = editorState.dashboardScriptPath.isNotBlank() && dashboardTestState !is ProviderDashboardState.Loading,
                                modifier = Modifier.size(36.dp)
                            ) {
                                if (dashboardTestState is ProviderDashboardState.Loading) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                } else {
                                    AppIcon(
                                        imageVector = FeatherIcons.Play,
                                        contentDescription = stringResource(R.string.provider_dashboard_run_test),
                                        tint = if (editorState.dashboardScriptPath.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                        SettingsDivider()
                        SettingsRow(
                            icon = null,
                            title = stringResource(R.string.provider_script_params_title),
                            subtitle = if (editorState.scriptParams.isEmpty()) {
                                stringResource(R.string.provider_script_params_desc)
                            } else {
                                stringResource(R.string.provider_script_params_count, editorState.scriptParams.count { it.first.isNotBlank() })
                            },
                            onClick = { showScriptParamsSheet = true },
                            trailing = {
                                Text(
                                    text = if (editorState.scriptParams.isEmpty()) {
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
                                providerName = editorState.name.ifBlank { stringResource(R.string.provider_dashboard_preview_title) }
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
                            stringResource(R.string.provider_models_count, editorState.models.size),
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
                            AppIcon(FeatherIcons.DownloadCloud, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(Spacing.xs))
                            Text(stringResource(R.string.provider_fetch_models))
                        }
                    }
                    if (editorState.models.isEmpty()) {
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
                            contentPadding = PaddingValues(bottom = (if (isSelectionMode) 88.dp else 70.dp) + navBottom)
                        ) {
                            itemsIndexed(
                                items = editorState.models,
                                key = { _, model -> model }
                            ) { index, model ->
                                ReorderableItem(
                                    state = modelsReorderableState,
                                    key = model
                                ) { isDragging ->
                                    val isFirst = index == 0
                                    val isLast = index == editorState.models.lastIndex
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
                                            metadata = mergeModelMetadata(model, modelMetadata[modelMetadataKey(editorState.providerId, model)], customMetadata[modelMetadataKey(editorState.providerId, model)]),
                                            testing = model in testing,
                                            result = testResults[model],
                                            onTest = { viewModel.testModel(editorState.currentConfig(), model) },
                                            onEdit = {
                                                editingModel = model
                                                showAddModelSheet = true
                                            },
                                            onRemove = {
                                                editorState.models.remove(model)
                                                selectedModels.remove(model)
                                                scope.launch {
                                                    customMetadataStore.remove(editorState.providerId, model)
                                                    customMetadata = customMetadataStore.all()
                                                }
                                                editorState.saveCurrent(onSave)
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
                                                        editorState.saveCurrent(onSave)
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

            val allModelsSelected = editorState.models.isNotEmpty() && selectedModels.size == editorState.models.size
            FloatingSelectionBar(
                visible = isSelectionMode,
                selectedCount = selectedModels.size,
                allSelected = allModelsSelected,
                onToggleSelectAll = {
                    if (allModelsSelected) {
                        selectedModels.clear()
                    } else {
                        selectedModels.clear()
                        selectedModels.addAll(editorState.models)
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
                            viewModel.testModel(editorState.currentConfig(), m)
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
            selected = editorState.type,
            onSelected = { editorState.type = it },
            onDismiss = { showTypeSheet = false }
        )
    }

    if (showProxyPage) {
        ProviderProxyPage(
            config = ProxyConfig(
                enabled = editorState.proxyEnabled,
                type = editorState.proxyType,
                host = editorState.proxyHost,
                port = editorState.proxyPort,
                username = editorState.proxyUsername,
                password = editorState.proxyPassword
            ),
            testState = proxyTestState,
            onBack = { showProxyPage = false },
            onSetEnabled = { editorState.proxyEnabled = it },
            onSetType = { editorState.proxyType = it },
            onSetHost = { editorState.proxyHost = it },
            onSetPort = { editorState.proxyPort = it },
            onSetUsername = { editorState.proxyUsername = it },
            onSetPassword = { editorState.proxyPassword = it },
            onTestProxy = { url ->
                viewModel.testProxy(
                    ProxyConfig(
                        enabled = true,
                        type = editorState.proxyType,
                        host = editorState.proxyHost,
                        port = editorState.proxyPort,
                        username = editorState.proxyUsername,
                        password = editorState.proxyPassword
                    ),
                    url
                )
            }
        )
    }

    if (showKeysPage) {
        ProviderKeysPage(
            keys = editorState.apiKeys,
            strategy = editorState.keyRotationStrategy,
            cooldownMinutes = editorState.keyCooldownMinutes,
            switchStatusCodes = editorState.keySwitchStatusCodes,
            onBack = { showKeysPage = false },
            onSetStrategy = { editorState.keyRotationStrategy = it },
            onSetCooldownMinutes = { editorState.keyCooldownMinutes = it },
            onSetSwitchStatusCodes = { editorState.keySwitchStatusCodes = it }
        )
    }

    if (showScriptPickerSheet) {
        ScriptPickerBottomSheet(
            scripts = dashboardScripts,
            onSelect = { selectedScript ->
                editorState.dashboardScriptPath = selectedScript
                showScriptPickerSheet = false
            },
            onDismiss = { showScriptPickerSheet = false }
        )
    }

    if (showHeadersSheet) {
        ProviderHeadersSheet(
            headers = editorState.customHeaders,
            onDismiss = { showHeadersSheet = false }
        )
    }

    if (showScriptParamsSheet) {
        ProviderScriptParamsSheet(
            params = editorState.scriptParams,
            onDismiss = { showScriptParamsSheet = false }
        )
    }

    if (showAddModelSheet) {
        key(editingModel) {
            AddModelSheet(
                existingModels = editorState.models,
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
                initial = editingModel?.let { mergeModelMetadata(it, modelMetadata[modelMetadataKey(editorState.providerId, it)], customMetadata[modelMetadataKey(editorState.providerId, it)]) },
                resolveDefault = { id -> viewModel.resolveAutoModelMetadata(editorState.type, id) },
                onSave = { model, meta ->
                    val editing = editingModel
                    if (editing != null && model != editing) {
                        val idx = editorState.models.indexOf(editing)
                        if (idx >= 0) editorState.models[idx] = model else editorState.models.add(model)
                    } else if (model !in editorState.models) {
                        editorState.models.add(model)
                    }
                    scope.launch {
                        if (editing != null && model != editing) {
                            customMetadataStore.remove(editorState.providerId, editing)
                        }
                        customMetadataStore.put(editorState.providerId, model, meta)
                        customMetadata = customMetadataStore.all()
                    }
                    editorState.saveCurrent(onSave)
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
                        editorState.models.removeAll(toDelete.toSet())
                        selectedModels.clear()
                        isSelectionMode = false
                        scope.launch {
                            toDelete.forEach { m -> customMetadataStore.remove(editorState.providerId, m) }
                            customMetadata = customMetadataStore.all()
                        }
                        editorState.saveCurrent(onSave)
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
                providerId = editorState.providerId,
                modelMetadata = modelMetadata,
                existingModels = editorState.models,
                isOnboarding = onboardingStep == OnboardingStep.SIMULATE_FETCH_DIALOG,
                onFetchModels = { viewModel.fetchModels(editorState.currentConfig()) },
                onAddModel = { m ->
                    if (m !in editorState.models) {
                        editorState.models.add(m)
                        editorState.saveCurrent(onSave)
                    }
                },
                onAddModels = { list ->
                    val toAdd = list.filter { it !in editorState.models }
                    if (toAdd.isNotEmpty()) {
                        editorState.models.addAll(toAdd)
                        editorState.saveCurrent(onSave)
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

internal fun providerTypeLabel(type: ProviderType): String = when (type) {
    ProviderType.OPENAI -> "OpenAI"
    ProviderType.ANTHROPIC -> "Anthropic"
    ProviderType.GEMINI -> "Gemini"
}
